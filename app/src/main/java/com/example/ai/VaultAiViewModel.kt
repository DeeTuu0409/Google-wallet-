package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.BarcodeKind
import com.example.data.DecryptedPass
import com.example.data.GoogleWalletWebImporter
import com.example.data.PassCategory
import com.example.data.PassSource
import com.example.data.UniversalFileImporter
import com.example.data.ValueUnit
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

private const val TAG = "VaultAiViewModel"
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MAX_INLINE_IMAGE_BYTES = 18 * 1024 * 1024

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class AiChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val isUser: Boolean,
    val text: String
)

sealed interface AiExtractUiState {
    data object Idle : AiExtractUiState
    data object Loading : AiExtractUiState
    data class BatchLoading(val currentIndex: Int, val totalFiles: Int, val fileName: String) : AiExtractUiState
    data class Success(val pass: DecryptedPass, val summary: String) : AiExtractUiState
    data class BatchSuccess(val passes: List<DecryptedPass>, val summary: String) : AiExtractUiState
    data class Error(val message: String) : AiExtractUiState
}

sealed interface AiChatUiState {
    data object Idle : AiChatUiState
    data object Loading : AiChatUiState
    data class Streaming(val partialText: String) : AiChatUiState
    data class Error(val message: String) : AiChatUiState
}

class VaultAiViewModel : ViewModel() {
    private val advisorSystemPrompt = content {
        text(
            "You are VaultPass Advisor, a concise, practical mobile security and digital wallet assistant. " +
                "Help users harden Google Wallet, organize passes/loyalty points, verify suspicious tickets, " +
                "and migrate .pkpass, PDF, CSV, JSON, or screenshot passes safely. " +
                "Never ask users to paste full credit card numbers, CVVs, SSNs, or passwords. " +
                "Remind users when relevant that Android sandboxes Google Wallet directly, so passes transfer via user-initiated imports."
        )
    }

