package com.warehouse.tsd

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.warehouse.tsd.core.database.PackageEntity
import com.warehouse.tsd.feature.receiving.SeriesOverride
import java.time.LocalDate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.warehouse.tsd.core.database.DocumentEntity
import com.warehouse.tsd.core.database.DocumentLineWithProduct
import com.warehouse.tsd.core.diagnostics.RingLogger
import com.warehouse.tsd.core.mdm.MdmConfig
import com.warehouse.tsd.core.mdm.ScannerInputMode
import com.warehouse.tsd.feature.receiving.CameraScannerOverlay
import com.warehouse.tsd.feature.receiving.FreeOpsUiState
import com.warehouse.tsd.feature.receiving.LastScanBanner
import com.warehouse.tsd.feature.receiving.OtaUiState
import com.warehouse.tsd.feature.receiving.ReceivingUiState
import com.warehouse.tsd.feature.receiving.ReceivingViewModel
import com.warehouse.tsd.ui.components.DarkBottomMenuSheet
import com.warehouse.tsd.ui.components.DarkChip
import com.warehouse.tsd.ui.components.DarkIndustrialDock
import com.warehouse.tsd.ui.components.DarkOutlineButton
import com.warehouse.tsd.ui.components.DarkPrimaryButton
import com.warehouse.tsd.ui.components.DockAccent
import com.warehouse.tsd.ui.components.DockAction
import com.warehouse.tsd.ui.components.DockBg
import com.warehouse.tsd.ui.components.DockIcon
import com.warehouse.tsd.ui.components.MinimalVectorIcon
import com.warehouse.tsd.ui.components.OutlineBorderColor
import com.warehouse.tsd.ui.components.SheetMenuItem
import com.warehouse.tsd.ui.i18n.AppLanguage
import com.warehouse.tsd.ui.i18n.LocalStrings
import com.warehouse.tsd.ui.i18n.stringsForCode
import kotlinx.coroutines.launch

