package com.example.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import org.json.JSONObject
import kotlin.math.abs

enum class PassCategory(val label: String, val shortLabel: String) {
    PAYMENT("Payment Card", "Payment"),
    BOARDING("Boarding & Transit", "Transit"),
    LOYALTY("Loyalty & Rewards", "Loyalty"),
    EVENT("Event Ticket", "Event"),
    ID_DOCUMENT("ID & Document", "ID"),
    MEMBERSHIP("Membership & Access", "Access"),
    OTHER("Other Pass", "Other")
}

enum class BarcodeKind(val label: String) {
    QR_CODE("QR Code"),
    CODE_128("Code 128"),
    PDF_417("PDF417"),
    AZTEC("Aztec"),
    EAN_13("EAN-13"),
    NONE("No Barcode")
}

enum class PassSource(val label: String) {
    MANUAL("Manual Entry"),
    PKPASS("PKPASS Import"),
    JSON("JSON Import"),
    CSV("CSV Import"),
    IMAGE_QR("Image Barcode"),
    VCF_ICS("Event / Card File"),
    ENCRYPTED_BACKUP("Vault Backup"),
    WALLET_WEB("wallet.google.com")
}

enum class FileCategory(val label: String) {
    PASS_BUNDLE("Pass Bundle"),
    DOCUMENT("Document"),
    IMAGE("Image"),
    ARCHIVE("Archive"),
    DATA("Structured Data"),
    BINARY_OTHER("Any File")
}

@Entity(tableName = "passes")
data class PassEntity(
    @PrimaryKey val id: String,
    val title: String,
    val issuer: String,
    val category: String,
    val barcodeKind: String,
    val encryptedPayload: String,
    val source: String,
    val isPinned: Boolean = false,
    val isFromGoogleWallet: Boolean = false,
    val attachedFileId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "vault_files")
data class VaultFileEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val extension: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val encryptedStorageName: String,
    val fileCategory: String,
    val parsedSummary: String,
    val createdAt: Long = System.currentTimeMillis()
)

enum class ValueUnit(val symbol: String, val label: String, val isCurrency: Boolean) {
    USD("$", "USD ($)", true),
    EUR("€", "EUR (€)", true),
    GBP("£", "GBP (£)", true),
    POINTS("pts", "Points", false),
    MILES("mi", "Miles", false),
    CREDITS("cr", "Credits", false),
    NONE("", "No Value", false)
}

/**
 * Decrypted domain model held strictly in memory while the vault is unlocked.
 */
data class DecryptedPass(
    val id: String,
    val title: String,
    val issuer: String,
    val category: PassCategory,
    val barcodeKind: BarcodeKind,
    val holderName: String,
    val primaryValue: String,
    val secondaryValue: String,
    val expiry: String,
    val notes: String,
    val source: PassSource,
    val isPinned: Boolean,
    val isFromGoogleWallet: Boolean,
    val attachedFileId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val valueAmount: Double? = null,
    val valueUnit: ValueUnit = ValueUnit.NONE
) {
    fun formattedValue(): String? {
        val amount = valueAmount ?: return null
        if (!amount.isFinite() || valueUnit == ValueUnit.NONE) return null
        return formatValueWithUnit(amount, valueUnit)
    }

    fun maskedPrimary(): String {
        val trimmed = primaryValue.trim()
        if (trimmed.isEmpty()) return "No code stored"
        if (category == PassCategory.PAYMENT && trimmed.length >= 4) {
            return "•••• •••• •••• ${trimmed.takeLast(4)}"
        }
        return if (trimmed.length <= 6) {
            "•".repeat(trimmed.length)
        } else {
            "••••••${trimmed.takeLast(4)}"
        }
    }

    fun toPayloadJson(): String = JSONObject().apply {
        put("holderName", holderName)
        put("primaryValue", primaryValue)
        put("secondaryValue", secondaryValue)
        put("expiry", expiry)
        put("notes", notes)
        if (valueAmount != null) put("valueAmount", valueAmount)
        put("valueUnit", valueUnit.name)
    }.toString()

    companion object {
        fun fromPayloadJson(entity: PassEntity, decryptedJson: String): DecryptedPass {
            val obj = runCatching { JSONObject(decryptedJson) }.getOrNull() ?: JSONObject()
            val cat = runCatching { PassCategory.valueOf(entity.category) }.getOrDefault(PassCategory.OTHER)
            val kind = runCatching { BarcodeKind.valueOf(entity.barcodeKind) }.getOrDefault(BarcodeKind.NONE)
            val src = runCatching { PassSource.valueOf(entity.source) }.getOrDefault(PassSource.MANUAL)
            val parsedAmount = if (obj.has("valueAmount") && !obj.isNull("valueAmount")) {
                obj.optDouble("valueAmount").takeIf { it.isFinite() }
            } else {
                null
            }
            val parsedUnit = runCatching {
                ValueUnit.valueOf(obj.optString("valueUnit", ValueUnit.NONE.name))
            }.getOrDefault(if (parsedAmount != null) ValueUnit.USD else ValueUnit.NONE)

            return DecryptedPass(
                id = entity.id,
                title = entity.title,
                issuer = entity.issuer,
                category = cat,
                barcodeKind = kind,
                holderName = obj.optString("holderName", ""),
                primaryValue = obj.optString("primaryValue", ""),
                secondaryValue = obj.optString("secondaryValue", ""),
                expiry = obj.optString("expiry", ""),
                notes = obj.optString("notes", ""),
                source = src,
                isPinned = entity.isPinned,
                isFromGoogleWallet = entity.isFromGoogleWallet,
                attachedFileId = entity.attachedFileId,
                createdAt = entity.createdAt,
                updatedAt = entity.updatedAt,
                valueAmount = parsedAmount,
                valueUnit = parsedUnit
            )
        }
    }
}

data class VaultFileItem(
    val id: String,
    val displayName: String,
    val extension: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val encryptedStorageName: String,
    val fileCategory: FileCategory,
    val parsedSummary: String,
    val createdAt: Long
) {
    companion object {
        fun fromEntity(entity: VaultFileEntity): VaultFileItem {
            val cat = runCatching { FileCategory.valueOf(entity.fileCategory) }
                .getOrDefault(FileCategory.BINARY_OTHER)
            return VaultFileItem(
                id = entity.id,
                displayName = entity.displayName,
                extension = entity.extension,
                mimeType = entity.mimeType,
                sizeBytes = entity.sizeBytes,
                sha256Hex = entity.sha256Hex,
                encryptedStorageName = entity.encryptedStorageName,
                fileCategory = cat,
                parsedSummary = entity.parsedSummary,
                createdAt = entity.createdAt
            )
        }
    }
}

fun formatValueWithUnit(amount: Double, unit: ValueUnit): String {
    val safeAmount = if (amount.isFinite()) amount else 0.0
    return if (unit.isCurrency) {
        val sign = if (safeAmount < 0.0) "-" else ""
        "$sign${unit.symbol}${String.format("%,.2f", abs(safeAmount))}"
    } else {
        val whole = if (safeAmount % 1.0 == 0.0) {
            String.format("%,.0f", safeAmount)
        } else {
            String.format("%,.1f", safeAmount)
        }
        "$whole ${unit.symbol}"
    }
}

fun formatByteSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    if (safe < 1024L) return "$safe B"
    val kb = safe / 1024.0
    if (kb < 1024.0) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format("%.2f MB", mb)
}
