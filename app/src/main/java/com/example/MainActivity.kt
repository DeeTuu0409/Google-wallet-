package com.example

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ai.VaultAiViewModel
import com.example.data.DecryptedPass
import com.example.data.GoogleWalletWebImporter
import com.example.data.MigrationCandidate
import com.example.data.PassCategory
import com.example.data.ScanSourceType
import com.example.data.UniversalFileImporter
import com.example.data.VaultFileItem
import com.example.security.AuthAvailability
import com.example.security.BiometricAuthHelper
import com.example.security.configureAppCheck
import com.example.ui.VaultViewModel
import com.example.ui.components.BackupPasswordDialog
import com.example.ui.components.VaultLockOverlay
import com.example.ui.screens.FileDetailScreen
import com.example.ui.screens.FilesScreen
import com.example.ui.screens.FinanceHubScreen
import com.example.ui.screens.LiveBarcodeScannerScreen
import com.example.ui.screens.MigrationWizardScreen
import com.example.ui.screens.PassDetailScreen
import com.example.ui.screens.PassEditorScreen
import com.example.ui.screens.SecurityScreen
import com.example.ui.screens.TransferScreen
import com.example.ui.screens.VaultAiScreen
import com.example.ui.screens.VaultScreen
import com.example.ui.screens.WalletWebImportScreen
import com.example.ui.theme.VaultPassTheme
import kotlinx.coroutines.launch

private enum class VaultTab(
    val route: String,
    val labelRes: Int,
    val iconSelected: ImageVector,
    val iconUnselected: ImageVector
) {
    VAULT("vault", R.string.nav_vault, Icons.Filled.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet),
    FILES("files", R.string.nav_files, Icons.Filled.FolderOpen, Icons.Outlined.FolderOpen),
    AI("ai", R.string.nav_ai, Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome),
    TRANSFER("transfer", R.string.nav_transfer, Icons.Filled.SwapHoriz, Icons.Outlined.SwapHoriz),
    SECURITY("security", R.string.nav_security, Icons.Filled.Shield, Icons.Outlined.Shield)
}

class MainActivity : FragmentActivity() {
    private val viewModel: VaultViewModel by viewModels()
    private val aiViewModel: VaultAiViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Must configure Firebase App Check before any Firebase or ViewModel access.
        configureAppCheck(this, intent)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(uiState.settings.blockScreenshots) {
                if (uiState.settings.blockScreenshots) {
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_SECURE,
                        WindowManager.LayoutParams.FLAG_SECURE
                    )
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            VaultPassTheme(darkTheme = uiState.settings.darkThemeEnabled) {
                VaultPassAppRoot(
                    activity = this,
                    viewModel = viewModel,
                    aiViewModel = aiViewModel
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        viewModel.onAppBackgrounded()
    }

    override fun onStart() {
        super.onStart()
        viewModel.onAppForegrounded()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            UniversalFileImporter.clearPreviewCache(this)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) {
                    uris.add(uri)
                } else {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
                    if (sharedText.isNotBlank() && GoogleWalletWebImporter.containsWalletSignal(sharedText)) {
                        viewModel.handleIncomingSharedText(sharedText)
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (!list.isNullOrEmpty()) uris.addAll(list)
            }
            Intent.ACTION_VIEW -> {
                intent.data?.let { uris.add(it) }
            }
        }
        if (uris.isNotEmpty()) {
            viewModel.handleIncomingUris(uris)
        }
    }
}

@Composable
private fun VaultPassAppRoot(
    activity: FragmentActivity,
    viewModel: VaultViewModel,
    aiViewModel: VaultAiViewModel
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val aiMessages by aiViewModel.messages.collectAsStateWithLifecycle()
    val aiChatState by aiViewModel.chatUiState.collectAsStateWithLifecycle()
    val aiExtractState by aiViewModel.extractUiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var activeTab by remember { mutableStateOf(VaultTab.VAULT) }
    var editingPass by remember { mutableStateOf<DecryptedPass?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var showMigrationWizard by remember { mutableStateOf(false) }
    var showWalletWebImport by remember { mutableStateOf(false) }
    var showBarcodeScanner by remember { mutableStateOf(false) }
    var showFinanceHub by remember { mutableStateOf(false) }
    val migrationState by viewModel.migrationState.collectAsStateWithLifecycle()
    val walletWebState by viewModel.walletWebState.collectAsStateWithLifecycle()
    val financeState by viewModel.financeState.collectAsStateWithLifecycle()

    LaunchedEffect(walletWebState.importEventId) {
        if (walletWebState.importEventId > 0L && walletWebState.candidates.isNotEmpty() && !showWalletWebImport) {
            showWalletWebImport = true
        }
    }

    var pendingExportBackupPassword by remember { mutableStateOf<String?>(null) }
    var showExportBackupDialog by remember { mutableStateOf(false) }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var pendingExportFile by remember { mutableStateOf<VaultFileItem?>(null) }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Zero-permission universal file importer (*/*)
    val importAnyFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importFiles(uris)
        }
    }

    // Zero-permission Takeout ZIP / JSON / HTML / PKPASS preview importer for wallet.google.com flow
    val walletTakeoutImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importWalletTakeoutFiles(uris)
        }
    }

    // Zero-permission CSV importer for Google Sheets / Google Finance watchlist
    val watchlistCsvPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importWatchlistCsv(uri)
        }
    }

    // Zero-permission Photo Picker for AI screenshot extraction
    val aiScreenshotPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            aiViewModel.extractPassFromImage(context, uri)
        }
    }

    // Zero-permission multi-file picker for Auto AI File Import (*/*)
    val aiAutoFileImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            activeTab = VaultTab.AI
            aiViewModel.extractPassesFromFiles(context, uris)
        }
    }