    private val passExtractionSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Concise pass, loyalty card, or ticket title"),
            "issuer" to Schema.string(description = "Brand, airline, store, or issuing organization"),
            "category" to Schema.enumeration(
                values = PassCategory.entries.map { it.name },
                description = "Best matching VaultPass category"
            ),
            "barcodeKind" to Schema.enumeration(
                values = BarcodeKind.entries.map { it.name },
                description = "Barcode format if clearly identifiable, otherwise NONE"
            ),
            "primaryValue" to Schema.string(description = "Confirmation code, member ID, or pass number if shown; empty string if sensitive full card number or absent"),
            "expiry" to Schema.string(description = "Expiration or event date (YYYY-MM-DD or MM/YY) if present"),
            "valueAmount" to Schema.double(description = "Numeric monetary balance or points balance if present", nullable = true),
            "valueUnit" to Schema.enumeration(
                values = ValueUnit.entries.map { it.name },
                description = "Unit matching valueAmount, or NONE"
            ),
            "notes" to Schema.string(description = "Short helpful details like gate, seat, tier, or restrictions"),
            "summary" to Schema.string(description = "One-sentence summary of what was extracted")
        ),
        optionalProperties = listOf("valueAmount", "expiry", "primaryValue", "notes")
    )

    private val batchExtractionSchema = Schema.obj(
        properties = mapOf(
            "passes" to Schema.array(
                items = passExtractionSchema,
                description = "All passes, tickets, gift cards, or loyalty balances found in the file"
            ),
            "summary" to Schema.string(description = "Brief one-sentence overview of what was extracted")
        )
    )

    private fun createChatModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            systemInstruction = advisorSystemPrompt,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private fun createExtractorModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = passExtractionSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private fun createBatchExtractorModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = batchExtractionSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryChatModel by lazy { createChatModel(PRIMARY_MODEL, ThinkingLevel.LOW) }
    private val fallbackChatModel by lazy { createChatModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL) }

    private val primaryExtractorModel by lazy { createExtractorModel(PRIMARY_MODEL, ThinkingLevel.LOW) }
    private val fallbackExtractorModel by lazy { createExtractorModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL) }

    private val primaryBatchModel by lazy { createBatchExtractorModel(PRIMARY_MODEL, ThinkingLevel.LOW) }
    private val fallbackBatchModel by lazy { createBatchExtractorModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL) }

    private val chatHistory = mutableListOf<Content>()

    private val _messages = MutableStateFlow(
        listOf(
            AiChatMessage(
                isUser = false,
                text = "Ask me how to harden Google Wallet, organize loyalty balances, spot fake tickets, or migrate passes from emails and screenshots. Please avoid sharing full card numbers, CVVs, or passwords."
            )
        )
    )
    val messages: StateFlow<List<AiChatMessage>> = _messages.asStateFlow()

    private val _chatUiState = MutableStateFlow<AiChatUiState>(AiChatUiState.Idle)
    val chatUiState: StateFlow<AiChatUiState> = _chatUiState.asStateFlow()

    private val _extractUiState = MutableStateFlow<AiExtractUiState>(AiExtractUiState.Idle)
    val extractUiState: StateFlow<AiExtractUiState> = _extractUiState.asStateFlow()

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model hit transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    fun sendChatMessage(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty() || _chatUiState.value is AiChatUiState.Loading || _chatUiState.value is AiChatUiState.Streaming) {
            return
        }

        _messages.value = _messages.value + AiChatMessage(isUser = true, text = trimmed)
        _chatUiState.value = AiChatUiState.Loading

        viewModelScope.launch {
            try {
                val replyText = runWithFallback(primaryChatModel, fallbackChatModel) { model ->
                    val chat = model.startChat(history = chatHistory.toList())
                    val buffer = StringBuilder()
                    chat.sendMessageStream(trimmed).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            buffer.append(delta)
                            _chatUiState.value = AiChatUiState.Streaming(buffer.toString())
                        }
                    }
                    buffer.toString()
                }
                if (replyText.isNotBlank()) {
                    chatHistory.add(content("user") { text(trimmed) })
                    chatHistory.add(content("model") { text(replyText) })
                    _messages.value = _messages.value + AiChatMessage(isUser = false, text = replyText)
                    _chatUiState.value = AiChatUiState.Idle
                } else {
                    _chatUiState.value = AiChatUiState.Error("Gemini returned an empty response. Please try again.")
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Chat timed out after fallback", e)
                _chatUiState.value = AiChatUiState.Error("Request timed out. Please check your connection and retry.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini chat failed", e)
                _chatUiState.value = AiChatUiState.Error(e.localizedMessage ?: "Failed to reach Gemini.")
            }
        }
    }

    fun extractPassFromText(rawText: String) {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return

        _extractUiState.value = AiExtractUiState.Loading
        viewModelScope.launch {
            try {
                val prompt = "Extract structured digital wallet pass, loyalty card, ticket, or balance info from this text. " +
                    "Do not invent missing fields. Leave primaryValue empty if it looks like a full credit/debit card number.\n\n$trimmed"
                val jsonString = runWithFallback(primaryExtractorModel, fallbackExtractorModel) { model ->
                    val buffer = StringBuilder()
                    model.generateContentStream(prompt).collect { chunk ->
                        buffer.append(chunk.text.orEmpty())
                    }
                    buffer.toString()
                }
                handleExtractedJson(jsonString)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Text pass extraction timed out", e)
                _extractUiState.value = AiExtractUiState.Error("Extraction timed out. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Text pass extraction failed", e)
                _extractUiState.value = AiExtractUiState.Error(e.localizedMessage ?: "Could not extract pass details.")
            }
        }
    }

    fun extractPassFromImage(context: Context, uri: Uri) {
        _extractUiState.value = AiExtractUiState.Loading
        viewModelScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) { decodeScaledBitmap(context, uri) }
                    ?: throw IllegalStateException("Could not decode the selected image.")
                val multimodalPrompt = content {
                    image(bitmap)
                    text(
                        "Extract digital wallet pass, ticket, loyalty reward balance, or gift card metadata from this image. " +
                            "Do NOT output full payment card PANs, CVVs, or SSNs in primaryValue."
                    )
                }
                val jsonString = try {
                    runWithFallback(primaryExtractorModel, fallbackExtractorModel) { model ->
                        val buffer = StringBuilder()
                        model.generateContentStream(multimodalPrompt).collect { chunk ->
                            buffer.append(chunk.text.orEmpty())
                        }
                        buffer.toString()
                    }
                } finally {
                    bitmap.recycle()
                }
                handleExtractedJson(jsonString)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Image pass extraction timed out", e)
                _extractUiState.value = AiExtractUiState.Error("Image analysis timed out. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Image pass extraction failed", e)
                _extractUiState.value = AiExtractUiState.Error(e.localizedMessage ?: "Could not analyze image.")
            }
        }
    }

    /**
     * Auto AI File Import: accepts any user-picked file(s) — PDFs, screenshots, emails, HTML,
     * JSON, CSV, TXT, PKPASS, or Takeout ZIPs — using fast local structured parsing first and
     * Gemini multimodal/text AI extraction for unstructured files.
     */
    fun extractPassesFromFiles(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val appContext = context.applicationContext
        viewModelScope.launch {
            val allPasses = mutableListOf<DecryptedPass>()
            var aiAnalyzedCount = 0
            var localParsedCount = 0
            var lastError: String? = null

            for ((index, uri) in uris.withIndex()) {
                val fileName = queryFileName(appContext, uri)
                _extractUiState.value = AiExtractUiState.BatchLoading(
                    currentIndex = index + 1,
                    totalFiles = uris.size,
                    fileName = fileName
                )
                try {
                    // 1. Fast offline structured parser first (PKPASS, Takeout ZIP, Wallet JSON, HTML, CSV, ICS, VCF)
                    val ext = fileName.substringAfterLast('.', "").lowercase()
                    val mime = appContext.contentResolver.getType(uri).orEmpty().lowercase()
                    if (ext in setOf("pkpass", "pkpasses", "zip", "ics", "vcf", "json", "csv", "html", "htm")) {
                        val offlinePasses = withContext(Dispatchers.IO) {
                            runCatching { UniversalFileImporter.parseUriForPreview(appContext, uri) }
                                .getOrDefault(emptyList())
                        }
                        if (offlinePasses.isNotEmpty()) {
                            localParsedCount += offlinePasses.size
                            allPasses.addAll(offlinePasses)
                            continue
                        }
                    }

                    // 2. For images, PDFs, emails, HTML, JSON, CSV, TXT, or unstructured docs -> Gemini AI
                    val isImage = mime.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "webp", "bmp")
                    val isPdf = mime == "application/pdf" || ext == "pdf"
                    val promptContent = withContext(Dispatchers.IO) {
                        when {
                            isImage -> {
                                val bmp = decodeScaledBitmap(appContext, uri)
                                    ?: throw IllegalStateException("Could not decode image $fileName.")
                                bmp to content {
                                    image(bmp)
                                    text(
                                        "Extract ALL digital wallet passes, tickets, loyalty cards, gift cards, or reward balances from '$fileName'. " +
                                            "Do NOT output full payment card PANs, CVVs, or SSNs in primaryValue."
                                    )
                                }
                            }
                            isPdf -> {
                                val pdfBytes = readBytesBounded(appContext, uri, 10 * 1024 * 1024)
                                    ?: throw IllegalStateException("Could not read PDF $fileName.")
                                null to content {
                                    inlineData(pdfBytes, "application/pdf")
                                    text(
                                        "Extract ALL digital wallet passes, boarding passes, tickets, gift cards, or loyalty balances from PDF '$fileName'. " +
                                            "Do NOT output full payment card PANs, CVVs, or SSNs in primaryValue."
                                    )
                                }
                            }
                            else -> {
                                val rawBytes = readBytesBounded(appContext, uri, 2 * 1024 * 1024)
                                    ?: throw IllegalStateException("Could not read $fileName.")
                                // Try Google Wallet Web JWT/JSON offline fast path first if it contains structured Wallet data
                                val text = String(rawBytes, Charsets.UTF_8)
                                val webParsed = if (ext in setOf("json", "html", "htm", "txt", "eml")) {
                                    GoogleWalletWebImporter.parseSharedTextOrLink(text, fileName).passes
                                } else emptyList()
                                if (webParsed.isNotEmpty()) {
                                    localParsedCount += webParsed.size
                                    allPasses.addAll(webParsed)
                                    null to null
                                } else {
                                    val snippet = text
                                        .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                                        .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                                        .replace(Regex("\\s+"), " ")
                                        .take(60_000)
                                    if (snippet.isBlank()) throw IllegalStateException("$fileName appears empty.")
                                    null to content {
                                        text(
                                            "Extract ALL digital wallet passes, tickets, loyalty programs, confirmation codes, and monetary/points balances from file '$fileName'. " +
                                                "Do not invent missing fields. Leave primaryValue empty for full payment card numbers.\n\n$snippet"
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val bitmapToRecycle = promptContent.first
                    val aiPrompt = promptContent.second ?: continue
                    try {
                        val jsonString = runWithFallback(primaryBatchModel, fallbackBatchModel) { model ->
                            val buffer = StringBuilder()
                            model.generateContentStream(aiPrompt).collect { chunk ->
                                buffer.append(chunk.text.orEmpty())
                            }
                            buffer.toString()
                        }
                        val (parsedPasses, _) = parseBatchExtractedJson(jsonString)
                        if (parsedPasses.isNotEmpty()) {
                            aiAnalyzedCount += parsedPasses.size
                            allPasses.addAll(parsedPasses)
                        }
                    } finally {
                        bitmapToRecycle?.recycle()
                    }
                } catch (e: TimeoutCancellationException) {
                    Log.e(TAG, "Auto AI import timed out for $fileName", e)
                    lastError = "Timed out analyzing $fileName."
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Auto AI import failed for $fileName", e)
                    lastError = e.localizedMessage ?: "Failed to analyze $fileName."
                }
            }

            val deduped = allPasses.distinctBy {
                "${it.title.lowercase()}|${it.primaryValue.lowercase()}|${it.category.name}"
            }
            if (deduped.isNotEmpty()) {
                val breakdown = buildList {
                    if (aiAnalyzedCount > 0) add("$aiAnalyzedCount via Gemini AI")
                    if (localParsedCount > 0) add("$localParsedCount via fast offline parser")
                }.joinToString(" · ")
                val suffix = if (breakdown.isNotEmpty()) " ($breakdown)" else ""
                _extractUiState.value = AiExtractUiState.BatchSuccess(
                    passes = deduped,
                    summary = "Found ${deduped.size} pass${if (deduped.size == 1) "" else "es"} from ${uris.size} file${if (uris.size == 1) "" else "s"}$suffix."
                )
            } else {
                _extractUiState.value = AiExtractUiState.Error(
                    lastError ?: "No passes, tickets, or loyalty balances were detected in the selected file(s)."
                )
            }
        }
    }

    fun removeBatchExtractedPass(passId: String) {
        val current = _extractUiState.value
        if (current is AiExtractUiState.BatchSuccess) {
            val remaining = current.passes.filterNot { it.id == passId }
            _extractUiState.value = if (remaining.isEmpty()) {
                AiExtractUiState.Idle
            } else {
                current.copy(passes = remaining)
            }
        }
    }

    private fun queryFileName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "file" } ?: "file"
    }

    private fun readBytesBounded(context: Context, uri: Uri, maxBytes: Int): ByteArray? {
        return context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > maxBytes) {
                    throw IllegalArgumentException("File exceeds ${maxBytes / (1024 * 1024)} MB AI analysis limit.")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    private fun handleExtractedJson(rawJson: String) {
        if (rawJson.isBlank()) {
            _extractUiState.value = AiExtractUiState.Error("Gemini returned empty pass data.")
            return
        }
        val parsed = runCatching { parseExtractedPassJson(rawJson) }
        parsed.onSuccess { (pass, summary) ->
            _extractUiState.value = AiExtractUiState.Success(pass = pass, summary = summary)
        }.onFailure { err ->
            Log.e(TAG, "Failed to parse Gemini JSON output", err)
            _extractUiState.value = AiExtractUiState.Error(
                "Gemini returned unexpected formatting. Please retry or shorten the pasted text."
            )
        }
    }

    internal companion object {
        fun redactPaymentCardPan(candidate: String): String {
            val digits = candidate.filter { it.isDigit() }
            if (digits.length in 13..19 && passesLuhnCheck(digits)) {
                return "•••• ${digits.takeLast(4)}"
            }
            return candidate
        }

        fun passesLuhnCheck(digits: String): Boolean {
            if (digits.any { !it.isDigit() } || digits.length < 13) return false
            var sum = 0
            var doubleDigit = false
            for (i in digits.length - 1 downTo 0) {
                var d = digits[i] - '0'
                if (doubleDigit) {
                    d *= 2
                    if (d > 9) d -= 9
                }
                sum += d
                doubleDigit = !doubleDigit
            }
            return sum % 10 == 0
        }

        fun parseExtractedPassJson(rawJson: String): Pair<DecryptedPass, String> {
            val obj = JSONObject(rawJson)
            val title = obj.optString("title", "").ifBlank { "Extracted Pass" }
            val issuer = obj.optString("issuer", "")
            val category = runCatching {
                PassCategory.valueOf(obj.optString("category", PassCategory.OTHER.name))
            }.getOrDefault(PassCategory.OTHER)
            val barcodeKind = runCatching {
                BarcodeKind.valueOf(obj.optString("barcodeKind", BarcodeKind.NONE.name))
            }.getOrDefault(BarcodeKind.NONE)
            val rawPrimary = obj.optString("primaryValue", "").trim()
            val safePrimary = redactPaymentCardPan(rawPrimary)
            val wasRedacted = safePrimary != rawPrimary
            val expiry = obj.optString("expiry", "").trim()
            val amount = if (obj.has("valueAmount") && !obj.isNull("valueAmount")) {
                obj.optDouble("valueAmount").takeIf { it.isFinite() }
            } else null
            val unit = runCatching {
                ValueUnit.valueOf(obj.optString("valueUnit", ValueUnit.NONE.name))
            }.getOrDefault(if (amount != null) ValueUnit.USD else ValueUnit.NONE)
            val baseNotes = obj.optString("notes", "").trim()
            val notes = if (wasRedacted) {
                listOf(baseNotes, "Card number masked for safety.")
                    .filter { it.isNotBlank() }.joinToString("\n")
            } else baseNotes
            val summary = obj.optString("summary", "Ready to save to your encrypted vault.")
            val now = System.currentTimeMillis()

            val pass = DecryptedPass(
                id = UUID.randomUUID().toString(),
                title = title,
                issuer = issuer,
                category = category,
                barcodeKind = if (!wasRedacted && safePrimary.isNotBlank() && barcodeKind == BarcodeKind.NONE) {
                    BarcodeKind.QR_CODE
                } else if (wasRedacted) {
                    BarcodeKind.NONE
                } else barcodeKind,
                holderName = "",
                primaryValue = safePrimary,
                secondaryValue = "",
                expiry = expiry,
                notes = notes,
                source = PassSource.JSON,
                isPinned = false,
                isFromGoogleWallet = true,
                attachedFileId = null,
                createdAt = now,
                updatedAt = now,
                valueAmount = amount,
                valueUnit = if (amount != null && unit == ValueUnit.NONE) ValueUnit.USD else unit
            )
            return pass to summary
        }

        fun parseBatchExtractedJson(rawJson: String): Pair<List<DecryptedPass>, String> {
            val obj = JSONObject(rawJson)
            val arr = obj.optJSONArray("passes")
            val summary = obj.optString("summary", "")
            if (arr == null || arr.length() == 0) {
                // Support fallback if model emitted single pass object directly
                return if (obj.has("title") || obj.has("issuer")) {
                    val (single, s) = parseExtractedPassJson(rawJson)
                    listOf(single) to summary.ifBlank { s }
                } else {
                    emptyList<DecryptedPass>() to summary
                }
            }
            val list = mutableListOf<DecryptedPass>()
            for (i in 0 until minOf(arr.length(), 100)) {
                val item = arr.optJSONObject(i) ?: continue
                runCatching { parseExtractedPassJson(item.toString()).first }
                    .onSuccess { list.add(it) }
            }
            return list to summary.ifBlank { "Extracted ${list.size} pass${if (list.size == 1) "" else "es"}." }
        }
    }

    private fun decodeScaledBitmap(context: Context, uri: Uri): Bitmap? {
        val raw = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > MAX_INLINE_IMAGE_BYTES) {
                    throw IllegalArgumentException("Image exceeds 18 MB inline analysis limit.")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        var sample = 1
        val maxDim = 1280
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) {
            sample *= 2
        }
        return BitmapFactory.decodeByteArray(
            raw,
            0,
            raw.size,
            BitmapFactory.Options().apply { inSampleSize = sample }
        )
    }

    fun resetExtraction() {
        _extractUiState.value = AiExtractUiState.Idle
    }

    fun clearChat() {
        chatHistory.clear()
        _messages.value = listOf(
            AiChatMessage(
                isUser = false,
                text = "Started a fresh conversation. Ask anything about securing Google Wallet, organizing loyalty totals, or transferring passes."
            )
        )
        _chatUiState.value = AiChatUiState.Idle
    }
}
