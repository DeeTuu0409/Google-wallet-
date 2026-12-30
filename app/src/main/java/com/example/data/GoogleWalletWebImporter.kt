package com.example.data

import android.net.Uri
import android.util.Base64
import com.example.ai.VaultAiViewModel
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

data class WalletWebImportResult(
    val passes: List<DecryptedPass>,
    val sourceSummary: String,
    val detectedJwtCount: Int = 0,
    val detectedLinkCount: Int = 0
)

/**
 * Offline, zero-permission auto-importer for Google Wallet Web (`wallet.google.com`),
 * Save-to-Google-Wallet JWT links (`pay.google.com/gp/v/save/<jwt>`), Google Wallet API JSON,
 * saved HTML pages, and Google Takeout Wallet export ZIP archives.
 */
object GoogleWalletWebImporter {
    const val WALLET_WEB_PASSES_URL = "https://wallet.google.com/wallet/passes"
    const val GOOGLE_TAKEOUT_WALLET_URL = "https://takeout.google.com/settings/takeout/custom/google_pay"

    private const val MAX_ZIP_ENTRY_BYTES = 5 * 1024 * 1024 // 5 MB uncompressed per entry
    private const val MAX_ZIP_ENTRIES = 100

    private val SAVE_JWT_URL_REGEX = Regex(
        """https?://pay\.google\.com/gp/v/save/([A-Za-z0-9\-_]+\.[A-Za-z0-9\-_]+\.[A-Za-z0-9\-_]*)""",
        RegexOption.IGNORE_CASE
    )
    private val RAW_JWT_REGEX = Regex(
        """\b(eyJ[A-Za-z0-9\-_]{10,}\.[A-Za-z0-9\-_]{10,}\.[A-Za-z0-9\-_]*)\b"""
    )
    private val WALLET_PAGE_URL_REGEX = Regex(
        """https?://(?:wallet\.google\.com|pay\.google\.com|w\.google\.com)/[^\s"'<>)\]]+""",
        RegexOption.IGNORE_CASE
    )

    fun containsWalletSignal(text: String): Boolean {
        if (text.isBlank()) return false
        return SAVE_JWT_URL_REGEX.containsMatchIn(text) ||
            WALLET_PAGE_URL_REGEX.containsMatchIn(text) ||
            RAW_JWT_REGEX.containsMatchIn(text) ||
            text.contains("loyaltyObjects", ignoreCase = true) ||
            text.contains("giftCardObjects", ignoreCase = true) ||
            text.contains("eventTicketObjects", ignoreCase = true) ||
            text.contains("flightObjects", ignoreCase = true) ||
            text.contains("transitObjects", ignoreCase = true) ||
            text.contains("offerObjects", ignoreCase = true) ||
            text.contains("genericObjects", ignoreCase = true)
    }

