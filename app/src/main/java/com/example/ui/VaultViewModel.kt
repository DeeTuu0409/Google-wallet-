package com.example.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.DecryptedPass
import com.example.data.FileCategory
import com.example.data.FinanceRepository
import com.example.data.GoogleWalletWebImporter
import com.example.data.MigrationCandidate
import com.example.data.MigrationScanSummary
import com.example.data.PassCategory
import com.example.data.PassEntity
import com.example.data.PassMigrationScanner
import com.example.data.ScanSourceType
import com.example.data.UniversalFileImporter
import com.example.data.VaultDatabase
import com.example.data.VaultFileItem
import com.example.data.VaultPreferences
import com.example.data.VaultRepository
import com.example.data.VaultSettings
import com.example.data.WatchlistItem
import com.example.security.AuthAvailability
import com.example.security.BiometricAuthHelper
import com.example.security.VaultCrypto
import com.example.ui.screens.FinanceUiState
import com.example.ui.screens.MigrationScannerUiState
import com.example.ui.screens.WalletWebUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HardeningStep(
    val id: String,
    val title: String,
    val description: String,
    val group: String,
    val isHighPriority: Boolean = false
)

object WalletChecklistCatalog {
    val steps: List<HardeningStep> = listOf(
        HardeningStep(
            id = "gw_verify_unlock",
            title = "Require device unlock for every Google Wallet tap",
            description = "In Google Wallet settings → Security → Verification settings, turn on verification for transit and payments so a locked phone can never pay.",
            group = "Harden Google Wallet",
            isHighPriority = true
        ),
        HardeningStep(
            id = "gw_account_2sv",
            title = "Enable 2-Step Verification & Passkeys on Google Account",
            description = "Your Google Wallet cards and cloud passes are tied to your Google Account. Add a passkey or hardware security key to stop account takeovers.",
            group = "Harden Google Wallet",
            isHighPriority = true
        ),
        HardeningStep(
            id = "gw_remove_unused",
            title = "Audit & remove expired or unused payment cards",
            description = "Delete old cards, one-time event passes, and stale memberships inside Google Wallet to shrink your exposure.",
            group = "Harden Google Wallet"
        ),
        HardeningStep(
            id = "gw_lockscreen_notify",
            title = "Hide sensitive Wallet notifications on lock screen",
            description = "Open Android Settings → Notifications → Hide sensitive content when locked so ticket details and balances stay private.",
            group = "Harden Google Wallet"
        ),
        HardeningStep(
            id = "tx_loyalty_qr",
            title = "Transfer loyalty, gym, and membership barcodes",
            description = "Screenshot each barcode or save its number in Google Wallet, then import the image or code here—Alt Vault auto-decodes QR, Aztec, PDF417, and Code 128.",
            group = "Transfer All Passes & Info",
            isHighPriority = true
        ),
        HardeningStep(
            id = "tx_tickets_pkpass",
            title = "Import boarding passes, tickets, and .pkpass bundles",
            description = "Use 'Import Any File' or Share → Alt Vault from Gmail, Files, or Drive to encrypt .pkpass, .pkpasses, PDFs, JSON, CSV, or calendar tickets.",
            group = "Transfer All Passes & Info",
            isHighPriority = true
        ),
        HardeningStep(
            id = "tx_docs_any",
            title = "Move sensitive IDs, receipts, and recovery files",
            description = "Alt Vault accepts every file type (*/*). Store PDFs, photos, archives, keys, or notes with AES-256-GCM encryption and SHA-256 verification.",
            group = "Transfer All Passes & Info"
        ),
        HardeningStep(
            id = "tx_encrypted_backup",
            title = "Create an encrypted .vaultpass backup copy",
            description = "Export a password-protected archive of all passes and files to an offline drive or private storage so nothing is ever lost.",
            group = "Transfer All Passes & Info"
        )
    )
}

data class UnitTotal(
    val unit: com.example.data.ValueUnit,
    val total: Double,
    val count: Int
) {
    fun formatted(): String = com.example.data.formatValueWithUnit(total, unit)
}

