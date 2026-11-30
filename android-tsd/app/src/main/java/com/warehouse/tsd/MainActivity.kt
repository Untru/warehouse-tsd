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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import com.warehouse.tsd.core.database.PackageEntity
import com.warehouse.tsd.feature.receiving.SeriesOverride
import java.time.LocalDate
import androidx.compose.runtime.Composable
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
import kotlinx.coroutines.launch

private val WarehouseColorScheme = lightColorScheme(
    primary = Color(0xFF1D4ED8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF0F172A),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFF0F766E),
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
                var showCameraScanner by remember { mutableStateOf(false) }
                var showLogsDialog by remember { mutableStateOf(false) }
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

                if (showLogsDialog) {
                    val lines = remember(logsRefreshTick, state.lastScan, state.syncStatusText) {
                        RingLogger.recentLines(120)
                    }
                    AlertDialog(
                        onDismissRequest = { showLogsDialog = false },
                        title = { Text("Логи ТСД (${lines.size})") },
                        text = {
                            Column(
                                modifier = Modifier
                                    .height(340.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (lines.isEmpty()) {
                                    Text("Событий пока нет", style = MaterialTheme.typography.bodySmall)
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
                            Button(onClick = {
                                viewModel.sendDiagnosticLogs()
                                showLogsDialog = false
                            }) { Text("Отправить в BFF") }
                        },
                        dismissButton = {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { logsRefreshTick++ }) { Text("↻") }
                                TextButton(onClick = { showLogsDialog = false }) { Text("Закрыть") }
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
                            onCheckOta = { viewModel.checkForOtaUpdate(manual = true) },
                            onInstallOta = viewModel::downloadAndInstallOta,
                            onInputFocusChanged = viewModel::setManualInputFocused,
                        )
                        state.freeOps.isOpen -> FreeOpsScreen(
                            state = state.freeOps,
                            pendingOutboxCount = state.pendingOutboxCount,
                            onBack = viewModel::closeFreeOps,
                            onOpenCamera = openCamera,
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
                    "Доступно обновление по сети: v${upd.versionName} (build ${upd.versionCode})",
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
                Button(
                    onClick = onInstallOta,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                ) {
                    Text(if (otaState.downloadedApkPath != null) "Установить v${upd.versionName}" else "Скачать и обновить по Wi-Fi")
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
    onCheckOta: () -> Unit,
    onInstallOta: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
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
        // Тёмная шапка, чтобы системные часы/батарея были чётко видны и на 4" экране ТСД
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.primaryContainer)
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text(
                "Склад ТСД v${BuildConfig.VERSION_NAME} — Вход",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Отсканируйте бейдж (Urovo/Zebra/HID) или введите вручную",
                color = Color(0xFFCBD5E1),
                style = MaterialTheme.typography.bodySmall,
            )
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
                label = { Text("Код бейджа") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onInputFocusChanged(it.isFocused) },
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = { pin = it },
                label = { Text("PIN-код") },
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
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { onLogin(badge, pin) },
                    enabled = !isBusy,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp),
                ) {
                    Text(if (isBusy) "Подключение..." else "Начать смену")
                }
                OutlinedButton(
                    onClick = onOpenCamera,
                    modifier = Modifier.height(52.dp),
                ) {
                    Text("Камера")
                }
            }
            Spacer(Modifier.height(8.dp))
            if (!config.isManagedByMdm) {
                TextButton(onClick = { showSettings = !showSettings }) {
                    Text(if (showSettings) "Скрыть настройки сервера ▲" else "Настройки сервера / сканера ▼")
                }
                if (showSettings) {
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("URL сервера (http://IP:8080/api/v1)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = devToken,
                        onValueChange = { devToken = it },
                        label = { Text("X-Device-Token") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("Режим сканера:", style = MaterialTheme.typography.labelSmall, color = Color(0xFF475569))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ScannerInputMode.entries.forEach { mode ->
                            OutlinedButton(onClick = { inputMode = mode }) {
                                Text(if (mode == inputMode) "✓ ${mode.name}" else mode.name)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Пресет интента ТСД (авто-приём включён для всех):", style = MaterialTheme.typography.labelSmall, color = Color(0xFF475569))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedButton(onClick = {
                            intentAction = "android.intent.ACTION_DECODE_DATA"
                            dataExtra = "barcode_string"
                            inputMode = ScannerInputMode.BROADCAST
                        }) { Text("Urovo") }
                        OutlinedButton(onClick = {
                            intentAction = "com.symbol.datawedge.api.RESULT_ACTION"
                            dataExtra = "com.symbol.datawedge.data_string"
                            inputMode = ScannerInputMode.BROADCAST
                        }) { Text("Zebra") }
                        OutlinedButton(onClick = {
                            intentAction = "com.honeywell.decode.intent.action.EDIT_DATA"
                            dataExtra = "data"
                            inputMode = ScannerInputMode.BROADCAST
                        }) { Text("Honeywell") }
                        OutlinedButton(onClick = {
                            intentAction = "nlscan.action.SCANNER_RESULT"
                            dataExtra = "SCAN_BARCODE1"
                            inputMode = ScannerInputMode.BROADCAST
                        }) { Text("Newland") }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = intentAction,
                        onValueChange = { intentAction = it },
                        label = { Text("Broadcast Intent Action") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = dataExtra,
                        onValueChange = { dataExtra = it },
                        label = { Text("Extra-ключ штрихкода") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    if (!scannedBadge.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "✓ Последний принятый скан: $scannedBadge",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFF047857),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            onSaveSettings(serverUrl, devToken, inputMode, intentAction, dataExtra)
                            showSettings = false
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Text("Сохранить настройки")
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onCheckOta,
                        enabled = !otaState.isChecking && otaState.downloadProgress == null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                    ) {
                        Text(
                            if (otaState.isChecking) "Проверка..."
                            else "Проверить обновление (v${BuildConfig.VERSION_NAME})"
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DocumentListScreen(
    state: ReceivingUiState,
    onSync: () -> Unit,
    onOpenLogs: () -> Unit,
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
    var showMoreMenu by remember { mutableStateOf(false) }

    if (showMoreMenu) {
        ModalBottomSheet(
            onDismissRequest = { showMoreMenu = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color.White,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "Дополнительные функции",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF0F172A),
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                BottomMenuRow(
                    title = "Перемещение между ячейками",
                    subtitle = "Переложить товар из одной ячейки в другую",
                    onClick = {
                        showMoreMenu = false
                        onOpenTool("TRANSFER")
                    },
                )
                BottomMenuRow(
                    title = "Проверить обновление (v${BuildConfig.VERSION_NAME})",
                    subtitle = "Загрузить новую версию приложения по Wi-Fi",
                    onClick = {
                        showMoreMenu = false
                        onCheckOta()
                    },
                )
                BottomMenuRow(
                    title = "Логи ТСД",
                    subtitle = "Просмотр сканов, интентов и отправка на сервер",
                    onClick = {
                        showMoreMenu = false
                        onOpenLogs()
                    },
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                BottomMenuRow(
                    title = "Выйти со смены",
                    subtitle = state.session?.displayName.orEmpty(),
                    titleColor = Color(0xFFB91C1C),
                    onClick = {
                        showMoreMenu = false
                        onLogout()
                    },
                )
                Spacer(Modifier.height(12.dp))
            }
        }
    }
    if (state.activeToolModal == "LOOKUP") {
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onOpenTool(null) },
            title = { Text("Инфо-экран (Lookup)") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        label = { Text("ШК товара или ячейка") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    if (!state.toolResultText.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(state.toolResultText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { Button(onClick = { onRunLookup(code) }) { Text("Найти") } },
            dismissButton = { TextButton(onClick = { onOpenTool(null) }) { Text("Закрыть") } },
        )
    }

    if (state.activeToolModal == "TRANSFER") {
        var fromCell by remember { mutableStateOf("A-01-02-01") }
        var toCell by remember { mutableStateOf("B-03-01-04") }
        var bc by remember { mutableStateOf("4607001234567") }
        var qty by remember { mutableStateOf("5") }
        AlertDialog(
            onDismissRequest = { onOpenTool(null) },
            title = { Text("Перемещение между ячейками") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(value = fromCell, onValueChange = { fromCell = it }, label = { Text("Откуда") }, singleLine = true, modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) })
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = bc, onValueChange = { bc = it }, label = { Text("ШК / артикул") }, singleLine = true, modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) })
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = toCell, onValueChange = { toCell = it }, label = { Text("Куда") }, singleLine = true, modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) })
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(value = qty, onValueChange = { qty = it }, label = { Text("Кол-во") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) })
                    if (!state.toolResultText.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(state.toolResultText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { Button(onClick = { onRunTransfer(fromCell, toCell, bc, qty.toDoubleOrNull() ?: 1.0) }) { Text("Переместить") } },
            dismissButton = { TextButton(onClick = { onOpenTool(null) }) { Text("Закрыть") } },
        )
    }

    Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Задания склада",
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            state.session?.displayName.orEmpty() +
                                if (state.pendingOutboxCount > 0) " • Outbox: ${state.pendingOutboxCount}" else "",
                            color = if (state.pendingOutboxCount > 0) Color(0xFFFDE68A) else Color(0xFFCBD5E1),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    OutlinedButton(
                        onClick = onSync,
                        enabled = !state.isBusy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                    ) { Text(if (state.isBusy) "..." else "↻ Синк") }
                }
                if (!state.syncStatusText.isNullOrBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        state.syncStatusText,
                        color = Color(0xFF93C5FD),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                NavigationBarItem(
                    selected = true,
                    onClick = { },
                    icon = { Text("📋", style = MaterialTheme.typography.titleMedium) },
                    label = { Text("Задания", maxLines = 1) },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = onOpenFreeOps,
                    icon = { Text("⚡", style = MaterialTheme.typography.titleMedium) },
                    label = { Text("Свободные", maxLines = 1) },
                )
                NavigationBarItem(
                    selected = false,
                    onClick = { onOpenTool("LOOKUP") },
                    icon = { Text("🔍", style = MaterialTheme.typography.titleMedium) },
                    label = { Text("Инфо", maxLines = 1) },
                )
                NavigationBarItem(
                    selected = showMoreMenu,
                    onClick = { showMoreMenu = true },
                    icon = { Text("☰", style = MaterialTheme.typography.titleMedium) },
                    label = { Text("Меню", maxLines = 1) },
                )
            }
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
                Text("Нет активных заданий", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Нажмите «Обновить задания», чтобы загрузить накладные с сервера",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                Button(onClick = onSync, enabled = !state.isBusy) {
                    Text(if (state.isBusy) "Загрузка..." else "Обновить задания")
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
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val titlePrefix = when (doc.docType) {
                    "SHIPPING" -> "Отгрузка"
                    "INVENTORY" -> if (doc.blindCount) "Инвентаризация (BLIND)" else "Инвентаризация"
                    else -> "Приёмка"
                }
                val statusLabel = when (doc.status) {
                    "COMPLETED_OFFLINE" -> "НА ТСД (ждёт сети)"
                    "COMPLETED" -> "ЗАВЕРШЕНО"
                    "IN_PROGRESS" -> "В РАБОТЕ"
                    else -> doc.status
                }
                val statusColor = when (doc.status) {
                    "COMPLETED_OFFLINE" -> Color(0xFFB45309)
                    "COMPLETED" -> Color(0xFF047857)
                    else -> MaterialTheme.colorScheme.primary
                }
                Text("$titlePrefix ${doc.docNumber}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(statusLabel, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = statusColor)
            }
            Text("Поставщик: ${doc.counterpartyName ?: "—"}", style = MaterialTheme.typography.bodySmall)
            if (doc.activeOperatorsCsv.isNotBlank()) {
                Text("Участники: ${doc.activeOperatorsCsv}", style = MaterialTheme.typography.bodySmall)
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
    onSelectType: (String) -> Unit,
    onUpdateFields: (section: String, reason: String, comment: String) -> Unit,
    onSubmitBarcode: (String) -> Unit,
    onAdjustQty: (index: Int, delta: Double) -> Unit,
    onRemoveItem: (index: Int) -> Unit,
    onSaveOffline: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
    var manualQuery by remember { mutableStateOf("") }
    var section by remember(state.sectionCode) { mutableStateOf(state.sectionCode) }
    var reason by remember(state.reason) { mutableStateOf(state.reason) }
    var comment by remember(state.comment) { mutableStateOf(state.comment) }

    val typeLabels = listOf(
        "WRITE_OFF" to "Списание",
        "STOCK_IN" to "Оприход.",
        "MIS_SORT" to "Пересорт",
        "ADHOC_COUNT" to "Пересчёт",
    )
    val reasonPresets = when (state.opType) {
        "WRITE_OFF" -> listOf("Бой / брак", "Просрочка", "Порча упаковки")
        "STOCK_IN" -> listOf("Излишек на полке", "Возврат в зал")
        "MIS_SORT" -> listOf("Пересорт по цвету", "Пересорт по артикулу")
        else -> listOf("Выборочная проверка", "Контроль полки")
    }

    Scaffold(
        containerColor = Color(0xFFF1F5F9),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onBack,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                    ) { Text("←") }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp)
                    ) {
                        Text(
                            "Свободные операции",
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "Работает без сети • Outbox: $pendingOutboxCount",
                            color = if (pendingOutboxCount > 0) Color(0xFFFDE68A) else Color(0xFF86EFAC),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenCamera,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                    ) { Text("Камера") }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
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
                            val selected = state.opType == code
                            if (selected) {
                                Button(onClick = { onSelectType(code) }) { Text("✓ $label") }
                            } else {
                                OutlinedButton(onClick = { onSelectType(code) }) { Text(label) }
                            }
                        }
                    }
                }

                item(key = "op-meta") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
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
                                label = { Text("Участок / полка / ячейка (опц.)") },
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
                                    OutlinedButton(onClick = {
                                        reason = preset
                                        onUpdateFields(section, reason, comment)
                                    }) { Text(preset, style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                            OutlinedTextField(
                                value = reason,
                                onValueChange = {
                                    reason = it
                                    onUpdateFields(section, reason, comment)
                                },
                                label = { Text("Причина / комментарий") },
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
                            label = { Text("Скан или поиск (ШК / артикул / название)") },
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
                        Button(
                            onClick = {
                                if (manualQuery.isNotBlank()) {
                                    onSubmitBarcode(manualQuery)
                                    manualQuery = ""
                                }
                            },
                            modifier = Modifier.height(52.dp),
                        ) { Text("OK") }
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
                        "ПОЗИЦИИ В ЧЕРНОВИКЕ (${state.draftItems.size})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF475569),
                    )
                }

                if (state.draftItems.isEmpty()) {
                    item(key = "draft-empty") {
                        Text(
                            "Отсканируйте товар кнопкой сканера или введите ШК/название выше.",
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
                                            (item.batchNumber?.let { " • сер: $it" } ?: ""),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFF475569),
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    OutlinedButton(onClick = { onAdjustQty(idx, -1.0) }) { Text("-1") }
                                    OutlinedButton(onClick = { onAdjustQty(idx, 1.0) }) { Text("+1") }
                                    TextButton(onClick = { onRemoveItem(idx) }) { Text("✕", color = Color(0xFFB91C1C)) }
                                }
                            }
                        }
                    }
                }

                if (state.savedHistory.isNotEmpty()) {
                    item(key = "history-header") {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "СОХРАНЁННЫЕ ЧЕРНОВИКИ НА ТСД (${state.savedHistory.size})",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF475569),
                        )
                    }
                    items(state.savedHistory, key = { it.opId }) { h ->
                        val tName = typeLabels.firstOrNull { it.first == h.opType }?.second ?: h.opType
                        val statusTxt = when (h.syncStatus) {
                            "SYNCED" -> "✓ Отправлено (${h.serverDraftId ?: "OK"})"
                            "REJECTED" -> "✕ Отклонено: ${h.lastError ?: ""}"
                            else -> "⏳ Ждёт сети (в очереди)"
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

            Button(
                onClick = onSaveOffline,
                enabled = state.draftItems.isNotEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
            ) {
                Text("Сохранить черновик (${state.draftItems.size} поз.)")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReceivingScreen(
    state: ReceivingUiState,
    onBack: () -> Unit,
    onSync: () -> Unit,
    onOpenCamera: () -> Unit,
    onOpenLogs: () -> Unit,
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
    val doc = state.activeDocument ?: return
    val activeLine = state.activeLine
    val activePkg = state.activePackage
    var manualBarcode by remember { mutableStateOf("") }
    var discrepancyComment by remember { mutableStateOf("") }
    var showDocMenu by remember { mutableStateOf(false) }

    val finishActionLabel = when (doc.docType) {
        "SHIPPING" -> "Завершить отгрузку"
        "INVENTORY" -> "Завершить пересчёт"
        else -> "Завершить приёмку"
    }

    if (showDocMenu) {
        ModalBottomSheet(
            onDismissRequest = { showDocMenu = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color.White,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    "Меню • ${doc.docNumber}",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF0F172A),
                    modifier = Modifier.padding(bottom = 4.dp),
                )
                if (doc.status != "COMPLETED") {
                    BottomMenuRow(
                        title = finishActionLabel,
                        subtitle = "Проверить расхождения и закрыть задание (работает и оффлайн)",
                        titleColor = Color(0xFF1D4ED8),
                        onClick = {
                            showDocMenu = false
                            onComplete(false, "")
                        },
                    )
                }
                if (activeLine != null) {
                    BottomMenuRow(
                        title = "Печать этикетки товара",
                        subtitle = "${activeLine.productName} (${activeLine.article})",
                        onClick = {
                            showDocMenu = false
                            onPrintProductZpl(activeLine)
                        },
                    )
                }
                if (doc.usePallets) {
                    BottomMenuRow(
                        title = "Печать этикетки палеты",
                        subtitle = state.activeContainerId.ifBlank { "Текущая палета / тара" },
                        onClick = {
                            showDocMenu = false
                            onPrintPalletZpl()
                        },
                    )
                }
                BottomMenuRow(
                    title = "Синхронизировать с сервером",
                    subtitle = "Обновить строки и отправить Outbox (${state.pendingOutboxCount})",
                    onClick = {
                        showDocMenu = false
                        onSync()
                    },
                )
                BottomMenuRow(
                    title = "Сканировать камерой",
                    subtitle = "Резервный сканер штрихкодов через камеру",
                    onClick = {
                        showDocMenu = false
                        onOpenCamera()
                    },
                )
                BottomMenuRow(
                    title = "Логи ТСД",
                    subtitle = "Просмотр последних сканов и отправка на сервер",
                    onClick = {
                        showDocMenu = false
                        onOpenLogs()
                    },
                )
                Spacer(Modifier.height(12.dp))
            }
        }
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
            title = { Text("Серия / партия товара") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(activeLine.productName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    if (!activeLine.plannedBatchNumber.isNullOrBlank() || !activeLine.plannedExpiryDate.isNullOrBlank()) {
                        OutlinedButton(
                            onClick = {
                                batch = activeLine.plannedBatchNumber.orEmpty()
                                expiry = activeLine.plannedExpiryDate.orEmpty()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Взять плановую: ${activeLine.plannedBatchNumber ?: "—"} / ${activeLine.plannedExpiryDate ?: "—"}")
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val today = LocalDate.now()
                            batch = "SER-${today.toString().replace("-", "")}"
                            expiry = today.plusMonths(12).toString()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("+ Создать новую серию (автономер)")
                    }
                    OutlinedTextField(
                        value = batch,
                        onValueChange = { batch = it },
                        label = { Text("Номер партии / серии") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    OutlinedTextField(
                        value = expiry,
                        onValueChange = { expiry = it },
                        label = { Text("Срок годности (ГГГГ-ММ-ДД)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                }
            },
            confirmButton = {
                Button(onClick = { onApplyManualSeries(batch, expiry) }) { Text("Применить") }
            },
            dismissButton = {
                TextButton(onClick = onDismissManualSeries) { Text("Отмена") }
            },
        )
    }

    state.phase4Overlay.recountPrompt?.let { rp ->
        var recountInput by remember(rp) { mutableStateOf(rp.currentActual.toString()) }
        AlertDialog(
            onDismissRequest = onDismissRecount,
            title = { Text("Контрольный пересчёт (Recount)") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(rp.productName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = recountInput,
                        onValueChange = { recountInput = it },
                        label = { Text("Фактическое количество") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                }
            },
            confirmButton = {
                Button(onClick = { recountInput.toDoubleOrNull()?.let(onConfirmRecount) }) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRecount) { Text("Отмена") }
            },
        )
    }

    state.phase4Overlay.zplPreviewText?.let { zplText ->
        AlertDialog(
            onDismissRequest = onDismissZpl,
            title = { Text(state.phase4Overlay.zplPreviewTitle ?: "Этикетка ZPL") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(zplText, style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = {
                Button(onClick = onDismissZpl) { Text("Готово") }
            },
        )
    }

    state.pendingSeriesPrompt?.let { prompt ->
        val today = remember { LocalDate.now() }
        var batch by remember(prompt) { mutableStateOf(prompt.parsed.batchNumber ?: "SER-${today.toString().replace("-", "")}") }
        var expiry by remember(prompt) { mutableStateOf(prompt.parsed.expiryDateIso ?: today.plusMonths(12).toString()) }
        AlertDialog(
            onDismissRequest = onCancelSeries,
            title = { Text("Серия не задана — создайте или введите") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(prompt.lookup.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    OutlinedButton(
                        onClick = {
                            batch = "SER-${today.toString().replace("-", "")}"
                            expiry = today.plusMonths(12).toString()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("+ Сгенерировать новую серию")
                    }
                    OutlinedTextField(
                        value = batch,
                        onValueChange = { batch = it },
                        label = { Text("Номер партии") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    OutlinedTextField(
                        value = expiry,
                        onValueChange = { expiry = it },
                        label = { Text("Срок годности (ГГГГ-ММ-ДД)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                }
            },
            confirmButton = {
                Button(onClick = { onConfirmSeries(batch, expiry) }) { Text("Принять с этой серией") }
            },
            dismissButton = {
                TextButton(onClick = onCancelSeries) { Text("Отмена") }
            },
        )
    }

    state.completionWarning?.let { warn ->
        AlertDialog(
            onDismissRequest = onDismissDiscrepancies,
            title = {
                Text(
                    if (warn.staleParticipants.isNotEmpty()) "Участники оффлайн"
                    else "Расхождения в приёмке"
                )
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    warn.staleParticipants.forEach { p ->
                        Text(
                            "• ${p.displayName} не был в сети ${p.offlineSeconds} сек",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    warn.discrepancies.forEach { d ->
                        Text(
                            "• ${d.productName}: факт ${d.actualQty} / план ${d.plannedQty} (${d.conflictState})",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = discrepancyComment,
                        onValueChange = { discrepancyComment = it },
                        label = { Text("Комментарий") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                }
            },
            confirmButton = {
                Button(onClick = { onComplete(true, discrepancyComment) }) {
                    Text("Подтвердить и закрыть")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDiscrepancies) { Text("Отмена") }
            },
        )
    }

    Scaffold(
        containerColor = Color(0xFFF1F5F9),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onBack,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                    ) { Text("←") }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp),
                    ) {
                        val headerPrefix = when (doc.docType) {
                            "SHIPPING" -> "Отгрузка"
                            "INVENTORY" -> "Инвентаризация"
                            else -> "Приёмка"
                        }
                        Text(
                            "$headerPrefix • ${doc.docNumber}",
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${doc.activeOperatorsCsv.ifBlank { state.session?.displayName.orEmpty() }} • Outbox: ${state.pendingOutboxCount}",
                            color = if (state.pendingOutboxCount > 0) Color(0xFFFDE68A) else Color(0xFF86EFAC),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenCamera,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                    ) {
                        Text("Камера")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Закреплённая всплывалка результата последнего скана (всегда видна на 4" экране!)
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
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = bg),
                    border = BorderStroke(1.5.dp, borderCol),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = prefix + (banner.productName ?: "ШК: ${banner.barcode}"),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = titleCol,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = banner.statusText,
                                style = MaterialTheme.typography.bodySmall,
                                color = titleCol,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = onDismissLastScan) {
                            Text("✕", color = titleCol, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            val remainingCount = state.lines.count { !it.plannedQtyHidden && it.actualQty < it.plannedQty }

            // Единый LazyColumn гарантирует, что на 4" экране (Urovo DT40) при открытой клавиатуре
            // любое поле ввода (Палета, ШК) поднимается над клавиатурой и вся карточка прокручивается.
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (doc.usePallets) {
                    item(key = "pallet-strip") {
                        OutlinedTextField(
                            value = state.activeContainerId,
                            onValueChange = onContainerChanged,
                            label = { Text("Палета / тара (напр. PALLET-01)") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { onInputFocusChanged(it.isFocused) },
                        )
                    }
                }

                item(key = "hero-card") {
                    if (activeLine != null) {
                        HeroActiveLineCard(
                            line = activeLine,
                            packages = state.activeSelection.availablePackages,
                            selectedPackage = activePkg,
                            seriesOverride = state.activeSelection.seriesOverride,
                            isShipping = doc.docType == "SHIPPING",
                            mediaBaseUrl = state.mdmConfig.apiBaseUrl,
                            onSelectPackage = onSelectPackage,
                            onOpenManualSeries = onOpenManualSeries,
                            onQuickAdjust = onQuickAdjust,
                            onOpenRecount = { onOpenRecount(activeLine) },
                            onReportShortage = { onReportShortage(activeLine.lineId) },
                        )
                    } else {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = Color.White),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("В документе пока нет строк", fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(6.dp))
                                OutlinedButton(onClick = onSync) { Text("Обновить с сервера") }
                            }
                        }
                    }
                }

                item(key = "manual-barcode-row") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = manualBarcode,
                            onValueChange = { manualBarcode = it },
                            label = { Text("Скан или ШК / артикул вручную") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (manualBarcode.isNotBlank()) {
                                        onManualBarcodeSubmit(manualBarcode, null)
                                        manualBarcode = ""
                                    }
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .onFocusChanged { onInputFocusChanged(it.isFocused) },
                        )
                        Spacer(Modifier.width(6.dp))
                        Button(
                            onClick = {
                                if (manualBarcode.isNotBlank()) {
                                    onManualBarcodeSubmit(manualBarcode, null)
                                    manualBarcode = ""
                                }
                            },
                            modifier = Modifier.height(52.dp),
                        ) { Text("OK") }
                    }
                }

                item(key = "queue-header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "ОЧЕРЕДЬ • ПОЗИЦИЙ (${state.lines.size}, осталось $remainingCount)",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF475569),
                        )
                        TextButton(onClick = onSync, enabled = !state.isBusy) {
                            Text("↻ Синк", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                items(state.lines, key = { it.lineId }) { line ->
                    QueueLineCard(
                        line = line,
                        isSelected = line.lineId == activeLine?.lineId,
                        mediaBaseUrl = state.mdmConfig.apiBaseUrl,
                        onClick = { onSelectLine(line.lineId) },
                    )
                }
            }

            // Нижняя панель действий: Завершить приёмку + выдвижное Меню (печать, синк, логи, камера)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { onComplete(false, "") },
                    enabled = !state.isBusy && doc.status != "COMPLETED",
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    Text(
                        if (doc.status == "COMPLETED") "Завершено" else finishActionLabel,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = { showDocMenu = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.height(48.dp),
                ) {
                    Text("☰ Меню", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun BottomMenuRow(
    title: String,
    subtitle: String? = null,
    titleColor: Color = Color(0xFF0F172A),
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        color = Color(0xFFF8FAFC),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = titleColor)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF64748B),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HeroActiveLineCard(
    line: DocumentLineWithProduct,
    packages: List<PackageEntity>,
    selectedPackage: PackageEntity?,
    seriesOverride: SeriesOverride?,
    isShipping: Boolean,
    mediaBaseUrl: String,
    onSelectPackage: (String?) -> Unit,
    onOpenManualSeries: () -> Unit,
    onQuickAdjust: (Double) -> Unit,
    onOpenRecount: () -> Unit,
    onReportShortage: () -> Unit,
) {
    val progress = when {
        line.plannedQtyHidden -> if (line.actualQty > 0.0) 1f else 0f
        line.plannedQty > 0.0 -> (line.actualQty / line.plannedQty).toFloat().coerceIn(0f, 1f)
        else -> 1f
    }
    val pct = (progress * 100).toInt()
    val progressColor = when {
        line.recountRequired || line.conflictState != "NONE" -> Color(0xFFD97706)
        !line.plannedQtyHidden && line.plannedQty > 0.0 && line.actualQty >= line.plannedQty -> Color(0xFF15803D)
        else -> Color(0xFF1D4ED8)
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .size(92.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF1F5F9)),
                    contentAlignment = Alignment.Center,
                ) {
                    AsyncImage(
                        model = "$mediaBaseUrl/media/${line.skuId}/thumb.webp?h=${line.imageHash ?: "0"}",
                        contentDescription = line.productName,
                        modifier = Modifier.size(86.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        line.productName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "Арт: ${line.article}" + (line.characteristicName?.let { " • $it" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF475569),
                    )
                    // Плашка целевой ячейки (как в Концепте #03)
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0F172A))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "Ячейка ${line.expectedCellCode ?: "не указана"}",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            // Интерактивные чипы упаковок (product_packages)
            if (packages.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    packages.forEach { pkg ->
                        val isActive = pkg.packageId == selectedPackage?.packageId
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isActive) Color(0xFF1D4ED8) else Color(0xFFE2E8F0),
                            modifier = Modifier.clickable { onSelectPackage(pkg.packageId) },
                        ) {
                            Text(
                                pkg.name,
                                color = if (isActive) Color.White else Color(0xFF0F172A),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }

            // Блок учёта серий: плановая из 1С / созданная вручную / выбор
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val (seriesLabel, seriesBg, seriesInk) = when {
                    seriesOverride != null -> Triple(
                        "★ Серия: ${seriesOverride.batchNumber ?: "—"} ${seriesOverride.expiryDateIso?.let { "до $it" } ?: ""}",
                        Color(0xFFFEF3C7),
                        Color(0xFF92400E),
                    )
                    !line.plannedBatchNumber.isNullOrBlank() || !line.plannedExpiryDate.isNullOrBlank() -> Triple(
                        "План серии: ${line.plannedBatchNumber ?: "—"} ${line.plannedExpiryDate?.let { "до $it" } ?: ""}",
                        Color(0xFFDBEAFE),
                        Color(0xFF1E40AF),
                    )
                    line.seriesPolicy != "NONE" -> Triple(
                        "Серия не задана (${line.seriesPolicy})",
                        Color(0xFFFFEDD5),
                        Color(0xFF9A3412),
                    )
                    else -> Triple(
                        "Без учёта серий",
                        Color(0xFFF1F5F9),
                        Color(0xFF64748B),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = seriesBg,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        seriesLabel.trim(),
                        color = seriesInk,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(
                    onClick = onOpenManualSeries,
                    modifier = Modifier.height(32.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                ) {
                    Text("Серия", style = MaterialTheme.typography.labelSmall)
                }
            }

            if (line.seriesSummary.isNotBlank()) {
                Text(
                    "Принято по сериям: ${line.seriesSummary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF15803D),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Крупный план-факт + прогресс-бар (как в Концепте #03)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (line.plannedQtyHidden) "${fmtQty(line.actualQty)}"
                        else "${fmtQty(line.actualQty)} / ${fmtQty(line.plannedQty)}",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color(0xFF0F172A),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (line.plannedQtyHidden) "${line.baseUnit} (слепой)" else "${line.baseUnit} принято",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF64748B),
                    )
                }
                Text(
                    if (line.plannedQtyHidden) "" else "$pct%",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = progressColor,
                )
            }
            LinearProgressIndicator(
                progress = { progress },
                color = progressColor,
                trackColor = Color(0xFFE2E8F0),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp)),
            )

            // Быстрые действия для активного товара (-1, +1 упаковка, Recount/Недостача; печать перенесена в нижнее Меню)
            val mult = selectedPackage?.multiplier ?: 1.0
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { onQuickAdjust(-1.0) },
                    enabled = line.actualQty > 0.0,
                ) { Text("−${fmtQty(mult)}") }
                Button(
                    onClick = { onQuickAdjust(1.0) },
                    modifier = Modifier.weight(1f),
                ) { Text("+${fmtQty(mult)} ${line.baseUnit}") }
                if (line.recountRequired) {
                    OutlinedButton(onClick = onOpenRecount) { Text("Пересчёт") }
                } else if (isShipping && !line.plannedQtyHidden && line.actualQty < line.plannedQty) {
                    OutlinedButton(onClick = onReportShortage) { Text("Нет") }
                }
            }
        }
    }
}

@Composable
private fun QueueLineCard(
    line: DocumentLineWithProduct,
    isSelected: Boolean,
    mediaBaseUrl: String,
    onClick: () -> Unit,
) {
    val progress = when {
        line.plannedQtyHidden -> if (line.actualQty > 0.0) 1f else 0f
        line.plannedQty > 0.0 -> (line.actualQty / line.plannedQty).toFloat().coerceIn(0f, 1f)
        else -> 1f
    }
    val isDone = !line.plannedQtyHidden && line.plannedQty > 0.0 && line.actualQty >= line.plannedQty && line.conflictState == "NONE"
    val borderColor = when {
        isSelected -> Color(0xFF1D4ED8)
        line.recountRequired || line.conflictState != "NONE" -> Color(0xFFF59E0B)
        isDone -> Color(0xFF86EFAC)
        else -> Color(0xFFE2E8F0)
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = if (isSelected) Color(0xFFEFF6FF) else Color.White),
        border = BorderStroke(if (isSelected) 2.dp else 1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = "$mediaBaseUrl/media/${line.skuId}/thumb.webp?h=${line.imageHash ?: "0"}",
                contentDescription = line.productName,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFFF1F5F9)),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    line.productName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "Яч: ${line.expectedCellCode ?: "—"}" +
                        (line.plannedBatchNumber?.let { " • Партия $it" } ?: "") +
                        (line.characteristicName?.let { " • $it" } ?: ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF64748B),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    color = if (isDone) Color(0xFF15803D) else Color(0xFF1D4ED8),
                    trackColor = Color(0xFFE2E8F0),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    if (line.plannedQtyHidden) fmtQty(line.actualQty)
                    else "${fmtQty(line.actualQty)} / ${fmtQty(line.plannedQty)}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isDone) Color(0xFF15803D) else Color(0xFF0F172A),
                )
                if (line.recountRequired) {
                    Text("RECOUNT", color = Color(0xFFB45309), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                } else if (line.conflictState != "NONE") {
                    Text(line.conflictState, color = Color(0xFFB45309), style = MaterialTheme.typography.labelSmall)
                } else {
                    Text(line.baseUnit, color = Color(0xFF64748B), style = MaterialTheme.typography.labelSmall)
                }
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
