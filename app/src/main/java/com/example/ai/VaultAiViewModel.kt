package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.BarcodeKind
import com.example.data.DecryptedPass
import com.example.data.PassCategory
import com.example.data.PassSource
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
    data class Success(val pass: DecryptedPass, val summary: String) : AiExtractUiState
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

    private val primaryChatModel by lazy { createChatModel(PRIMARY_MODEL, ThinkingLevel.LOW) }
    private val fallbackChatModel by lazy { createChatModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL) }

    private val primaryExtractorModel by lazy { createExtractorModel(PRIMARY_MODEL, ThinkingLevel.LOW) }
    private val fallbackExtractorModel by lazy { createExtractorModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL) }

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
                val jsonString = runWithFallback(primaryExtractorModel, fallbackExtractorModel) { model ->
                    val buffer = StringBuilder()
                    model.generateContentStream(multimodalPrompt).collect { chunk ->
                        buffer.append(chunk.text.orEmpty())
                    }
                    buffer.toString()
                }
                bitmap.recycle()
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

    private fun handleExtractedJson(rawJson: String) {
        if (rawJson.isBlank()) {
            _extractUiState.value = AiExtractUiState.Error("Gemini returned empty pass data.")
            return
        }
        val obj = JSONObject(rawJson)
        val title = obj.optString("title", "").ifBlank { "Extracted Pass" }
        val issuer = obj.optString("issuer", "")
        val category = runCatching {
            PassCategory.valueOf(obj.optString("category", PassCategory.OTHER.name))
        }.getOrDefault(PassCategory.OTHER)
        val barcodeKind = runCatching {
            BarcodeKind.valueOf(obj.optString("barcodeKind", BarcodeKind.NONE.name))
        }.getOrDefault(BarcodeKind.NONE)
        val primaryValue = obj.optString("primaryValue", "")
        val expiry = obj.optString("expiry", "")
        val amount = if (obj.has("valueAmount") && !obj.isNull("valueAmount")) {
            obj.optDouble("valueAmount").takeIf { !it.isNaN() }
        } else null
        val unit = runCatching {
            ValueUnit.valueOf(obj.optString("valueUnit", ValueUnit.NONE.name))
        }.getOrDefault(if (amount != null) ValueUnit.USD else ValueUnit.NONE)
        val notes = obj.optString("notes", "")
        val summary = obj.optString("summary", "Ready to save to your encrypted vault.")
        val now = System.currentTimeMillis()

        val pass = DecryptedPass(
            id = UUID.randomUUID().toString(),
            title = title,
            issuer = issuer,
            category = category,
            barcodeKind = if (primaryValue.isNotBlank() && barcodeKind == BarcodeKind.NONE) {
                BarcodeKind.QR_CODE
            } else barcodeKind,
            holderName = "",
            primaryValue = primaryValue,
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
        _extractUiState.value = AiExtractUiState.Success(pass = pass, summary = summary)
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
