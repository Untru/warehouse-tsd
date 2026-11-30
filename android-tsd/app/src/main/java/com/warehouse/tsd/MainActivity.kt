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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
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
import com.warehouse.tsd.core.mdm.MdmConfig
import com.warehouse.tsd.core.mdm.ScannerInputMode
import com.warehouse.tsd.feature.receiving.CameraScannerOverlay
import com.warehouse.tsd.feature.receiving.LastScanBanner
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
                            onLogin = viewModel::loginByBadge,
                            onOpenCamera = openCamera,
                            onSaveSettings = viewModel::updateServerSettings,
                            onInputFocusChanged = viewModel::setManualInputFocused,
                        )
                        state.activeDocument == null -> DocumentListScreen(
                            state = state,
                            onSync = viewModel::syncNow,
                            onSendLogs = viewModel::sendDiagnosticLogs,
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
                            onContainerChanged = viewModel::setActiveContainerId,
                            onManualBarcodeSubmit = viewModel::submitManualBarcode,
                            onInputFocusChanged = viewModel::setManualInputFocused,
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
private fun BadgeLoginScreen(
    config: MdmConfig,
    scannedBadge: String?,
    loginError: String?,
    isBusy: Boolean,
    onLogin: (badge: String, pin: String) -> Unit,
    onOpenCamera: () -> Unit,
    onSaveSettings: (url: String, token: String, mode: ScannerInputMode) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
    var badge by remember(scannedBadge) { mutableStateOf(scannedBadge ?: "EMP-00001") }
    var pin by remember { mutableStateOf("1234") }
    var showSettings by remember { mutableStateOf(false) }
    var serverUrl by remember(config.apiBaseUrl) { mutableStateOf(config.apiBaseUrl) }
    var devToken by remember(config.deviceToken) { mutableStateOf(config.deviceToken) }
    var inputMode by remember(config.scannerInputMode) { mutableStateOf(config.scannerInputMode) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Вход на смену (ТСД)", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            "Отсканируйте бейдж (Broadcast / HID) или введите вручную:",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(14.dp))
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
        Spacer(Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { onLogin(badge, pin) },
                enabled = !isBusy,
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),
            ) {
                Text(if (isBusy) "Подключение..." else "Начать смену")
            }
            OutlinedButton(
                onClick = onOpenCamera,
                modifier = Modifier.height(56.dp),
            ) {
                Text("Камера")
            }
        }
        Spacer(Modifier.height(12.dp))
        if (!config.isManagedByMdm) {
            TextButton(onClick = { showSettings = !showSettings }) {
                Text(if (showSettings) "Скрыть настройки сервера" else "Настройки сервера / сканера")
            }
            if (showSettings) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("URL Warehouse BFF") },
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
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ScannerInputMode.entries.forEach { mode ->
                        OutlinedButton(onClick = { inputMode = mode }) {
                            Text(if (mode == inputMode) "✓ ${mode.name}" else mode.name)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        onSaveSettings(serverUrl, devToken, inputMode)
                        showSettings = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Сохранить настройки")
                }
            }
        }
    }
}

