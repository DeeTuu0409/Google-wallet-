package com.example.security

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.example.data.BarcodeKind
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.MultiFormatWriter
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer

data class DecodedBarcodeResult(
    val content: String,
    val kind: BarcodeKind
)

object BarcodeEngine {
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
                DecodeHintType.POSSIBLE_FORMATS to listOf(
                    BarcodeFormat.QR_CODE,
                    BarcodeFormat.AZTEC,
                    BarcodeFormat.PDF_417,
                    BarcodeFormat.CODE_128,
                    BarcodeFormat.EAN_13,
                    BarcodeFormat.DATA_MATRIX
                )
            )
            val result = MultiFormatReader().decode(binaryBitmap, hints)
            val kind = when (result.barcodeFormat) {
                BarcodeFormat.QR_CODE -> BarcodeKind.QR_CODE
                BarcodeFormat.AZTEC -> BarcodeKind.AZTEC
                BarcodeFormat.PDF_417 -> BarcodeKind.PDF_417
                BarcodeFormat.CODE_128 -> BarcodeKind.CODE_128
                BarcodeFormat.EAN_13 -> BarcodeKind.EAN_13
                else -> BarcodeKind.QR_CODE
            }
            val text = result.text?.trim().orEmpty()
            if (text.isEmpty()) null else DecodedBarcodeResult(text, kind)
        }.getOrNull()
    }
}