    // Zero-permission Photo Picker for scanning screenshots
    val scanScreenshotsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.scanUrisForMigration(uris, ScanSourceType.SCREENSHOT)
        }
    }

    // Zero-permission document picker for scanning exported email files (.eml, .mbox, .html, .txt, .ics)
    val scanEmailsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.scanUrisForMigration(uris, ScanSourceType.EMAIL)
        }
    }

    // Zero-permission SAF folder tree picker for batch scanning Downloads / Documents / Screenshots
    val scanFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.scanFolderTreeForMigration(treeUri)
        }
    }

    // Export encrypted backup (.vaultpass)
    val createBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { destUri ->
        val pw = pendingExportBackupPassword
        pendingExportBackupPassword = null
        if (destUri != null && !pw.isNullOrEmpty()) {
            viewModel.exportEncryptedBackup(destUri, pw)
        }
    }

    // Pick backup file to restore
    val pickBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingRestoreUri = uri
        }
    }

    // Export decrypted file copy
    val exportSingleFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { destUri ->
        val target = pendingExportFile
        pendingExportFile = null
        if (destUri != null && target != null) {
            viewModel.exportDecryptedFile(target, destUri)
        }
    }

    fun triggerUnlock() {
        viewModel.setAuthenticating(true)
        BiometricAuthHelper.authenticate(
            activity = activity,
            onSuccess = { viewModel.unlockVault() },
            onError = { err ->
                viewModel.setAuthenticating(false)
                viewModel.emitMessage(err)
            }
        )
    }

    fun openGoogleWallet() {
        val launchIntent = context.packageManager.getLaunchIntentForPackage("com.google.android.apps.walletnfcrel")
        if (launchIntent != null) {
            runCatching { context.startActivity(launchIntent) }
                .onFailure { viewModel.emitMessage("Could not launch Google Wallet") }
        } else {
            viewModel.emitMessage("Google Wallet isn't installed on this device")
        }
    }

    fun openExternalUrl(url: String, fallbackMessage: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            viewModel.emitMessage(fallbackMessage)
        }
    }

    fun openSecuritySettings() {
        val intent = Intent(Settings.ACTION_SECURITY_SETTINGS)
        runCatching { context.startActivity(intent) }
            .onFailure { viewModel.emitMessage("Open device Settings → Security") }
    }

    fun openBiometricEnroll() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_BIOMETRIC_ENROLL)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { viewModel.emitMessage("Open device Settings → Security to add a lock") }
    }

    fun openEncryptedFileExternal(item: VaultFileItem) {
        scope.launch {
            runCatching {
                val previewFile = viewModel.preparePreviewFile(item)
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    previewFile
                )
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, item.mimeType.ifBlank { "*/*" })
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(viewIntent, "Open ${item.displayName}"))
            }.onFailure {
                viewModel.emitMessage("No app found to open .${item.extension} files")
            }
        }
    }

    // Lock screen gate
    if (uiState.isLocked) {
        VaultLockOverlay(
            hasBiometrics = uiState.authAvailability == AuthAvailability.AVAILABLE,
            onUnlockClick = ::triggerUnlock
        )
        return
    }

    val selectedPass = uiState.selectedPassId?.let { id -> uiState.passes.firstOrNull { it.id == id } }
    val selectedFile = uiState.selectedFileId?.let { id -> uiState.files.firstOrNull { it.id == id } }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            floatingActionButton = {
                AnimatedVisibility(
                    visible = activeTab == VaultTab.VAULT && !showEditor && !showMigrationWizard && !showWalletWebImport && !showBarcodeScanner && !showFinanceHub && selectedPass == null && selectedFile == null,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    ExtendedFloatingActionButton(
                        onClick = {
                            editingPass = null
                            showEditor = true
                        },
                        icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                        text = { Text(stringResource(R.string.action_add_pass)) },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.testTag("fab_add_pass")
                    )
                }
            },
            bottomBar = {
                if (!useNavRail && !showEditor && !showMigrationWizard && !showWalletWebImport && !showBarcodeScanner && !showFinanceHub && selectedPass == null && selectedFile == null) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        VaultTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.iconSelected else tab.iconUnselected,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("nav_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail && !showEditor && !showMigrationWizard && !showWalletWebImport && !showBarcodeScanner && !showFinanceHub && selectedPass == null && selectedFile == null) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        VaultTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.iconSelected else tab.iconUnselected,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("rail_${tab.route}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when {
                        showBarcodeScanner -> {
                            LiveBarcodeScannerScreen(
                                onBack = { showBarcodeScanner = false },
                                onUseScannedPass = { scannedPass ->
                                    showBarcodeScanner = false
                                    editingPass = if (editingPass != null) {
                                        editingPass!!.copy(
                                            primaryValue = scannedPass.primaryValue,
                                            barcodeKind = scannedPass.barcodeKind
                                        )
                                    } else {
                                        scannedPass
                                    }
                                    showEditor = true
                                },
                                onUseWalletLink = { raw ->
                                    showBarcodeScanner = false
                                    viewModel.handleIncomingSharedText(raw)
                                    showWalletWebImport = true
                                },
                                onCopyCode = viewModel::copySensitive,
                                onMessage = viewModel::emitMessage
                            )
                        }
                        showFinanceHub -> {
                            LaunchedEffect(Unit) {
                                viewModel.loadWatchlistIfNeeded()
                            }
                            FinanceHubScreen(
                                uiState = financeState,
                                passCurrencyTotals = uiState.allPassTotalsByUnit.filter { it.unit.isCurrency },
                                onBack = { showFinanceHub = false },
                                onRefreshFx = viewModel::refreshFxRates,
                                onHomeCurrencyChange = viewModel::setHomeCurrency,
                                onAddWatchlistItem = viewModel::addWatchlistItem,
                                onDeleteWatchlistItem = viewModel::removeWatchlistItem,
                                onImportCsv = {
                                    watchlistCsvPickerLauncher.launch(arrayOf("text/*", "application/csv", "*/*"))
                                },
                                onOpenUrl = { url ->
                                    openExternalUrl(url, "Could not open Google Finance")
                                }
                            )
                        }
                        showWalletWebImport -> {
                            WalletWebImportScreen(
                                uiState = walletWebState,
                                onBack = { showWalletWebImport = false },
                                onOpenWalletWeb = {
                                    openExternalUrl(
                                        GoogleWalletWebImporter.WALLET_WEB_PASSES_URL,
                                        "Could not open wallet.google.com"
                                    )
                                },
                                onOpenGoogleTakeout = {
                                    openExternalUrl(
                                        GoogleWalletWebImporter.GOOGLE_TAKEOUT_WALLET_URL,
                                        "Could not open Google Takeout"
                                    )
                                },
                                onImportTakeoutFiles = { walletTakeoutImportLauncher.launch(arrayOf("*/*")) },
                                onCheckClipboard = viewModel::checkClipboardForWalletPasses,
                                onParseInput = viewModel::parseWalletWebInput,
                                onConfirmImportAll = {
                                    viewModel.confirmImportWalletWebPasses()
                                    showWalletWebImport = false
                                    activeTab = VaultTab.VAULT
                                },
                                onRemoveCandidate = viewModel::removeWalletWebCandidate,
                                onClearResults = viewModel::clearWalletWebResults
                            )
                        }
                        showMigrationWizard -> {
                            MigrationWizardScreen(
                                scannerState = migrationState,
                                onBack = { showMigrationWizard = false },
                                onScanScreenshots = {
                                    scanScreenshotsLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onScanEmails = {
                                    scanEmailsLauncher.launch(arrayOf("*/*"))
                                },
                                onScanFolder = {
                                    scanFolderLauncher.launch(null)
                                },
                                onToggleCandidate = viewModel::toggleMigrationCandidate,
                                onSelectAll = viewModel::selectAllMigrationCandidates,
                                onImportSelected = viewModel::importSelectedMigrationCandidates,
                                onSendCandidateToWallet = { cand: MigrationCandidate ->
                                    if (!cand.walletSaveUrl.isNullOrBlank()) {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(cand.walletSaveUrl))
                                            )
                                        }.onFailure {
                                            viewModel.copySensitive(cand.pass.title, cand.walletSaveUrl)
                                            openGoogleWallet()
                                        }
                                    } else {
                                        val copyPayload = cand.pass.primaryValue.ifBlank { cand.pass.title }
                                        viewModel.copySensitive(cand.pass.title, copyPayload)
                                        openGoogleWallet()
                                    }
                                },
                                onClearResults = viewModel::clearMigrationResults
                            )
                        }
                        showEditor -> {
                            PassEditorScreen(
                                existingPass = editingPass,
                                onBack = {
                                    showEditor = false
                                    editingPass = null
                                },
                                onSave = { updated ->
                                    viewModel.savePass(updated)
                                    showEditor = false
                                    editingPass = null
                                },
                                onScanBarcode = { showBarcodeScanner = true }
                            )
                        }
                        selectedFile != null -> {
                            FileDetailScreen(
                                file = selectedFile,
                                textPreview = uiState.selectedFileTextPreview,
                                loadBytes = { viewModel.readDecryptedBytes(it) },
                                onBack = { viewModel.openFileDetail(null) },
                                onOpenWithExternal = { item ->
                                    if (uiState.settings.requireBiometricForFileAccess &&
                                        uiState.authAvailability == AuthAvailability.AVAILABLE
                                    ) {
                                        BiometricAuthHelper.authenticate(
                                            activity = activity,
                                            title = "Verify Identity",
                                            subtitle = "Authenticate to decrypt and open ${item.displayName}",
                                            onSuccess = { openEncryptedFileExternal(item) },
                                            onError = { viewModel.emitMessage(it) }
                                        )
                                    } else {
                                        openEncryptedFileExternal(item)
                                    }
                                },
                                onExportDecrypted = { f ->
                                    val launchExport = {
                                        pendingExportFile = f
                                        exportSingleFileLauncher.launch(f.displayName)
                                    }
                                    if (uiState.settings.requireBiometricForFileAccess &&
                                        uiState.authAvailability == AuthAvailability.AVAILABLE
                                    ) {
                                        BiometricAuthHelper.authenticate(
                                            activity = activity,
                                            title = "Verify Identity",
                                            subtitle = "Authenticate to export decrypted ${f.displayName}",
                                            onSuccess = launchExport,
                                            onError = { viewModel.emitMessage(it) }
                                        )
                                    } else {
                                        launchExport()
                                    }
                                },
                                onCopyHash = { hash -> viewModel.copySensitive("SHA-256", hash) },
                                onDelete = { viewModel.deleteFile(it) }
                            )
                        }
                        selectedPass != null -> {
                            val attached = selectedPass.attachedFileId?.let { fid ->
                                uiState.files.firstOrNull { it.id == fid }
                            }
                            PassDetailScreen(
                                pass = selectedPass,
                                hasAttachedFile = attached != null,
                                requireBiometricToReveal = uiState.settings.requireBiometricForSensitive &&
                                    uiState.authAvailability == AuthAvailability.AVAILABLE,
                                onAuthenticateReveal = { reason, onSuccess ->
                                    BiometricAuthHelper.authenticate(
                                        activity = activity,
                                        title = "Verify Identity",
                                        subtitle = reason,
                                        onSuccess = onSuccess,
                                        onError = { viewModel.emitMessage(it) }
                                    )
                                },
                                onBack = { viewModel.openPassDetail(null) },
                                onEdit = {
                                    editingPass = selectedPass
                                    showEditor = true
                                },
                                onTogglePin = { viewModel.togglePassPinned(selectedPass) },
                                onDelete = { viewModel.deletePass(selectedPass.id) },
                                onCopy = { lbl, value -> viewModel.copySensitive(lbl, value) },
                                onOpenAttachedFile = {
                                    if (attached != null) {
                                        viewModel.openPassDetail(null)
                                        viewModel.openFileDetail(attached)
                                    }
                                }
                            )
                        }
                        else -> {
                            when (activeTab) {
                                VaultTab.VAULT -> VaultScreen(
                                    uiState = uiState,
                                    onSearchChange = viewModel::updatePassSearch,
                                    onSelectCategory = viewModel::selectPassCategory,
                                    onToggleHideTotals = viewModel::toggleHideTotals,
                                    onOpenPass = { pass ->
                                        if (uiState.settings.requireBiometricForSensitive &&
                                            uiState.isSensitivePass(pass) &&
                                            uiState.authAvailability == AuthAvailability.AVAILABLE
                                        ) {
                                            BiometricAuthHelper.authenticate(
                                                activity = activity,
                                                title = "Verify Identity",
                                                subtitle = "Fingerprint or face required to view ${pass.title}",
                                                onSuccess = { viewModel.openPassDetail(pass.id) },
                                                onError = { viewModel.emitMessage(it) }
                                            )
                                        } else {
                                            viewModel.openPassDetail(pass.id)
                                        }
                                    },
                                    onTogglePin = viewModel::togglePassPinned,
                                    onAddPass = {
                                        editingPass = null
                                        showEditor = true
                                    },
                                    onImportAnyFile = { importAnyFilesLauncher.launch(arrayOf("*/*")) },
                                    onOpenScanner = { showMigrationWizard = true },
                                    onOpenBarcodeScanner = { showBarcodeScanner = true },
                                    onOpenFinanceHub = { showFinanceHub = true },
                                    onLockNow = viewModel::lockNow
                                )
                                VaultTab.FILES -> FilesScreen(
                                    uiState = uiState,
                                    onSearchChange = viewModel::updateFileSearch,
                                    onSelectCategory = viewModel::selectFileCategory,
                                    onImportAnyFile = { importAnyFilesLauncher.launch(arrayOf("*/*")) },
                                    onAutoAiImport = { aiAutoFileImportLauncher.launch(arrayOf("*/*")) },
                                    onOpenFile = { file -> viewModel.openFileDetail(file) }
                                )
                                VaultTab.AI -> {
                                    // Strictly anonymized aggregate summary (no card numbers, names, or IDs).
                                    val anonymizedSummary = remember(uiState.passes, uiState.files) {
                                        val byCategory = PassCategory.entries.mapNotNull { cat ->
                                            val count = uiState.passes.count { it.category == cat }
                                            if (count == 0) null else {
                                                val totals = uiState.categoryTotals(cat)
                                                    .joinToString(", ") { it.formatted() }
                                                if (totals.isNotEmpty()) "${cat.label}: $count ($totals)"
                                                else "${cat.label}: $count"
                                            }
                                        }.joinToString("; ")
                                        val allTotals = uiState.allPassTotalsByUnit
                                            .joinToString(", ") { it.formatted() }
                                            .ifBlank { "none recorded" }
                                        "Total passes: ${uiState.passes.size}; Encrypted files: ${uiState.files.size}; Combined totals: $allTotals; Breakdown: ${byCategory.ifBlank { "empty" }}"
                                    }
                                    VaultAiScreen(
                                        messages = aiMessages,
                                        chatUiState = aiChatState,
                                        extractUiState = aiExtractState,
                                        vaultSummaryText = anonymizedSummary,
                                        onPickScreenshot = {
                                            aiScreenshotPickerLauncher.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                            )
                                        },
                                        onAutoAiFileImport = { aiAutoFileImportLauncher.launch(arrayOf("*/*")) },
                                        onExtractText = aiViewModel::extractPassFromText,
                                        onResetExtraction = aiViewModel::resetExtraction,
                                        onSaveExtractedPass = { pass ->
                                            viewModel.savePass(pass)
                                            activeTab = VaultTab.VAULT
                                        },
                                        onSaveBatchPasses = { passes ->
                                            viewModel.saveBatchPasses(passes)
                                            aiViewModel.resetExtraction()
                                            activeTab = VaultTab.VAULT
                                        },
                                        onRemoveBatchPass = aiViewModel::removeBatchExtractedPass,
                                        onSendChat = aiViewModel::sendChatMessage,
                                        onClearChat = aiViewModel::clearChat,
                                        onCopyText = { text -> viewModel.copySensitive("AI advice", text) }
                                    )
                                }
                                VaultTab.TRANSFER -> TransferScreen(
                                    uiState = uiState,
                                    onToggleStep = viewModel::toggleChecklistStep,
                                    onOpenMigrationWizard = { showMigrationWizard = true },
                                    onOpenWalletWebImport = { showWalletWebImport = true },
                                    onOpenGoogleWallet = ::openGoogleWallet,
                                    onOpenSecuritySettings = ::openSecuritySettings,
                                    onImportAnyFile = { importAnyFilesLauncher.launch(arrayOf("*/*")) },
                                    onExportBackup = { showExportBackupDialog = true },
                                    onRestoreBackup = { pickBackupLauncher.launch(arrayOf("*/*")) }
                                )
                                VaultTab.SECURITY -> {
                                    fun requireAuthForDowngrade(enabled: Boolean, reason: String, action: () -> Unit) {
                                        if (!enabled && uiState.authAvailability == AuthAvailability.AVAILABLE && uiState.settings.biometricLockEnabled) {
                                            BiometricAuthHelper.authenticate(
                                                activity = activity,
                                                title = "Confirm Security Change",
                                                subtitle = reason,
                                                onSuccess = action,
                                                onError = { viewModel.emitMessage(it) }
                                            )
                                        } else {
                                            action()
                                        }
                                    }
                                    SecurityScreen(
                                        uiState = uiState,
                                        onToggleBiometric = { en ->
                                            requireAuthForDowngrade(en, "Authenticate to turn off Alt Vault lock") {
                                                viewModel.setBiometricLock(en)
                                            }
                                        },
                                        onToggleBiometricSensitive = { en ->
                                            requireAuthForDowngrade(en, "Authenticate to lower protection for payment cards & IDs") {
                                                viewModel.setBiometricForSensitive(en)
                                            }
                                        },
                                        onToggleBiometricFileAccess = { en ->
                                            requireAuthForDowngrade(en, "Authenticate to lower protection for encrypted files") {
                                                viewModel.setBiometricForFileAccess(en)
                                            }
                                        },
                                        onToggleBlockScreenshots = { en ->
                                            requireAuthForDowngrade(en, "Authenticate to allow screenshots") {
                                                viewModel.setBlockScreenshots(en)
                                            }
                                        },
                                        onToggleDarkTheme = viewModel::setDarkTheme,
                                        onAutoLockChange = viewModel::setAutoLockSeconds,
                                        onClipboardClearChange = viewModel::setClearClipboardSeconds,
                                        onEnrollBiometrics = ::openBiometricEnroll,
                                        onLockNow = viewModel::lockNow,
                                        onExportBackup = { showExportBackupDialog = true },
                                        onRestoreBackup = { pickBackupLauncher.launch(arrayOf("*/*")) },
                                        onWipeAllData = {
                                            requireAuthForDowngrade(false, "Authenticate to permanently erase all vault data") {
                                                viewModel.wipeAllData()
                                                aiViewModel.clearChat()
                                                aiViewModel.resetExtraction()
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showExportBackupDialog) {
        BackupPasswordDialog(
            title = "Encrypt Backup Archive",
            subtitle = "Choose a strong passphrase to protect all passes, balances, and encrypted files in a portable .vaultpass archive.",
            confirmLabel = "Choose Save Location",
            onDismiss = { showExportBackupDialog = false },
            onConfirm = { pw ->
                showExportBackupDialog = false
                pendingExportBackupPassword = pw
                createBackupLauncher.launch("vaultpass_backup.vaultpass")
            }
        )
    }

    pendingRestoreUri?.let { uri ->
        BackupPasswordDialog(
            title = "Restore Encrypted Backup",
            subtitle = "Enter the passphrase used when this .vaultpass backup was created.",
            confirmLabel = "Decrypt & Restore",
            onDismiss = { pendingRestoreUri = null },
            onConfirm = { pw ->
                pendingRestoreUri = null
                viewModel.restoreEncryptedBackup(uri, pw)
            }
        )
    }
}
