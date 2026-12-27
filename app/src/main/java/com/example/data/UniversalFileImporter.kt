package com.example.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.example.security.BarcodeEngine
import com.example.security.VaultCrypto
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

data class ImportedFileResult(
    val fileEntity: VaultFileEntity,
    val extractedPasses: List<DecryptedPass>,
    val summaryMessage: String
)

/**
 * Safely imports ANY file type via Android's zero-permission Storage Access Framework
 * or Share Intents, encrypts the original bytes with AES-256-GCM inside app-private storage,
 * and extracts scannable passes from PKPASS, PKPASSES, JSON, CSV, VCF, ICS, and QR images.
 */
object UniversalFileImporter {
    private const val MAX_FILE_BYTES = 50L * 1024L * 1024L // 50 MB per file guard
    private const val MAX_ZIP_ENTRY_BYTES = 5 * 1024 * 1024 // 5 MB uncompressed zip guard
    private const val ENCRYPTED_DIR_NAME = "encrypted_vault"
    private const val PREVIEW_DIR_NAME = "decrypted_preview"

    fun encryptedDir(context: Context): File =
        File(context.filesDir, ENCRYPTED_DIR_NAME).apply { mkdirs() }

    fun previewDir(context: Context): File =
        File(context.cacheDir, PREVIEW_DIR_NAME).apply { mkdirs() }