private val WarehouseColorScheme = lightColorScheme(
    primary = Color(0xFF0F172A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF0F172A),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFF10B981),
    onSecondary = Color.White,
    background = Color(0xFFF1F5F9),
    surface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    onSurfaceVariant = Color(0xFF475569),
)

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: ReceivingViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val app = application as WarehouseTsdApplication

        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ReceivingViewModel(
                    dao = app.database.warehouseDao(),
                    scanRouter = app.scanInputRouter,
                    mdmRepo = app.mdmConfigRepository,
                    authRepo = app.authRepository,
                    syncManager = app.syncManager,
                    feedback = app.feedbackManager,
                    otaManager = app.otaUpdateManager,
                ) as T
            }
        }
        viewModel = ViewModelProvider(this, factory)[ReceivingViewModel::class.java]

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.mdmConfigRepository.config.collect { config ->
                    app.scanInputRouter.applyConfig(config)
                }
            }
        }

        setContent {
            MaterialTheme(colorScheme = WarehouseColorScheme) {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val strings = remember(state.mdmConfig.appLanguage) {
                    stringsForCode(state.mdmConfig.appLanguage)
                }
                CompositionLocalProvider(LocalStrings provides strings) {
                    val s = LocalStrings.current
                    var showCameraScanner by remember { mutableStateOf(false) }
                    var showLogsDialog by remember { mutableStateOf(false) }
                    var showLanguageDialog by remember { mutableStateOf(false) }
                    var logsRefreshTick by remember { mutableStateOf(0) }
                    val cameraPermissionLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        if (granted) {
                            showCameraScanner = true
                        }
                    }
                    val openCamera: () -> Unit = {
                        val granted = ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.CAMERA,
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            showCameraScanner = true
                        } else {
                            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    }

                    if (showLanguageDialog) {
                        val currentLang = AppLanguage.fromCode(state.mdmConfig.appLanguage)
                        AlertDialog(
                            onDismissRequest = { showLanguageDialog = false },
                            title = { Text(s.languageDialogTitle, fontWeight = FontWeight.Bold) },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    AppLanguage.entries.forEach { lang ->
                                        val isCurrent = lang == currentLang
                                        if (isCurrent) {
                                            DarkPrimaryButton(
                                                onClick = {
                                                    viewModel.setAppLanguage(lang.code)
                                                    showLanguageDialog = false
                                                },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(42.dp),
                                            ) {
                                                MinimalVectorIcon(
                                                    icon = DockIcon.CHECK,
                                                    color = DockAccent,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                Text("${lang.nativeName} (${lang.shortLabel})", fontWeight = FontWeight.SemiBold)
                                            }
                                        } else {
                                            DarkOutlineButton(
                                                onClick = {
                                                    viewModel.setAppLanguage(lang.code)
                                                    showLanguageDialog = false
                                                },
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(42.dp),
                                            ) {
                                                Text("${lang.nativeName} (${lang.shortLabel})", fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { showLanguageDialog = false }) { Text(s.close) }
                            },
                        )
                    }

                    if (showLogsDialog) {
                        val lines = remember(logsRefreshTick, state.lastScan, state.syncStatusText) {
                            RingLogger.recentLines(120)
                        }
                        AlertDialog(
                            onDismissRequest = { showLogsDialog = false },
                            title = { Text("${s.tsdLogsTitle} (${lines.size})") },
                            text = {
                                Column(
                                    modifier = Modifier
                                        .height(340.dp)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (lines.isEmpty()) {
                                        Text(s.logsEmpty, style = MaterialTheme.typography.bodySmall)
                                    } else {
                                        lines.forEach { entry ->
                                            val col = when {
                                                entry.contains("MISS") || entry.contains("ERROR") -> Color(0xFFB91C1C)
                                                entry.contains("MATCH") || entry.contains("Intent") -> Color(0xFF047857)
                                                else -> Color(0xFF334155)
                                            }
                                            Text(entry, style = MaterialTheme.typography.labelSmall, color = col)
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                DarkPrimaryButton(
                                    onClick = {
                                        viewModel.sendDiagnosticLogs()
                                        showLogsDialog = false
                                    },
                                    modifier = Modifier.height(38.dp),
                                ) { Text(s.sendToBff) }
                            },
                            dismissButton = {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(onClick = { logsRefreshTick++ }) { Text("↻") }
                                    TextButton(onClick = { showLogsDialog = false }) { Text(s.close) }
                                }
                            },
                        )
                    }

                    Surface(modifier = Modifier.fillMaxSize()) {
                        if (showCameraScanner) {
                            CameraScannerOverlay(
                                onBarcodeScanned = { raw, sym ->
                                    viewModel.submitCameraBarcode(raw, sym)
                                },
                                onClose = { showCameraScanner = false },
                            )
                        } else when {
                            state.session == null -> BadgeLoginScreen(
                                config = state.mdmConfig,
                                scannedBadge = state.scannedBadge,
                                loginError = state.loginError,
                                isBusy = state.isBusy,
                                otaState = state.otaState,
                                onLogin = viewModel::loginByBadge,
                                onOpenCamera = openCamera,
                                onSaveSettings = viewModel::updateServerSettings,
                                onSelectLanguage = viewModel::setAppLanguage,
                                onOpenLanguageDialog = { showLanguageDialog = true },
                                onCheckOta = { viewModel.checkForOtaUpdate(manual = true) },
                                onInstallOta = viewModel::downloadAndInstallOta,
                                onInputFocusChanged = viewModel::setManualInputFocused,
                            )
                            state.freeOps.isOpen -> FreeOpsScreen(
                                state = state.freeOps,
                                pendingOutboxCount = state.pendingOutboxCount,
                                onBack = viewModel::closeFreeOps,
                                onOpenCamera = openCamera,
                                onSync = viewModel::syncNow,
                                onOpenLogs = {
                                    logsRefreshTick++
                                    showLogsDialog = true
                                },
                                onOpenLanguage = { showLanguageDialog = true },
                                onSelectType = viewModel::setFreeOpType,
                                onUpdateFields = viewModel::updateFreeOpFields,
                                onSubmitBarcode = viewModel::addFreeOpBarcode,
                                onAdjustQty = viewModel::adjustFreeOpItemQty,
                                onRemoveItem = viewModel::removeFreeOpItem,
                                onSaveOffline = viewModel::saveFreeOperationOffline,
                                onInputFocusChanged = viewModel::setManualInputFocused,
                            )
                            state.activeDocument == null -> DocumentListScreen(
                                state = state,
                                onSync = viewModel::syncNow,
                                onOpenLogs = {
                                    logsRefreshTick++
                                    showLogsDialog = true
                                },
                                onOpenLanguage = { showLanguageDialog = true },
                                onCheckOta = { viewModel.checkForOtaUpdate(manual = true) },
                                onInstallOta = viewModel::downloadAndInstallOta,
                                onOpenFreeOps = viewModel::openFreeOps,
                                onOpenTool = viewModel::openToolModal,
                                onRunLookup = viewModel::runLookup,
                                onRunTransfer = viewModel::runTransfer,
                                onInputFocusChanged = viewModel::setManualInputFocused,
                                onSelectDoc = viewModel::openDocument,
                                onLogout = viewModel::logout,
                            )
                            else -> ReceivingScreen(
                                state = state,
                                onBack = viewModel::closeDocumentScreen,
                                onSync = viewModel::syncNow,
                                onOpenCamera = openCamera,
                                onOpenLogs = {
                                    logsRefreshTick++
                                    showLogsDialog = true
                                },
                                onOpenLanguage = { showLanguageDialog = true },
                                onDismissLastScan = viewModel::dismissLastScan,
                                onContainerChanged = viewModel::setActiveContainerId,
                                onManualBarcodeSubmit = viewModel::submitManualBarcode,
                                onInputFocusChanged = viewModel::setManualInputFocused,
                                onSelectLine = viewModel::selectLine,
                                onSelectPackage = viewModel::selectPackage,
                                onQuickAdjust = viewModel::quickAdjustActiveLine,
                                onOpenManualSeries = viewModel::openManualSeriesDialog,
                                onDismissManualSeries = viewModel::dismissManualSeriesDialog,
                                onApplyManualSeries = viewModel::applyManualSeries,
                                onConfirmSeries = viewModel::confirmSeriesPrompt,
                                onCancelSeries = viewModel::cancelSeriesPrompt,
                                onReportShortage = viewModel::reportShortage,
                                onOpenRecount = viewModel::openRecountPrompt,
                                onConfirmRecount = viewModel::confirmRecount,
                                onDismissRecount = viewModel::dismissRecountPrompt,
                                onPrintProductZpl = viewModel::printProductZpl,
                                onPrintPalletZpl = viewModel::printPalletZpl,
                                onDismissZpl = viewModel::dismissZplPreview,
                                onComplete = viewModel::completeActiveDocument,
                                onDismissDiscrepancies = viewModel::dismissDiscrepanciesDialog,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as WarehouseTsdApplication).mdmConfigRepository.startObserving()
    }

    override fun onStop() {
        val app = application as WarehouseTsdApplication
        app.mdmConfigRepository.stopObserving()
        app.scanInputRouter.release()
        super.onStop()
    }

    /**
     * Сбрасывает таймер автоблокировки MDM (offline_pin_timeout_min) при любом касании или клавише.
     */
    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::viewModel.isInitialized) {
            viewModel.recordUserActivity()
        }
    }

    /**
     * Глобальный перехват Keyboard Wedge / Bluetooth HID-сканеров без фокуса в TextField.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val router = (application as WarehouseTsdApplication).scanInputRouter
        if (router.keyEventAdapter.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

@Composable
private fun OtaUpdateCard(
    otaState: OtaUiState,
    onInstallOta: () -> Unit,
) {
    val s = LocalStrings.current
    val upd = otaState.availableUpdate
    if (upd == null && otaState.statusText.isNullOrBlank()) return

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (upd != null) Color(0xFFECFDF5) else Color(0xFFF1F5F9),
        ),
        border = BorderStroke(1.dp, if (upd != null) Color(0xFF10B981) else Color(0xFFCBD5E1)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (upd != null) {
                Text(
                    s.otaAvailableTitle(upd.versionName, upd.versionCode),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF065F46),
                )
                if (upd.releaseNotes.isNotBlank()) {
                    Text(upd.releaseNotes, style = MaterialTheme.typography.bodySmall, color = Color(0xFF047857))
                }
            }
            if (!otaState.statusText.isNullOrBlank()) {
                Text(
                    otaState.statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF334155),
                )
            }
            if (otaState.downloadProgress != null) {
                LinearProgressIndicator(
                    progress = { (otaState.downloadProgress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (upd != null && otaState.downloadProgress == null) {
                DarkPrimaryButton(
                    onClick = onInstallOta,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp),
                ) {
                    MinimalVectorIcon(
                        icon = DockIcon.UPDATE,
                        color = DockAccent,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (otaState.downloadedApkPath != null) s.otaInstallVersion(upd.versionName) else s.otaDownloadWifi,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun BadgeLoginScreen(
    config: MdmConfig,
    scannedBadge: String?,
    loginError: String?,
    isBusy: Boolean,
    otaState: OtaUiState,
    onLogin: (badge: String, pin: String) -> Unit,
    onOpenCamera: () -> Unit,
    onSaveSettings: (url: String, token: String, mode: ScannerInputMode, intentAction: String, dataExtra: String) -> Unit,
    onSelectLanguage: (String) -> Unit,
    onOpenLanguageDialog: () -> Unit,
    onCheckOta: () -> Unit,
    onInstallOta: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
    val s = LocalStrings.current
    val curLang = AppLanguage.fromCode(config.appLanguage)
    var badge by remember(scannedBadge) { mutableStateOf(scannedBadge ?: "EMP-00001") }
    var pin by remember { mutableStateOf("1234") }
    var showSettings by remember { mutableStateOf(false) }
    var serverUrl by remember(config.apiBaseUrl) { mutableStateOf(config.apiBaseUrl) }
    var devToken by remember(config.deviceToken) { mutableStateOf(config.deviceToken) }
    var inputMode by remember(config.scannerInputMode) { mutableStateOf(config.scannerInputMode) }
    var intentAction by remember(config.scannerIntentAction) { mutableStateOf(config.scannerIntentAction) }
    var dataExtra by remember(config.scannerDataExtra) { mutableStateOf(config.scannerDataExtra) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF8FAFC))
    ) {
        // Компактная тёмная шапка в едином стиле со всеми экранами приложения + быстрый переключатель языка
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DockBg)
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                s.loginHeaderTitle,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    onClick = onOpenLanguageDialog,
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF1E293B),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        MinimalVectorIcon(
                            icon = DockIcon.GLOBE,
                            color = DockAccent,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            curLang.shortLabel,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Text(
                    "v${BuildConfig.VERSION_NAME}",
                    color = Color(0xFF94A3B8),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }

        val scrollState = rememberScrollState()
        LaunchedEffect(showSettings) {
            if (showSettings) {
                scrollState.animateScrollTo(scrollState.maxValue)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .verticalScroll(scrollState)
                .padding(16.dp),
        ) {
            if (otaState.availableUpdate != null || !otaState.statusText.isNullOrBlank()) {
                OtaUpdateCard(otaState = otaState, onInstallOta = onInstallOta)
                Spacer(Modifier.height(10.dp))
            }
            OutlinedTextField(
                value = badge,
                onValueChange = { badge = it },
                label = { Text(s.badgeCodeLabel) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onInputFocusChanged(it.isFocused) },
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = { pin = it },
                label = { Text(s.pinCodeLabel) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onLogin(badge, pin) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onInputFocusChanged(it.isFocused) },
            )
            if (!loginError.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(loginError, color = Color(0xFFB91C1C), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DarkPrimaryButton(
                    onClick = { onLogin(badge, pin) },
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp),
                ) {
                    MinimalVectorIcon(
                        icon = DockIcon.CHECK,
                        color = DockAccent,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (isBusy) s.connecting else s.startShift,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Surface(
                    onClick = onOpenCamera,
                    shape = RoundedCornerShape(10.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, OutlineBorderColor),
                    modifier = Modifier.size(46.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MinimalVectorIcon(
                            icon = DockIcon.CAMERA,
                            color = DockBg,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (!config.isManagedByMdm) {
                TextButton(onClick = { showSettings = !showSettings }) {
                    Text(if (showSettings) s.hideServerSettings else s.showServerSettings)
                }
                if (showSettings) {
                    Text(s.languageLabel, style = MaterialTheme.typography.labelSmall, color = Color(0xFF475569))
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AppLanguage.entries.forEach { lang ->
                            DarkChip(
                                label = "${lang.nativeName} (${lang.shortLabel})",
                                selected = lang == curLang,
                                onClick = { onSelectLanguage(lang.code) },
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text(s.serverUrlLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = devToken,
                        onValueChange = { devToken = it },
                        label = { Text(s.deviceTokenLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(s.scannerModeLabel, style = MaterialTheme.typography.labelSmall, color = Color(0xFF475569))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ScannerInputMode.entries.forEach { mode ->
                            DarkChip(
                                label = mode.name,
                                selected = mode == inputMode,
                                onClick = { inputMode = mode },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(s.intentPresetLabel, style = MaterialTheme.typography.labelSmall, color = Color(0xFF475569))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        DarkChip(
                            label = "Urovo",
                            selected = intentAction == "android.intent.ACTION_DECODE_DATA",
                            onClick = {
                                intentAction = "android.intent.ACTION_DECODE_DATA"
                                dataExtra = "barcode_string"
                                inputMode = ScannerInputMode.BROADCAST
                            },
                        )
                        DarkChip(
                            label = "Zebra",
                            selected = intentAction == "com.symbol.datawedge.api.RESULT_ACTION",
                            onClick = {
                                intentAction = "com.symbol.datawedge.api.RESULT_ACTION"
                                dataExtra = "com.symbol.datawedge.data_string"
                                inputMode = ScannerInputMode.BROADCAST
                            },
                        )
                        DarkChip(
                            label = "Honeywell",
                            selected = intentAction == "com.honeywell.decode.intent.action.EDIT_DATA",
                            onClick = {
                                intentAction = "com.honeywell.decode.intent.action.EDIT_DATA"
                                dataExtra = "data"
                                inputMode = ScannerInputMode.BROADCAST
                            },
                        )
                        DarkChip(
                            label = "Newland",
                            selected = intentAction == "nlscan.action.SCANNER_RESULT",
                            onClick = {
                                intentAction = "nlscan.action.SCANNER_RESULT"
                                dataExtra = "SCAN_BARCODE1"
                                inputMode = ScannerInputMode.BROADCAST
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = intentAction,
                        onValueChange = { intentAction = it },
                        label = { Text(s.broadcastActionLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = dataExtra,
                        onValueChange = { dataExtra = it },
                        label = { Text(s.extraKeyLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    if (!scannedBadge.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            s.lastAcceptedScan(scannedBadge),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF047857),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    DarkPrimaryButton(
                        onClick = {
                            onSaveSettings(serverUrl, devToken, inputMode, intentAction, dataExtra)
                            showSettings = false
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Text(s.saveSettings, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(8.dp))
                    DarkOutlineButton(
                        onClick = onCheckOta,
                        enabled = !otaState.isChecking && otaState.downloadProgress == null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Text(
                            if (otaState.isChecking) s.checking
                            else s.checkUpdateVersion(BuildConfig.VERSION_NAME),
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DocumentListScreen(
    state: ReceivingUiState,
    onSync: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenLanguage: () -> Unit,
    onCheckOta: () -> Unit,
    onInstallOta: () -> Unit,
    onOpenFreeOps: () -> Unit,
    onOpenTool: (String?) -> Unit,
    onRunLookup: (String) -> Unit,
    onRunTransfer: (from: String, to: String, bc: String, qty: Double) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    onSelectDoc: (String) -> Unit,
    onLogout: () -> Unit,
) {
    val s = LocalStrings.current
    var showMoreMenu by remember { mutableStateOf(false) }

    if (showMoreMenu) {
        DarkBottomMenuSheet(
            title = s.warehouseMenuTitle,
            items = listOf(
                SheetMenuItem(
                    icon = DockIcon.TRANSFER,
                    title = s.transferBetweenCells,
                    subtitle = s.transferBetweenCellsSub,
                    onClick = { onOpenTool("TRANSFER") },
                ),
                SheetMenuItem(
                    icon = DockIcon.SYNC,
                    title = s.syncWithServer,
                    subtitle = s.syncDocumentsSub(state.pendingOutboxCount),
                    onClick = onSync,
                ),
                SheetMenuItem(
                    icon = DockIcon.GLOBE,
                    title = s.languageMenuTitle,
                    subtitle = "${s.lang.nativeName} (${s.lang.shortLabel})",
                    onClick = onOpenLanguage,
                ),
                SheetMenuItem(
                    icon = DockIcon.UPDATE,
                    title = s.checkUpdateTitle(BuildConfig.VERSION_NAME),
                    subtitle = s.checkUpdateSub,
                    onClick = onCheckOta,
                ),
                SheetMenuItem(
                    icon = DockIcon.LOGS,
                    title = s.tsdLogsTitle,
                    subtitle = s.tsdLogsSub,
                    onClick = onOpenLogs,
                ),
                SheetMenuItem(
                    icon = DockIcon.LOGOUT,
                    title = s.logoutTitle,
                    subtitle = state.session?.displayName.orEmpty(),
                    isDanger = true,
                    onClick = onLogout,
                ),
            ),
            onDismiss = { showMoreMenu = false },
        )
    }
    if (state.activeToolModal == "LOOKUP") {
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onOpenTool(null) },
            title = { Text(s.lookupTitle) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text(s.lookupFieldLabel) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onRunLookup(code) }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    val lookupSkuId = state.phase4Overlay.lookupSkuId
                    if (!lookupSkuId.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(132.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFFF1F5F9)),
                            contentAlignment = Alignment.Center,
                        ) {
                            AsyncImage(
                                model = "${state.mdmConfig.apiBaseUrl}/media/$lookupSkuId/thumb.webp?h=${state.phase4Overlay.lookupImageHash ?: "0"}",
                                contentDescription = lookupSkuId,
                                modifier = Modifier.size(122.dp),
                            )
                        }
                    }
                    if (!state.toolResultText.isNullOrBlank()) {
                        Text(state.toolResultText, style = MaterialTheme.typography.bodySmall, color = DockBg)
                    }
                }
            },
            confirmButton = {
                DarkPrimaryButton(
                    onClick = { onRunLookup(code) },
                    modifier = Modifier.height(38.dp),
                ) { Text(s.find) }
            },
            dismissButton = { TextButton(onClick = { onOpenTool(null) }) { Text(s.close) } },
        )
    }

    if (state.activeToolModal == "TRANSFER") {
        var fromCell by remember { mutableStateOf("A-01-02-01") }
        var toCell by remember { mutableStateOf("B-03-01-04") }
        var bc by remember { mutableStateOf("4607001234567") }
        var qty by remember { mutableStateOf("5") }
        AlertDialog(
            onDismissRequest = { onOpenTool(null) },
            title = { Text(s.transferBetweenCells) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(value = fromCell, onValueChange = { fromCell = it }, label = { Text(s.transferFrom) }, singleLine = true, modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) })
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = bc, onValueChange = { bc = it }, label = { Text(s.transferBarcode) }, singleLine = true, modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) })
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = toCell, onValueChange = { toCell = it }, label = { Text(s.transferTo) }, singleLine = true, modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) })
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = qty, onValueChange = { qty = it }, label = { Text(s.transferQty) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) })
                    if (!state.toolResultText.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(state.toolResultText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                DarkPrimaryButton(
                    onClick = { onRunTransfer(fromCell, toCell, bc, qty.toDoubleOrNull() ?: 1.0) },
                    modifier = Modifier.height(38.dp),
                ) { Text(s.moveAction) }
            },
            dismissButton = { TextButton(onClick = { onOpenTool(null) }) { Text(s.close) } },
        )
    }

    Scaffold(
        containerColor = Color(0xFFF1F5F9),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DockBg)
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        s.warehouseTasksTitle,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        state.session?.displayName.orEmpty() +
                            if (state.pendingOutboxCount > 0) " • Outbox: ${state.pendingOutboxCount}" else "",
                        color = if (state.pendingOutboxCount > 0) Color(0xFFFDE68A) else Color(0xFF94A3B8),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    Text(
                        if (state.isBusy) "..." else "↻",
                        color = Color(0xFF93C5FD),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clickable(enabled = !state.isBusy, onClick = onSync)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (!state.syncStatusText.isNullOrBlank()) {
                    Text(
                        state.syncStatusText,
                        color = Color(0xFF93C5FD),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        bottomBar = {
            DarkIndustrialDock(
                actions = listOf(
                    DockAction(icon = DockIcon.TASKS, label = s.dockTasks, selected = true, onClick = { }),
                    DockAction(icon = DockIcon.PLUS, label = s.dockOps, onClick = onOpenFreeOps),
                    DockAction(icon = DockIcon.SEARCH, label = s.dockInfo, onClick = { onOpenTool("LOOKUP") }),
                    DockAction(icon = DockIcon.MENU, label = s.dockMenu, selected = showMoreMenu, onClick = { showMoreMenu = true }),
                )
            )
        },
    ) { padding ->
        if (state.documents.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.otaState.availableUpdate != null || !state.otaState.statusText.isNullOrBlank()) {
                    OtaUpdateCard(otaState = state.otaState, onInstallOta = onInstallOta)
                    Spacer(Modifier.height(14.dp))
                }
                Text(s.noActiveTasks, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(
                    s.noActiveTasksHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                DarkPrimaryButton(
                    onClick = onSync,
                    enabled = !state.isBusy,
                    modifier = Modifier.height(44.dp),
                ) {
                    Text(if (state.isBusy) s.loading else s.refreshTasks, fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.otaState.availableUpdate != null || !state.otaState.statusText.isNullOrBlank()) {
                    item(key = "ota-banner") {
                        OtaUpdateCard(otaState = state.otaState, onInstallOta = onInstallOta)
                    }
                }
                items(state.documents, key = { it.docId }) { doc ->
                    DocumentSummaryCard(doc = doc, onClick = { onSelectDoc(doc.docId) })
                }
            }
        }
    }
}

@Composable
private fun DocumentSummaryCard(doc: DocumentEntity, onClick: () -> Unit) {
    val s = LocalStrings.current
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val titlePrefix = when (doc.docType) {
                    "SHIPPING" -> s.docTypeShipping
                    "INVENTORY" -> if (doc.blindCount) s.docTypeInventoryBlind else s.docTypeInventory
                    else -> s.docTypeReceiving
                }
                val statusLabel = when (doc.status) {
                    "COMPLETED_OFFLINE" -> s.statusCompletedOffline
                    "COMPLETED" -> s.statusCompleted
                    "IN_PROGRESS" -> s.statusInProgress
                    else -> doc.status
                }
                val statusColor = when (doc.status) {
                    "COMPLETED_OFFLINE" -> Color(0xFFB45309)
                    "COMPLETED" -> Color(0xFF047857)
                    "IN_PROGRESS" -> Color(0xFF0F172A)
                    else -> Color(0xFF475569)
                }
                Text(
                    "$titlePrefix ${doc.docNumber}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF0F172A),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(statusLabel, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = statusColor)
            }
            Text("${s.supplierPrefix}${doc.counterpartyName ?: "—"}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF475569))
            if (doc.activeOperatorsCsv.isNotBlank()) {
                Text("${s.participantsPrefix}${doc.activeOperatorsCsv}", style = MaterialTheme.typography.labelSmall, color = Color(0xFF64748B))
            }
        }
    }
}

@Composable
private fun FreeOpsScreen(
    state: FreeOpsUiState,
    pendingOutboxCount: Int,
    onBack: () -> Unit,
    onOpenCamera: () -> Unit,
    onSync: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenLanguage: () -> Unit,
    onSelectType: (String) -> Unit,
    onUpdateFields: (section: String, reason: String, comment: String) -> Unit,
    onSubmitBarcode: (String) -> Unit,
    onAdjustQty: (index: Int, delta: Double) -> Unit,
    onRemoveItem: (index: Int) -> Unit,
    onSaveOffline: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
    val s = LocalStrings.current
    var manualQuery by remember { mutableStateOf("") }
    var section by remember(state.sectionCode) { mutableStateOf(state.sectionCode) }
    var reason by remember(state.reason) { mutableStateOf(state.reason) }
    var comment by remember(state.comment) { mutableStateOf(state.comment) }
    var showFreeMenu by remember { mutableStateOf(false) }

    val typeLabels = listOf(
        "WRITE_OFF" to s.opWriteOff,
        "STOCK_IN" to s.opStockIn,
        "MIS_SORT" to s.opMisSort,
        "ADHOC_COUNT" to s.opAdhocCount,
    )
    val reasonPresets = when (state.opType) {
        "WRITE_OFF" -> s.reasonsWriteOff
        "STOCK_IN" -> s.reasonsStockIn
        "MIS_SORT" -> s.reasonsMisSort
        else -> s.reasonsAdhoc
    }

    if (showFreeMenu) {
        DarkBottomMenuSheet(
            title = s.freeOpsTitle,
            items = listOf(
                SheetMenuItem(
                    icon = DockIcon.CHECK,
                    title = s.saveDraftTitle(state.draftItems.size),
                    subtitle = s.saveDraftSub,
                    isPrimary = true,
                    onClick = onSaveOffline,
                ),
                SheetMenuItem(
                    icon = DockIcon.SYNC,
                    title = s.syncOutboxTitle(pendingOutboxCount),
                    subtitle = s.syncOutboxSub,
                    onClick = onSync,
                ),
                SheetMenuItem(
                    icon = DockIcon.CAMERA,
                    title = s.scanWithCamera,
                    subtitle = s.fallbackScannerSub,
                    onClick = onOpenCamera,
                ),
                SheetMenuItem(
                    icon = DockIcon.GLOBE,
                    title = s.languageMenuTitle,
                    subtitle = "${s.lang.nativeName} (${s.lang.shortLabel})",
                    onClick = onOpenLanguage,
                ),
                SheetMenuItem(
                    icon = DockIcon.LOGS,
                    title = s.tsdLogsTitle,
                    subtitle = s.scanDiagnosticsSub,
                    onClick = onOpenLogs,
                ),
            ),
            onDismiss = { showFreeMenu = false },
        )
    }

    Scaffold(
        containerColor = Color(0xFFF1F5F9),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DockBg)
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    s.freeOpsTitle,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    s.freeOpsOfflineOutbox(pendingOutboxCount),
                    color = if (pendingOutboxCount > 0) Color(0xFFFDE68A) else Color(0xFF86EFAC),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        },
        bottomBar = {
            DarkIndustrialDock(
                actions = listOf(
                    DockAction(icon = DockIcon.BACK, label = s.dockBackList, onClick = onBack),
                    DockAction(icon = DockIcon.CAMERA, label = s.dockCamera, onClick = onOpenCamera),
                    DockAction(
                        icon = DockIcon.CHECK,
                        label = s.dockSave,
                        highlighted = state.draftItems.isNotEmpty(),
                        enabled = state.draftItems.isNotEmpty(),
                        onClick = onSaveOffline,
                    ),
                    DockAction(icon = DockIcon.MENU, label = s.dockMenu, selected = showFreeMenu, onClick = { showFreeMenu = true }),
                )
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .windowInsetsPadding(WindowInsets.ime)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "op-types") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        typeLabels.forEach { (code, label) ->
                            DarkChip(
                                label = label,
                                selected = state.opType == code,
                                onClick = { onSelectType(code) },
                            )
                        }
                    }
                }

                item(key = "op-meta") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            OutlinedTextField(
                                value = section,
                                onValueChange = {
                                    section = it
                                    onUpdateFields(section, reason, comment)
                                },
                                label = { Text(s.sectionFieldLabel) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { onInputFocusChanged(it.isFocused) },
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                reasonPresets.forEach { preset ->
                                    DarkChip(
                                        label = preset,
                                        selected = reason == preset,
                                        onClick = {
                                            reason = preset
                                            onUpdateFields(section, reason, comment)
                                        },
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = reason,
                                onValueChange = {
                                    reason = it
                                    onUpdateFields(section, reason, comment)
                                },
                                label = { Text(s.reasonFieldLabel) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { onInputFocusChanged(it.isFocused) },
                            )
                        }
                    }
                }

                item(key = "scan-input") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = manualQuery,
                            onValueChange = { manualQuery = it },
                            label = { Text(s.scanOrSearchLabel) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (manualQuery.isNotBlank()) {
                                        onSubmitBarcode(manualQuery)
                                        manualQuery = ""
                                    }
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .onFocusChanged { onInputFocusChanged(it.isFocused) },
                        )
                        Spacer(Modifier.width(6.dp))
                        DarkPrimaryButton(
                            onClick = {
                                if (manualQuery.isNotBlank()) {
                                    onSubmitBarcode(manualQuery)
                                    manualQuery = ""
                                }
                            },
                            modifier = Modifier.height(52.dp),
                        ) { Text(s.ok, fontWeight = FontWeight.SemiBold) }
                    }
                }

                if (!state.statusMessage.isNullOrBlank()) {
                    item(key = "free-status") {
                        Text(
                            state.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.statusMessage.startsWith("Не найдено")) Color(0xFFB91C1C) else Color(0xFF047857),
                        )
                    }
                }

                item(key = "draft-header") {
                    Text(
                        s.draftItemsHeader(state.draftItems.size),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF475569),
                    )
                }

                if (state.draftItems.isEmpty()) {
                    item(key = "draft-empty") {
                        Text(
                            s.draftEmptyHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF64748B),
                        )
                    }
                } else {
                    itemsIndexed(state.draftItems) { idx, item ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        item.productName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val qtyStr = if (item.qty % 1.0 == 0.0) item.qty.toInt().toString() else "%.2f".format(item.qty)
                                    Text(
                                        "${item.article} • $qtyStr ${item.baseUnit}" +
                                            (item.batchNumber?.let { "${s.seriesShortPrefix}$it" } ?: ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF475569),
                                    )
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    DarkOutlineButton(
                                        onClick = { onAdjustQty(idx, -1.0) },
                                        cornerRadius = 8.dp,
                                        contentPadding = PaddingValues(horizontal = 10.dp),
                                        modifier = Modifier.height(32.dp),
                                    ) { Text("−1", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                    DarkPrimaryButton(
                                        onClick = { onAdjustQty(idx, 1.0) },
                                        cornerRadius = 8.dp,
                                        contentPadding = PaddingValues(horizontal = 10.dp),
                                        modifier = Modifier.height(32.dp),
                                    ) { Text("+1", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                    TextButton(
                                        onClick = { onRemoveItem(idx) },
                                        contentPadding = PaddingValues(horizontal = 6.dp),
                                    ) { Text("✕", color = Color(0xFFB91C1C)) }
                                }
                            }
                        }
                    }
                }

                if (state.savedHistory.isNotEmpty()) {
                    item(key = "history-header") {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            s.savedDraftsHeader(state.savedHistory.size),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF475569),
                        )
                    }
                    items(state.savedHistory, key = { it.opId }) { h ->
                        val tName = typeLabels.firstOrNull { it.first == h.opType }?.second ?: h.opType
                        val statusTxt = when (h.syncStatus) {
                            "SYNCED" -> s.draftSynced(h.serverDraftId ?: s.ok)
                            "REJECTED" -> s.draftRejected(h.lastError ?: "")
                            else -> s.draftPending
                        }
                        val statusCol = when (h.syncStatus) {
                            "SYNCED" -> Color(0xFF047857)
                            "REJECTED" -> Color(0xFFB91C1C)
                            else -> Color(0xFFB45309)
                        }
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFFF8FAFC)),
                            border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        "$tName${if (h.sectionCode.isNotBlank()) " • ${h.sectionCode}" else ""}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(statusTxt, style = MaterialTheme.typography.labelSmall, color = statusCol, fontWeight = FontWeight.SemiBold)
                                }
                                if (h.reason.isNotBlank()) {
                                    Text(h.reason, style = MaterialTheme.typography.bodySmall, color = Color(0xFF64748B))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceivingScreen(
    state: ReceivingUiState,
    onBack: () -> Unit,
    onSync: () -> Unit,
    onOpenCamera: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenLanguage: () -> Unit,
    onDismissLastScan: () -> Unit,
    onContainerChanged: (String) -> Unit,
    onManualBarcodeSubmit: (String, Double?) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    onSelectLine: (String) -> Unit,
    onSelectPackage: (String?) -> Unit,
    onQuickAdjust: (Double) -> Unit,
    onOpenManualSeries: () -> Unit,
    onDismissManualSeries: () -> Unit,
    onApplyManualSeries: (batch: String?, expiry: String?) -> Unit,
    onConfirmSeries: (batch: String?, expiry: String?) -> Unit,
    onCancelSeries: () -> Unit,
    onReportShortage: (lineId: String) -> Unit,
    onOpenRecount: (DocumentLineWithProduct) -> Unit,
    onConfirmRecount: (Double) -> Unit,
    onDismissRecount: () -> Unit,
    onPrintProductZpl: (DocumentLineWithProduct) -> Unit,
    onPrintPalletZpl: () -> Unit,
    onDismissZpl: () -> Unit,
    onComplete: (acceptDiscrepancies: Boolean, comment: String) -> Unit,
    onDismissDiscrepancies: () -> Unit,
) {
    val s = LocalStrings.current
    val doc = state.activeDocument ?: return
    val activeLine = state.activeLine
    val activePkg = state.activePackage
    var manualBarcode by remember { mutableStateOf("") }
    var discrepancyComment by remember { mutableStateOf("") }
    var showDocMenu by remember { mutableStateOf(false) }
    var showManualInput by remember { mutableStateOf(false) }
    var showProductDetail by remember { mutableStateOf(false) }
    var queueFilter by remember(doc.docId) { mutableStateOf("ALL") }

    val finishActionLabel = when (doc.docType) {
        "SHIPPING" -> s.finishShipping
        "INVENTORY" -> s.finishInventory
        else -> s.finishReceiving
    }

    if (showDocMenu) {
        val menuItems = buildList {
            if (doc.status != "COMPLETED") {
                add(
                    SheetMenuItem(
                        icon = DockIcon.CHECK,
                        title = finishActionLabel,
                        subtitle = s.finishSubtitle,
                        isPrimary = true,
                        onClick = { onComplete(false, "") },
                    )
                )
            }
            if (activeLine != null) {
                add(
                    SheetMenuItem(
                        icon = DockIcon.TASKS,
                        title = s.productSeriesTitle,
                        subtitle = state.activeSelection.seriesOverride?.batchNumber
                            ?: activeLine.plannedBatchNumber
                            ?: s.productSeriesSub,
                        onClick = onOpenManualSeries,
                    )
                )
                add(
                    SheetMenuItem(
                        icon = DockIcon.PRINT,
                        title = s.printProductLabel,
                        subtitle = "${activeLine.productName} (${activeLine.article})",
                        onClick = { onPrintProductZpl(activeLine) },
                    )
                )
            }
            if (doc.usePallets) {
                add(
                    SheetMenuItem(
                        icon = DockIcon.PRINT,
                        title = s.printPalletLabel,
                        subtitle = state.activeContainerId.ifBlank { s.currentPalletFallback },
                        onClick = onPrintPalletZpl,
                    )
                )
            }
            add(
                SheetMenuItem(
                    icon = DockIcon.SYNC,
                    title = s.syncWithServer,
                    subtitle = s.syncLinesSub(state.pendingOutboxCount),
                    onClick = onSync,
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.CAMERA,
                    title = s.scanWithCamera,
                    subtitle = s.fallbackScannerSub,
                    onClick = onOpenCamera,
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.GLOBE,
                    title = s.languageMenuTitle,
                    subtitle = "${s.lang.nativeName} (${s.lang.shortLabel})",
                    onClick = onOpenLanguage,
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.LOGS,
                    title = s.tsdLogsTitle,
                    subtitle = s.logsInspectSub,
                    onClick = onOpenLogs,
                )
            )
        }
        DarkBottomMenuSheet(
            title = s.menuDocTitle(doc.docNumber),
            items = menuItems,
            onDismiss = { showDocMenu = false },
        )
    }

    // Диалог подробного просмотра товара и крупного фото (по тапу на миниатюру 42dp)
    if (showProductDetail && activeLine != null) {
        ProductDetailDialog(
            line = activeLine,
            packages = state.activeSelection.availablePackages,
            selectedPackage = activePkg,
            seriesOverride = state.activeSelection.seriesOverride,
            mediaBaseUrl = state.mdmConfig.apiBaseUrl,
            onSelectPackage = onSelectPackage,
            onOpenManualSeries = {
                showProductDetail = false
                onOpenManualSeries()
            },
            onDismiss = { showProductDetail = false },
        )
    }

    // Диалог выбора плановой или создания новой серии для активной позиции
    if (state.phase4Overlay.showManualSeriesDialog && activeLine != null) {
        val currentOv = state.activeSelection.seriesOverride
        var batch by remember(activeLine.lineId, currentOv) {
            mutableStateOf(currentOv?.batchNumber ?: activeLine.plannedBatchNumber ?: "")
        }
        var expiry by remember(activeLine.lineId, currentOv) {
            mutableStateOf(currentOv?.expiryDateIso ?: activeLine.plannedExpiryDate ?: "")
        }
        AlertDialog(
            onDismissRequest = onDismissManualSeries,
            title = { Text(s.productSeriesTitle) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(activeLine.productName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    if (!activeLine.plannedBatchNumber.isNullOrBlank() || !activeLine.plannedExpiryDate.isNullOrBlank()) {
                        DarkOutlineButton(
                            onClick = {
                                batch = activeLine.plannedBatchNumber.orEmpty()
                                expiry = activeLine.plannedExpiryDate.orEmpty()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(38.dp),
                        ) {
                            Text(
                                s.plannedSeriesBtn(activeLine.plannedBatchNumber ?: "—", activeLine.plannedExpiryDate ?: "—"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 12.sp,
                            )
                        }
                    }
                    DarkOutlineButton(
                        onClick = {
                            val today = LocalDate.now()
                            batch = "SER-${today.toString().replace("-", "")}"
                            expiry = today.plusMonths(12).toString()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp),
                    ) {
                        Text(s.createNewSeriesAuto, fontSize = 12.sp)
                    }
                    OutlinedTextField(
                        value = batch,
                        onValueChange = { batch = it },
                        label = { Text(s.batchFieldLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    OutlinedTextField(
                        value = expiry,
                        onValueChange = { expiry = it },
                        label = { Text(s.expiryFieldLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                }
            },
            confirmButton = {
                DarkPrimaryButton(
                    onClick = { onApplyManualSeries(batch, expiry) },
                    modifier = Modifier.height(38.dp),
                ) { Text(s.apply) }
            },
            dismissButton = {
                TextButton(onClick = onDismissManualSeries) { Text(s.cancel) }
            },
        )
    }

    state.phase4Overlay.recountPrompt?.let { rp ->
        var recountInput by remember(rp) { mutableStateOf(rp.currentActual.toString()) }
        AlertDialog(
            onDismissRequest = onDismissRecount,
            title = { Text(s.recountDialogTitle) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(rp.productName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = recountInput,
                        onValueChange = { recountInput = it },
                        label = { Text(s.actualQtyLabel) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                }
            },
            confirmButton = {
                DarkPrimaryButton(
                    onClick = { recountInput.toDoubleOrNull()?.let(onConfirmRecount) },
                    modifier = Modifier.height(38.dp),
                ) { Text(s.save) }
            },
            dismissButton = {
                TextButton(onClick = onDismissRecount) { Text(s.cancel) }
            },
        )
    }

    state.phase4Overlay.zplPreviewText?.let { zplText ->
        AlertDialog(
            onDismissRequest = onDismissZpl,
            title = { Text(state.phase4Overlay.zplPreviewTitle ?: s.zplLabelDefaultTitle) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(zplText, style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = {
                DarkPrimaryButton(
                    onClick = onDismissZpl,
                    modifier = Modifier.height(38.dp),
                ) { Text(s.done) }
            },
        )
    }

    state.pendingSeriesPrompt?.let { prompt ->
        val today = remember { LocalDate.now() }
        var batch by remember(prompt) { mutableStateOf(prompt.parsed.batchNumber ?: "SER-${today.toString().replace("-", "")}") }
        var expiry by remember(prompt) { mutableStateOf(prompt.parsed.expiryDateIso ?: today.plusMonths(12).toString()) }
        AlertDialog(
            onDismissRequest = onCancelSeries,
            title = { Text(s.seriesNotSetTitle) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(prompt.lookup.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    DarkOutlineButton(
                        onClick = {
                            batch = "SER-${today.toString().replace("-", "")}"
                            expiry = today.plusMonths(12).toString()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp),
                    ) {
                        Text(s.generateNewSeries, fontSize = 12.sp)
                    }
                    OutlinedTextField(
                        value = batch,
                        onValueChange = { batch = it },
                        label = { Text(s.batchNumberShortLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    OutlinedTextField(
                        value = expiry,
                        onValueChange = { expiry = it },
                        label = { Text(s.expiryFieldLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                }
            },
            confirmButton = {
                DarkPrimaryButton(
                    onClick = { onConfirmSeries(batch, expiry) },
                    modifier = Modifier.height(38.dp),
                ) { Text(s.acceptAction) }
            },
            dismissButton = {
                TextButton(onClick = onCancelSeries) { Text(s.cancel) }
            },
        )
    }

    state.completionWarning?.let { warn ->
        AlertDialog(
            onDismissRequest = onDismissDiscrepancies,
            title = {
                Text(
                    if (warn.staleParticipants.isNotEmpty()) s.participantsOfflineTitle
                    else s.discrepanciesTitle
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    warn.staleParticipants.forEach { p ->
                        Text(
                            s.offlineSecondsLine(p.displayName, p.offlineSeconds),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    warn.discrepancies.forEach { d ->
                        Text(
                            s.discrepancyLine(d.productName, fmtQty(d.actualQty), fmtQty(d.plannedQty), s.formatConflict(d.conflictState)),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = discrepancyComment,
                        onValueChange = { discrepancyComment = it },
                        label = { Text(s.commentLabel) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                }
            },
            confirmButton = {
                DarkPrimaryButton(
                    onClick = { onComplete(true, discrepancyComment) },
                    modifier = Modifier.height(38.dp),
                ) { Text(s.confirm) }
            },
            dismissButton = {
                TextButton(onClick = onDismissDiscrepancies) { Text(s.cancel) }
            },
        )
    }

    Scaffold(
        containerColor = Color(0xFFF1F5F9),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            // Ультра-компактная 1-строчная шапка: приоритет заголовку накладной, справа компактная плашка Outbox
            val headerPrefix = when (doc.docType) {
                "SHIPPING" -> s.docTypeShipping
                "INVENTORY" -> s.docTypeRecountShort
                else -> s.docTypeReceiving
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DockBg)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "$headerPrefix · ${doc.docNumber}",
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xFF1E293B),
                ) {
                    Text(
                        "Outbox: ${state.pendingOutboxCount}",
                        color = if (state.pendingOutboxCount > 0) Color(0xFFFDE68A) else Color(0xFF86EFAC),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
        },
        bottomBar = {
            DarkIndustrialDock(
                actions = listOf(
                    DockAction(icon = DockIcon.BACK, label = s.dockBackList, onClick = onBack),
                    DockAction(icon = DockIcon.CAMERA, label = s.dockCamera, onClick = onOpenCamera),
                    DockAction(
                        icon = DockIcon.CHECK,
                        label = if (doc.status == "COMPLETED") s.dockDone else s.dockFinish,
                        highlighted = doc.status != "COMPLETED",
                        enabled = !state.isBusy && doc.status != "COMPLETED",
                        onClick = { onComplete(false, "") },
                    ),
                    DockAction(icon = DockIcon.MENU, label = s.dockMenu, selected = showDocMenu, onClick = { showDocMenu = true }),
                )
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .windowInsetsPadding(WindowInsets.ime),
        ) {
            // ВАРИАНТ 3: Липкая компактная мини-полоса текущего скана (всегда сверху, не прокручивается!)
            StickyActiveLineStrip(
                line = activeLine,
                packages = state.activeSelection.availablePackages,
                selectedPackage = activePkg,
                seriesOverride = state.activeSelection.seriesOverride,
                isShipping = doc.docType == "SHIPPING",
                usePallets = doc.usePallets,
                activeContainerId = state.activeContainerId,
                mediaBaseUrl = state.mdmConfig.apiBaseUrl,
                showManualInput = showManualInput,
                manualBarcode = manualBarcode,
                onContainerChanged = onContainerChanged,
                onToggleManualInput = { showManualInput = !showManualInput },
                onManualBarcodeChange = { manualBarcode = it },
                onManualBarcodeSubmit = {
                    if (manualBarcode.isNotBlank()) {
                        onManualBarcodeSubmit(manualBarcode, null)
                        manualBarcode = ""
                    }
                },
                onInputFocusChanged = onInputFocusChanged,
                onOpenProductDetail = { showProductDetail = true },
                onSelectPackage = onSelectPackage,
                onOpenManualSeries = onOpenManualSeries,
                onQuickAdjust = onQuickAdjust,
                onOpenRecount = { activeLine?.let(onOpenRecount) },
                onReportShortage = { activeLine?.let { onReportShortage(it.lineId) } },
                onSync = onSync,
            )

            // Закреплённая компактная всплывалка результата последнего скана (всегда видна)
            state.lastScan?.let { banner ->
                val bg = when {
                    banner.isError -> Color(0xFFFEF2F2)
                    banner.isWarning -> Color(0xFFFFFBEB)
                    else -> Color(0xFFECFDF5)
                }
                val borderCol = when {
                    banner.isError -> Color(0xFFDC2626)
                    banner.isWarning -> Color(0xFFD97706)
                    else -> Color(0xFF059669)
                }
                val titleCol = when {
                    banner.isError -> Color(0xFF991B1B)
                    banner.isWarning -> Color(0xFF92400E)
                    else -> Color(0xFF065F46)
                }
                val prefix = when {
                    banner.isError -> "✕ "
                    banner.isWarning -> "⚠ "
                    else -> "✓ "
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = bg,
                    border = BorderStroke(1.2.dp, borderCol),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, top = 6.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = prefix + (banner.productName ?: "${s.barcodePrefix}${banner.barcode}"),
                                fontSize = 12.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = titleCol,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = banner.statusText,
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                color = titleCol,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = onDismissLastScan,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp),
                        ) {
                            Text("✕", color = titleCol, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }

            val remainingCount = state.lines.count {
                if (it.plannedQtyHidden) it.actualQty <= 0.0 else it.actualQty < it.plannedQty
            }
            val doneCount = state.lines.count { it.actualQty > 0.0 }
            val filteredLines = remember(state.lines, queueFilter) {
                when (queueFilter) {
                    "REMAINING" -> state.lines.filter {
                        if (it.plannedQtyHidden) it.actualQty <= 0.0 else it.actualQty < it.plannedQty
                    }
                    "DONE" -> state.lines.filter { it.actualQty > 0.0 }
                    else -> state.lines
                }
            }

            // Полоса фильтров очереди + компактная кнопка синка (никогда не переносится по буквам!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    DarkChip(
                        label = s.filterAll(state.lines.size),
                        selected = queueFilter == "ALL",
                        onClick = { queueFilter = "ALL" },
                    )
                    DarkChip(
                        label = s.filterRemaining(remainingCount),
                        selected = queueFilter == "REMAINING",
                        onClick = { queueFilter = "REMAINING" },
                    )
                    DarkChip(
                        label = s.filterDone(doneCount),
                        selected = queueFilter == "DONE",
                        onClick = { queueFilter = "DONE" },
                    )
                }
                Surface(
                    onClick = onSync,
                    enabled = !state.isBusy,
                    shape = RoundedCornerShape(8.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, OutlineBorderColor),
                    modifier = Modifier.size(28.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        MinimalVectorIcon(
                            icon = DockIcon.SYNC,
                            color = if (state.isBusy) Color(0xFF94A3B8) else DockBg,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }

            // Основная очередь позиций (занимает ~75% экрана — 4-5 строк видно сразу!)
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (filteredLines.isEmpty()) {
                    item(key = "filtered-empty") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = when (queueFilter) {
                                    "REMAINING" -> s.emptyRemaining
                                    "DONE" -> s.emptyDone
                                    else -> s.emptyDocLines
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF64748B),
                            )
                        }
                    }
                } else {
                    items(filteredLines, key = { it.lineId }) { line ->
                        QueueLineCard(
                            line = line,
                            isSelected = line.lineId == activeLine?.lineId,
                            mediaBaseUrl = state.mdmConfig.apiBaseUrl,
                            onClick = { onSelectLine(line.lineId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StickyActiveLineStrip(
    line: DocumentLineWithProduct?,
    packages: List<PackageEntity>,
    selectedPackage: PackageEntity?,
    seriesOverride: SeriesOverride?,
    isShipping: Boolean,
    usePallets: Boolean,
    activeContainerId: String,
    mediaBaseUrl: String,
    showManualInput: Boolean,
    manualBarcode: String,
    onContainerChanged: (String) -> Unit,
    onToggleManualInput: () -> Unit,
    onManualBarcodeChange: (String) -> Unit,
    onManualBarcodeSubmit: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    onOpenProductDetail: () -> Unit,
    onSelectPackage: (String?) -> Unit,
    onOpenManualSeries: () -> Unit,
    onQuickAdjust: (Double) -> Unit,
    onOpenRecount: () -> Unit,
    onReportShortage: () -> Unit,
    onSync: () -> Unit,
) {
    val s = LocalStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.White),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (usePallets) {
                OutlinedTextField(
                    value = activeContainerId,
                    onValueChange = onContainerChanged,
                    placeholder = { Text(s.palletPlaceholder, fontSize = 12.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { onInputFocusChanged(it.isFocused) },
                )
            }

            if (line == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        s.noLinesYet,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = DockBg,
                    )
                    DarkOutlineButton(
                        onClick = onSync,
                        cornerRadius = 8.dp,
                        modifier = Modifier.height(32.dp),
                    ) { Text(s.refresh, fontSize = 12.sp) }
                }
            } else {
                val progress = when {
                    line.plannedQtyHidden -> if (line.actualQty > 0.0) 1f else 0f
                    line.plannedQty > 0.0 -> (line.actualQty / line.plannedQty).toFloat().coerceIn(0f, 1f)
                    else -> 1f
                }
                val isExtraOrWarn = line.recountRequired || line.conflictState != "NONE"
                val isDone = !line.plannedQtyHidden && line.plannedQty > 0.0 && line.actualQty >= line.plannedQty && !isExtraOrWarn
                val progressColor = when {
                    isExtraOrWarn -> Color(0xFFD97706)
                    isDone -> DockAccent
                    else -> DockBg
                }
                val mult = selectedPackage?.multiplier ?: 1.0
                val showSeriesChip = line.seriesPolicy != "NONE" ||
                    seriesOverride != null ||
                    !line.plannedBatchNumber.isNullOrBlank() ||
                    !line.plannedExpiryDate.isNullOrBlank()

                // Строка 1: миниатюра 42dp (тап = крупное фото) + название/ячейка/счётчик + кнопка клавиатуры
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(Color(0xFFF1F5F9))
                            .clickable(onClick = onOpenProductDetail),
                        contentAlignment = Alignment.Center,
                    ) {
                        AsyncImage(
                            model = "$mediaBaseUrl/media/${line.skuId}/thumb.webp?h=${line.imageHash ?: "0"}",
                            contentDescription = line.productName,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = onOpenProductDetail),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            line.productName,
                            fontSize = 13.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = DockBg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val qtyText = if (line.plannedQtyHidden) {
                            "${fmtQty(line.actualQty)} ${line.baseUnit}"
                        } else {
                            "${fmtQty(line.actualQty)}/${fmtQty(line.plannedQty)} ${line.baseUnit}"
                        }
                        val seriesSuffix = seriesOverride?.batchNumber?.let { " · ★$it" }
                            ?: line.plannedBatchNumber?.let { " · $it" }
                            ?: ""
                        Text(
                            text = buildAnnotatedString {
                                withStyle(SpanStyle(color = Color(0xFF64748B))) {
                                    append("${line.expectedCellCode ?: s.noCellShort} · ")
                                }
                                withStyle(SpanStyle(color = progressColor, fontWeight = FontWeight.ExtraBold)) {
                                    append(qtyText)
                                }
                                if (seriesSuffix.isNotEmpty()) {
                                    withStyle(SpanStyle(color = Color(0xFF0F766E), fontWeight = FontWeight.SemiBold)) {
                                        append(seriesSuffix)
                                    }
                                }
                            },
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        LinearProgressIndicator(
                            progress = { progress },
                            color = progressColor,
                            trackColor = Color(0xFFE2E8F0),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(99.dp)),
                        )
                    }
                    Surface(
                        onClick = onToggleManualInput,
                        shape = RoundedCornerShape(9.dp),
                        color = if (showManualInput) DockBg else Color.White,
                        border = BorderStroke(1.dp, if (showManualInput) DockBg else OutlineBorderColor),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            MinimalVectorIcon(
                                icon = DockIcon.KEYBOARD,
                                color = if (showManualInput) DockAccent else DockBg,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                // Строка 2: компактная панель действий в едином стиле Dark Industrial (#0F172A / 10dp / #10B981)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (packages.size > 1) {
                        val curIdx = packages.indexOfFirst { it.packageId == selectedPackage?.packageId }.coerceAtLeast(0)
                        val curPkg = packages[curIdx]
                        DarkOutlineButton(
                            onClick = {
                                val nextPkg = packages[(curIdx + 1) % packages.size]
                                onSelectPackage(nextPkg.packageId)
                            },
                            cornerRadius = 8.dp,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier.height(34.dp),
                        ) {
                            Text(
                                curPkg.name,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    if (showSeriesChip) {
                        DarkOutlineButton(
                            onClick = onOpenManualSeries,
                            cornerRadius = 8.dp,
                            borderColor = if (seriesOverride != null) Color(0xFFF59E0B) else OutlineBorderColor,
                            contentColor = if (seriesOverride != null) Color(0xFF92400E) else DockBg,
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier.height(34.dp),
                        ) {
                            Text(s.seriesChip, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    DarkOutlineButton(
                        onClick = { onQuickAdjust(-1.0) },
                        enabled = line.actualQty > 0.0,
                        cornerRadius = 9.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier.height(34.dp),
                    ) {
                        Text("−${fmtQty(mult)}", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    DarkPrimaryButton(
                        onClick = { onQuickAdjust(1.0) },
                        cornerRadius = 9.dp,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(34.dp),
                    ) {
                        Text(
                            text = buildAnnotatedString {
                                withStyle(SpanStyle(color = DockAccent, fontWeight = FontWeight.ExtraBold)) {
                                    append("+")
                                }
                                append("${fmtQty(mult)} ${line.baseUnit}")
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                        )
                    }
                    if (line.recountRequired) {
                        DarkOutlineButton(
                            onClick = onOpenRecount,
                            cornerRadius = 9.dp,
                            borderColor = Color(0xFFF59E0B),
                            contentColor = Color(0xFFB45309),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier.height(34.dp),
                        ) { Text(s.recountShort, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                    } else if (isShipping && !line.plannedQtyHidden && line.actualQty < line.plannedQty) {
                        DarkOutlineButton(
                            onClick = onReportShortage,
                            cornerRadius = 9.dp,
                            borderColor = Color(0xFFF59E0B),
                            contentColor = Color(0xFFB45309),
                            contentPadding = PaddingValues(horizontal = 8.dp),
                            modifier = Modifier.height(34.dp),
                        ) { Text(s.shortageShort, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                    }
                }
            }

            // Строка 3 (раскрываемая): ручной ввод ШК/артикула + кнопка OK в стиле «Начать смену»
            if (showManualInput) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = manualBarcode,
                        onValueChange = onManualBarcodeChange,
                        placeholder = { Text(s.manualBarcodePlaceholder, fontSize = 12.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onManualBarcodeSubmit() }),
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    DarkPrimaryButton(
                        onClick = onManualBarcodeSubmit,
                        cornerRadius = 10.dp,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        modifier = Modifier.height(48.dp),
                    ) {
                        Text(s.ok, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }
        HorizontalDivider(thickness = 1.5.dp, color = DockBg)
    }
}

@Composable
private fun ProductDetailDialog(
    line: DocumentLineWithProduct,
    packages: List<PackageEntity>,
    selectedPackage: PackageEntity?,
    seriesOverride: SeriesOverride?,
    mediaBaseUrl: String,
    onSelectPackage: (String?) -> Unit,
    onOpenManualSeries: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalStrings.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                line.productName,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF1F5F9)),
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncImage(
                        model = "$mediaBaseUrl/media/${line.skuId}/thumb.webp?h=${line.imageHash ?: "0"}",
                        contentDescription = line.productName,
                        modifier = Modifier.size(140.dp),
                    )
                }
                Text(
                    "${s.artPrefix}${line.article}" + (line.characteristicName?.let { " • $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF475569),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(shape = RoundedCornerShape(6.dp), color = DockBg) {
                        Text(
                            s.cellLabel(line.expectedCellCode ?: s.cellUnassigned),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Text(
                        if (line.plannedQtyHidden) "${fmtQty(line.actualQty)} ${line.baseUnit}"
                        else "${fmtQty(line.actualQty)} / ${fmtQty(line.plannedQty)} ${line.baseUnit}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = DockBg,
                    )
                }
                if (packages.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        packages.forEach { pkg ->
                            DarkChip(
                                label = pkg.name,
                                selected = pkg.packageId == selectedPackage?.packageId,
                                onClick = { onSelectPackage(pkg.packageId) },
                            )
                        }
                    }
                }
                val seriesInfo = when {
                    seriesOverride != null -> s.selectedSeriesInfo(seriesOverride.batchNumber ?: "—", seriesOverride.expiryDateIso)
                    !line.plannedBatchNumber.isNullOrBlank() -> s.plannedSeriesInfo(line.plannedBatchNumber, line.plannedExpiryDate)
                    line.seriesPolicy != "NONE" -> s.requiredSeriesInfo(line.seriesPolicy)
                    else -> s.noSeriesTracking
                }
                Text(seriesInfo.trim(), style = MaterialTheme.typography.labelSmall, color = Color(0xFF475569))
                if (line.seriesSummary.isNotBlank()) {
                    Text(
                        s.acceptedBySeries(line.seriesSummary),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF047857),
                    )
                }
                DarkOutlineButton(
                    onClick = onOpenManualSeries,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp),
                ) { Text(s.editCreateSeriesBtn, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            DarkPrimaryButton(
                onClick = onDismiss,
                modifier = Modifier.height(38.dp),
            ) { Text(s.close) }
        },
    )
}

@Composable
private fun QueueLineCard(
    line: DocumentLineWithProduct,
    isSelected: Boolean,
    mediaBaseUrl: String,
    onClick: () -> Unit,
) {
    val s = LocalStrings.current
    val progress = when {
        line.plannedQtyHidden -> if (line.actualQty > 0.0) 1f else 0f
        line.plannedQty > 0.0 -> (line.actualQty / line.plannedQty).toFloat().coerceIn(0f, 1f)
        else -> 1f
    }
    val hasConflict = line.recountRequired || line.conflictState != "NONE"
    val isDone = !line.plannedQtyHidden && line.plannedQty > 0.0 && line.actualQty >= line.plannedQty && !hasConflict
    val accentColor = when {
        hasConflict -> Color(0xFFD97706)
        isDone -> DockAccent
        else -> DockBg
    }
    val borderColor = when {
        isSelected -> DockBg
        hasConflict -> Color(0xFFF59E0B)
        isDone -> Color(0xFF86EFAC)
        else -> Color(0xFFE2E8F0)
    }

    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(if (isSelected) 1.6.dp else 1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = "$mediaBaseUrl/media/${line.skuId}/thumb.webp?h=${line.imageHash ?: "0"}",
                contentDescription = line.productName,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0xFFF1F5F9)),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    line.productName,
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = DockBg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        (line.expectedCellCode ?: s.noCellFull) +
                            (line.plannedBatchNumber?.let { " · $it" } ?: "") +
                            (line.characteristicName?.let { " · $it" } ?: ""),
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        color = Color(0xFF64748B),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (line.recountRequired) {
                        Surface(shape = RoundedCornerShape(4.dp), color = Color(0xFFFEF3C7)) {
                            Text(
                                s.conflictRecount,
                                color = Color(0xFFB45309),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    } else if (line.conflictState != "NONE") {
                        Surface(shape = RoundedCornerShape(4.dp), color = Color(0xFFFEF3C7)) {
                            Text(
                                s.formatConflict(line.conflictState),
                                color = Color(0xFFB45309),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    color = accentColor,
                    trackColor = Color(0xFFE2E8F0),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(99.dp)),
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    if (line.plannedQtyHidden) fmtQty(line.actualQty)
                    else "${fmtQty(line.actualQty)}/${fmtQty(line.plannedQty)}",
                    fontSize = 12.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = accentColor,
                )
                Text(
                    line.baseUnit,
                    fontSize = 10.sp,
                    lineHeight = 11.sp,
                    color = Color(0xFF64748B),
                )
            }
        }
    }
}

private fun fmtQty(v: Double): String {
    val rounded = kotlin.math.round(v * 1000.0) / 1000.0
    return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else rounded.toString()
}

@Composable
private fun ScanResultCard(banner: LastScanBanner, mediaBaseUrl: String) {
    val containerColor = when {
        banner.isError -> Color(0xFFFFEBEE)
        banner.isWarning -> Color(0xFFFFF8E1)
        else -> Color(0xFFE8F5E9)
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (banner.skuId != null) {
                AsyncImage(
                    model = "$mediaBaseUrl/media/${banner.skuId}/thumb.webp",
                    contentDescription = banner.productName,
                    modifier = Modifier.size(44.dp),
                )
                Spacer(Modifier.width(10.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    banner.productName ?: banner.barcode,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(banner.statusText, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