    fun parseSharedTextOrLink(
        rawText: String,
        sourceLabel: String = "wallet.google.com",
        fileId: String = ""
    ): WalletWebImportResult {
        val text = rawText.trim()
        if (text.isEmpty()) {
            return WalletWebImportResult(emptyList(), "No text or link provided.")
        }

        val collected = mutableListOf<DecryptedPass>()
        var jwtCount = 0

        // 1. Decode any Save-to-Google-Wallet JWT links (pay.google.com/gp/v/save/<jwt>)
        val jwtMatches = SAVE_JWT_URL_REGEX.findAll(text).map { it.groupValues[1] }.toMutableSet()
        if (jwtMatches.isEmpty()) {
            RAW_JWT_REGEX.findAll(text).forEach { jwtMatches.add(it.groupValues[1]) }
        }
        for (jwt in jwtMatches) {
            val decoded = decodeJwtPayloadJson(jwt) ?: continue
            val parsed = parseWalletApiJsonObject(decoded, sourceLabel, fileId)
            if (parsed.isNotEmpty()) {
                jwtCount++
                collected.addAll(parsed)
            }
        }

        // 2. Parse raw JSON payload if pasted directly
        val trimmedJson = if (text.startsWith("{") || text.startsWith("[")) text else null
        if (trimmedJson != null) {
            val parsed = parseWalletJsonString(trimmedJson, sourceLabel, fileId)
            if (parsed.isNotEmpty()) {
                collected.addAll(parsed)
            }
        }

        // 3. Parse wallet.google.com / w.google.com links without embedded JWTs
        val walletLinks = WALLET_PAGE_URL_REGEX.findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ':', ')', ']') }
            .distinct()
            .toList()

        if (collected.isEmpty() && walletLinks.isNotEmpty()) {
            val now = System.currentTimeMillis()
            walletLinks.take(10).forEach { url ->
                val isSaveLink = url.contains("/gp/v/save/", ignoreCase = true)
                val uri = runCatching { Uri.parse(url) }.getOrNull()
                val seg = uri?.lastPathSegment?.takeIf { it.isNotBlank() && it.length < 48 }
                val title = when {
                    url.contains("/loyalty", true) -> "Google Wallet Loyalty Card"
                    url.contains("/passes", true) -> "Google Wallet Pass"
                    url.contains("/tickets", true) -> "Google Wallet Ticket"
                    isSaveLink -> "Google Wallet Save Link"
                    else -> "wallet.google.com Item"
                }
                val cat = when {
                    url.contains("/loyalty", true) -> PassCategory.LOYALTY
                    url.contains("/ticket", true) || url.contains("/event", true) -> PassCategory.EVENT
                    url.contains("/payment", true) || url.contains("/card", true) -> PassCategory.PAYMENT
                    else -> PassCategory.OTHER
                }
                collected.add(
                    DecryptedPass(
                        id = UUID.randomUUID().toString(),
                        title = title,
                        issuer = "wallet.google.com",
                        category = cat,
                        barcodeKind = BarcodeKind.NONE,
                        holderName = "",
                        primaryValue = seg ?: "",
                        secondaryValue = "",
                        expiry = "",
                        notes = "Imported link from wallet.google.com:\n$url\n\nTip: Export via Google Takeout (ZIP/JSON) to pull full barcodes & balances.",
                        source = PassSource.WALLET_WEB,
                        isPinned = false,
                        isFromGoogleWallet = true,
                        attachedFileId = fileId.ifBlank { null },
                        createdAt = now,
                        updatedAt = now
                    )
                )
            }
        }

        val deduped = collected.distinctBy {
            "${it.title.lowercase(Locale.US)}|${it.primaryValue.lowercase(Locale.US)}|${it.category.name}"
        }
        val summary = when {
            deduped.isEmpty() -> "No Google Wallet passes, JWT links, or JSON found."
            jwtCount > 0 -> "Decoded ${deduped.size} pass${if (deduped.size == 1) "" else "es"} from $jwtCount Google Wallet JWT link${if (jwtCount == 1) "" else "s"}"
            walletLinks.isNotEmpty() && trimmedJson == null -> "Captured ${deduped.size} wallet.google.com link${if (deduped.size == 1) "" else "s"}"
            else -> "Parsed ${deduped.size} Google Wallet pass${if (deduped.size == 1) "" else "es"} from $sourceLabel"
        }
        return WalletWebImportResult(
            passes = deduped,
            sourceSummary = summary,
            detectedJwtCount = jwtCount,
            detectedLinkCount = walletLinks.size
        )
    }

    fun parseTakeoutZipOrJson(
        bytes: ByteArray,
        displayName: String,
        fileId: String = ""
    ): List<DecryptedPass> {
        if (bytes.isEmpty()) return emptyList()
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        val isZipMagic = bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte())

        if (ext == "zip" || isZipMagic) {
            return parseTakeoutZip(bytes, displayName, fileId)
        }
        if (ext == "json") {
            return parseWalletJsonString(String(bytes, Charsets.UTF_8), displayName, fileId)
        }
        if (ext in setOf("html", "htm", "mhtml", "txt", "eml")) {
            val text = String(bytes, Charsets.UTF_8)
            val webResult = parseSharedTextOrLink(text, displayName, fileId)
            return webResult.passes
        }
        return emptyList()
    }

    private fun parseTakeoutZip(bytes: ByteArray, displayName: String, fileId: String): List<DecryptedPass> {
        val results = mutableListOf<DecryptedPass>()
        runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                var count = 0
                while (entry != null && count < MAX_ZIP_ENTRIES) {
                    val safeLeaf = entry.name.replace('\\', '/').substringAfterLast('/')
                    val entryExt = safeLeaf.substringAfterLast('.', "").lowercase(Locale.US)
                    if (!entry.isDirectory && entryExt in setOf("json", "html", "htm", "txt", "csv", "pkpass")) {
                        val content = readBounded(zis, MAX_ZIP_ENTRY_BYTES)
                        if (content != null && content.isNotEmpty()) {
                            count++
                            when (entryExt) {
                                "json" -> {
                                    results.addAll(parseWalletJsonString(String(content, Charsets.UTF_8), safeLeaf, fileId))
                                }
                                "html", "htm", "txt" -> {
                                    val res = parseSharedTextOrLink(String(content, Charsets.UTF_8), safeLeaf, fileId)
                                    // Only accept decoded JWT/JSON passes from generic zip HTML files to avoid noise
                                    if (res.detectedJwtCount > 0) results.addAll(res.passes)
                                }
                                "csv", "pkpass" -> {
                                    results.addAll(
                                        UniversalFileImporter.extractPassesFromBytes(
                                            bytes = content,
                                            displayName = safeLeaf,
                                            extension = entryExt,
                                            mimeType = if (entryExt == "pkpass") "application/vnd.apple.pkpass" else "text/csv",
                                            fileId = fileId
                                        )
                                    )
                                }
                            }
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        }
        return results.distinctBy {
            "${it.title.lowercase(Locale.US)}|${it.primaryValue.lowercase(Locale.US)}|${it.category.name}"
        }
    }

    internal fun decodeJwtPayloadJson(jwt: String): JSONObject? {
        val parts = jwt.split('.')
        if (parts.size < 2) return null
        return runCatching {
            val payloadBytes = Base64.decode(
                parts[1],
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            )
            JSONObject(String(payloadBytes, Charsets.UTF_8))
        }.getOrNull()
    }

    internal fun parseWalletJsonString(
        rawJson: String,
        sourceLabel: String,
        fileId: String
    ): List<DecryptedPass> {
        val trimmed = rawJson.trim()
        return runCatching {
            when {
                trimmed.startsWith("{") -> parseWalletApiJsonObject(JSONObject(trimmed), sourceLabel, fileId)
                trimmed.startsWith("[") -> {
                    val arr = JSONArray(trimmed)
                    val out = mutableListOf<DecryptedPass>()
                    for (i in 0 until minOf(arr.length(), 200)) {
                        val obj = arr.optJSONObject(i) ?: continue
                        out.addAll(parseWalletApiJsonObject(obj, sourceLabel, fileId))
                    }
                    out
                }
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseWalletApiJsonObject(
        root: JSONObject,
        sourceLabel: String,
        fileId: String
    ): List<DecryptedPass> {
        val out = mutableListOf<DecryptedPass>()
        // Unwrap JWT wrapper if present: { "payload": { ... } }
        val payload = root.optJSONObject("payload") ?: root

        payload.optJSONArray("loyaltyObjects")?.let { arr ->
            out.addAll(parseTypedObjects(arr, PassCategory.LOYALTY, sourceLabel, fileId))
        }
        payload.optJSONArray("giftCardObjects")?.let { arr ->
            out.addAll(parseTypedObjects(arr, PassCategory.PAYMENT, sourceLabel, fileId))
        }
        payload.optJSONArray("eventTicketObjects")?.let { arr ->
            out.addAll(parseTypedObjects(arr, PassCategory.EVENT, sourceLabel, fileId))
        }
        payload.optJSONArray("flightObjects")?.let { arr ->
            out.addAll(parseTypedObjects(arr, PassCategory.BOARDING, sourceLabel, fileId))
        }
        payload.optJSONArray("transitObjects")?.let { arr ->
            out.addAll(parseTypedObjects(arr, PassCategory.BOARDING, sourceLabel, fileId))
        }
        payload.optJSONArray("offerObjects")?.let { arr ->
            out.addAll(parseTypedObjects(arr, PassCategory.LOYALTY, sourceLabel, fileId))
        }
        payload.optJSONArray("genericObjects")?.let { arr ->
            out.addAll(parseTypedObjects(arr, PassCategory.OTHER, sourceLabel, fileId))
        }

        // Single Takeout/API object without outer array
        if (out.isEmpty() && looksLikeSingleWalletObject(payload)) {
            val cat = inferCategoryFromSingleObject(payload)
            parseSingleObject(payload, cat, sourceLabel, fileId)?.let { out.add(it) }
        }
        return out
    }

    private fun looksLikeSingleWalletObject(obj: JSONObject): Boolean =
        obj.has("accountId") ||
            obj.has("programName") ||
            obj.has("cardNumber") ||
            obj.has("loyaltyPoints") ||
            obj.has("reservationInfo") ||
            obj.has("eventName") ||
            obj.has("cardTitle") ||
            obj.has("merchantName") ||
            obj.has("barcode")

    private fun inferCategoryFromSingleObject(obj: JSONObject): PassCategory = when {
        obj.has("loyaltyPoints") || obj.has("programName") || obj.has("accountId") -> PassCategory.LOYALTY
        obj.has("cardNumber") && obj.has("balance") -> PassCategory.PAYMENT
        obj.has("eventName") || obj.has("seatInfo") -> PassCategory.EVENT
        obj.has("flightHeader") || obj.has("reservationInfo") -> PassCategory.BOARDING
        obj.has("cardTitle") -> PassCategory.MEMBERSHIP
        else -> PassCategory.OTHER
    }

    private fun parseTypedObjects(
        arr: JSONArray,
        category: PassCategory,
        sourceLabel: String,
        fileId: String
    ): List<DecryptedPass> {
        val list = mutableListOf<DecryptedPass>()
        for (i in 0 until minOf(arr.length(), 200)) {
            val obj = arr.optJSONObject(i) ?: continue
            parseSingleObject(obj, category, sourceLabel, fileId)?.let { list.add(it) }
        }
        return list
    }

    private fun parseSingleObject(
        obj: JSONObject,
        category: PassCategory,
        sourceLabel: String,
        fileId: String
    ): DecryptedPass? {
        val title = localizedText(obj.opt("cardTitle"))
            .ifBlank { localizedText(obj.opt("eventName")) }
            .ifBlank { localizedText(obj.opt("programName")) }
            .ifBlank { localizedText(obj.opt("header")) }
            .ifBlank { obj.optString("title") }
            .ifBlank { obj.optString("merchantName") }
            .ifBlank { obj.optJSONObject("reservationInfo")?.optString("confirmationCode")?.let { "Flight $it" }.orEmpty() }
            .ifBlank { obj.optString("name") }
            .trim()

        val issuer = obj.optString("issuerName")
            .ifBlank { obj.optString("merchantName") }
            .ifBlank { obj.optString("provider") }
            .ifBlank { localizedText(obj.opt("subheader")) }
            .ifBlank { "wallet.google.com" }
            .trim()

        val barcodeObj = obj.optJSONObject("barcode")
        val rawBarcodeVal = barcodeObj?.optString("value").orEmpty()
            .ifBlank { obj.optString("accountId") }
            .ifBlank { obj.optString("cardNumber") }
            .ifBlank { obj.optJSONObject("reservationInfo")?.optString("confirmationCode").orEmpty() }
            .ifBlank { obj.optString("redemptionCode") }
            .ifBlank { obj.optString("confirmationCode") }
            .trim()

        val safePrimary = VaultAiViewModel.redactPaymentCardPan(rawBarcodeVal)
        val wasRedacted = safePrimary != rawBarcodeVal

        if (title.isBlank() && safePrimary.isBlank()) return null

        val barcodeKind = when {
            wasRedacted || safePrimary.isBlank() -> BarcodeKind.NONE
            barcodeObj != null -> mapGoogleBarcodeType(barcodeObj.optString("type", ""))
            else -> BarcodeKind.CODE_128
        }

        val (amount, unit) = extractWalletValue(obj)

        val expiry = obj.optJSONObject("validTimeInterval")
            ?.optJSONObject("end")
            ?.optString("date", "")
            ?.take(10)
            .orEmpty()
            .ifBlank {
                obj.optJSONObject("dateTime")?.optString("start", "")?.take(10).orEmpty()
            }
            .ifBlank { obj.optString("expiry", "").take(10) }

        val notesParts = mutableListOf<String>()
        if (wasRedacted) notesParts.add("Full card number masked for security.")
        obj.optString("id").takeIf { it.isNotBlank() }?.let { notesParts.add("Wallet ID: $it") }
        obj.optJSONObject("seatInfo")?.let { seat ->
            val desc = listOf(
                localizedText(seat.opt("section")).takeIf { it.isNotBlank() }?.let { "Sec $it" },
                localizedText(seat.opt("row")).takeIf { it.isNotBlank() }?.let { "Row $it" },
                localizedText(seat.opt("seat")).takeIf { it.isNotBlank() }?.let { "Seat $it" }
            ).filterNotNull().joinToString(" · ")
            if (desc.isNotBlank()) notesParts.add(desc)
        }
        notesParts.add("Auto-imported from $sourceLabel")

        val now = System.currentTimeMillis()
        return DecryptedPass(
            id = UUID.randomUUID().toString(),
            title = title.ifBlank { "${category.shortLabel} Pass" }.take(90),
            issuer = issuer.take(60),
            category = category,
            barcodeKind = barcodeKind,
            holderName = obj.optString("accountName").ifBlank { obj.optString("passengerName", "") }.trim(),
            primaryValue = safePrimary,
            secondaryValue = obj.optString("pin", "").trim(),
            expiry = expiry,
            notes = notesParts.joinToString("\n"),
            source = PassSource.WALLET_WEB,
            isPinned = false,
            isFromGoogleWallet = true,
            attachedFileId = fileId.ifBlank { null },
            createdAt = now,
            updatedAt = now,
            valueAmount = amount,
            valueUnit = unit
        )
    }

    private fun extractWalletValue(obj: JSONObject): Pair<Double?, ValueUnit> {
        // 1. Loyalty points balance
        val ptsBalance = obj.optJSONObject("loyaltyPoints")?.optJSONObject("balance")
        if (ptsBalance != null) {
            ptsBalance.optJSONObject("money")?.let { money ->
                val pair = parseMoneyObject(money)
                if (pair != null) return pair
            }
            val num = when {
                ptsBalance.has("int") -> ptsBalance.optDouble("int")
                ptsBalance.has("double") -> ptsBalance.optDouble("double")
                ptsBalance.has("string") -> ptsBalance.optString("string").replace(",", "").toDoubleOrNull()
                else -> null
            }
            if (num != null && num.isFinite()) {
                return num to ValueUnit.POINTS
            }
        }
        // 2. Gift card / ticket balance or faceValue (micros + currencyCode)
        obj.optJSONObject("balance")?.let { bal ->
            parseMoneyObject(bal)?.let { return it }
        }
        obj.optJSONObject("faceValue")?.let { fv ->
            parseMoneyObject(fv)?.let { return it }
        }
        // 3. Direct numeric fields
        if (obj.has("points") && !obj.isNull("points")) {
            val pts = obj.optDouble("points").takeIf { it.isFinite() }
            if (pts != null) return pts to ValueUnit.POINTS
        }
        if (obj.has("balance") && obj.opt("balance") is Number) {
            val num = obj.optDouble("balance").takeIf { it.isFinite() }
            if (num != null) return num to ValueUnit.USD
        }
        return null to ValueUnit.NONE
    }

    private fun parseMoneyObject(money: JSONObject): Pair<Double, ValueUnit>? {
        val micros = if (money.has("micros") && !money.isNull("micros")) {
            money.optLong("micros", Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }
        } else null
        val amount = micros?.let { it / 1_000_000.0 }
            ?: money.optString("string").replace(",", "").toDoubleOrNull()
            ?: return null
        if (!amount.isFinite()) return null
        val code = money.optString("currencyCode", "USD").uppercase(Locale.US)
        val unit = when (code) {
            "EUR" -> ValueUnit.EUR
            "GBP" -> ValueUnit.GBP
            else -> ValueUnit.USD
        }
        return amount to unit
    }

    private fun localizedText(value: Any?): String = when (value) {
        is String -> value
        is JSONObject -> value.optJSONObject("defaultValue")?.optString("value").orEmpty()
            .ifBlank { value.optString("value", "") }
        else -> ""
    }

    private fun mapGoogleBarcodeType(type: String): BarcodeKind = when (type.uppercase(Locale.US)) {
        "QR_CODE", "QR" -> BarcodeKind.QR_CODE
        "AZTEC" -> BarcodeKind.AZTEC
        "PDF_417", "PDF417" -> BarcodeKind.PDF_417
        "EAN_13", "EAN13" -> BarcodeKind.EAN_13
        "CODE_128", "CODE128", "CODE_39", "UPC_A", "ITF_14" -> BarcodeKind.CODE_128
        else -> BarcodeKind.QR_CODE
    }

    private fun readBounded(zis: ZipInputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val n = zis.read(buf)
            if (n == -1) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