data class VaultUiState(
    val isLocked: Boolean = false,
    val isAuthenticating: Boolean = false,
    val isImporting: Boolean = false,
    val keystoreActive: Boolean = false,
    val authAvailability: AuthAvailability = AuthAvailability.UNAVAILABLE,
    val biometricCapabilityLabel: String = "Device Lock",
    val settings: VaultSettings = VaultSettings(),
    val passes: List<DecryptedPass> = emptyList(),
    val files: List<VaultFileItem> = emptyList(),
    val passSearchQuery: String = "",
    val selectedPassCategory: PassCategory? = null,
    val fileSearchQuery: String = "",
    val selectedFileCategory: FileCategory? = null,
    val selectedPassId: String? = null,
    val selectedFileId: String? = null,
    val selectedFileTextPreview: String? = null,
    val hideTotals: Boolean = false
) {
    fun isSensitivePass(pass: DecryptedPass): Boolean =
        pass.category == PassCategory.PAYMENT ||
            pass.category == PassCategory.ID_DOCUMENT ||
            pass.secondaryValue.isNotBlank()

    val filteredPasses: List<DecryptedPass>
        get() = passes.filter { pass ->
            val catMatch = selectedPassCategory == null || pass.category == selectedPassCategory
            val q = passSearchQuery.trim().lowercase()
            val textMatch = q.isEmpty() ||
                pass.title.lowercase().contains(q) ||
                pass.issuer.lowercase().contains(q) ||
                pass.category.label.lowercase().contains(q) ||
                pass.holderName.lowercase().contains(q) ||
                pass.expiry.lowercase().contains(q) ||
                pass.notes.lowercase().contains(q)
            catMatch && textMatch
        }

    val filteredFiles: List<VaultFileItem>
        get() = files.filter { file ->
            val catMatch = selectedFileCategory == null || file.fileCategory == selectedFileCategory
            val q = fileSearchQuery.trim().lowercase()
            val textMatch = q.isEmpty() ||
                file.displayName.lowercase().contains(q) ||
                file.extension.lowercase().contains(q) ||
                file.mimeType.lowercase().contains(q) ||
                file.parsedSummary.lowercase().contains(q)
            catMatch && textMatch
        }

    val totalEncryptedBytes: Long
        get() = files.sumOf { it.sizeBytes }

    val allPassTotalsByUnit: List<UnitTotal>
        get() = aggregateTotals(passes)

    val loyaltyTotalsByUnit: List<UnitTotal>
        get() = aggregateTotals(passes.filter { it.category == PassCategory.LOYALTY })

    val filteredTotalsByUnit: List<UnitTotal>
        get() = aggregateTotals(filteredPasses)

    fun categoryTotals(category: PassCategory): List<UnitTotal> =
        aggregateTotals(passes.filter { it.category == category })

    private fun aggregateTotals(list: List<DecryptedPass>): List<UnitTotal> {
        return list
            .filter { it.valueAmount != null && it.valueUnit != com.example.data.ValueUnit.NONE }
            .groupBy { it.valueUnit }
            .map { (unit, items) ->
                UnitTotal(
                    unit = unit,
                    total = items.sumOf { it.valueAmount ?: 0.0 },
                    count = items.size
                )
            }
            .sortedWith(compareByDescending<UnitTotal> { it.unit.isCurrency }.thenBy { it.unit.ordinal })
    }

    val securityScorePercent: Int
        get() {
            var score = 0
            if (keystoreActive) score += 20
            if (settings.blockScreenshots) score += 15
            if (settings.biometricLockEnabled) score += 15
            if (settings.requireBiometricForSensitive) score += 10
            if (settings.requireBiometricForFileAccess) score += 10
            if (settings.autoLockSeconds in 0..60) score += 5
            if (settings.clearClipboardSeconds in 1..60) score += 5
            val checklistRatio = if (WalletChecklistCatalog.steps.isNotEmpty()) {
                settings.completedChecklistIds.count { id ->
                    WalletChecklistCatalog.steps.any { it.id == id }
                }.toFloat() / WalletChecklistCatalog.steps.size.toFloat()
            } else 0f
            score += (checklistRatio * 20f).toInt()
            return score.coerceIn(0, 100)
        }
}

class VaultViewModel(application: Application) : AndroidViewModel(application) {
    private val database = VaultDatabase.getInstance(application)
    private val repository = VaultRepository(application, database)
    private val preferences = VaultPreferences(application)

    private val _isLocked = MutableStateFlow(false)
    private val _isAuthenticating = MutableStateFlow(false)
    private val _isImporting = MutableStateFlow(false)
    private val _passEntities = MutableStateFlow<List<PassEntity>>(emptyList())
    private val _decryptedPasses = MutableStateFlow<List<DecryptedPass>>(emptyList())
    private val _files = MutableStateFlow<List<VaultFileItem>>(emptyList())
    private val _settings = MutableStateFlow(VaultSettings())
    private val _passQuery = MutableStateFlow("")
    private val _selectedPassCat = MutableStateFlow<PassCategory?>(null)
    private val _fileQuery = MutableStateFlow("")
    private val _selectedFileCat = MutableStateFlow<FileCategory?>(null)
    private val _selectedPassId = MutableStateFlow<String?>(null)
    private val _selectedFileId = MutableStateFlow<String?>(null)
    private val _selectedFilePreview = MutableStateFlow<String?>(null)
    private val _hideTotals = MutableStateFlow(false)
    private val _pendingSharedUris = MutableStateFlow<List<Uri>>(emptyList())
    private val _pendingSharedTexts = MutableStateFlow<List<String>>(emptyList())
    private val _migrationState = MutableStateFlow(MigrationScannerUiState())
    val migrationState: StateFlow<MigrationScannerUiState> = _migrationState.asStateFlow()