@Composable
private fun DocumentListScreen(
    state: ReceivingUiState,
    onSync: () -> Unit,
    onSendLogs: () -> Unit,
    onOpenTool: (String?) -> Unit,
    onRunLookup: (String) -> Unit,
    onRunTransfer: (from: String, to: String, bc: String, qty: Double) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    onSelectDoc: (String) -> Unit,
    onLogout: () -> Unit,
) {
    if (state.activeToolModal == "LOOKUP") {
        var code by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { onOpenTool(null) },
            title = { Text("Инфо-экран (Lookup)") },
            text = {
                Column {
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
                Column {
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
                            state.session?.displayName.orEmpty(),
                            color = Color(0xFFCBD5E1),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = onSync,
                            enabled = !state.isBusy,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                            border = BorderStroke(1.dp, Color(0xFF475569)),
                        ) { Text("Синк") }
                        OutlinedButton(
                            onClick = onLogout,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFCA5A5)),
                            border = BorderStroke(1.dp, Color(0xFF7F1D1D)),
                        ) { Text("Выход") }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = { onOpenTool("LOOKUP") },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                    ) { Text("Инфо") }
                    OutlinedButton(
                        onClick = { onOpenTool("TRANSFER") },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        border = BorderStroke(1.dp, Color(0xFF475569)),
                    ) { Text("Перемещение") }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = onSendLogs,
                        enabled = !state.isBusy,
                    ) {
                        Text("Логи", color = Color(0xFF94A3B8), style = MaterialTheme.typography.labelMedium)
                    }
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
        }
    ) { padding ->
        if (state.documents.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .navigationBarsPadding()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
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
                    .navigationBarsPadding()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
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
                Text("$titlePrefix ${doc.docNumber}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(doc.status, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            }
            Text("Поставщик: ${doc.counterpartyName ?: "—"}", style = MaterialTheme.typography.bodySmall)
            if (doc.activeOperatorsCsv.isNotBlank()) {
                Text("Участники: ${doc.activeOperatorsCsv}", style = MaterialTheme.typography.bodySmall)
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
    onContainerChanged: (String) -> Unit,
    onManualBarcodeSubmit: (String, Double?) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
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
    var manualBarcode by remember { mutableStateOf("") }
    var manualQty by remember { mutableStateOf("1") }
    var discrepancyComment by remember { mutableStateOf("") }

    state.phase4Overlay.recountPrompt?.let { rp ->
        var recountInput by remember(rp) { mutableStateOf(rp.currentActual.toString()) }
        AlertDialog(
            onDismissRequest = onDismissRecount,
            title = { Text("Контрольный пересчёт (Recount)") },
            text = {
                Column {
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
                Text(zplText, style = MaterialTheme.typography.labelSmall)
            },
            confirmButton = {
                Button(onClick = onDismissZpl) { Text("Готово") }
            },
        )
    }

    state.pendingSeriesPrompt?.let { prompt ->
        var batch by remember(prompt) { mutableStateOf(prompt.parsed.batchNumber ?: "B-2026-11") }
        var expiry by remember(prompt) { mutableStateOf(prompt.parsed.expiryDateIso ?: "2027-06-01") }
        AlertDialog(
            onDismissRequest = onCancelSeries,
            title = { Text("Серия и срок годности") },
            text = {
                Column {
                    Text(prompt.lookup.name, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = batch,
                        onValueChange = { batch = it },
                        label = { Text("Номер партии") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    Spacer(Modifier.height(8.dp))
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
                Button(onClick = { onConfirmSeries(batch, expiry) }) { Text("Принять") }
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
                Column {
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
                        label = { Text("Комментарий для 1С") },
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
                    ) { Text("← Список") }
                    val headerPrefix = when (doc.docType) {
                        "SHIPPING" -> "Отгрузка"
                        "INVENTORY" -> "Инв."
                        else -> "Приёмка"
                    }
                    Text(
                        "$headerPrefix ${doc.docNumber}",
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    OutlinedButton(
                        onClick = onSync,
                        enabled = !state.isBusy,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFDE68A)),
                        border = BorderStroke(1.dp, Color(0xFF78350F)),
                    ) {
                        Text("Outbox: ${state.pendingOutboxCount}")
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Участники: ${doc.activeOperatorsCsv.ifBlank { state.session?.displayName.orEmpty() }} • Режим: ${state.mdmConfig.scannerInputMode}",
                    color = Color(0xFFCBD5E1),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .navigationBarsPadding()
                .padding(12.dp)
        ) {
            state.lastScan?.let { banner ->
                ScanResultCard(
                    banner = banner,
                    mediaBaseUrl = state.mdmConfig.apiBaseUrl,
                )
                Spacer(Modifier.height(10.dp))
            }

            // Палета / тарное место + печать ZPL этикетки палеты
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = state.activeContainerId,
                    onValueChange = onContainerChanged,
                    label = { Text("Палета / тара (напр. PALLET-01)") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { onInputFocusChanged(it.isFocused) },
                )
                Spacer(Modifier.width(6.dp))
                OutlinedButton(
                    onClick = onOpenCamera,
                    modifier = Modifier.height(54.dp),
                ) {
                    Text("Камера")
                }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(
                    onClick = onPrintPalletZpl,
                    modifier = Modifier.height(54.dp),
                ) {
                    Text("ZPL")
                }
            }
            Spacer(Modifier.height(6.dp))

            // Поле ручного ввода ШК (физическая или экранная клавиатура) + количество + отмена
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = manualBarcode,
                    onValueChange = { manualBarcode = it },
                    label = { Text("ШК / артикул") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (manualBarcode.isNotBlank()) {
                                onManualBarcodeSubmit(manualBarcode, manualQty.toDoubleOrNull())
                                manualBarcode = ""
                            }
                        }
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { onInputFocusChanged(it.isFocused) },
                )
                Spacer(Modifier.width(6.dp))
                OutlinedTextField(
                    value = manualQty,
                    onValueChange = { manualQty = it },
                    label = { Text("Кол") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier
                        .width(68.dp)
                        .onFocusChanged { onInputFocusChanged(it.isFocused) },
                )
                Spacer(Modifier.width(6.dp))
                Button(
                    onClick = {
                        if (manualBarcode.isNotBlank()) {
                            onManualBarcodeSubmit(manualBarcode, manualQty.toDoubleOrNull())
                            manualBarcode = ""
                        }
                    },
                    modifier = Modifier.height(56.dp),
                ) {
                    Text("+")
                }
            }

            Spacer(Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.lines, key = { it.lineId }) { line ->
                    DocumentLineRow(
                        line = line,
                        isShipping = doc.docType == "SHIPPING",
                        mediaBaseUrl = state.mdmConfig.apiBaseUrl,
                        onDecrement = { onManualBarcodeSubmit(line.article, -1.0) },
                        onReportShortage = { onReportShortage(line.lineId) },
                        onOpenRecount = { onOpenRecount(line) },
                        onPrintZpl = { onPrintProductZpl(line) },
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onComplete(false, "") },
                enabled = !state.isBusy && doc.status != "COMPLETED",
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp),
            ) {
                Text(
                    if (doc.status == "COMPLETED") "Завершена (${doc.external1cRef ?: "1С"})"
                    else "Завершить приёмку и отправить в 1С"
                )
            }
        }
    }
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
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (banner.skuId != null) {
                AsyncImage(
                    model = "$mediaBaseUrl/media/${banner.skuId}/thumb.webp",
                    contentDescription = banner.productName,
                    modifier = Modifier.size(56.dp),
                )
                Spacer(Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    banner.productName ?: banner.barcode,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(banner.statusText, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Источник: ${banner.source.name} • ШК: ${banner.barcode}",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun DocumentLineRow(
    line: DocumentLineWithProduct,
    isShipping: Boolean,
    mediaBaseUrl: String,
    onDecrement: () -> Unit,
    onReportShortage: () -> Unit,
    onOpenRecount: () -> Unit,
    onPrintZpl: () -> Unit,
) {
    val progress = when {
        line.plannedQtyHidden -> if (line.actualQty > 0.0) 1f else 0f
        line.plannedQty > 0.0 -> (line.actualQty / line.plannedQty).toFloat().coerceIn(0f, 1f)
        else -> 1f
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(
                model = "$mediaBaseUrl/media/${line.skuId}/thumb.webp",
                contentDescription = line.productName,
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    line.productName + (line.characteristicName?.let { " • $it" } ?: ""),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Арт: ${line.article} • Яч: ${line.expectedCellCode ?: "—"}" +
                        (line.expectedExpiryDate?.let { " • FEFO ≤ $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                val qtyText = if (line.plannedQtyHidden) {
                    "Факт: ${line.actualQty} ${line.baseUnit} (слепой)"
                } else {
                    "Факт: ${line.actualQty} / План: ${line.plannedQty} ${line.baseUnit}"
                }
                val suffix = when {
                    line.recountRequired -> " [RECOUNT]"
                    line.conflictState != "NONE" -> " [${line.conflictState}]"
                    else -> ""
                }
                Text(
                    qtyText + suffix,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (line.recountRequired) {
                        TextButton(onClick = onOpenRecount) { Text("Пересчитать") }
                    }
                    if (isShipping && !line.plannedQtyHidden && line.actualQty < line.plannedQty) {
                        TextButton(onClick = onReportShortage) { Text("Нет в ячейке") }
                    }
                    TextButton(onClick = onPrintZpl) { Text("ZPL") }
                }
            }
            if (line.actualQty > 0.0) {
                OutlinedButton(onClick = onDecrement) { Text("−1") }
            }
        }
    }
}
