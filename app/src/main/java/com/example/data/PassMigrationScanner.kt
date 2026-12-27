package com.example.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.example.security.BarcodeEngine
import com.example.security.VaultCrypto
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID

enum class ScanSourceType(val label: String) {
    SCREENSHOT("Screenshot"),
    EMAIL("Email File"),
    FOLDER("Device Folder"),
    FILE("Imported File")
}

data class MigrationCandidate(
    val id: String = UUID.randomUUID().toString(),
    val pass: DecryptedPass,
    val sourceUri: Uri,
    val sourceFileName: String,
    val sourceType: ScanSourceType,
    val confidenceLabel: String,
    val walletSaveUrl: String? = null,
    val isDuplicate: Boolean = false,
    val isSelected: Boolean = true
)

data class MigrationScanSummary(
    val scannedFiles: Int,
    val skippedFiles: Int,
    val candidatesFound: Int
)

/**
 * Zero-permission automated scanner that inspects user-selected screenshots (Photo Picker),
 * exported email files (.eml/.mbox/.html/.txt/.ics), and user-picked storage folders (SAF tree)
 * to discover passes, tickets, loyalty balances, booking confirmations, and barcodes offline.
 */
object PassMigrationScanner {
    private const val MAX_SCAN_FILE_BYTES = 20L * 1024L * 1024L // 20 MB per scanned file
    private const val MAX_FOLDER_FILES = 150
    private val SCANNABLE_EXTENSIONS = setOf(
        "pkpass", "pkpasses", "json", "csv", "ics", "vcf",
        "eml", "mbox", "txt", "html", "htm", "md",
        "png", "jpg", "jpeg", "webp", "bmp"
    )

    private val WALLET_URL_REGEX = Regex(
        """https://(?:pay\.google\.com/gp/v/save/[^\s"'<>]+|wallet\.google\.com/[^\s"'<>]+|w\.google\.com/[^\s"'<>]+)""",
        RegexOption.IGNORE_CASE
    )
    private val CONFIRMATION_REGEX = Regex(
        """(?i)(?:confirmation|booking|pnr|record\s+locator|reservation|order|ticket|member(?:ship)?|loyalty)\s*(?:#|code|id|no\.?|number)?\s*[:=\-]\s*([A-Z0-9][A-Z0-9\-]{4,22})"""
    )
    private val BALANCE_REGEX = Regex(
        """(?i)(?:balance|total|amount|credit|remaining|value)\s*[:=\-]?\s*(\$|€|£)?\s*([0-9][0-9,]*\.[0-9]{2})"""
    )
    private val POINTS_REGEX = Regex(
        """(?i)([0-9][0-9,]{1,9})\s*(?:points?|pts|reward\s+points?|miles?|stars?)"""
    )
    private val CURRENCY_INLINE_REGEX = Regex("""(\$|€|£)\s*([0-9][0-9,]*\.[0-9]{2})""")
    private val EXPIRY_DATE_REGEX = Regex(
        """(?i)(?:expir(?:es?|ation)|valid\s+(?:until|thru|through)|event\s+date|date)\s*[:=\-]?\s*(\d{4}-\d{2}-\d{2}|\d{1,2}/\d{1,2}/\d{2,4})"""
    )