    private val _walletWebState = MutableStateFlow(WalletWebUiState())
    val walletWebState: StateFlow<WalletWebUiState> = _walletWebState.asStateFlow()

    private val _financeState = MutableStateFlow(FinanceUiState())
    val financeState: StateFlow<FinanceUiState> = _financeState.asStateFlow()

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    val pendingSharedUris: StateFlow<List<Uri>> = _pendingSharedUris.asStateFlow()

    private var lastBackgroundTimestamp: Long = 0L
    private var clipboardClearJob: Job? = null
    private var lockInitialized = false

    val keystoreActive: Boolean = VaultCrypto.isKeystoreActive()
    val biometricCapability = BiometricAuthHelper.inspectCapability(application)
    val authAvailability: AuthAvailability = biometricCapability.availability

    private data class FilterState(
        val passQuery: String,
        val passCat: PassCategory?,
        val fileQuery: String,
        val fileCat: FileCategory?,
        val passId: String?,
        val fileId: String?,
        val filePreview: String?,
        val hideTotals: Boolean
    )

    private data class CoreState(
        val locked: Boolean,
        val authBusy: Boolean,
        val importBusy: Boolean,
        val settings: VaultSettings,
        val passes: List<DecryptedPass>,
        val files: List<VaultFileItem>
    )

    private val filterFlow = combine(
        _passQuery, _selectedPassCat, _fileQuery, _selectedFileCat
    ) { pq, pc, fq, fc -> listOf(pq, pc, fq, fc) }

    private val selectionFlow = combine(
        _selectedPassId, _selectedFileId, _selectedFilePreview, _hideTotals
    ) { pid, fid, preview, hide -> listOf(pid, fid, preview, hide) }

    private val combinedFilters = combine(filterFlow, selectionFlow) { f, s ->
        FilterState(
            passQuery = f[0] as String,
            passCat = f[1] as PassCategory?,
            fileQuery = f[2] as String,
            fileCat = f[3] as FileCategory?,
            passId = s[0] as String?,
            fileId = s[1] as String?,
            filePreview = s[2] as String?,
            hideTotals = s[3] as Boolean
        )
    }

    private val coreFlow = combine(
        combine(_isLocked, _isAuthenticating, _isImporting) { l, a, i -> Triple(l, a, i) },
        _settings,
        _decryptedPasses,
        _files
    ) { flags, settings, passes, files ->
        CoreState(
            locked = flags.first,
            authBusy = flags.second,
            importBusy = flags.third,
            settings = settings,
            passes = passes,
            files = files
        )
    }

