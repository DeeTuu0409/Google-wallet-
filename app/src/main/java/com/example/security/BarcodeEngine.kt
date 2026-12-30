package com.example.security

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import com.example.ai.VaultAiViewModel
import com.example.data.BarcodeKind
import com.example.data.DecryptedPass
import com.example.data.GoogleWalletWebImporter
import com.example.data.PassCategory
import com.example.data.PassSource
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.MultiFormatWriter
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.UUID

data class DecodedBarcodeResult(
    val content: String,
    val kind: BarcodeKind
)

data class ScannedPassDraft(
    val pass: DecryptedPass,
    val isWalletWebLink: Boolean,
    val summaryLabel: String
)

object BarcodeEngine {
    private val SCAN_FORMATS = listOf(
        BarcodeFormat.QR_CODE,
        BarcodeFormat.AZTEC,
        BarcodeFormat.PDF_417,
        BarcodeFormat.CODE_128,
        BarcodeFormat.EAN_13,
        BarcodeFormat.EAN_8,
        BarcodeFormat.UPC_A,
        BarcodeFormat.CODE_39,
        BarcodeFormat.DATA_MATRIX
    )

    fun generateBarcodeBitmap(
        content: String,
        kind: BarcodeKind,
        widthPx: Int = 640,
        heightPx: Int = 640
    ): Bitmap? {
        val safeContent = content.trim()
        if (safeContent.isEmpty() || kind == BarcodeKind.NONE) return null

        val format = when (kind) {
            BarcodeKind.QR_CODE -> BarcodeFormat.QR_CODE
            BarcodeKind.CODE_128 -> BarcodeFormat.CODE_128
            BarcodeKind.PDF_417 -> BarcodeFormat.PDF_417
            BarcodeKind.AZTEC -> BarcodeFormat.AZTEC
            BarcodeKind.EAN_13 -> BarcodeFormat.EAN_13
            BarcodeKind.NONE -> return null
        }

        val isLinear = kind == BarcodeKind.CODE_128 || kind == BarcodeKind.EAN_13 || kind == BarcodeKind.PDF_417
        val targetW = widthPx
        val targetH = if (isLinear) (widthPx * 0.42f).toInt().coerceAtLeast(180) else heightPx

        return runCatching {
            val hints = mapOf(EncodeHintType.MARGIN to 1)
            val bitMatrix = MultiFormatWriter().encode(safeContent, format, targetW, targetH, hints)
            val w = bitMatrix.width
            val h = bitMatrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val offset = y * w
                for (x in 0 until w) {
                    pixels[offset + x] = if (bitMatrix[x, y]) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        }.getOrNull()
    }

    fun decodeFromImageBytes(bytes: ByteArray): DecodedBarcodeResult? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sampleSize = 1
            val maxDim = 1400
            while (bounds.outWidth / sampleSize > maxDim || bounds.outHeight / sampleSize > maxDim) {
                sampleSize *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            bitmap.recycle()

            val source = RGBLuminanceSource(width, height, pixels)
            val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
            val hints = mapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.POSSIBLE_FORMATS to SCAN_FORMATS
            )
            val result = MultiFormatReader().decode(binaryBitmap, hints)
            val text = result.text?.trim().orEmpty()
            if (text.isEmpty()) null else DecodedBarcodeResult(text, mapBarcodeFormat(result.barcodeFormat))
        }.getOrNull()
    }

    fun decodeFromYuvLuminance(
        yPlaneBytes: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
        rotationDegrees: Int
    ): DecodedBarcodeResult? {
        if (width <= 0 || height <= 0 || yPlaneBytes.isEmpty()) return null
        return runCatching {
            // Copy Y plane into a tightly packed buffer honoring rowStride
            val packed = if (rowStride == width && yPlaneBytes.size >= width * height) {
                yPlaneBytes
            } else {
                ByteArray(width * height).also { dst ->
                    for (row in 0 until height) {
                        val srcOffset = row * rowStride
                        val copyLen = minOf(width, yPlaneBytes.size - srcOffset)
                        if (copyLen > 0) {
                            System.arraycopy(yPlaneBytes, srcOffset, dst, row * width, copyLen)
                        }
                    }
                }
            }

            val rotated = when (rotationDegrees) {
                90 -> rotateLuminance90(packed, width, height) to Pair(height, width)
                180 -> rotateLuminance180(packed, width, height) to Pair(width, height)
                270 -> rotateLuminance270(packed, width, height) to Pair(height, width)
                else -> packed to Pair(width, height)
            }
            val data = rotated.first
            val rw = rotated.second.first
            val rh = rotated.second.second

            val source = PlanarYUVLuminanceSource(data, rw, rh, 0, 0, rw, rh, false)
            val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
            val hints = mapOf(
                DecodeHintType.POSSIBLE_FORMATS to SCAN_FORMATS
            )
            val result = MultiFormatReader().decode(binaryBitmap, hints)
            val text = result.text?.trim().orEmpty()
            if (text.isEmpty()) null else DecodedBarcodeResult(text, mapBarcodeFormat(result.barcodeFormat))
        }.getOrNull()
    }

    fun smartParseScannedPayload(raw: String, kind: BarcodeKind): ScannedPassDraft {
        val text = raw.trim()
        val now = System.currentTimeMillis()
        val isWalletUrl = GoogleWalletWebImporter.containsWalletSignal(text)

        if (isWalletUrl) {
            val webResult = GoogleWalletWebImporter.parseSharedTextOrLink(text, "Live Scanner")
            val first = webResult.passes.firstOrNull()
            if (first != null) {
                return ScannedPassDraft(
                    pass = first.copy(barcodeKind = kind),
                    isWalletWebLink = true,
                    summaryLabel = "Google Wallet Link Detected"
                )
            }
        }

        if (text.startsWith("WIFI:", ignoreCase = true)) {
            val ssid = Regex("S:([^;]+)").find(text)?.groupValues?.getOrNull(1).orEmpty().ifBlank { "Wi-Fi Network" }
            val sec = Regex("T:([^;]+)").find(text)?.groupValues?.getOrNull(1).orEmpty()
            val passWord = Regex("P:([^;]+)").find(text)?.groupValues?.getOrNull(1).orEmpty()
            return ScannedPassDraft(
                pass = DecryptedPass(
                    id = UUID.randomUUID().toString(),
                    title = "Wi-Fi: $ssid",
                    issuer = sec.ifBlank { "Network Access" },
                    category = PassCategory.MEMBERSHIP,
                    barcodeKind = kind,
                    holderName = "",
                    primaryValue = text,
                    secondaryValue = passWord,
                    expiry = "",
                    notes = "Scanned Wi-Fi QR (${sec.ifBlank { "Open" }})",
                    source = PassSource.IMAGE_QR,
                    isPinned = false,
                    isFromGoogleWallet = false,
                    attachedFileId = null,
                    createdAt = now,
                    updatedAt = now
                ),
                isWalletWebLink = false,
                summaryLabel = "Wi-Fi Access QR"
            )
        }

        if (text.startsWith("BEGIN:VEVENT", ignoreCase = true)) {
            val summary = Regex("(?im)^SUMMARY:(.+)$").find(text)?.groupValues?.getOrNull(1)?.trim()
                .orEmpty().ifBlank { "Scanned Event Ticket" }
            val dtStart = Regex("(?im)^DTSTART[^:]*:([0-9T]+)").find(text)?.groupValues?.getOrNull(1).orEmpty()
                .take(8).let { d -> if (d.length == 8) "${d.substring(0, 4)}-${d.substring(4, 6)}-${d.substring(6, 8)}" else "" }
            return ScannedPassDraft(
                pass = DecryptedPass(
                    id = UUID.randomUUID().toString(),
                    title = summary,
                    issuer = "Calendar Event",
                    category = PassCategory.EVENT,
                    barcodeKind = kind,
                    holderName = "",
                    primaryValue = text.take(220),
                    secondaryValue = "",
                    expiry = dtStart,
                    notes = "Scanned event QR",
                    source = PassSource.IMAGE_QR,
                    isPinned = false,
                    isFromGoogleWallet = false,
                    attachedFileId = null,
                    createdAt = now,
                    updatedAt = now
                ),
                isWalletWebLink = false,
                summaryLabel = "Event Ticket QR"
            )
        }

        if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
            val host = runCatching { Uri.parse(text).host.orEmpty() }.getOrDefault("").removePrefix("www.")
            return ScannedPassDraft(
                pass = DecryptedPass(
                    id = UUID.randomUUID().toString(),
                    title = if (host.isNotBlank()) "Pass · $host" else "Scanned QR Link",
                    issuer = host,
                    category = PassCategory.OTHER,
                    barcodeKind = kind,
                    holderName = "",
                    primaryValue = text,
                    secondaryValue = "",
                    expiry = "",
                    notes = "Scanned web link",
                    source = PassSource.IMAGE_QR,
                    isPinned = false,
                    isFromGoogleWallet = false,
                    attachedFileId = null,
                    createdAt = now,
                    updatedAt = now
                ),
                isWalletWebLink = false,
                summaryLabel = "Web Link QR"
            )
        }

        val redacted = VaultAiViewModel.redactPaymentCardPan(text)
        val wasCardMasked = redacted != text
        val category = when {
            wasCardMasked -> PassCategory.PAYMENT
            kind == BarcodeKind.EAN_13 || kind == BarcodeKind.CODE_128 -> PassCategory.LOYALTY
            kind == BarcodeKind.AZTEC || kind == BarcodeKind.PDF_417 -> PassCategory.BOARDING
            else -> PassCategory.LOYALTY
        }
        val title = when {
            wasCardMasked -> "Payment Card ${redacted.takeLast(4)}"
            else -> "Scanned ${kind.label} Pass"
        }
        return ScannedPassDraft(
            pass = DecryptedPass(
                id = UUID.randomUUID().toString(),
                title = title,
                issuer = "",
                category = category,
                barcodeKind = if (wasCardMasked) BarcodeKind.NONE else kind,
                holderName = "",
                primaryValue = redacted,
                secondaryValue = "",
                expiry = "",
                notes = if (wasCardMasked) "Full card number masked automatically for security." else "Captured with live camera scanner",
                source = PassSource.IMAGE_QR,
                isPinned = false,
                isFromGoogleWallet = false,
                attachedFileId = null,
                createdAt = now,
                updatedAt = now
            ),
            isWalletWebLink = false,
            summaryLabel = if (wasCardMasked) "Masked Payment Card" else kind.label
        )
    }

    private fun mapBarcodeFormat(format: BarcodeFormat): BarcodeKind = when (format) {
        BarcodeFormat.QR_CODE -> BarcodeKind.QR_CODE
        BarcodeFormat.AZTEC -> BarcodeKind.AZTEC
        BarcodeFormat.PDF_417 -> BarcodeKind.PDF_417
        BarcodeFormat.CODE_128, BarcodeFormat.CODE_39 -> BarcodeKind.CODE_128
        BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A -> BarcodeKind.EAN_13
        else -> BarcodeKind.QR_CODE
    }

    private fun rotateLuminance90(src: ByteArray, w: Int, h: Int): ByteArray {
        val dst = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                dst[x * h + (h - 1 - y)] = src[y * w + x]
            }
        }
        return dst
    }

    private fun rotateLuminance180(src: ByteArray, w: Int, h: Int): ByteArray {
        val dst = ByteArray(w * h)
        val total = w * h
        for (i in 0 until total) {
            dst[total - 1 - i] = src[i]
        }
        return dst
    }

    private fun rotateLuminance270(src: ByteArray, w: Int, h: Int): ByteArray {
        val dst = ByteArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                dst[(w - 1 - x) * h + y] = src[y * w + x]
            }
        }
        return dst
    }
}