    fun clearPreviewCache(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, PREVIEW_DIR_NAME)
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    fun sanitizeFileName(rawName: String?): String {
        val base = (rawName ?: "imported_file")
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\u0000-\\u001F\\u007F<>:\"|?*]"), "_")
            .trim()
            .trimStart('.')
        return if (base.isEmpty()) "imported_file" else base.take(120)
    }

    fun readEncryptedFileBytes(context: Context, storageName: String): ByteArray {
        val safeStorageName = File(storageName).name
        val baseDir = encryptedDir(context).canonicalFile
        val target = File(baseDir, safeStorageName).canonicalFile
        require(target.path.startsWith(baseDir.path + File.separator)) {
            "Blocked invalid storage path."
        }
        val encrypted = target.readBytes()
        return VaultCrypto.decryptBytes(encrypted)
    }

    fun writeDecryptedPreviewFile(context: Context, item: VaultFileItem): File {
        val bytes = readEncryptedFileBytes(context, item.encryptedStorageName)
        val baseDir = previewDir(context).canonicalFile
        val safeName = sanitizeFileName(item.displayName)
        val uniqueName = "${item.id.take(8)}_$safeName"
        val outFile = File(baseDir, uniqueName).canonicalFile
        require(outFile.path.startsWith(baseDir.path + File.separator)) {
            "Blocked invalid preview path."
        }
        outFile.writeBytes(bytes)
        return outFile
    }

    fun deleteEncryptedBlob(context: Context, storageName: String) {
        runCatching {
            val safeName = File(storageName).name
            val baseDir = encryptedDir(context).canonicalFile
            val target = File(baseDir, safeName).canonicalFile
            if (target.path.startsWith(baseDir.path + File.separator) && target.exists()) {
                target.delete()
            }
        }
    }

    fun importUri(context: Context, uri: Uri): ImportedFileResult {
        val resolver = context.contentResolver
        val displayName = sanitizeFileName(queryDisplayName(context, uri))
        val detectedMime = resolver.getType(uri)
            ?.takeIf { it.isNotBlank() }
            ?: guessMimeFromName(displayName)
        val ext = extractExtension(displayName, detectedMime)

        val rawBytes = readUriBytesBounded(context, uri, MAX_FILE_BYTES)
        val sha256 = VaultCrypto.sha256Hex(rawBytes)
        val fileId = UUID.randomUUID().toString()
        val storageName = "${UUID.randomUUID()}.enc"

        // Encrypt raw bytes to app-private directory
        val encryptedBytes = VaultCrypto.encryptBytes(rawBytes)
        val baseDir = encryptedDir(context).canonicalFile
        val outFile = File(baseDir, storageName).canonicalFile
        require(outFile.path.startsWith(baseDir.path + File.separator)) { "Invalid destination path." }
        outFile.writeBytes(encryptedBytes)

        val fileCategory = classifyFile(ext, detectedMime)
        val extractedPasses = runCatching {
            extractPassesFromBytes(
                bytes = rawBytes,
                displayName = displayName,
                extension = ext,
                mimeType = detectedMime,
                fileId = fileId
            )
        }.getOrDefault(emptyList())

        val summary = buildSummary(
            bytes = rawBytes,
            extension = ext,
            mimeType = detectedMime,
            extractedCount = extractedPasses.size
        )

        val fileEntity = VaultFileEntity(
            id = fileId,
            displayName = displayName,
            extension = ext,
            mimeType = detectedMime,
            sizeBytes = rawBytes.size.toLong(),
            sha256Hex = sha256,
            encryptedStorageName = storageName,
            fileCategory = fileCategory.name,
            parsedSummary = summary,
            createdAt = System.currentTimeMillis()
        )

        return ImportedFileResult(
            fileEntity = fileEntity,
            extractedPasses = extractedPasses,
            summaryMessage = if (extractedPasses.isNotEmpty()) {
                "Encrypted $displayName & extracted ${extractedPasses.size} pass${if (extractedPasses.size > 1) "es" else ""}"
            } else {
                "Encrypted $displayName (${formatByteSize(rawBytes.size.toLong())})"
            }
        )
    }

    /**
     * Parses passes from a URI in memory without writing temporary encrypted files to disk.
     * Used by PassMigrationScanner during dry-run discovery scans.
     */
    fun parseUriForPreview(context: Context, uri: Uri): List<DecryptedPass> {
        val displayName = sanitizeFileName(queryDisplayName(context, uri))
        val detectedMime = context.contentResolver.getType(uri)
            ?.takeIf { it.isNotBlank() }
            ?: guessMimeFromName(displayName)
        val ext = extractExtension(displayName, detectedMime)
        val rawBytes = readUriBytesBounded(context, uri, MAX_FILE_BYTES)
        return runCatching {
            extractPassesFromBytes(
                bytes = rawBytes,
                displayName = displayName,
                extension = ext,
                mimeType = detectedMime,
                fileId = ""
            ).map { it.copy(attachedFileId = null) }
        }.getOrDefault(emptyList())
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        }
        return uri.lastPathSegment
    }

    private fun readUriBytesBounded(context: Context, uri: Uri, maxBytes: Long): ByteArray {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to read selected file.")
        return stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("File exceeds 50 MB single-file vault limit.")
                }
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
    }

    private fun extractExtension(displayName: String, mimeType: String): String {
        val dotIdx = displayName.lastIndexOf('.')
        if (dotIdx > 0 && dotIdx < displayName.length - 1) {
            return displayName.substring(dotIdx + 1)
                .lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]"), "")
                .take(10)
        }
        val fromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
        return fromMime?.lowercase(Locale.US)?.take(10) ?: "bin"
    }

    private fun guessMimeFromName(displayName: String): String {
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "pkpass" -> "application/vnd.apple.pkpass"
            "pkpasses" -> "application/vnd.apple.pkpasses"
            "vaultpass" -> "application/octet-stream"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "vcf" -> "text/vcard"
            "ics" -> "text/calendar"
            "md" -> "text/markdown"
            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"
        }
    }

    private fun classifyFile(ext: String, mimeType: String): FileCategory {
        return when {
            ext in setOf("pkpass", "pkpasses", "espass", "vaultpass") ||
                mimeType.contains("pkpass") -> FileCategory.PASS_BUNDLE
            mimeType.startsWith("image/") ||
                ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "heic") -> FileCategory.IMAGE
            ext in setOf("json", "csv", "xml", "yaml", "yml", "vcf", "ics") ||
                mimeType in setOf("application/json", "text/csv", "text/vcard", "text/calendar") -> FileCategory.DATA
            ext in setOf("zip", "tar", "gz", "7z", "rar") ||
                mimeType.contains("zip") || mimeType.contains("archive") -> FileCategory.ARCHIVE
            ext in setOf("pdf", "doc", "docx", "txt", "md", "rtf", "xls", "xlsx", "ppt", "pptx", "eml", "html") ||
                mimeType.startsWith("text/") || mimeType == "application/pdf" -> FileCategory.DOCUMENT
            else -> FileCategory.BINARY_OTHER
        }
    }

    private fun buildSummary(
        bytes: ByteArray,
        extension: String,
        mimeType: String,
        extractedCount: Int
    ): String {
        if (extractedCount > 0) {
            return "$extractedCount pass${if (extractedCount > 1) "es" else ""} extracted · AES-256 encrypted"
        }
        val isLikelyText = mimeType.startsWith("text/") ||
            extension in setOf("txt", "md", "json", "csv", "xml", "html", "log", "pem", "ics", "vcf")
        if (isLikelyText && bytes.isNotEmpty()) {
            val preview = String(bytes.copyOf(minOf(bytes.size, 4096)), Charsets.UTF_8)
            val lines = preview.lines().count()
            return "$lines line${if (lines == 1) "" else "s"} · Encrypted text"
        }
        return "${extension.uppercase(Locale.US)} · Encrypted binary vault item"
    }

    internal fun extractPassesFromBytes(
        bytes: ByteArray,
        displayName: String,
        extension: String,
        mimeType: String,
        fileId: String
    ): List<DecryptedPass> {
        return when {
            extension == "pkpass" || mimeType == "application/vnd.apple.pkpass" ->
                listOfNotNull(parsePkPassZip(bytes, displayName, fileId))
            extension == "pkpasses" || mimeType == "application/vnd.apple.pkpasses" ->
                parsePkPassesBundle(bytes, displayName, fileId)
            extension == "zip" || mimeType == "application/zip" ->
                GoogleWalletWebImporter.parseTakeoutZipOrJson(bytes, displayName, fileId)
            extension == "json" || mimeType == "application/json" -> {
                val walletParsed = GoogleWalletWebImporter.parseTakeoutZipOrJson(bytes, displayName, fileId)
                if (walletParsed.isNotEmpty()) walletParsed else parseJsonPasses(bytes, displayName, fileId)
            }
            extension == "csv" || mimeType == "text/csv" ->
                parseCsvPasses(bytes, fileId)
            extension == "ics" || mimeType == "text/calendar" ->
                parseIcsEvent(bytes, displayName, fileId)
            extension == "vcf" || mimeType == "text/vcard" ->
                parseVcfCard(bytes, displayName, fileId)
            extension in setOf("html", "htm", "mhtml") || mimeType == "text/html" ->
                GoogleWalletWebImporter.parseTakeoutZipOrJson(bytes, displayName, fileId)
            mimeType.startsWith("image/") || extension in setOf("png", "jpg", "jpeg", "webp") ->
                parseImageBarcode(bytes, displayName, fileId)
            else -> emptyList()
        }
    }

    private fun parsePkPassZip(bytes: ByteArray, fallbackTitle: String, fileId: String): DecryptedPass? {
        val passJsonBytes = extractZipEntrySafely(bytes, "pass.json") ?: return null
        val json = JSONObject(String(passJsonBytes, Charsets.UTF_8))

        val issuer = json.optString("organizationName", "").ifBlank {
            json.optString("logoText", "Wallet Pass")
        }
        val title = json.optString("description", "").ifBlank {
            json.optString("logoText", fallbackTitle.substringBeforeLast('.'))
        }

        val category = when {
            json.has("boardingPass") -> PassCategory.BOARDING
            json.has("eventTicket") -> PassCategory.EVENT
            json.has("storeCard") -> PassCategory.LOYALTY
            json.has("coupon") -> PassCategory.LOYALTY
            json.has("generic") -> PassCategory.MEMBERSHIP
            else -> PassCategory.OTHER
        }

        var barcodeValue = json.optString("serialNumber", "")
        var barcodeKind = BarcodeKind.QR_CODE
        val barcodeObj = json.optJSONArray("barcodes")?.optJSONObject(0)
            ?: json.optJSONObject("barcode")
        if (barcodeObj != null) {
            barcodeValue = barcodeObj.optString("message", barcodeValue)
            barcodeKind = when (barcodeObj.optString("format", "")) {
                "PKBarcodeFormatQR" -> BarcodeKind.QR_CODE
                "PKBarcodeFormatPDF417" -> BarcodeKind.PDF_417
                "PKBarcodeFormatAztec" -> BarcodeKind.AZTEC
                "PKBarcodeFormatCode128" -> BarcodeKind.CODE_128
                else -> BarcodeKind.QR_CODE
            }
        }

        val section = json.optJSONObject("boardingPass")
            ?: json.optJSONObject("eventTicket")
            ?: json.optJSONObject("storeCard")
            ?: json.optJSONObject("coupon")
            ?: json.optJSONObject("generic")

        val noteBuilder = StringBuilder()
        var detectedAmount: Double? = null
        var detectedUnit = ValueUnit.NONE

        fun inspectFieldForValue(label: String, value: String) {
            if (detectedAmount != null) return
            val parsed = parseValueFromText(label, value)
            if (parsed != null) {
                detectedAmount = parsed.first
                detectedUnit = parsed.second
            }
        }

        section?.optJSONArray("primaryFields")?.let { arr ->
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                val lbl = f.optString("label", "")
                val v = f.optString("value", "")
                if (v.isNotBlank()) {
                    noteBuilder.appendLine("${if (lbl.isNotBlank()) "$lbl: " else ""}$v")
                    inspectFieldForValue(lbl, v)
                }
            }
        }
        section?.optJSONArray("secondaryFields")?.let { arr ->
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                val lbl = f.optString("label", "")
                val v = f.optString("value", "")
                if (v.isNotBlank()) {
                    noteBuilder.appendLine("${if (lbl.isNotBlank()) "$lbl: " else ""}$v")
                    inspectFieldForValue(lbl, v)
                }
            }
        }

        val expiry = json.optString("expirationDate", "").take(10)
        val now = System.currentTimeMillis()
        return DecryptedPass(
            id = UUID.randomUUID().toString(),
            title = title,
            issuer = issuer,
            category = category,
            barcodeKind = if (barcodeValue.isNotBlank()) barcodeKind else BarcodeKind.NONE,
            holderName = json.optString("teamIdentifier", ""),
            primaryValue = barcodeValue,
            secondaryValue = json.optString("serialNumber", ""),
            expiry = expiry,
            notes = noteBuilder.toString().trim().ifBlank { "Imported from $fallbackTitle" },
            source = PassSource.PKPASS,
            isPinned = false,
            isFromGoogleWallet = true,
            attachedFileId = fileId,
            createdAt = now,
            updatedAt = now,
            valueAmount = detectedAmount,
            valueUnit = detectedUnit
        )
    }

    private fun parseValueFromText(label: String, rawValue: String): Pair<Double, ValueUnit>? {
        val lowerLbl = label.lowercase(Locale.US)
        val lowerVal = rawValue.lowercase(Locale.US)
        val numMatch = Regex("[-+]?[0-9][0-9,]*(\\.[0-9]+)?").find(rawValue) ?: return null
        val number = numMatch.value.replace(",", "").toDoubleOrNull() ?: return null
        return when {
            rawValue.contains("$") || lowerLbl.contains("usd") -> number to ValueUnit.USD
            rawValue.contains("€") || lowerLbl.contains("eur") -> number to ValueUnit.EUR
            rawValue.contains("£") || lowerLbl.contains("gbp") -> number to ValueUnit.GBP
            lowerLbl.contains("point") || lowerLbl.contains("pts") || lowerVal.contains("pts") || lowerVal.contains("point") ->
                number to ValueUnit.POINTS
            lowerLbl.contains("mile") || lowerVal.contains("mile") ->
                number to ValueUnit.MILES
            lowerLbl.contains("credit") || lowerVal.contains("credit") ->
                number to ValueUnit.CREDITS
            lowerLbl.contains("balance") || lowerLbl.contains("amount") || lowerLbl.contains("total") || lowerLbl.contains("value") ->
                number to ValueUnit.USD
            else -> null
        }
    }

    private fun parsePkPassesBundle(bytes: ByteArray, displayName: String, fileId: String): List<DecryptedPass> {
        val passes = mutableListOf<DecryptedPass>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            var count = 0
            while (entry != null && count < 50) {
                if (!entry.isDirectory && entry.name.lowercase(Locale.US).endsWith(".pkpass")) {
                    val innerBytes = readZipEntryBounded(zis, MAX_ZIP_ENTRY_BYTES)
                    if (innerBytes != null) {
                        parsePkPassZip(innerBytes, entry.name.substringAfterLast('/'), fileId)?.let {
                            passes.add(it)
                            count++
                        }
                    }
                }
                entry = zis.nextEntry
            }
        }
        return passes
    }

    private fun parseJsonPasses(bytes: ByteArray, displayName: String, fileId: String): List<DecryptedPass> {
        val text = String(bytes, Charsets.UTF_8).trim()
        val array = when {
            text.startsWith("[") -> JSONArray(text)
            text.startsWith("{") -> {
                val root = JSONObject(text)
                when {
                    root.has("passes") && root.opt("passes") is JSONArray -> root.getJSONArray("passes")
                    root.has("items") && root.opt("items") is JSONArray -> root.getJSONArray("items")
                    root.has("loyaltyObjects") && root.opt("loyaltyObjects") is JSONArray -> root.getJSONArray("loyaltyObjects")
                    else -> JSONArray().put(root)
                }
            }
            else -> return emptyList()
        }

        val results = mutableListOf<DecryptedPass>()
        val now = System.currentTimeMillis()
        for (i in 0 until minOf(array.length(), 200)) {
            val obj = array.optJSONObject(i) ?: continue
            val title = obj.optString("title")
                .ifBlank { obj.optString("name") }
                .ifBlank { obj.optString("programName") }
                .ifBlank { obj.optString("description") }
            val value = obj.optString("primaryValue")
                .ifBlank { obj.optString("value") }
                .ifBlank { obj.optString("accountId") }
                .ifBlank { obj.optString("code") }
                .ifBlank { obj.optJSONObject("barcode")?.optString("value").orEmpty() }
            if (title.isBlank() && value.isBlank()) continue

            val category = runCatching {
                PassCategory.valueOf(obj.optString("category", "").uppercase(Locale.US))
            }.getOrDefault(PassCategory.OTHER)

            val barcodeKind = runCatching {
                BarcodeKind.valueOf(obj.optString("barcodeKind", "").uppercase(Locale.US))
            }.getOrDefault(if (value.isNotBlank()) BarcodeKind.QR_CODE else BarcodeKind.NONE)

            val explicitAmount = when {
                obj.has("valueAmount") && !obj.isNull("valueAmount") -> obj.optDouble("valueAmount").takeIf { it.isFinite() }
                obj.has("balance") && !obj.isNull("balance") -> obj.optDouble("balance").takeIf { it.isFinite() }
                obj.has("points") && !obj.isNull("points") -> obj.optDouble("points").takeIf { it.isFinite() }
                obj.has("amount") && !obj.isNull("amount") -> obj.optDouble("amount").takeIf { it.isFinite() }
                else -> null
            }
            val inferredFallbackUnit = when {
                obj.has("points") && explicitAmount != null -> ValueUnit.POINTS
                explicitAmount != null -> ValueUnit.USD
                else -> ValueUnit.NONE
            }
            val explicitUnit = if (obj.has("valueUnit") && !obj.isNull("valueUnit")) {
                runCatching {
                    ValueUnit.valueOf(obj.optString("valueUnit", "").uppercase(Locale.US))
                }.getOrDefault(inferredFallbackUnit)
            } else {
                inferredFallbackUnit
            }

            results.add(
                DecryptedPass(
                    id = UUID.randomUUID().toString(),
                    title = title.ifBlank { displayName.substringBeforeLast('.') },
                    issuer = obj.optString("issuer").ifBlank { obj.optString("issuerName", "Imported JSON") },
                    category = category,
                    barcodeKind = barcodeKind,
                    holderName = obj.optString("holderName").ifBlank { obj.optString("accountName", "") },
                    primaryValue = value,
                    secondaryValue = obj.optString("secondaryValue", ""),
                    expiry = obj.optString("expiry", ""),
                    notes = obj.optString("notes", "Imported from $displayName"),
                    source = PassSource.JSON,
                    isPinned = false,
                    isFromGoogleWallet = true,
                    attachedFileId = fileId,
                    createdAt = now,
                    updatedAt = now,
                    valueAmount = explicitAmount,
                    valueUnit = explicitUnit
                )
            )
        }
        return results
    }

    private fun parseCsvPasses(bytes: ByteArray, fileId: String): List<DecryptedPass> {
        val text = String(bytes, Charsets.UTF_8)
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.size < 2) return emptyList()

        val headers = parseCsvLine(lines.first()).map { it.lowercase(Locale.US).trim() }
        val titleIdx = headers.indexOfFirst { it.contains("title") || it.contains("name") }
        val issuerIdx = headers.indexOfFirst { it.contains("issuer") || it.contains("brand") || it.contains("store") }
        val valueIdx = headers.indexOfFirst { it.contains("code") || it.contains("number") || it.contains("id") }
        val catIdx = headers.indexOfFirst { it.contains("category") || it.contains("type") }
        val expIdx = headers.indexOfFirst { it.contains("expir") || it.contains("date") }
        val noteIdx = headers.indexOfFirst { it.contains("note") || it.contains("desc") }
        val balanceIdx = headers.indexOfFirst {
            it.contains("balance") || it.contains("amount") || it.contains("points") || it.contains("total") || it.contains("value")
        }
        if (titleIdx == -1 && valueIdx == -1) return emptyList()

        val results = mutableListOf<DecryptedPass>()
        val now = System.currentTimeMillis()
        for (line in lines.drop(1).take(200)) {
            val cols = parseCsvLine(line)
            val title = cols.getOrNull(titleIdx).orEmpty().trim()
            val value = cols.getOrNull(valueIdx).orEmpty().trim()
            if (title.isBlank() && value.isBlank()) continue
            val catRaw = cols.getOrNull(catIdx).orEmpty().trim().lowercase(Locale.US)
            val category = when {
                catRaw == "id" || catRaw.contains("id_doc") || catRaw.contains("passport") ||
                    catRaw.contains("license") || catRaw.contains("identity") -> PassCategory.ID_DOCUMENT
                catRaw.contains("pay") || catRaw.contains("credit") || catRaw.contains("debit") ||
                    catRaw.contains("gift") || catRaw.contains("card") -> PassCategory.PAYMENT
                catRaw.contains("board") || catRaw.contains("flight") || catRaw.contains("transit") ||
                    catRaw.contains("train") || catRaw.contains("air") -> PassCategory.BOARDING
                catRaw.contains("event") || catRaw.contains("ticket") || catRaw.contains("concert") ||
                    catRaw.contains("movie") -> PassCategory.EVENT
                catRaw.contains("member") || catRaw.contains("gym") || catRaw.contains("access") ||
                    catRaw.contains("club") -> PassCategory.MEMBERSHIP
                catRaw.contains("loyal") || catRaw.contains("reward") || catRaw.contains("point") ||
                    catRaw.contains("store") || catRaw.contains("coupon") -> PassCategory.LOYALTY
                catRaw.isEmpty() -> PassCategory.LOYALTY
                else -> PassCategory.entries.firstOrNull {
                    it.name.equals(catRaw, ignoreCase = true) ||
                        it.shortLabel.equals(catRaw, ignoreCase = true)
                } ?: PassCategory.OTHER
            }

            val rawBal = cols.getOrNull(balanceIdx).orEmpty().trim()
            val headerLbl = headers.getOrNull(balanceIdx).orEmpty()
            val parsedVal = if (rawBal.isNotBlank()) parseValueFromText(headerLbl, rawBal) else null

            results.add(
                DecryptedPass(
                    id = UUID.randomUUID().toString(),
                    title = title.ifBlank { "Imported Pass" },
                    issuer = cols.getOrNull(issuerIdx).orEmpty().ifBlank { "CSV Import" },
                    category = category,
                    barcodeKind = if (value.isNotBlank()) BarcodeKind.CODE_128 else BarcodeKind.NONE,
                    holderName = "",
                    primaryValue = value,
                    secondaryValue = "",
                    expiry = cols.getOrNull(expIdx).orEmpty(),
                    notes = cols.getOrNull(noteIdx).orEmpty(),
                    source = PassSource.CSV,
                    isPinned = false,
                    isFromGoogleWallet = true,
                    attachedFileId = fileId,
                    createdAt = now,
                    updatedAt = now,
                    valueAmount = parsedVal?.first,
                    valueUnit = parsedVal?.second ?: ValueUnit.NONE
                )
            )
        }
        return results
    }

    private fun parseCsvLine(line: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    out.add(cur.toString())
                    cur.clear()
                }
                else -> cur.append(ch)
            }
        }
        out.add(cur.toString())
        return out
    }

    private fun parseIcsEvent(bytes: ByteArray, displayName: String, fileId: String): List<DecryptedPass> {
        val lines = String(bytes, Charsets.UTF_8).lines()
        val summary = lines.firstOrNull { it.startsWith("SUMMARY:", true) }?.substringAfter(":")?.trim().orEmpty()
        if (summary.isBlank()) return emptyList()
        val location = lines.firstOrNull { it.startsWith("LOCATION:", true) }?.substringAfter(":")?.trim().orEmpty()
        val dtStart = lines.firstOrNull { it.startsWith("DTSTART", true) }?.substringAfter(":")?.take(8).orEmpty()
        val uid = lines.firstOrNull { it.startsWith("UID:", true) }?.substringAfter(":")?.trim().orEmpty()
        val now = System.currentTimeMillis()
        return listOf(
            DecryptedPass(
                id = UUID.randomUUID().toString(),
                title = summary,
                issuer = location.ifBlank { "Calendar Ticket" },
                category = PassCategory.EVENT,
                barcodeKind = if (uid.isNotBlank()) BarcodeKind.QR_CODE else BarcodeKind.NONE,
                holderName = "",
                primaryValue = uid,
                secondaryValue = location,
                expiry = dtStart,
                notes = "Imported from $displayName",
                source = PassSource.VCF_ICS,
                isPinned = false,
                isFromGoogleWallet = false,
                attachedFileId = fileId,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    private fun parseVcfCard(bytes: ByteArray, displayName: String, fileId: String): List<DecryptedPass> {
        val lines = String(bytes, Charsets.UTF_8).lines()
        val fullName = lines.firstOrNull { it.startsWith("FN:", true) }?.substringAfter(":")?.trim().orEmpty()
        if (fullName.isBlank()) return emptyList()
        val org = lines.firstOrNull { it.startsWith("ORG:", true) }?.substringAfter(":")?.trim().orEmpty()
        val tel = lines.firstOrNull { it.startsWith("TEL", true) }?.substringAfter(":")?.trim().orEmpty()
        val email = lines.firstOrNull { it.startsWith("EMAIL", true) }?.substringAfter(":")?.trim().orEmpty()
        val now = System.currentTimeMillis()
        return listOf(
            DecryptedPass(
                id = UUID.randomUUID().toString(),
                title = fullName,
                issuer = org.ifBlank { "Contact Card" },
                category = PassCategory.MEMBERSHIP,
                barcodeKind = if (tel.isNotBlank() || email.isNotBlank()) BarcodeKind.QR_CODE else BarcodeKind.NONE,
                holderName = fullName,
                primaryValue = tel.ifBlank { email },
                secondaryValue = email,
                expiry = "",
                notes = "Imported from $displayName",
                source = PassSource.VCF_ICS,
                isPinned = false,
                isFromGoogleWallet = false,
                attachedFileId = fileId,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    private fun parseImageBarcode(bytes: ByteArray, displayName: String, fileId: String): List<DecryptedPass> {
        val decoded = BarcodeEngine.decodeFromImageBytes(bytes) ?: return emptyList()
        val now = System.currentTimeMillis()
        return listOf(
            DecryptedPass(
                id = UUID.randomUUID().toString(),
                title = displayName.substringBeforeLast('.').ifBlank { "Scanned Pass" },
                issuer = "From Image Barcode",
                category = PassCategory.LOYALTY,
                barcodeKind = decoded.kind,
                holderName = "",
                primaryValue = decoded.content,
                secondaryValue = "",
                expiry = "",
                notes = "Barcode extracted automatically from $displayName",
                source = PassSource.IMAGE_QR,
                isPinned = false,
                isFromGoogleWallet = true,
                attachedFileId = fileId,
                createdAt = now,
                updatedAt = now
            )
        )
    }

    private fun extractZipEntrySafely(zipBytes: ByteArray, targetName: String): ByteArray? {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val entryLeaf = entry.name.replace('\\', '/').substringAfterLast('/')
                if (!entry.isDirectory && entryLeaf.equals(targetName, ignoreCase = true)) {
                    return readZipEntryBounded(zis, MAX_ZIP_ENTRY_BYTES)
                }
                entry = zis.nextEntry
            }
        }
        return null
    }

    private fun readZipEntryBounded(zis: ZipInputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (true) {
            val count = zis.read(buffer)
            if (count == -1) break
            total += count
            if (total > maxBytes) return null
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }
}