    val uiState: StateFlow<VaultUiState> = combine(coreFlow, combinedFilters) { core, filters ->
        VaultUiState(
            isLocked = core.locked,
            isAuthenticating = core.authBusy,
            isImporting = core.importBusy,
            keystoreActive = keystoreActive,
            authAvailability = authAvailability,
            biometricCapabilityLabel = biometricCapability.label,
            settings = core.settings,
            passes = if (core.locked) emptyList() else core.passes,
            files = if (core.locked) emptyList() else core.files,
            passSearchQuery = filters.passQuery,
            selectedPassCategory = filters.passCat,
            fileSearchQuery = filters.fileQuery,
            selectedFileCategory = filters.fileCat,
            selectedPassId = filters.passId,
            selectedFileId = filters.fileId,
            selectedFileTextPreview = filters.filePreview,
            hideTotals = filters.hideTotals
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = VaultUiState(
            keystoreActive = keystoreActive,
            authAvailability = authAvailability,
            biometricCapabilityLabel = biometricCapability.label
        )
    )

    fun toggleHideTotals() {
        _hideTotals.value = !_hideTotals.value
    }

    init {
        viewModelScope.launch {
            preferences.settingsFlow.collect { s ->
                _settings.value = s
                if (!lockInitialized) {
                    lockInitialized = true
                    // Only start locked if device actually has biometric/PIN enrolled and toggle is enabled
                    _isLocked.value = s.biometricLockEnabled &&
                        BiometricAuthHelper.checkAvailability(getApplication()) == AuthAvailability.AVAILABLE
                    if (!_isLocked.value) {
                        decryptCurrentEntities()
                        val pending = _pendingSharedUris.value
                        if (pending.isNotEmpty()) {
                            _pendingSharedUris.value = emptyList()
                            importFiles(pending)
                        }
                        val pendingText = _pendingSharedTexts.value
                        if (pendingText.isNotEmpty()) {
                            _pendingSharedTexts.value = emptyList()
                            pendingText.forEach { processSharedWalletText(it) }
                        }
                    }
                }
            }
        }
        viewModelScope.launch {
            repository.observePassEntities().collect { entities ->
                _passEntities.value = entities
                if (!_isLocked.value) {
                    _decryptedPasses.value = repository.decryptAllPasses(entities)
                }
            }
        }
        viewModelScope.launch {
            repository.observeVaultFiles().collect { items ->
                _files.value = items
            }
        }
    }

    fun onAppBackgrounded() {
        lastBackgroundTimestamp = System.currentTimeMillis()
        UniversalFileImporter.clearPreviewCache(getApplication())
        if (_settings.value.autoLockSeconds == 0 &&
            _settings.value.biometricLockEnabled &&
            BiometricAuthHelper.checkAvailability(getApplication()) == AuthAvailability.AVAILABLE
        ) {
            lockNow()
        }
    }

    fun onAppForegrounded() {
        val elapsedSec = (System.currentTimeMillis() - lastBackgroundTimestamp) / 1000L
        val timeout = _settings.value.autoLockSeconds
        val shouldLock = lastBackgroundTimestamp > 0L &&
            timeout > 0 &&
            elapsedSec >= timeout &&
            _settings.value.biometricLockEnabled &&
            BiometricAuthHelper.checkAvailability(getApplication()) == AuthAvailability.AVAILABLE
        lastBackgroundTimestamp = 0L
        if (shouldLock) {
            lockNow()
        }
    }

    fun lockNow() {
        _isLocked.value = true
        _decryptedPasses.value = emptyList()
        _selectedPassId.value = null
        _selectedFileId.value = null
        _selectedFilePreview.value = null
        _financeState.update { it.copy(watchlist = emptyList()) }
        UniversalFileImporter.clearPreviewCache(getApplication())
    }

    fun unlockVault() {
        _isLocked.value = false
        _isAuthenticating.value = false
        viewModelScope.launch {
            decryptCurrentEntities()
            loadWatchlistInternal()
            val pending = _pendingSharedUris.value
            if (pending.isNotEmpty()) {
                _pendingSharedUris.value = emptyList()
                importFiles(pending)
            }
            val pendingText = _pendingSharedTexts.value
            if (pendingText.isNotEmpty()) {
                _pendingSharedTexts.value = emptyList()
                pendingText.forEach { processSharedWalletText(it) }
            }
        }
    }

    fun setAuthenticating(busy: Boolean) {
        _isAuthenticating.value = busy
    }

    fun emitMessage(message: String) {
        _snackbarEvents.tryEmit(message)
    }

    private suspend fun decryptCurrentEntities() {
        _decryptedPasses.value = repository.decryptAllPasses(_passEntities.value)
    }

    fun updatePassSearch(query: String) {
        _passQuery.value = query
    }

    fun selectPassCategory(category: PassCategory?) {
        _selectedPassCat.value = if (_selectedPassCat.value == category) null else category
    }

    fun updateFileSearch(query: String) {
        _fileQuery.value = query
    }

    fun selectFileCategory(category: FileCategory?) {
        _selectedFileCat.value = if (_selectedFileCat.value == category) null else category
    }

    fun openPassDetail(id: String?) {
        _selectedPassId.value = id
    }

    fun openFileDetail(item: VaultFileItem?) {
        _selectedFileId.value = item?.id
        _selectedFilePreview.value = null
        if (item != null) {
            viewModelScope.launch {
                _selectedFilePreview.value = repository.readTextPreview(item)
            }
        }
    }

    fun savePass(pass: DecryptedPass) {
        viewModelScope.launch {
            runCatching { repository.savePass(pass) }
                .onSuccess {
                    _snackbarEvents.tryEmit("Pass encrypted & saved to vault")
                }
                .onFailure {
                    _snackbarEvents.tryEmit("Could not save pass: ${it.message ?: "unknown error"}")
                }
        }
    }

    fun saveBatchPasses(passes: List<DecryptedPass>) {
        if (passes.isEmpty()) return
        viewModelScope.launch {
            val existingKeys = _decryptedPasses.value.map { passDedupKey(it) }.toMutableSet()
            var savedCount = 0
            var skippedDupes = 0
            for (pass in passes) {
                val key = passDedupKey(pass)
                if (!existingKeys.add(key)) {
                    skippedDupes++
                    continue
                }
                runCatching { repository.savePass(pass) }
                    .onSuccess { savedCount++ }
            }
            val msg = buildString {
                append("Encrypted & saved $savedCount pass${if (savedCount == 1) "" else "es"}")
                if (skippedDupes > 0) append(" ($skippedDupes duplicate${if (skippedDupes == 1) "" else "s"} skipped)")
            }
            _snackbarEvents.tryEmit(msg)
        }
    }

    private fun passDedupKey(pass: DecryptedPass): String {
        return "${pass.title.trim().lowercase()}|${pass.primaryValue.trim().lowercase()}|${pass.category.name}"
    }

    fun togglePassPinned(pass: DecryptedPass) {
        viewModelScope.launch {
            repository.setPassPinned(pass.id, !pass.isPinned)
        }
    }

    fun deletePass(id: String) {
        viewModelScope.launch {
            repository.deletePass(id)
            if (_selectedPassId.value == id) _selectedPassId.value = null
            _snackbarEvents.tryEmit("Pass deleted from vault")
        }
    }

    fun handleIncomingUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (!lockInitialized || _isLocked.value) {
            _pendingSharedUris.value = _pendingSharedUris.value + uris
            if (_isLocked.value) {
                _snackbarEvents.tryEmit("Unlock vault to encrypt ${uris.size} incoming file${if (uris.size > 1) "s" else ""}")
            }
        } else {
            importFiles(uris)
        }
    }

