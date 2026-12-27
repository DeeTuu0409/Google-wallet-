package com.example.data

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.example.security.VaultCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class VaultRepository(
    private val context: Context,
    private val database: VaultDatabase
) {
    private val passDao = database.passDao()
    private val fileDao = database.vaultFileDao()

    fun observePassEntities(): Flow<List<PassEntity>> = passDao.observeAll()

    fun observeVaultFiles(): Flow<List<VaultFileItem>> =
        fileDao.observeAll().map { list -> list.map(VaultFileItem::fromEntity) }

    suspend fun decryptAllPasses(entities: List<PassEntity>): List<DecryptedPass> =
        withContext(Dispatchers.IO) {
            entities.map { entity ->
                val json = runCatching { VaultCrypto.decryptString(entity.encryptedPayload) }
                    .getOrDefault("{}")
                DecryptedPass.fromPayloadJson(entity, json)
            }
        }

    suspend fun savePass(pass: DecryptedPass) = withContext(Dispatchers.IO) {
        val encrypted = VaultCrypto.encryptString(pass.toPayloadJson())
        val entity = PassEntity(
            id = pass.id.ifBlank { UUID.randomUUID().toString() },
            title = pass.title.trim(),
            issuer = pass.issuer.trim(),
            category = pass.category.name,
            barcodeKind = pass.barcodeKind.name,
            encryptedPayload = encrypted,
            source = pass.source.name,
            isPinned = pass.isPinned,
            isFromGoogleWallet = pass.isFromGoogleWallet,
            attachedFileId = pass.attachedFileId,
            createdAt = pass.createdAt,
            updatedAt = System.currentTimeMillis()
        )
        passDao.upsert(entity)
    }

    suspend fun setPassPinned(id: String, pinned: Boolean) = withContext(Dispatchers.IO) {
        passDao.setPinned(id, pinned, System.currentTimeMillis())
    }

    suspend fun deletePass(id: String) = withContext(Dispatchers.IO) {
        passDao.deleteById(id)
    }

    suspend fun importAnyFile(uri: Uri): ImportedFileResult = withContext(Dispatchers.IO) {
        val result = UniversalFileImporter.importUri(context, uri)
        fileDao.upsert(result.fileEntity)
        if (result.extractedPasses.isNotEmpty()) {
            val entities = result.extractedPasses.map { pass ->
                PassEntity(
                    id = pass.id,
                    title = pass.title,
                    issuer = pass.issuer,
                    category = pass.category.name,
                    barcodeKind = pass.barcodeKind.name,
                    encryptedPayload = VaultCrypto.encryptString(pass.toPayloadJson()),
                    source = pass.source.name,
                    isPinned = pass.isPinned,
                    isFromGoogleWallet = pass.isFromGoogleWallet,
                    attachedFileId = pass.attachedFileId,
                    createdAt = pass.createdAt,
                    updatedAt = pass.updatedAt
                )
            }
            passDao.upsertAll(entities)
        }
        result
    }

    suspend fun deleteFile(item: VaultFileItem) = withContext(Dispatchers.IO) {
        UniversalFileImporter.deleteEncryptedBlob(context, item.encryptedStorageName)
        fileDao.deleteById(item.id)
    }

    suspend fun readTextPreview(item: VaultFileItem, maxChars: Int = 6000): String? =
        withContext(Dispatchers.IO) {
            val isText = item.mimeType.startsWith("text/") ||
                item.extension in setOf("txt", "md", "json", "csv", "xml", "html", "log", "pem", "vcf", "ics", "yaml", "yml")
            if (!isText) return@withContext null
            runCatching {
                val bytes = UniversalFileImporter.readEncryptedFileBytes(context, item.encryptedStorageName)
                String(bytes, Charsets.UTF_8).take(maxChars)
            }.getOrNull()
        }

    suspend fun readDecryptedFileBytes(item: VaultFileItem): ByteArray =
        withContext(Dispatchers.IO) {
            UniversalFileImporter.readEncryptedFileBytes(context, item.encryptedStorageName)
        }

    suspend fun prepareDecryptedPreviewFile(item: VaultFileItem): File =
        withContext(Dispatchers.IO) {
            UniversalFileImporter.writeDecryptedPreviewFile(context, item)
        }

    suspend fun exportEncryptedBackupToUri(
        destinationUri: Uri,
        password: CharArray
    ): Int = withContext(Dispatchers.IO) {
        val passes = decryptAllPasses(passDao.getAll())
        val files = fileDao.getAll()

        val root = JSONObject().apply {
            put("version", 1)
            put("exportedAt", System.currentTimeMillis())
            put("passes", JSONArray().apply {
                for (p in passes) {
                    put(JSONObject().apply {
                        put("id", p.id)
                        put("title", p.title)
                        put("issuer", p.issuer)
                        put("category", p.category.name)
                        put("barcodeKind", p.barcodeKind.name)
                        put("holderName", p.holderName)
                        put("primaryValue", p.primaryValue)
                        put("secondaryValue", p.secondaryValue)
                        put("expiry", p.expiry)
                        put("notes", p.notes)
                        put("source", p.source.name)
                        put("isPinned", p.isPinned)
                        put("isFromGoogleWallet", p.isFromGoogleWallet)
                        put("attachedFileId", p.attachedFileId ?: "")
                        put("createdAt", p.createdAt)
                        if (p.valueAmount != null) put("valueAmount", p.valueAmount)
                        put("valueUnit", p.valueUnit.name)
                    })
                }
            })
            put("files", JSONArray().apply {
                for (f in files) {
                    val raw = runCatching {
                        UniversalFileImporter.readEncryptedFileBytes(context, f.encryptedStorageName)
                    }.getOrNull() ?: continue
                    put(JSONObject().apply {
                        put("id", f.id)
                        put("displayName", f.displayName)
                        put("extension", f.extension)
                        put("mimeType", f.mimeType)
                        put("sizeBytes", f.sizeBytes)
                        put("sha256Hex", f.sha256Hex)
                        put("fileCategory", f.fileCategory)
                        put("parsedSummary", f.parsedSummary)
                        put("createdAt", f.createdAt)
                        put("dataBase64", Base64.encodeToString(raw, Base64.NO_WRAP))
                    })
                }
            })
        }

        val encryptedArchive = VaultCrypto.encryptWithPassword(
            root.toString().toByteArray(Charsets.UTF_8),
            password
        )
        password.fill('\u0000')

        val outStream = context.contentResolver.openOutputStream(destinationUri)
            ?: throw IllegalStateException("Could not open backup destination.")
        outStream.use { it.write(encryptedArchive) }
        passes.size + files.size
    }

    suspend fun restoreEncryptedBackupFromUri(
        sourceUri: Uri,
        password: CharArray
    ): Int = withContext(Dispatchers.IO) {
        val maxArchiveBytes = 100L * 1024L * 1024L
        val stream = context.contentResolver.openInputStream(sourceUri)
            ?: throw IllegalStateException("Could not read backup file.")
        val rawArchive = stream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > maxArchiveBytes) {
                    throw IllegalArgumentException("Backup archive exceeds 100 MB limit.")
                }
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        val decryptedJson = try {
            String(VaultCrypto.decryptWithPassword(rawArchive, password), Charsets.UTF_8)
        } finally {
            password.fill('\u0000')
        }
        val root = JSONObject(decryptedJson)
        var restored = 0

        val baseDir = UniversalFileImporter.encryptedDir(context).canonicalFile
        val filesArr = root.optJSONArray("files") ?: JSONArray()
        for (i in 0 until filesArr.length()) {
            val fObj = filesArr.optJSONObject(i) ?: continue
            val b64 = fObj.optString("dataBase64", "")
            val bytes = runCatching { Base64.decode(b64, Base64.NO_WRAP) }.getOrNull() ?: continue
            val storageName = "${UUID.randomUUID()}.enc"
            val target = File(baseDir, storageName).canonicalFile
            if (!target.path.startsWith(baseDir.path + File.separator)) continue
            target.writeBytes(VaultCrypto.encryptBytes(bytes))
            fileDao.upsert(
                VaultFileEntity(
                    id = fObj.optString("id", UUID.randomUUID().toString()),
                    displayName = UniversalFileImporter.sanitizeFileName(fObj.optString("displayName")),
                    extension = fObj.optString("extension", "bin"),
                    mimeType = fObj.optString("mimeType", "application/octet-stream"),
                    sizeBytes = bytes.size.toLong(),
                    sha256Hex = VaultCrypto.sha256Hex(bytes),
                    encryptedStorageName = storageName,
                    fileCategory = fObj.optString("fileCategory", FileCategory.BINARY_OTHER.name),
                    parsedSummary = fObj.optString("parsedSummary", "Restored from backup"),
                    createdAt = fObj.optLong("createdAt", System.currentTimeMillis())
                )
            )
            restored++
        }

        val passesArr = root.optJSONArray("passes") ?: JSONArray()
        for (i in 0 until passesArr.length()) {
            val pObj = passesArr.optJSONObject(i) ?: continue
            val parsedAmount = if (pObj.has("valueAmount") && !pObj.isNull("valueAmount")) {
                pObj.optDouble("valueAmount").takeIf { !it.isNaN() }
            } else null
            val parsedUnit = runCatching {
                ValueUnit.valueOf(pObj.optString("valueUnit", ValueUnit.NONE.name))
            }.getOrDefault(if (parsedAmount != null) ValueUnit.USD else ValueUnit.NONE)
            val pass = DecryptedPass(
                id = pObj.optString("id", UUID.randomUUID().toString()),
                title = pObj.optString("title", "Restored Pass"),
                issuer = pObj.optString("issuer", ""),
                category = runCatching { PassCategory.valueOf(pObj.optString("category")) }
                    .getOrDefault(PassCategory.OTHER),
                barcodeKind = runCatching { BarcodeKind.valueOf(pObj.optString("barcodeKind")) }
                    .getOrDefault(BarcodeKind.NONE),
                holderName = pObj.optString("holderName", ""),
                primaryValue = pObj.optString("primaryValue", ""),
                secondaryValue = pObj.optString("secondaryValue", ""),
                expiry = pObj.optString("expiry", ""),
                notes = pObj.optString("notes", ""),
                source = PassSource.ENCRYPTED_BACKUP,
                isPinned = pObj.optBoolean("isPinned", false),
                isFromGoogleWallet = pObj.optBoolean("isFromGoogleWallet", false),
                attachedFileId = pObj.optString("attachedFileId", "").ifBlank { null },
                createdAt = pObj.optLong("createdAt", System.currentTimeMillis()),
                updatedAt = System.currentTimeMillis(),
                valueAmount = parsedAmount,
                valueUnit = parsedUnit
            )
            savePass(pass)
            restored++
        }
        restored
    }

    suspend fun wipeAllVaultData() = withContext(Dispatchers.IO) {
        passDao.clearAll()
        fileDao.clearAll()
        UniversalFileImporter.encryptedDir(context).listFiles()?.forEach { it.delete() }
        UniversalFileImporter.clearPreviewCache(context)
    }

    suspend fun exportDecryptedFileToUri(item: VaultFileItem, destinationUri: Uri) =
        withContext(Dispatchers.IO) {
            val bytes = UniversalFileImporter.readEncryptedFileBytes(context, item.encryptedStorageName)
            val out = context.contentResolver.openOutputStream(destinationUri)
                ?: throw IllegalStateException("Could not open export location.")
            out.use { it.write(bytes) }
        }
}