    fun collectTreeUris(context: Context, treeUri: Uri): List<Uri> {
        val result = mutableListOf<Uri>()
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return emptyList()
        val stack = ArrayDeque<String>()
        stack.add(rootDocId)

        while (stack.isNotEmpty() && result.size < MAX_FOLDER_FILES) {
            val currentDocId = stack.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, currentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            runCatching {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    while (cursor.moveToNext() && result.size < MAX_FOLDER_FILES) {
                        val docId = if (idIdx >= 0) cursor.getString(idIdx) else continue
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            stack.add(docId)
                        } else {
                            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
                            if (ext in SCANNABLE_EXTENSIONS || mime.startsWith("image/") || mime.startsWith("text/")) {
                                result.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, docId))
                            }
                        }
                    }
                }
            }
        }
        return result
    }

    fun scanSingleUri(
        context: Context,
        uri: Uri,
        sourceType: ScanSourceType,
        existingPasses: List<DecryptedPass>
    ): List<MigrationCandidate> {
        val name = UniversalFileImporter.sanitizeFileName(queryDisplayName(context, uri))
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.US)
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        val bytes = readBytesBounded(context, uri, MAX_SCAN_FILE_BYTES) ?: return emptyList()

        val found = mutableListOf<MigrationCandidate>()

        when {
            sourceType == ScanSourceType.SCREENSHOT || mime.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "webp", "bmp") -> {
                val decoded = BarcodeEngine.decodeFromImageBytes(bytes)
                if (decoded != null) {
                    val walletUrl = WALLET_URL_REGEX.find(decoded.content)?.value
                    val category = inferCategoryFromText(name + " " + decoded.content)
                    val issuer = inferIssuerFromText(name, decoded.content)
                    val now = System.currentTimeMillis()
                    val pass = DecryptedPass(
                        id = UUID.randomUUID().toString(),
                        title = prettifyTitle(name),
                        issuer = issuer,
                        category = category,
                        barcodeKind = decoded.kind,
                        holderName = "",
                        primaryValue = decoded.content,
                        secondaryValue = "",
                        expiry = "",
                        notes = "Auto-decoded ${decoded.kind.label} from $name",
                        source = PassSource.IMAGE_QR,
                        isPinned = false,
                        isFromGoogleWallet = true,
                        attachedFileId = null,
                        createdAt = now,
                        updatedAt = now
                    )
                    val isDup = isDuplicateOf(pass, existingPasses)
                    found.add(
                        MigrationCandidate(
                            pass = pass,
                            sourceUri = uri,
                            sourceFileName = name,
                            sourceType = sourceType,
                            confidenceLabel = "Barcode verified (${decoded.kind.label})",
                            walletSaveUrl = walletUrl?.trimEnd('.', ',', ';', ':', ')', ']'),
                            isDuplicate = isDup,
                            isSelected = !isDup
                        )
                    )
                }
            }

            ext in setOf("eml", "mbox", "html", "htm", "txt", "md") || mime.startsWith("text/") -> {
                val rawText = String(bytes, Charsets.UTF_8)
                val emailCandidates = parseEmailOrTextForPasses(
                    text = rawText,
                    fileName = name,
                    uri = uri,
                    sourceType = if (ext in setOf("eml", "mbox")) ScanSourceType.EMAIL else sourceType,
                    existingPasses = existingPasses
                )
                found.addAll(emailCandidates)
            }

            ext in setOf("pkpass", "pkpasses", "json", "csv", "ics", "vcf") -> {
                // Zero-disk dry-run parse; permanent encrypted storage happens only when user confirms import
                val previewPasses = runCatching { UniversalFileImporter.parseUriForPreview(context, uri) }
                    .getOrDefault(emptyList())
                for (p in previewPasses) {
                    val dup = isDuplicateOf(p, existingPasses)
                    found.add(
                        MigrationCandidate(
                            pass = p,
                            sourceUri = uri,
                            sourceFileName = name,
                            sourceType = sourceType,
                            confidenceLabel = "Parsed ${ext.uppercase(Locale.US)} pass",
                            isDuplicate = dup,
                            isSelected = !dup
                        )
                    )
                }
            }
        }
        return found
    }

    internal fun parseEmailOrTextForPasses(
        text: String,
        fileName: String,
        uri: Uri,
        sourceType: ScanSourceType,
        existingPasses: List<DecryptedPass>
    ): List<MigrationCandidate> {
        val cleaned = text
            .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("=3D", "=")
            .replace("=\r\n", "")
            .replace("=\n", "")

        val subject = Regex("(?im)^Subject:\\s*(.+)$").find(text)?.groupValues?.get(1)?.trim()
            ?: prettifyTitle(fileName)
        val from = Regex("(?im)^From:\\s*(.+)$").find(text)?.groupValues?.get(1)
            ?.substringBefore('<')?.replace("\"", "")?.trim().orEmpty()

        val walletUrl = WALLET_URL_REGEX.find(cleaned)?.value?.trimEnd('.', ',', ';', ':', ')', ']')
        val codeMatch = CONFIRMATION_REGEX.find(cleaned)
        val balanceMatch = BALANCE_REGEX.find(cleaned) ?: CURRENCY_INLINE_REGEX.find(cleaned)
        val pointsMatch = POINTS_REGEX.find(cleaned)
        val expiryDate = EXPIRY_DATE_REGEX.find(cleaned)?.groupValues?.getOrNull(1)?.trim().orEmpty()

        val hasPassSignal = walletUrl != null ||
            codeMatch != null ||
            pointsMatch != null ||
            Regex("(?i)(boarding\\s*pass|e-?ticket|gift\\s*card|loyalty|rewards?|membership|confirmation|flight|concert|gate|seat)")
                .containsMatchIn(subject + " " + cleaned.take(4000))

        if (!hasPassSignal) return emptyList()

        val category = inferCategoryFromText("$subject $from ${cleaned.take(3000)}")
        val extractedCode = codeMatch?.groupValues?.get(1)?.trim().orEmpty()

        var valueAmount: Double? = null
        var valueUnit = ValueUnit.NONE
        if (pointsMatch != null) {
            val pts = pointsMatch.groupValues[1].replace(",", "").toDoubleOrNull()
            if (pts != null && pts > 0) {
                valueAmount = pts
                valueUnit = ValueUnit.POINTS
            }
        }
        if (valueAmount == null && balanceMatch != null) {
            val symbol = balanceMatch.groupValues.getOrNull(1).orEmpty()
            val numStr = balanceMatch.groupValues.getOrNull(2).orEmpty().replace(",", "")
            val amt = numStr.toDoubleOrNull()
            if (amt != null && amt > 0) {
                valueAmount = amt
                valueUnit = when (symbol) {
                    "€" -> ValueUnit.EUR
                    "£" -> ValueUnit.GBP
                    else -> ValueUnit.USD
                }
            }
        }

        val confidence = when {
            walletUrl != null -> "Google Wallet link detected"
            extractedCode.isNotBlank() && valueAmount != null -> "Code + value detected"
            extractedCode.isNotBlank() -> "Confirmation code detected"
            valueAmount != null -> "Balance / points detected"
            else -> "Pass keywords matched"
        }

        val now = System.currentTimeMillis()
        val pass = DecryptedPass(
            id = UUID.randomUUID().toString(),
            title = subject.take(80),
            issuer = from.ifBlank { inferIssuerFromText(fileName, cleaned) },
            category = category,
            barcodeKind = if (extractedCode.isNotBlank()) BarcodeKind.CODE_128 else BarcodeKind.NONE,
            holderName = "",
            primaryValue = extractedCode,
            secondaryValue = "",
            expiry = expiryDate,
            notes = buildString {
                append("Scanned from $fileName")
                if (walletUrl != null) append("\nWallet Link: $walletUrl")
            },
            source = PassSource.JSON,
            isPinned = false,
            isFromGoogleWallet = true,
            attachedFileId = null,
            createdAt = now,
            updatedAt = now,
            valueAmount = valueAmount,
            valueUnit = valueUnit
        )
        val dup = isDuplicateOf(pass, existingPasses)
        return listOf(
            MigrationCandidate(
                pass = pass,
                sourceUri = uri,
                sourceFileName = fileName,
                sourceType = sourceType,
                confidenceLabel = confidence,
                walletSaveUrl = walletUrl,
                isDuplicate = dup,
                isSelected = !dup
            )
        )
    }

    private fun isDuplicateOf(candidate: DecryptedPass, existing: List<DecryptedPass>): Boolean {
        val code = candidate.primaryValue.trim()
        val title = candidate.title.trim().lowercase(Locale.US)
        return existing.any { e ->
            (code.isNotBlank() && e.primaryValue.trim().equals(code, ignoreCase = true)) ||
                (title.length >= 6 && e.title.trim().lowercase(Locale.US) == title && e.category == candidate.category)
        }
    }

    private fun inferCategoryFromText(text: String): PassCategory {
        val lower = text.lowercase(Locale.US)
        return when {
            lower.contains("flight") || lower.contains("boarding") || lower.contains("airline") ||
                lower.contains("train") || lower.contains("transit") || lower.contains("gate") -> PassCategory.BOARDING
            lower.contains("ticket") || lower.contains("concert") || lower.contains("cinema") ||
                lower.contains("movie") || lower.contains("seat") || lower.contains("admission") ||
                lower.contains("event") -> PassCategory.EVENT
            lower.contains("gift card") || lower.contains("visa") || lower.contains("mastercard") ||
                lower.contains("amex") || lower.contains("debit") || lower.contains("credit card") -> PassCategory.PAYMENT
            lower.contains("license") || lower.contains("passport") || lower.contains("insurance") ||
                lower.contains("national id") || lower.contains("health card") -> PassCategory.ID_DOCUMENT
            lower.contains("gym") || lower.contains("member") || lower.contains("club") ||
                lower.contains("access") || lower.contains("badge") -> PassCategory.MEMBERSHIP
            lower.contains("reward") || lower.contains("loyalty") || lower.contains("points") ||
                lower.contains("starbucks") || lower.contains("coupon") || lower.contains("store") -> PassCategory.LOYALTY
            else -> PassCategory.OTHER
        }
    }

    private fun inferIssuerFromText(fileName: String, content: String): String {
        val clean = fileName.substringBeforeLast('.')
        return when {
            content.contains("starbucks", true) -> "Starbucks"
            content.contains("delta", true) -> "Delta Air Lines"
            content.contains("united", true) -> "United Airlines"
            content.contains("target", true) -> "Target"
            content.contains("amazon", true) -> "Amazon"
            content.contains("ticketmaster", true) -> "Ticketmaster"
            clean.isNotBlank() && !clean.startsWith("Screenshot", true) && !clean.startsWith("IMG", true) ->
                prettifyTitle(clean).take(40)
            else -> "Migrated Pass"
        }
    }

    private fun prettifyTitle(fileName: String): String {
        return fileName.substringBeforeLast('.')
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { "Discovered Pass" }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        }
        return uri.lastPathSegment
    }

    private fun readBytesBounded(context: Context, uri: Uri, maxBytes: Long): ByteArray? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    total += n
                    if (total > maxBytes) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull()
    }
}