    fun handleIncomingSharedText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        if (!lockInitialized || _isLocked.value) {
            _pendingSharedTexts.value = _pendingSharedTexts.value + trimmed
            if (_isLocked.value) {
                _snackbarEvents.tryEmit("Unlock vault to import shared wallet.google.com link")
            }
        } else {
            processSharedWalletText(trimmed)
        }
    }

    private fun processSharedWalletText(rawText: String) {
        val result = GoogleWalletWebImporter.parseSharedTextOrLink(rawText)
        if (result.passes.isNotEmpty()) {
            _walletWebState.update { state ->
                val merged = (state.candidates + result.passes).distinctBy { passDedupKey(it) }
                WalletWebUiState(
                    candidates = merged,
                    statusSummary = result.sourceSummary,
                    isError = false,
                    importEventId = System.currentTimeMillis()
                )
            }
            _snackbarEvents.tryEmit(result.sourceSummary)
        } else {
            _walletWebState.update { state ->
                state.copy(
                    statusSummary = result.sourceSummary,
                    isError = true
                )
            }
            _snackbarEvents.tryEmit(result.sourceSummary)
        }
    }

    fun parseWalletWebInput(rawText: String) {
        processSharedWalletText(rawText)
    }

    fun importWalletTakeoutFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val discovered = mutableListOf<DecryptedPass>()
            var lastErr: String? = null
            withContext(Dispatchers.IO) {
                for (uri in uris) {
                    runCatching { UniversalFileImporter.parseUriForPreview(getApplication(), uri) }
                        .onSuccess { discovered.addAll(it) }
                        .onFailure { lastErr = it.message }
                }
            }
            if (discovered.isNotEmpty()) {
                _walletWebState.update { state ->
                    val merged = (state.candidates + discovered).distinctBy { passDedupKey(it) }
                    WalletWebUiState(
                        candidates = merged,
                        statusSummary = "Decoded ${discovered.size} pass${if (discovered.size == 1) "" else "es"} from ${uris.size} file${if (uris.size == 1) "" else "s"} — ready to encrypt & import.",
                        isError = false,
                        importEventId = System.currentTimeMillis()
                    )
                }
                _snackbarEvents.tryEmit("Found ${discovered.size} pass${if (discovered.size == 1) "" else "es"} ready to import")
            } else {
                _walletWebState.update { state ->
                    state.copy(
                        statusSummary = lastErr ?: "No Google Wallet passes found in selected file(s). Export Takeout JSON/ZIP or .pkpass.",
                        isError = true
                    )
                }
            }
        }
    }

    fun checkClipboardForWalletPasses() {
        val app = getApplication<Application>()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(app)
            ?.toString()
            .orEmpty()
            .trim()
        if (clipText.isEmpty()) {
            _walletWebState.update {
                it.copy(statusSummary = "Clipboard is empty. Copy a wallet.google.com link, Save JWT, or Wallet JSON first.", isError = true)
            }
            return
        }
        if (!GoogleWalletWebImporter.containsWalletSignal(clipText)) {
            _walletWebState.update {
                it.copy(statusSummary = "No wallet.google.com link, Save JWT, or Wallet JSON found in clipboard.", isError = true)
            }
            return
        }
        processSharedWalletText(clipText)
    }

    fun removeWalletWebCandidate(id: String) {
        _walletWebState.update { state ->
            state.copy(candidates = state.candidates.filterNot { it.id == id })
        }
    }

    fun clearWalletWebResults() {
        _walletWebState.value = WalletWebUiState()
    }

    fun confirmImportWalletWebPasses() {
        val toImport = _walletWebState.value.candidates
        if (toImport.isEmpty()) return
        viewModelScope.launch {
            val existingKeys = _decryptedPasses.value.map { passDedupKey(it) }.toMutableSet()
            var count = 0
            var skippedDupes = 0
            for (pass in toImport) {
                val key = passDedupKey(pass)
                if (!existingKeys.add(key)) {
                    skippedDupes++
                    continue
                }
                runCatching { repository.savePass(pass) }
                    .onSuccess { count++ }
            }
            val summary = buildString {
                append("Encrypted & imported $count pass${if (count == 1) "" else "es"} from wallet.google.com")
                if (skippedDupes > 0) append(" ($skippedDupes duplicate${if (skippedDupes == 1) "" else "s"} skipped)")
            }
            _walletWebState.value = WalletWebUiState(
                candidates = emptyList(),
                statusSummary = summary,
                isError = false
            )
            _snackbarEvents.tryEmit(summary)
        }
    }

    fun importFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _isImporting.value = true
            var successCount = 0
            var extractedTotal = 0
            var lastError: String? = null

            for (uri in uris) {
                runCatching { repository.importAnyFile(uri) }
                    .onSuccess { res ->
                        successCount++
                        extractedTotal += res.extractedPasses.size
                    }
                    .onFailure { err ->
                        lastError = err.message ?: "Failed to import file"
                    }
            }

            _isImporting.value = false
            val msg = when {
                successCount > 0 && extractedTotal > 0 ->
                    "Encrypted $successCount file${if (successCount > 1) "s" else ""} & extracted $extractedTotal pass${if (extractedTotal > 1) "es" else ""}"
                successCount > 0 ->
                    "Encrypted $successCount file${if (successCount > 1) "s" else ""} in Alt Vault"
                else -> lastError ?: "No files imported"
            }
            _snackbarEvents.tryEmit(msg)
        }
    }

    fun deleteFile(item: VaultFileItem) {
        viewModelScope.launch {
            repository.deleteFile(item)
            if (_selectedFileId.value == item.id) {
                _selectedFileId.value = null
                _selectedFilePreview.value = null
            }
            _snackbarEvents.tryEmit("Encrypted file removed")
        }
    }

    suspend fun preparePreviewFile(item: VaultFileItem) = repository.prepareDecryptedPreviewFile(item)

    suspend fun readDecryptedBytes(item: VaultFileItem) = repository.readDecryptedFileBytes(item)

    fun exportDecryptedFile(item: VaultFileItem, destUri: Uri) {
        viewModelScope.launch {
            runCatching { repository.exportDecryptedFileToUri(item, destUri) }
                .onSuccess { _snackbarEvents.tryEmit("Exported decrypted copy of ${item.displayName}") }
                .onFailure { _snackbarEvents.tryEmit("Export failed: ${it.message}") }
        }
    }

    fun exportEncryptedBackup(destUri: Uri, password: String) {
        if (password.length < 6) {
            _snackbarEvents.tryEmit("Use a backup passphrase with at least 6 characters")
            return
        }
        viewModelScope.launch {
            _isImporting.value = true
            runCatching {
                repository.exportEncryptedBackupToUri(destUri, password.toCharArray())
            }.onSuccess { count ->
                _snackbarEvents.tryEmit("Exported encrypted backup ($count items)")
            }.onFailure {
                _snackbarEvents.tryEmit("Backup failed: ${it.message ?: "unknown error"}")
            }
            _isImporting.value = false
        }
    }

    fun restoreEncryptedBackup(sourceUri: Uri, password: String) {
        if (password.isEmpty()) {
            _snackbarEvents.tryEmit("Enter the passphrase for this backup file")
            return
        }
        viewModelScope.launch {
            _isImporting.value = true
            runCatching {
                repository.restoreEncryptedBackupFromUri(sourceUri, password.toCharArray())
            }.onSuccess { count ->
                _snackbarEvents.tryEmit("Restored $count encrypted item${if (count == 1) "" else "s"}")
            }.onFailure {
                _snackbarEvents.tryEmit("Could not decrypt backup — check passphrase")
            }
            _isImporting.value = false
        }
    }

    fun copySensitive(label: String, value: String) {
        if (value.isBlank()) return
        val app = getApplication<Application>()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(label, value).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
        }
        clipboard.setPrimaryClip(clip)
        val clearSec = _settings.value.clearClipboardSeconds
        _snackbarEvents.tryEmit(
            if (clearSec > 0) "Copied $label (auto-clears in ${clearSec}s)" else "Copied $label"
        )
        clipboardClearJob?.cancel()
        if (clearSec > 0) {
            clipboardClearJob = viewModelScope.launch {
                delay(clearSec * 1000L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clipboard.clearPrimaryClip()
                } else {
                    clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }
    }

    fun setBiometricLock(enabled: Boolean) {
        viewModelScope.launch { preferences.setBiometricLock(enabled) }
    }

    fun setBiometricForSensitive(enabled: Boolean) {
        viewModelScope.launch { preferences.setBiometricForSensitive(enabled) }
    }

    fun setBiometricForFileAccess(enabled: Boolean) {
        viewModelScope.launch { preferences.setBiometricForFileAccess(enabled) }
    }

    fun setBlockScreenshots(enabled: Boolean) {
        viewModelScope.launch { preferences.setBlockScreenshots(enabled) }
    }

    fun setAutoLockSeconds(seconds: Int) {
        viewModelScope.launch { preferences.setAutoLockSeconds(seconds) }
    }

    fun setClearClipboardSeconds(seconds: Int) {
        viewModelScope.launch { preferences.setClearClipboardSeconds(seconds) }
    }

    fun setDarkTheme(enabled: Boolean) {
        viewModelScope.launch { preferences.setDarkTheme(enabled) }
    }

    fun toggleChecklistStep(id: String) {
        viewModelScope.launch { preferences.toggleChecklistItem(id) }
    }

    fun dismissSandboxBanner() {
        viewModelScope.launch { preferences.setShowSandboxBanner(false) }
    }

    fun scanUrisForMigration(uris: List<Uri>, sourceType: ScanSourceType) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _migrationState.value = _migrationState.value.copy(
                isScanning = true,
                progressText = "Preparing to scan ${uris.size} item${if (uris.size == 1) "" else "s"}…",
                progressFraction = 0f
            )
            val existing = _decryptedPasses.value
            val found = mutableListOf<MigrationCandidate>()
            var skipped = 0
            withContext(Dispatchers.IO) {
                uris.forEachIndexed { idx, uri ->
                    ensureActive()
                    _migrationState.update { state ->
                        state.copy(
                            progressText = "Scanning ${idx + 1} of ${uris.size} (${sourceType.label})…",
                            progressFraction = (idx + 1).toFloat() / uris.size.toFloat()
                        )
                    }
                    val discovered = PassMigrationScanner.scanSingleUri(
                        context = getApplication(),
                        uri = uri,
                        sourceType = sourceType,
                        existingPasses = existing + found.map { it.pass }
                    )
                    if (discovered.isEmpty()) skipped++ else found.addAll(discovered)
                }
            }
            val merged = (_migrationState.value.candidates + found).distinctBy {
                it.pass.primaryValue.ifBlank { it.pass.title } + "|" + it.sourceFileName
            }
            _migrationState.value = MigrationScannerUiState(
                isScanning = false,
                candidates = merged,
                lastSummary = MigrationScanSummary(
                    scannedFiles = uris.size,
                    skippedFiles = skipped,
                    candidatesFound = found.size
                )
            )
            _snackbarEvents.tryEmit(
                if (found.isNotEmpty()) {
                    "Discovered ${found.size} pass${if (found.size == 1) "" else "es"} ready to migrate"
                } else {
                    "No barcodes or pass info detected in ${uris.size} file${if (uris.size == 1) "" else "s"}"
                }
            )
        }
    }

    fun scanFolderTreeForMigration(treeUri: Uri) {
        viewModelScope.launch {
            _migrationState.value = _migrationState.value.copy(
                isScanning = true,
                progressText = "Indexing selected folder…",
                progressFraction = 0f
            )
            val uris = withContext(Dispatchers.IO) {
                PassMigrationScanner.collectTreeUris(getApplication(), treeUri)
            }
            if (uris.isEmpty()) {
                _migrationState.value = _migrationState.value.copy(
                    isScanning = false,
                    lastSummary = MigrationScanSummary(0, 0, 0)
                )
                _snackbarEvents.tryEmit("No supported pass files, emails, or images found in folder")
                return@launch
            }
            scanUrisForMigration(uris, ScanSourceType.FOLDER)
        }
    }

    fun toggleMigrationCandidate(id: String) {
        val updated = _migrationState.value.candidates.map {
            if (it.id == id) it.copy(isSelected = !it.isSelected) else it
        }
        _migrationState.value = _migrationState.value.copy(candidates = updated)
    }

    fun selectAllMigrationCandidates(selected: Boolean) {
        val updated = _migrationState.value.candidates.map { it.copy(isSelected = selected) }
        _migrationState.value = _migrationState.value.copy(candidates = updated)
    }

    fun importSelectedMigrationCandidates() {
        val toImport = _migrationState.value.candidates.filter { it.isSelected }
        if (toImport.isEmpty()) return
        viewModelScope.launch {
            _migrationState.value = _migrationState.value.copy(
                isScanning = true,
                progressText = "Encrypting ${toImport.size} selected pass${if (toImport.size == 1) "" else "es"}…",
                progressFraction = 0.5f
            )
            var importedCount = 0
            for (cand in toImport) {
                runCatching { repository.savePass(cand.pass) }
                    .onSuccess { importedCount++ }
            }
            val remaining = _migrationState.value.candidates.filterNot { it.isSelected }
            _migrationState.value = _migrationState.value.copy(
                isScanning = false,
                candidates = remaining,
                progressText = "",
                progressFraction = 0f
            )
            _snackbarEvents.tryEmit("Encrypted & transferred $importedCount pass${if (importedCount == 1) "" else "es"} to Alt Vault")
        }
    }

    fun clearMigrationResults() {
        _migrationState.value = MigrationScannerUiState()
    }

    fun loadWatchlistIfNeeded() {
        if (_financeState.value.watchlist.isEmpty() && !_isLocked.value) {
            viewModelScope.launch { loadWatchlistInternal() }
        }
        if (_financeState.value.fxRates == null && !_financeState.value.isLoadingFx) {
            refreshFxRates(_financeState.value.homeCurrency)
        }
    }

    private suspend fun loadWatchlistInternal() {
        val loaded = FinanceRepository.loadWatchlist(getApplication())
        _financeState.update { it.copy(watchlist = loaded) }
    }

    fun refreshFxRates(baseCurrency: String = _financeState.value.homeCurrency) {
        viewModelScope.launch {
            _financeState.update { it.copy(isLoadingFx = true) }
            val snapshot = FinanceRepository.fetchFxRates(getApplication(), baseCurrency)
            _financeState.update {
                it.copy(fxRates = snapshot, isLoadingFx = false)
            }
            if (!snapshot.isLive) {
                _snackbarEvents.tryEmit("Showing offline FX data (no network)")
            }
        }
    }

    fun setHomeCurrency(code: String) {
        _financeState.update { it.copy(homeCurrency = code) }
        refreshFxRates(code)
    }

    fun addWatchlistItem(item: WatchlistItem) {
        viewModelScope.launch {
            val updated = (_financeState.value.watchlist.filterNot {
                it.symbol.equals(item.symbol, true) && it.exchange.equals(item.exchange, true)
            } + item).sortedBy { it.symbol }
            runCatching { FinanceRepository.saveWatchlist(getApplication(), updated) }
                .onSuccess {
                    _financeState.update { it.copy(watchlist = updated) }
                    _snackbarEvents.tryEmit("Encrypted & added ${item.symbol} to watchlist")
                }
                .onFailure {
                    _snackbarEvents.tryEmit("Could not save ticker: ${it.message}")
                }
        }
    }

    fun removeWatchlistItem(id: String) {
        viewModelScope.launch {
            val updated = _financeState.value.watchlist.filterNot { it.id == id }
            runCatching { FinanceRepository.saveWatchlist(getApplication(), updated) }
            _financeState.update { it.copy(watchlist = updated) }
        }
    }

    fun importWatchlistCsv(uri: Uri) {
        viewModelScope.launch {
            val imported = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).readText()
                    }?.let { FinanceRepository.parseWatchlistCsv(it) }
                }.getOrNull().orEmpty()
            }
            if (imported.isEmpty()) {
                _snackbarEvents.tryEmit("No tickers found in CSV (expected Symbol/Ticker column)")
                return@launch
            }
            val merged = (_financeState.value.watchlist + imported)
                .distinctBy { "${it.symbol.uppercase()}:${it.exchange.uppercase()}" }
                .sortedBy { it.symbol }
            runCatching { FinanceRepository.saveWatchlist(getApplication(), merged) }
            _financeState.update { it.copy(watchlist = merged) }
            _snackbarEvents.tryEmit("Imported & encrypted ${imported.size} ticker${if (imported.size == 1) "" else "s"}")
        }
    }

    fun wipeAllData() {
        viewModelScope.launch {
            clipboardClearJob?.cancel()
            repository.wipeAllVaultData()
            FinanceRepository.clearWatchlistFile(getApplication())
            _decryptedPasses.value = emptyList()
            _selectedPassId.value = null
            _selectedFileId.value = null
            _selectedFilePreview.value = null
            _pendingSharedUris.value = emptyList()
            _pendingSharedTexts.value = emptyList()
            _migrationState.value = MigrationScannerUiState()
            _walletWebState.value = WalletWebUiState()
            _financeState.value = FinanceUiState()
            _snackbarEvents.tryEmit("All vault passes & encrypted files erased")
        }
    }
}
