package com.warehouse.tsd

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import com.warehouse.tsd.core.network.ConnectionSimulation
import com.warehouse.tsd.core.network.productThumbnailUrl
import android.view.KeyEvent
import android.widget.Toast
import com.warehouse.tsd.core.database.receiptRemainder
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.warehouse.tsd.core.database.AcceptedLineSeries
import com.warehouse.tsd.core.database.PackageEntity
import com.warehouse.tsd.feature.receiving.SeriesOverride
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import android.app.DatePickerDialog
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import com.warehouse.tsd.core.network.canonicalTerminalUrl
import com.warehouse.tsd.core.network.isDirectTerminalEndpoint
import com.warehouse.tsd.core.database.TerminalOperationIssue
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import com.warehouse.tsd.feature.receiving.SeriesFields
import java.time.LocalDate
import java.util.Locale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import com.warehouse.tsd.core.database.FreeOperationEntity
import com.warehouse.tsd.core.diagnostics.RingLogger
import com.warehouse.tsd.core.mdm.MdmConfig
import com.warehouse.tsd.core.mdm.ScannerInputMode
import com.warehouse.tsd.feature.receiving.CameraScannerOverlay
import com.warehouse.tsd.feature.receiving.DocumentSort
import com.warehouse.tsd.feature.receiving.documentDay
import com.warehouse.tsd.feature.receiving.inDocumentDateRange
import com.warehouse.tsd.feature.receiving.FreeOpsUiState
import com.warehouse.tsd.feature.receiving.LastScanBanner
import com.warehouse.tsd.feature.receiving.OtaUiState
import com.warehouse.tsd.feature.receiving.ReceivingUiState
import com.warehouse.tsd.feature.receiving.ReceivingViewModel
import com.warehouse.tsd.feature.receiving.parseLineQuantity
import com.warehouse.tsd.feature.receiving.MAX_QUANTITY_INPUT_LENGTH
import com.warehouse.tsd.feature.receiving.canEditLines
import com.warehouse.tsd.feature.receiving.exceedsRemainingPlan
import com.warehouse.tsd.feature.receiving.formatLineQuantity
import com.warehouse.tsd.feature.receiving.isDirectShipment
import com.warehouse.tsd.feature.receiving.quantityDelta
import androidx.compose.ui.window.DialogProperties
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
import com.warehouse.tsd.ui.i18n.AppStrings
import com.warehouse.tsd.ui.i18n.LocalStrings
import com.warehouse.tsd.ui.i18n.stringsForCode
import kotlinx.coroutines.delay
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
                launch {
                    app.mdmConfigRepository.config.collect { config ->
                        app.scanInputRouter.applyConfig(config)
                    }
                }
                launch {
                    viewModel.otaCheckNotices.collect { message ->
                        Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                    }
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

                    val simulatedOffline by ConnectionSimulation.offline.collectAsStateWithLifecycle()
                    var reviewId by remember { mutableStateOf<String?>(null) }
                    reviewId?.let { id ->
                        val doc = state.documents.find { it.docId == id && it.status == "RECEIPT_REVIEW" }
                        if (doc == null) {
                            LaunchedEffect(id) { reviewId = null }
                        } else {
                            val entries by remember(id) { viewModel.receiptReview(id) }.collectAsStateWithLifecycle(emptyList())
                            val strings = LocalStrings.current
                            AlertDialog(
                                onDismissRequest = { reviewId = null },
                                title = { Text("${strings.reviewReceipt} · ${doc.docNumber}") },
                                text = {
                                    Column(Modifier.verticalScroll(rememberScrollState())) {
                                        Text(strings.reviewReceiptHint)
                                        entries.forEach {
                                            val label = it.label ?: strings.finishReceiving
                                            Text(listOfNotNull(label, it.quantity?.let(::fmtQty), it.status).joinToString(" · "))
                                        }
                                    }
                                },
                                confirmButton = {
                                    TextButton(
                                        enabled = entries.isNotEmpty() && entries.none { it.quantity != null && it.status == "PENDING" },
                                        onClick = { viewModel.acknowledgeReceiptReview(id) },
                                    ) { Text(strings.reviewAcknowledged) }
                                },
                                dismissButton = { TextButton(onClick = { reviewId = null }) { Text(strings.close) } },
                            )
                        }
                    }
                    ConnectionTestLayout(
                        offline = simulatedOffline,
                        onToggle = {
                            val enableOffline = !ConnectionSimulation.offline.value
                            ConnectionSimulation.setOffline(applicationContext, enableOffline)
                            if (!enableOffline && state.session != null) viewModel.syncNow()
                        },
                        onOpenLanguage = if (state.session != null) ({ showLanguageDialog = true }) else null,
                        onSignInOnline = if (state.session?.isOfflineLogin == true &&
                            !state.freeOps.isOpen && !showCameraScanner) viewModel::logout else null,
                    ) {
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
                                terminalRegistrationId = state.terminalRegistrationId,
                                lastSuccessfulBadge = app.authRepository.lastSuccessfulBadge(state.mdmConfig.apiBaseUrl),
                                scannedBadge = state.scannedBadge,
                                loginError = state.loginError,
                                simulatedOffline = simulatedOffline,
                                isBusy = state.isBusy,
                                otaState = state.otaState,
                                onLogin = viewModel::loginByBadge,
                                onOpenCamera = openCamera,
                                onApplySettings = viewModel::updateServerSettings,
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
                                simulatedOffline = simulatedOffline,
                                onReviewTerminalIssue = viewModel::reviewTerminalOperation,
                                onSync = viewModel::syncNow,
                                onSaveConnectionSettings = viewModel::updateShiftConnectionSettings,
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
                                onSelectDoc = { id ->
                                    if (state.documents.any { it.docId == id && it.status == "RECEIPT_REVIEW" }) reviewId = id
                                    else viewModel.openDocument(id)
                                },
                                onLogout = viewModel::logout,
                            )
                            else -> WarehouseDocumentScreen(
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
                                onEnterQuantity = viewModel::enterLineQuantity,
                                onAcceptRemaining = viewModel::acceptRemaining,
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
    val upd = otaState.availableUpdate ?: return

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFECFDF5)),
        border = BorderStroke(1.dp, Color(0xFF10B981)),
        shape = RoundedCornerShape(12.dp),
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                s.otaAvailableTitle(upd.versionName, upd.versionCode),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF065F46),
            )
            if (upd.releaseNotes.isNotBlank()) {
                Text(upd.releaseNotes, style = MaterialTheme.typography.bodySmall, color = Color(0xFF047857))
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
            if (otaState.downloadProgress == null) {
                DarkPrimaryButton(
                    onClick = onInstallOta,
                    enabled = !otaState.isChecking,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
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
private fun TerminalIssuesDialog(
    issues: List<TerminalOperationIssue>,
    russian: Boolean,
    onReview: (TerminalOperationIssue) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (russian) "Отклонённые операции" else "Rejected operations") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 350.dp)) {
                items(issues, key = { it.kind + ":" + it.id }) { issue ->
                    Text(terminalIssueMessage(issue, russian))
                    TextButton(onClick = { onReview(issue) }) {
                        Text(if (russian) "Отметить прочитанным" else "Mark reviewed")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose) { Text(if (russian) "Закрыть" else "Close") }
        },
    )
}

private fun terminalIssueMessage(issue: TerminalOperationIssue, russian: Boolean): String = when (issue.reason) {
    "CONFLICT_WAREHOUSE_CHANGED" -> if (russian) "Склад задания изменился" else "The task warehouse changed"
    "QUARANTINED_DOC_CLOSED", "DOC_CLOSED" -> if (russian) "Задание уже закрыто" else "The task is already closed"
    "CONFLICT_OVER_RECEIPT" -> if (russian) "Скан сверх допустимого количества" else "Scan exceeds the allowed quantity"
    "CONFLICT_UNEXPECTED_SKU" -> if (russian) "Товар отсутствует в задании" else "Product is not in the task"
    "DUPLICATE_CIS" -> if (russian) "Код маркировки уже принят" else "Marking code already accepted"
    "LEGACY_OWNER_UNKNOWN" -> if (russian) {
        "Не удалось определить оператора старого завершения. Оно осталось в локальной очереди для разбора администратором."
    } else {
        "The operator of an old completion is unknown. It remains in the local queue for administrator review."
    }
    "ACCESS_DENIED", "FORBIDDEN" -> if (russian) "Нет доступа к операции" else "No access to the operation"
    else -> if (issue.kind == "COMPLETE") {
        if (russian) "Сервер отклонил завершение задания" else "The server rejected task completion"
    } else {
        if (russian) "Сервер отклонил скан" else "The server rejected the scan"
    }
}

@Composable
private fun RegistrationDetails(
    terminalId: String,
    onRetry: (() -> Unit)? = null,
) {
    val s = LocalStrings.current
    Surface(
        color = Color(0xFFF1F5F9),
        contentColor = DockBg,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(s.terminalRegistrationHelp, style = MaterialTheme.typography.bodySmall)
            SelectionContainer {
                Text("ID: $terminalId", style = MaterialTheme.typography.bodySmall)
            }
            if (onRetry != null) {
                DarkPrimaryButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                    Text(s.retryTerminalRegistration, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun BadgeLoginScreen(
    config: MdmConfig,
    terminalRegistrationId: String?,
    lastSuccessfulBadge: String?,
    scannedBadge: String?,
    loginError: String?,
    simulatedOffline: Boolean,
    isBusy: Boolean,
    otaState: OtaUiState,
    onLogin: (badge: String, pin: String) -> Unit,
    onOpenCamera: () -> Unit,
    onApplySettings: (MdmConfig) -> Boolean,
    onOpenLanguageDialog: () -> Unit,
    onCheckOta: () -> Unit,
    onInstallOta: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
    val s = LocalStrings.current
    val curLang = AppLanguage.fromCode(config.appLanguage)
    var badgeDraft by remember(scannedBadge) { mutableStateOf<String?>(null) }
    var pin by remember(scannedBadge) { mutableStateOf("") }
    val badge = badgeDraft ?: scannedBadge ?: lastSuccessfulBadge.orEmpty()
    var showSettings by remember { mutableStateOf(false) }
    var editedSettings by remember(config.isManagedByMdm) { mutableStateOf<MdmConfig?>(null) }
    val settings = editedSettings ?: config
    val inputMode = settings.scannerInputMode
    val intentAction = settings.scannerIntentAction
    val dataExtra = settings.scannerDataExtra
    val invalidUrl = !config.isManagedByMdm && canonicalTerminalUrl(settings.apiBaseUrl) == null
    val applyCurrentSettings = {
        config.isManagedByMdm || editedSettings == null || onApplySettings(settings)
    }
    val canLogin = !isBusy && !invalidUrl && badge.isNotBlank() && pin.trim().length >= 4
    val submitBadge: () -> Unit = {
        if (canLogin && applyCurrentSettings()) {
            onLogin(badge, pin)
        }
    }
    LaunchedEffect(editedSettings, isBusy, config.isManagedByMdm) {
        if (editedSettings != null && !isBusy && !config.isManagedByMdm) {
            delay(250)
            applyCurrentSettings()
        }
    }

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

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            if (otaState.availableUpdate != null) {
                OtaUpdateCard(otaState = otaState, onInstallOta = onInstallOta)
                Spacer(Modifier.height(10.dp))
            }
            OutlinedTextField(
                value = badge,
                onValueChange = {
                    if (it != badge) {
                        badgeDraft = it
                        pin = ""
                    }
                },
                label = { Text(s.badgeCodeLabel) },
                enabled = !isBusy,
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onInputFocusChanged(it.isFocused) },
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = pin,
                onValueChange = {
                    badgeDraft = badge
                    pin = it
                },
                label = { Text(s.pinCodeLabel) },
                enabled = !isBusy,
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.NumberPassword,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submitBadge() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onInputFocusChanged(it.isFocused) },
            )
            if (!loginError.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(loginError, color = Color(0xFFB91C1C), style = MaterialTheme.typography.bodySmall)
            }
            if (simulatedOffline) {
                Spacer(Modifier.height(8.dp))
                Text(s.reconnectToSignIn, color = Color(0xFF92400E), style = MaterialTheme.typography.bodySmall)
            }
            if (invalidUrl && !showSettings) {
                Spacer(Modifier.height(8.dp))
                Text(s.invalidServerUrl, color = Color(0xFFB91C1C), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DarkPrimaryButton(
                    onClick = submitBadge,
                    enabled = canLogin,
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
                TextButton(onClick = {
                    if (showSettings) applyCurrentSettings()
                    showSettings = !showSettings
                }) {
                    Text(if (showSettings) s.hideServerSettings else s.showServerSettings)
                }
                if (showSettings) {
                    ServerConnectionFields(
                        settings = settings,
                        enabled = !isBusy,
                        invalidUrl = invalidUrl,
                        onChange = { editedSettings = it },
                        onInputFocusChanged = onInputFocusChanged,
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
                                onClick = { if (!isBusy) editedSettings = settings.copy(scannerInputMode = mode) },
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
                                if (isBusy) return@DarkChip
                                editedSettings = settings.copy(
                                    scannerIntentAction = "android.intent.ACTION_DECODE_DATA",
                                    scannerDataExtra = "barcode_string",
                                    scannerInputMode = ScannerInputMode.BROADCAST,
                                )
                            },
                        )
                        DarkChip(
                            label = "Zebra",
                            selected = intentAction == "com.symbol.datawedge.api.RESULT_ACTION",
                            onClick = {
                                if (isBusy) return@DarkChip
                                editedSettings = settings.copy(
                                    scannerIntentAction = "com.symbol.datawedge.api.RESULT_ACTION",
                                    scannerDataExtra = "com.symbol.datawedge.data_string",
                                    scannerInputMode = ScannerInputMode.BROADCAST,
                                )
                            },
                        )
                        DarkChip(
                            label = "Honeywell",
                            selected = intentAction == "com.honeywell.decode.intent.action.EDIT_DATA",
                            onClick = {
                                if (isBusy) return@DarkChip
                                editedSettings = settings.copy(
                                    scannerIntentAction = "com.honeywell.decode.intent.action.EDIT_DATA",
                                    scannerDataExtra = "data",
                                    scannerInputMode = ScannerInputMode.BROADCAST,
                                )
                            },
                        )
                        DarkChip(
                            label = "Newland",
                            selected = intentAction == "nlscan.action.SCANNER_RESULT",
                            onClick = {
                                if (isBusy) return@DarkChip
                                editedSettings = settings.copy(
                                    scannerIntentAction = "nlscan.action.SCANNER_RESULT",
                                    scannerDataExtra = "SCAN_BARCODE1",
                                    scannerInputMode = ScannerInputMode.BROADCAST,
                                )
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = intentAction,
                        onValueChange = { editedSettings = settings.copy(scannerIntentAction = it) },
                        label = { Text(s.broadcastActionLabel) },
                        enabled = !isBusy,
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = dataExtra,
                        onValueChange = { editedSettings = settings.copy(scannerDataExtra = it) },
                        label = { Text(s.extraKeyLabel) },
                        enabled = !isBusy,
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
                    DarkOutlineButton(
                        onClick = { if (applyCurrentSettings()) onCheckOta() },
                        enabled = !isBusy && !otaState.isChecking && otaState.downloadProgress == null && !invalidUrl,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Text(
                            if (otaState.isChecking) s.checking
                            else s.checkUpdateVersion(BuildConfig.VERSION_NAME),
                        )
                    }
                    terminalRegistrationId?.let {
                        Spacer(Modifier.height(12.dp))
                        RegistrationDetails(it)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ServerConnectionFields(
    settings: MdmConfig,
    enabled: Boolean,
    invalidUrl: Boolean,
    onChange: (MdmConfig) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
    val s = LocalStrings.current
    val fieldModifier = Modifier
        .fillMaxWidth()
        .onFocusChanged { onInputFocusChanged(it.isFocused) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = settings.apiBaseUrl,
            onValueChange = { onChange(settings.copy(apiBaseUrl = it)) },
            label = { Text(s.serverUrlLabel) },
            enabled = enabled,
            isError = invalidUrl,
            supportingText = if (invalidUrl) ({ Text(s.invalidServerUrl) }) else null,
            singleLine = true,
            modifier = fieldModifier,
        )
        if (!settings.isDirectTerminalEndpoint()) {
            OutlinedTextField(
                value = settings.deviceToken,
                onValueChange = { onChange(settings.copy(deviceToken = it)) },
                label = { Text(s.deviceTokenLabel) },
                enabled = enabled,
                singleLine = true,
                modifier = fieldModifier,
            )
        }
        OutlinedTextField(
            value = settings.httpBasicUser,
            onValueChange = { onChange(settings.copy(httpBasicUser = it)) },
            label = { Text(s.httpBasicUserLabel) },
            enabled = enabled,
            singleLine = true,
            modifier = fieldModifier,
        )
        OutlinedTextField(
            value = settings.httpBasicPassword,
            onValueChange = { onChange(settings.copy(httpBasicPassword = it)) },
            label = { Text(s.httpBasicPasswordLabel) },
            enabled = enabled,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = fieldModifier,
        )
        Text(
            s.httpBasicHint,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF64748B),
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

@Composable
private fun ConnectionSettingsDialog(
    config: MdmConfig,
    pendingOutboxCount: Int,
    isBusy: Boolean,
    onSave: (MdmConfig) -> Boolean,
    onDismiss: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
    val s = LocalStrings.current
    var draft by remember(config) { mutableStateOf(config) }
    val endpoint = canonicalTerminalUrl(draft.apiBaseUrl)
    val invalidUrl = endpoint == null
    val changedEndpoint = endpoint != null && endpoint != canonicalTerminalUrl(config.apiBaseUrl)
    val canEdit = !config.isManagedByMdm && !isBusy

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(s.connectionSettings) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (config.isManagedByMdm) {
                    Text(s.connectionManaged)
                    Text(config.apiBaseUrl)
                } else {
                    ServerConnectionFields(
                        settings = draft,
                        enabled = canEdit,
                        invalidUrl = invalidUrl,
                        onChange = { draft = it },
                        onInputFocusChanged = onInputFocusChanged,
                    )
                    if (draft != config) {
                        Text(s.connectionSignInAgain)
                    }
                    if (changedEndpoint && pendingOutboxCount > 0) {
                        Text(s.connectionPendingOperations)
                    }
                }
            }
        },
        confirmButton = {
            if (config.isManagedByMdm) {
                TextButton(onClick = onDismiss) { Text(s.close) }
            } else {
                TextButton(
                    onClick = { if (onSave(draft)) onDismiss() },
                    enabled = canEdit && !invalidUrl && draft != config,
                ) { Text(s.save) }
            }
        },
        dismissButton = {
            if (!config.isManagedByMdm) {
                TextButton(onClick = onDismiss) { Text(s.cancel) }
            }
        },
    )
}

@Composable
private fun DocumentListScreen(
    state: ReceivingUiState,
    simulatedOffline: Boolean,
    onReviewTerminalIssue: (TerminalOperationIssue) -> Unit,
    onSync: () -> Unit,
    onSaveConnectionSettings: (MdmConfig) -> Boolean,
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
    val s = LocalStrings.current
    var showTerminalIssues by remember(state.terminalContextId, state.workspaceAvailable) { mutableStateOf(false) }
    if (showTerminalIssues && state.terminalOperationIssues.isNotEmpty()) {
        TerminalIssuesDialog(
            issues = state.terminalOperationIssues,
            russian = state.mdmConfig.appLanguage == "ru",
            onReview = onReviewTerminalIssue,
            onClose = { showTerminalIssues = false },
        )
    }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showConnectionSettings by remember { mutableStateOf(false) }
    var docTypeFilter by remember { mutableStateOf("ALL") } // ALL, RECEIVING, SHIPPING, INVENTORY
    var searchQuery by remember { mutableStateOf("") }
    var showSearch by remember { mutableStateOf(false) }
    var showFilters by remember { mutableStateOf(false) }
    var warehouseFilter by remember { mutableStateOf<String?>(null) }
    var orgFilter by remember { mutableStateOf<String?>(null) }
    var fromDate by remember { mutableStateOf("") }
    var toDate by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(DocumentSort.NEWEST) }
    var showDateFilter by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    val dateActive = fromDate.isNotEmpty() || toDate.isNotEmpty()
    val filtersActive = dateActive || warehouseFilter != null || orgFilter != null || sort != DocumentSort.NEWEST
    val searchFocus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val syncMessage = state.syncStatusText.takeIf { state.terminalRegistrationMessage == null }

    LaunchedEffect(showSearch) {
        if (showSearch) searchFocus.requestFocus()
    }
    LaunchedEffect(syncMessage, state.isBusy) {
        if (!state.isBusy && !syncMessage.isNullOrBlank()) snackbarHostState.showSnackbar(syncMessage)
    }

    if (showDateFilter) {
        DocumentDateFilterDialog(
            initialFrom = fromDate,
            initialTo = toDate,
            onApply = { from, to ->
                fromDate = from
                toDate = to
                showDateFilter = false
            },
            onClose = { showDateFilter = false },
        )
    }

    val availableWarehouses = remember(state.documents) {
        state.documents.mapNotNull { d ->
            val id = d.warehouseId.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            id to (d.warehouseName?.takeIf { it.isNotBlank() } ?: id)
        }.distinctBy { it.first }
    }
    val availableOrgs = remember(state.documents) {
        state.documents.mapNotNull { d ->
            val id = d.organizationId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            id to (d.organizationName?.takeIf { it.isNotBlank() } ?: id)
        }.distinctBy { it.first }
    }

    val scopeFilteredDocs = remember(state.documents, warehouseFilter, orgFilter, fromDate, toDate) {
        state.documents.filter { d ->
            (warehouseFilter == null || d.warehouseId == warehouseFilter) &&
                (orgFilter == null || d.organizationId == orgFilter) &&
                d.inDocumentDateRange(fromDate, toDate)
        }
    }
    val receivingCount = scopeFilteredDocs.count { it.docType == "RECEIVING" || (it.docType != "SHIPPING" && it.docType != "INVENTORY") }
    val shippingCount = scopeFilteredDocs.count { it.docType == "SHIPPING" }
    val inventoryCount = scopeFilteredDocs.count { it.docType == "INVENTORY" }

    val filteredDocs = remember(scopeFilteredDocs, docTypeFilter, searchQuery, sort) {
        val q = searchQuery.trim().lowercase()
        scopeFilteredDocs.filter { d ->
            val typeOk = when (docTypeFilter) {
                "RECEIVING" -> d.docType == "RECEIVING" || (d.docType != "SHIPPING" && d.docType != "INVENTORY")
                "SHIPPING" -> d.docType == "SHIPPING"
                "INVENTORY" -> d.docType == "INVENTORY"
                else -> true
            }
            val queryOk = q.isEmpty() ||
                d.docNumber.lowercase().contains(q) ||
                d.docId.lowercase().contains(q) ||
                (d.counterpartyName?.lowercase()?.contains(q) == true) ||
                (d.warehouseName?.lowercase()?.contains(q) == true) ||
                (d.organizationName?.lowercase()?.contains(q) == true)
            typeOk && queryOk
        }.sortedWith(sort.comparator)
    }

    if (showMoreMenu) {
        val menuItems = buildList {
            add(
                SheetMenuItem(
                    icon = DockIcon.TASKS,
                    title = "${s.menuFilterTypePrefix}${s.allTypesFilter(scopeFilteredDocs.size)}",
                    isPrimary = docTypeFilter == "ALL",
                    onClick = { docTypeFilter = "ALL" },
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.TASKS,
                    title = "${s.menuFilterTypePrefix}${s.receivingFilter(receivingCount)}",
                    isPrimary = docTypeFilter == "RECEIVING",
                    onClick = { docTypeFilter = "RECEIVING" },
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.TASKS,
                    title = "${s.menuFilterTypePrefix}${s.shippingFilter(shippingCount)}",
                    isPrimary = docTypeFilter == "SHIPPING",
                    onClick = { docTypeFilter = "SHIPPING" },
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.TASKS,
                    title = "${s.menuFilterTypePrefix}${s.inventoryFilter(inventoryCount)}",
                    isPrimary = docTypeFilter == "INVENTORY",
                    onClick = { docTypeFilter = "INVENTORY" },
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.TRANSFER,
                    title = s.transferBetweenCells,
                    subtitle = s.transferBetweenCellsSub,
                    onClick = { onOpenTool("TRANSFER") },
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.SYNC,
                    title = s.syncWithServer,
                    subtitle = syncMessage ?: s.syncDocumentsSub(state.pendingOutboxCount),
                    onClick = onSync,
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.SETTINGS,
                    title = s.connectionSettings,
                    onClick = { showConnectionSettings = true },
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.UPDATE,
                    title = if (state.otaState.isChecking) s.checking else s.checkUpdateTitle(BuildConfig.VERSION_NAME),
                    subtitle = s.checkUpdateSub,
                    onClick = onCheckOta,
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.LOGS,
                    title = s.tsdLogsTitle,
                    subtitle = s.tsdLogsSub,
                    onClick = onOpenLogs,
                )
            )
            add(
                SheetMenuItem(
                    icon = DockIcon.LOGOUT,
                    title = s.logoutTitle,
                    subtitle = state.session?.displayName.orEmpty(),
                    isDanger = true,
                    onClick = onLogout,
                )
            )
        }
        DarkBottomMenuSheet(
            title = s.warehouseMenuTitle,
            items = menuItems,
            onDismiss = { showMoreMenu = false },
        )
    }
    if (showConnectionSettings) {
        ConnectionSettingsDialog(
            config = state.mdmConfig,
            pendingOutboxCount = state.pendingOutboxCount,
            isBusy = state.isBusy,
            onSave = onSaveConnectionSettings,
            onDismiss = {
                onInputFocusChanged(false)
                showConnectionSettings = false
            },
            onInputFocusChanged = onInputFocusChanged,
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
                                model = productThumbnailUrl(state.mdmConfig.apiBaseUrl, lookupSkuId, state.phase4Overlay.lookupImageHash ?: "0"),
                                contentDescription = state.phase4Overlay.lookupProductName,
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
        var qty by remember { mutableStateOf("") }
        val amount = parseLineQuantity(qty)?.takeIf { it > 0.0 }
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
                    OutlinedTextField(
                        value = qty,
                        onValueChange = { if (it.length <= MAX_QUANTITY_INPUT_LENGTH) qty = it },
                        label = { Text(s.transferQty) },
                        isError = qty.isNotBlank() && amount == null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    if (!state.toolResultText.isNullOrBlank()) {
                        Spacer(Modifier.height(8.dp))
                        Text(state.toolResultText, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                DarkPrimaryButton(
                    onClick = { amount?.let { onRunTransfer(fromCell.trim(), toCell.trim(), bc.trim(), it) } },
                    enabled = amount != null && fromCell.isNotBlank() && toCell.isNotBlank() && bc.isNotBlank() && !state.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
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
                    .padding(start = 12.dp, end = 8.dp, top = 2.dp, bottom = 2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (simulatedOffline) {
                            Box(
                                Modifier.size(8.dp).clip(RoundedCornerShape(50)).background(Color(0xFFFBBF24)),
                            )
                        }
                        Text(
                            "${s.dockTasks} (${filteredDocs.size})",
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = Color(0xFF1E293B),
                            modifier = Modifier.semantics {
                                contentDescription = s.pendingSendCount(state.pendingOutboxCount)
                            },
                        ) {
                            Text(
                                "↑ ${state.pendingOutboxCount}",
                                color = if (state.pendingOutboxCount > 0) Color(0xFFFDE68A) else Color(0xFF86EFAC),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                    TaskHeaderAction(
                        icon = DockIcon.SEARCH,
                        label = if (showSearch) s.taskControls.closeSearch else s.taskControls.search,
                        highlighted = showSearch,
                        onClick = {
                            if (showSearch) {
                                focusManager.clearFocus()
                                searchQuery = ""
                            }
                            showSearch = !showSearch
                        },
                    )
                    TaskHeaderAction(
                        icon = DockIcon.FILTER,
                        label = s.taskControls.filters,
                        highlighted = showFilters || filtersActive,
                        onClick = { showFilters = !showFilters },
                    )
                    TaskHeaderAction(
                        icon = DockIcon.SYNC,
                        label = s.refreshTasks,
                        highlighted = true,
                        enabled = !state.isBusy,
                        onClick = onSync,
                    )
                }
                state.terminalRegistrationMessage?.let { message ->
                    Text(message, color = Color(0xFFFDE68A), fontSize = 12.sp)
                    state.terminalRegistrationId?.let {
                        RegistrationDetails(it, onRetry = onSync)
                    }
                }
                if (state.terminalOperationIssues.isNotEmpty()) {
                    val count = state.terminalOperationIssues.size
                    val label = if (state.mdmConfig.appLanguage == "ru") "Операций требуют проверки: $count"
                        else "Operations requiring review: $count"
                    TextButton(onClick = { showTerminalIssues = true }) {
                        Text(label, color = Color(0xFFFDE68A), fontSize = 12.sp)
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            DarkIndustrialDock(
                actions = listOf(
                    DockAction(icon = DockIcon.TASKS, label = s.dockTasks, selected = true, onClick = { }),
                    DockAction(
                        icon = DockIcon.PLUS, label = s.dockOps,
                        enabled = state.workspaceAvailable && state.session?.canAccessFreeOps(state.warehouseId) == true,
                        onClick = onOpenFreeOps,
                    ),
                    DockAction(icon = DockIcon.SEARCH, label = s.dockInfo, enabled = state.workspaceAvailable, onClick = { onOpenTool("LOOKUP") }),
                    DockAction(icon = DockIcon.MENU, label = s.dockMenu, selected = showMoreMenu, onClick = { showMoreMenu = true }),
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
            if (state.otaState.availableUpdate != null) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
                    OtaUpdateCard(otaState = state.otaState, onInstallOta = onInstallOta)
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.White),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        DarkChip(
                            label = s.allTypesFilter(scopeFilteredDocs.size),
                            selected = docTypeFilter == "ALL",
                            onClick = { docTypeFilter = "ALL" },
                        )
                        DarkChip(
                            label = s.receivingFilter(receivingCount),
                            selected = docTypeFilter == "RECEIVING",
                            onClick = { docTypeFilter = "RECEIVING" },
                        )
                        DarkChip(
                            label = s.shippingFilter(shippingCount),
                            selected = docTypeFilter == "SHIPPING",
                            onClick = { docTypeFilter = "SHIPPING" },
                        )
                        DarkChip(
                            label = s.inventoryFilter(inventoryCount),
                            selected = docTypeFilter == "INVENTORY",
                            onClick = { docTypeFilter = "INVENTORY" },
                        )
                    }

                    if (showSearch) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = {
                                Text(s.taskControls.searchPlaceholder, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Default.Close, contentDescription = s.taskControls.clearSearch)
                                    }
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocus)
                                .onFocusChanged { onInputFocusChanged(it.isFocused) },
                        )
                    }

                    if (showFilters) {
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            DarkChip(
                                label = if (dateActive) {
                                    listOf(fromDate, toDate).joinToString(" – ") { it.ifEmpty { "…" } }
                                } else s.taskDateFilter,
                                selected = dateActive,
                                onClick = { showDateFilter = true },
                            )
                            Box {
                                DarkChip(
                                    label = s.taskSort,
                                    selected = sort != DocumentSort.NEWEST,
                                    onClick = { showSortMenu = true },
                                )
                                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                                    DocumentSort.entries.forEach { option ->
                                        val label = when (option) {
                                            DocumentSort.NEWEST -> s.taskNewest
                                            DocumentSort.OLDEST -> s.taskOldest
                                            DocumentSort.NUMBER -> s.taskNumber
                                        }
                                        DropdownMenuItem(
                                            text = { Text(label, fontWeight = if (sort == option) FontWeight.Bold else FontWeight.Normal) },
                                            onClick = { sort = option; showSortMenu = false },
                                        )
                                    }
                                }
                            }
                        }

                        // Фильтры по Складу / Организации (показываются только если у сотрудника >1 склада или организации)
                        if (availableWarehouses.size > 1 || availableOrgs.size > 1) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (availableWarehouses.size > 1) {
                                    DarkChip(
                                        label = s.allWarehousesFilter,
                                        selected = warehouseFilter == null,
                                        onClick = { warehouseFilter = null },
                                    )
                                    availableWarehouses.forEach { (whId, whName) ->
                                        DarkChip(
                                            label = whName,
                                            selected = warehouseFilter == whId,
                                            onClick = { warehouseFilter = whId },
                                        )
                                    }
                                }
                                if (availableOrgs.size > 1) {
                                    DarkChip(
                                        label = s.allOrganizationsFilter,
                                        selected = orgFilter == null,
                                        onClick = { orgFilter = null },
                                    )
                                    availableOrgs.forEach { (oId, oName) ->
                                        DarkChip(
                                            label = oName,
                                            selected = orgFilter == oId,
                                            onClick = { orgFilter = oId },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = OutlineBorderColor)
            }

            if (state.documents.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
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
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    if (filteredDocs.isEmpty()) {
                        item(key = "no-match-docs") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 28.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(s.noMatchingTasks, style = MaterialTheme.typography.bodySmall, color = Color(0xFF64748B))
                            }
                        }
                    } else {
                        items(filteredDocs, key = { it.docId }) { doc ->
                            DocumentSummaryCard(doc = doc, onClick = { onSelectDoc(doc.docId) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskHeaderAction(
    icon: DockIcon,
    label: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
    enabled: Boolean = true,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
    ) {
        Box(
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF1E293B)),
            contentAlignment = Alignment.Center,
        ) {
            MinimalVectorIcon(
                icon = icon,
                color = when {
                    !enabled -> Color(0xFF94A3B8)
                    highlighted -> DockAccent
                    else -> Color(0xFFE2E8F0)
                },
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun DocumentDateFilterDialog(
    initialFrom: String,
    initialTo: String,
    onApply: (String, String) -> Unit,
    onClose: () -> Unit,
) {
    val s = LocalStrings.current
    var from by remember { mutableStateOf(initialFrom) }
    var to by remember { mutableStateOf(initialTo) }
    val valid = from.isEmpty() || to.isEmpty() || from <= to
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(s.taskDateFilter) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                CalendarField(from, s.taskDateFrom) { from = it }
                CalendarField(to, s.taskDateTo) { to = it }
                if (!valid) Text(s.taskDateInvalid, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { onApply("", "") }) { Text(s.taskAllDates) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(from, to) }, enabled = valid) { Text(s.apply) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(s.cancel) } },
    )
}

@Composable
private fun DocumentSummaryCard(doc: DocumentEntity, onClick: () -> Unit) {
    val s = LocalStrings.current
    val previousReceipt = doc.previousReceiptNumber?.takeIf {
        it.isNotBlank() && doc.docType == "RECEIVING" && (doc.status == "NEW" || doc.status == "IN_PROGRESS")
    }
    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val titlePrefix = if (doc.status == "RECEIPT_REVIEW") s.reviewReceipt else when (doc.docType) {
                    "SHIPPING" -> s.docTypeShipping
                    "INVENTORY" -> if (doc.blindCount) s.docTypeInventoryBlind else s.docTypeInventory
                    else -> s.docTypeReceiving
                }
                val statusLabel = if (previousReceipt != null) s.partialReceiptStatus else s.documentStatusLabel(doc.status)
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
            doc.counterpartyName?.takeIf { it.isNotBlank() }?.let { counterparty ->
                val label = if (doc.docType == "SHIPPING") s.recipientPrefix else s.supplierPrefix
                Text(
                    "$label$counterparty",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF475569),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val scopeTag = listOfNotNull(
                doc.warehouseName?.takeIf { it.isNotBlank() },
                doc.organizationName?.takeIf { it.isNotBlank() },
                doc.documentDay,
            ).joinToString(" · ")
            if (scopeTag.isNotBlank()) {
                Text(scopeTag, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF0F766E), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (previousReceipt != null) {
                Text(
                    "${s.previousReceiptLabel} · $previousReceipt",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF0F766E),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (doc.activeOperatorsCsv.isNotBlank()) {
                Text("${s.participantsPrefix}${doc.activeOperatorsCsv}", style = MaterialTheme.typography.labelSmall, color = Color(0xFF64748B), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
    var showDetails by remember { mutableStateOf(false) }
    var listTab by remember { mutableStateOf("DRAFT") } // DRAFT | HISTORY
    var listSearch by remember { mutableStateOf("") }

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

    val filteredDraftItems = remember(state.draftItems, listSearch) {
        val q = listSearch.trim().lowercase()
        state.draftItems.mapIndexed { idx, it -> idx to it }.filter { (_, it) ->
            q.isEmpty() || it.productName.lowercase().contains(q) || it.article.lowercase().contains(q) || it.barcode.lowercase().contains(q)
        }
    }
    val filteredHistory = remember(state.savedHistory, state.opType, listSearch) {
        val q = listSearch.trim().lowercase()
        state.savedHistory.filter { h ->
            (q.isEmpty() || h.sectionCode.lowercase().contains(q) || h.reason.lowercase().contains(q) || h.opType.lowercase().contains(q))
        }
    }
    val latestSaved = state.savedHistory.firstOrNull { it.opId == state.latestSavedOperationId }
    val statusText = state.statusMessage ?: latestSaved?.deliveryStatus(s) ?:
        s.freeOperations.pending.takeIf { state.latestSavedOperationId != null }
    val statusIsError = if (state.statusMessage != null) state.statusIsError else
        latestSaved?.lastError != null || latestSaved?.syncStatus == "REJECTED"

    if (showFreeMenu) {
        val menuItems = buildList {
            typeLabels.forEach { (code, label) ->
                add(
                    SheetMenuItem(
                        icon = DockIcon.TASKS,
                        title = "${s.freeOpsTypeMenuPrefix}$label",
                        isPrimary = state.opType == code,
                        onClick = { onSelectType(code) },
                    )
                )
            }
            if (state.canSave) {
                add(
                    SheetMenuItem(
                        icon = DockIcon.CHECK,
                        title = s.saveDraftTitle(state.draftItems.size),
                        subtitle = s.saveDraftSub,
                        isPrimary = true,
                        onClick = onSaveOffline,
                    )
                )
            }
            add(
                SheetMenuItem(
                    icon = DockIcon.SYNC,
                    title = s.syncOutboxTitle(pendingOutboxCount),
                    subtitle = s.syncOutboxSub,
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
                    icon = DockIcon.LOGS,
                    title = s.tsdLogsTitle,
                    subtitle = s.scanDiagnosticsSub,
                    onClick = onOpenLogs,
                )
            )
        }
        DarkBottomMenuSheet(
            title = s.freeOpsTitle,
            items = menuItems,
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
                    .padding(horizontal = 12.dp, vertical = 7.dp),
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
                Surface(shape = RoundedCornerShape(6.dp), color = Color(0xFF1E293B)) {
                    Text(
                        s.pendingSendCount(pendingOutboxCount),
                        color = if (pendingOutboxCount > 0) Color(0xFFFDE68A) else Color(0xFF86EFAC),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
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
                        label = s.dockSave,
                        highlighted = state.canSave,
                        enabled = state.canSave,
                        loading = state.savingOperationId != null,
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
                .windowInsetsPadding(WindowInsets.ime),
        ) {
            // Липкая верхняя полоса скана + выбор типа + сворачиваемые реквизиты (как Вариант 3 в приёмке)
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
                    // Строка 1: липкое поле сканирования / ввода ШК + кнопка OK
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = manualQuery,
                            onValueChange = { manualQuery = it },
                            placeholder = { Text(s.scanOrSearchLabel, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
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
                        DarkPrimaryButton(
                            onClick = {
                                if (manualQuery.isNotBlank()) {
                                    onSubmitBarcode(manualQuery)
                                    manualQuery = ""
                                }
                            },
                            cornerRadius = 10.dp,
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            modifier = Modifier.height(48.dp),
                        ) { Text(s.ok, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                    }

                    // Строка 2: чипы типов операций
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        typeLabels.forEach { (code, label) ->
                            DarkChip(
                                label = label,
                                selected = state.opType == code,
                                onClick = { onSelectType(code) },
                            )
                        }
                    }

                    // Строка 3: компактный переключатель «Участок / причина»
                    Surface(
                        onClick = { showDetails = !showDetails },
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFFF8FAFC),
                        border = BorderStroke(1.dp, OutlineBorderColor),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val summary = listOfNotNull(
                                section.takeIf { it.isNotBlank() },
                                reason.takeIf { it.isNotBlank() },
                            ).joinToString(" · ").ifBlank { s.freeOpsDetailsToggle }
                            Text(
                                summary,
                                fontSize = 11.sp,
                                color = if (section.isBlank() && reason.isBlank()) Color(0xFF64748B) else DockBg,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                if (showDetails) "▲" else "▼",
                                fontSize = 10.sp,
                                color = Color(0xFF64748B),
                                modifier = Modifier.padding(start = 6.dp),
                            )
                        }
                    }

                    if (showDetails) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = section,
                                onValueChange = {
                                    section = it
                                    onUpdateFields(section, reason, comment)
                                },
                                label = { Text(s.sectionFieldLabel) },
                                singleLine = true,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { onInputFocusChanged(it.isFocused) },
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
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
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { onInputFocusChanged(it.isFocused) },
                            )
                        }
                    }
                }
                HorizontalDivider(thickness = 1.5.dp, color = DockBg)
            }

            if (!statusText.isNullOrBlank() && listTab == "DRAFT") {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (statusIsError) Color(0xFFFEF2F2) else Color(0xFFF8FAFC),
                    border = BorderStroke(1.dp, if (statusIsError) Color(0xFFDC2626) else OutlineBorderColor),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, top = 6.dp),
                ) {
                    Text(
                        statusText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (statusIsError) Color(0xFF991B1B) else DockBg,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                    )
                }
            }

            // Полоса переключения «Черновик / История» + быстрый поиск по списку
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DarkChip(
                    label = s.freeOpsTabDraft(state.draftItems.size),
                    selected = listTab == "DRAFT",
                    onClick = { listTab = "DRAFT" },
                )
                DarkChip(
                    label = s.freeOpsTabHistory(state.savedHistory.size),
                    selected = listTab == "HISTORY",
                    onClick = { listTab = "HISTORY" },
                )
            }

            if (state.draftItems.size > 3 || (listTab == "HISTORY" && state.savedHistory.size > 3)) {
                OutlinedTextField(
                    value = listSearch,
                    onValueChange = { listSearch = it },
                    placeholder = { Text(s.freeOpsSearchHistoryPlaceholder, fontSize = 11.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 3.dp)
                        .onFocusChanged { onInputFocusChanged(it.isFocused) },
                )
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (listTab == "DRAFT") {
                    if (state.needsMisSortPair) {
                        item(key = "mis-sort-pair") {
                            Text(
                                s.freeOperations.misSortPairRequired,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF475569),
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    }
                    if (filteredDraftItems.isEmpty()) {
                        item(key = "draft-empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 22.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    s.draftEmptyHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF64748B),
                                )
                            }
                        }
                    } else {
                        items(filteredDraftItems, key = { (idx, item) -> "${item.skuId}-${item.batchNumber}-$idx" }) { (idx, item) ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = Color.White),
                                border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 9.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        if (state.opType == "MIS_SORT") {
                                            Text(
                                                if (item.misSortDirection == "OUT") s.freeOperations.misSortFrom
                                                else s.freeOperations.misSortTo,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color(0xFF475569),
                                            )
                                        }
                                        Text(
                                            item.productName,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = DockBg,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val qtyStr = formatLineQuantity(item.qty, s.lang.code)
                                        Text(
                                            "${item.article} · $qtyStr ${item.baseUnit}" +
                                                (item.batchNumber?.let { "${s.seriesShortPrefix}$it" } ?: ""),
                                            fontSize = 10.sp,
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
                                            contentPadding = PaddingValues(horizontal = 9.dp),
                                            modifier = Modifier.height(30.dp),
                                        ) { Text("−1", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                                        DarkPrimaryButton(
                                            onClick = { onAdjustQty(idx, 1.0) },
                                            cornerRadius = 8.dp,
                                            contentPadding = PaddingValues(horizontal = 9.dp),
                                            modifier = Modifier.height(30.dp),
                                        ) { Text("+1", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                                        TextButton(
                                            onClick = { onRemoveItem(idx) },
                                            contentPadding = PaddingValues(horizontal = 4.dp),
                                            modifier = Modifier.height(30.dp),
                                        ) { Text("✕", color = Color(0xFFB91C1C), fontSize = 12.sp) }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    if (filteredHistory.isEmpty()) {
                        item(key = "history-empty") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 22.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(s.noMatchingTasks, style = MaterialTheme.typography.bodySmall, color = Color(0xFF64748B))
                            }
                        }
                    } else {
                        items(filteredHistory, key = { it.opId }) { h ->
                            val tName = typeLabels.firstOrNull { it.first == h.opType }?.second ?: h.opType
                            val statusCol = when {
                                h.syncStatus == "SYNCED" -> Color(0xFF047857)
                                h.syncStatus == "REJECTED" || !h.lastError.isNullOrBlank() -> Color(0xFFB91C1C)
                                else -> Color(0xFFB45309)
                            }
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = Color.White),
                                border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Column(modifier = Modifier.padding(9.dp)) {
                                    Text(
                                        "$tName${if (h.sectionCode.isNotBlank()) " · ${h.sectionCode}" else ""}",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = DockBg,
                                    )
                                    Text(h.deliveryStatus(s), fontSize = 11.sp, color = statusCol, fontWeight = FontWeight.SemiBold)
                                    if (h.reason.isNotBlank()) {
                                        Text(h.reason, fontSize = 11.sp, color = Color(0xFF64748B))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun FreeOperationEntity.deliveryStatus(s: AppStrings): String = when (syncStatus) {
    "SYNCED" -> s.freeOperations.sent(serverDraftId.orEmpty())
    "REJECTED" -> s.freeOperations.rejected(lastError.orEmpty())
    else -> lastError?.takeIf { it.isNotBlank() }?.let(s.freeOperations.retry) ?: s.freeOperations.pending
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun WarehouseDocumentScreen(
    state: ReceivingUiState,
    onBack: () -> Unit,
    onSync: () -> Unit,
    onOpenCamera: () -> Unit,
    onOpenLogs: () -> Unit,
    onDismissLastScan: () -> Unit,
    onContainerChanged: (String) -> Unit,
    onManualBarcodeSubmit: (String) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    onSelectLine: (String) -> Unit,
    onSelectPackage: (String?) -> Unit,
    onQuickAdjust: (Double) -> Unit,
    onEnterQuantity: (String, Double) -> Unit,
    onAcceptRemaining: (DocumentLineWithProduct) -> Unit,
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
    var discrepancyComment by remember(doc.docId) { mutableStateOf("") }
    var showDocMenu by remember { mutableStateOf(false) }
    var showManualInput by remember { mutableStateOf(false) }
    var showProductDetail by remember { mutableStateOf(false) }
    var quantityLineId by remember(doc.docId) { mutableStateOf<String?>(null) }
    var queueFilter by remember(doc.docId) { mutableStateOf("ALL") }
    val isShipping = doc.docType == "SHIPPING"
    val directShipment = doc.isDirectShipment(state.mdmConfig)
    val viewOnlyShipment = directShipment && !doc.nativePickingAvailable && doc.status in setOf("NEW", "IN_PROGRESS")
    val editableDocument = doc.canEditLines(state.mdmConfig)
    val canEdit = editableDocument && !state.isBusy
    val canFinish = canEdit && state.lines.isNotEmpty() &&
        (!doc.docId.startsWith("ship-") || state.lines.any { it.actualQty > 0.0 })
    val focusManager = LocalFocusManager.current
    val workListState = rememberLazyListState()
    LaunchedEffect(doc.docId, activeLine?.lineId) {
        workListState.scrollToItem(0)
    }

    val finishActionLabel = when (doc.docType) {
        "SHIPPING" -> s.finishShipping
        "INVENTORY" -> s.finishInventory
        else -> s.finishReceiving
    }

    val quantityLine = quantityLineId?.let { id -> state.lines.firstOrNull { it.lineId == id } }
    if (quantityLine != null && canEdit) {
        LineQuantityDialog(
            line = quantityLine,
            allowOverPlan = doc.allowOverReceipt,
            maxFractionDigits = if (directShipment) 3 else 6,
            onSetQuantity = { amount ->
                quantityLineId = null
                onEnterQuantity(quantityLine.lineId, amount)
            },
            onClose = { quantityLineId = null },
            onInputFocusChanged = onInputFocusChanged,
        )
    }

    if (showDocMenu) {
        val menuItems = buildList {
            if (isShipping && !directShipment && canEdit && activeLine != null &&
                !activeLine.plannedQtyHidden && activeLine.actualQty < activeLine.plannedQty) {
                add(
                    SheetMenuItem(
                        icon = DockIcon.TASKS,
                        title = s.shortageShort,
                        subtitle = activeLine.productName,
                        onClick = { onReportShortage(activeLine.lineId) },
                    )
                )
            }
            if (activeLine != null) {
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
            onOpenManualSeries = if (canEdit && !directShipment) {
                {
                    showProductDetail = false
                    onOpenManualSeries()
                }
            } else null,
            onDismiss = { showProductDetail = false },
        )
    }

    val manualSeriesSelection = state.phase4Overlay.manualSeriesSelection
    if (manualSeriesSelection != null && activeLine != null && editableDocument && !directShipment &&
        manualSeriesSelection.docId == doc.docId && manualSeriesSelection.lineId == activeLine.lineId) {
        ManualLineSeriesPicker(
            line = activeLine,
            current = state.activeSelection.seriesOverride,
            accepted = manualSeriesSelection.accepted,
            onSelect = onApplyManualSeries,
            onDismiss = onDismissManualSeries,
            onInputFocusChanged = onInputFocusChanged,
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
        val fields = SeriesFields.forPolicy(prompt.policy)
        val title = when {
            prompt.removing && fields.expiry && !fields.batch -> s.removeExpiryTitle
            prompt.removing -> s.removeSeriesTitle
            fields.expiry && (!fields.batch || !prompt.batch.isNullOrBlank()) -> s.requestExpiryTitle
            else -> s.seriesNotSetTitle
        }
        if (prompt.reductions.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = onCancelSeries,
                title = { Text(s.subtractQuantity) },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(prompt.productName, fontWeight = FontWeight.Bold)
                        prompt.reductions.forEach { series ->
                            val details = listOfNotNull(series.batch, series.expiry)
                            Text((details + "−${formatLineQuantity(series.quantity, s.lang.code)} ${activeLine?.baseUnit.orEmpty()}").joinToString(" · "))
                        }
                    }
                },
                confirmButton = {
                    DarkPrimaryButton(onClick = { onConfirmSeries(null, null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(s.save)
                    }
                },
                dismissButton = { TextButton(onClick = onCancelSeries) { Text(s.cancel) } },
            )
        } else if (prompt.acceptedSeries.isEmpty()) {
            SeriesEntryDialog(
                key = prompt, fields = fields, product = prompt.productName,
                title = title, confirmLabel = if (prompt.removing) s.subtractQuantity else s.acceptAction,
                initialBatch = prompt.batch, initialExpiry = prompt.expiry,
                onConfirm = onConfirmSeries, onDismiss = onCancelSeries, onInputFocusChanged = onInputFocusChanged,
            )
        } else {
            AlertDialog(
                onDismissRequest = onCancelSeries,
                title = { Text(title) },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(prompt.productName, style = MaterialTheme.typography.bodyMedium)
                        prompt.acceptedSeries.forEach { series ->
                            val details = listOfNotNull(series.batch, series.expiry)
                            DarkOutlineButton(
                                onClick = { onConfirmSeries(series.batch, series.expiry) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text((details + formatLineQuantity(series.quantity, s.lang.code)).joinToString(" · "))
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = onCancelSeries) { Text(s.cancel) } },
            )
        }
    }

    state.completionWarning?.let { warn ->
        AlertDialog(
            onDismissRequest = { if (!state.isCompletingDocument) onDismissDiscrepancies() },
            properties = DialogProperties(
                dismissOnBackPress = !state.isCompletingDocument,
                dismissOnClickOutside = !state.isCompletingDocument,
            ),
            title = {
                Text(
                    if (warn.staleParticipants.isNotEmpty()) s.participantsOfflineTitle
                    else if (isShipping) s.shippingDiscrepanciesTitle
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
                            s.discrepancyLine(
                                d.productName,
                                formatLineQuantity(d.actualQty, s.lang.code),
                                formatLineQuantity(d.plannedQty, s.lang.code),
                                s.formatConflict(d.conflictState),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = discrepancyComment,
                        onValueChange = { discrepancyComment = it },
                        label = { Text(s.commentLabel) },
                        enabled = !state.isCompletingDocument,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    warn.errorMessage?.let { message ->
                        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                DarkPrimaryButton(
                    onClick = {
                        focusManager.clearFocus()
                        onComplete(true, discrepancyComment)
                    },
                    enabled = !state.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(if (state.isCompletingDocument) s.finishInProgress else s.confirm) }
            },
            dismissButton = {
                TextButton(onClick = onDismissDiscrepancies, enabled = !state.isCompletingDocument) { Text(s.cancel) }
            },
        )
    }

    Scaffold(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        containerColor = Color(0xFFF1F5F9),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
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
                        s.pendingSendCount(state.pendingOutboxCount),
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
                actions = listOfNotNull(
                    DockAction(icon = DockIcon.BACK, label = s.dockBackList, onClick = onBack),
                    DockAction(
                        icon = DockIcon.CHECK,
                        label = when (doc.status) {
                            "COMPLETED" -> s.done
                            "COMPLETED_OFFLINE" -> s.statusCompletedOffline
                            else -> s.dockFinish
                        },
                        contentDescription = when {
                            state.isCompletingDocument -> s.finishInProgress
                            doc.status == "COMPLETED" -> s.documentCompleted
                            doc.status == "COMPLETED_OFFLINE" -> s.statusCompletedOffline
                            else -> finishActionLabel
                        },
                        highlighted = canFinish,
                        enabled = canFinish,
                        loading = state.isCompletingDocument,
                        onClick = { onComplete(false, "") },
                    ).takeUnless { viewOnlyShipment },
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

            LazyColumn(
                state = workListState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (viewOnlyShipment) {
                    item(key = "direct-shipment-hint") {
                        Surface(
                            color = Color(0xFFFFFBEB),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 6.dp),
                        ) {
                            val reason = doc.nativePickingReason?.takeIf { it.isNotBlank() }
                            val cachedLegacyOrder = state.session?.isOfflineLogin == true && !doc.docId.startsWith("ship-")
                            Text(
                                when {
                                    reason != null -> reason
                                    cachedLegacyOrder -> s.offlineShift.cachedShipment
                                    else -> s.directShipmentHint
                                },
                                color = Color(0xFF92400E),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }
                }
                if (isShipping && doc.activeOperatorsCsv.isNotBlank()) {
                    item(key = "shipment-participants") {
                        Text(
                            s.participantsPrefix + doc.activeOperatorsCsv,
                            color = Color(0xFF475569),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp),
                        )
                    }
                }
                item(key = "active-line") {
                    ActiveDocumentLine(
                        line = activeLine,
                        packages = state.activeSelection.availablePackages,
                        selectedPackage = activePkg,
                        seriesOverride = state.activeSelection.seriesOverride,
                        actionsEnabled = canEdit,
                        showActions = !viewOnlyShipment,
                        manualSeriesEnabled = !directShipment,
                        allowOverPlan = doc.allowOverReceipt,
                        showPlanRemainder = (doc.docType == "RECEIVING" || isShipping) && !doc.blindCount,
                        usePallets = doc.usePallets,
                        activeContainerId = state.activeContainerId,
                        mediaBaseUrl = state.mdmConfig.apiBaseUrl,
                        showManualInput = showManualInput,
                        manualBarcode = manualBarcode,
                        onContainerChanged = onContainerChanged,
                        onOpenCamera = onOpenCamera,
                        onToggleManualInput = { showManualInput = !showManualInput },
                        onManualBarcodeChange = { manualBarcode = it },
                        onManualBarcodeSubmit = {
                            if (manualBarcode.isNotBlank()) {
                                onManualBarcodeSubmit(manualBarcode)
                                manualBarcode = ""
                            }
                        },
                        onInputFocusChanged = onInputFocusChanged,
                        onOpenProductDetail = { showProductDetail = true },
                        onSelectPackage = onSelectPackage,
                        onOpenManualSeries = onOpenManualSeries,
                        onQuickAdjust = onQuickAdjust,
                        onOpenQuantity = if (editableDocument && activeLine != null) {
                            { quantityLineId = activeLine.lineId }
                        } else null,
                        onAcceptRemaining = onAcceptRemaining,
                        onOpenRecount = { activeLine?.let(onOpenRecount) },
                        onSync = onSync,
                    )
                }
                state.lastScan?.let { banner ->
                    item(key = "scan-result") {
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
                }
                item(key = "line-filters") {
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
                                label = if (isShipping) "${s.pickedLabel} ($doneCount)" else s.filterDone(doneCount),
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
                            modifier = Modifier.size(48.dp).semantics { contentDescription = s.refresh },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MinimalVectorIcon(
                                    icon = DockIcon.SYNC,
                                    color = if (state.isBusy) Color(0xFF94A3B8) else DockBg,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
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
                        Box(Modifier.padding(horizontal = 12.dp)) {
                            QueueLineCard(
                                line = line,
                                isSelected = line.lineId == activeLine?.lineId,
                                mediaBaseUrl = state.mdmConfig.apiBaseUrl,
                                editQuantityEnabled = canEdit,
                                onClick = { onSelectLine(line.lineId) },
                                onEditQuantity = if (editableDocument) { { quantityLineId = line.lineId } } else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun LineQuantityDialog(
    line: DocumentLineWithProduct,
    allowOverPlan: Boolean,
    maxFractionDigits: Int,
    onSetQuantity: (Double) -> Unit,
    onClose: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
    val s = LocalStrings.current
    var input by remember(line.lineId) { mutableStateOf("") }
    val amount = parseLineQuantity(input, maxFractionDigits)
    val exceedsPlan = amount != null && !allowOverPlan && !line.plannedQtyHidden &&
        exceedsRemainingPlan(quantityDelta(amount, line.actualQty), line.actualQty, line.plannedQty)
    val error = when {
        amount == null && maxFractionDigits == 3 && parseLineQuantity(input) != null -> s.shipmentQuantityPrecision
        input.isNotBlank() && amount == null -> s.invalidQuantity
        exceedsPlan -> s.quantityOutsidePlan
        else -> null
    }
    val validAmount = amount.takeIf { error == null }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(s.editLineQuantity) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(line.productName, fontWeight = FontWeight.Bold)
                Text("${s.actualQtyLabel}: ${formatLineQuantity(line.actualQty, s.lang.code)} ${line.baseUnit}")
                OutlinedTextField(
                    value = input,
                    onValueChange = { if (it.length <= MAX_QUANTITY_INPUT_LENGTH) input = it },
                    label = { Text("${s.quantityInputLabel}, ${line.baseUnit}") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = if (error == null) null else { { Text(error) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { validAmount?.let(onSetQuantity) }),
                    modifier = Modifier.fillMaxWidth().testTag("lineQuantityInput")
                        .semantics { testTagsAsResourceId = true }
                        .onFocusChanged { onInputFocusChanged(it.isFocused) },
                )
            }
        },
        confirmButton = {
            DarkPrimaryButton(
                onClick = { validAmount?.let(onSetQuantity) },
                enabled = validAmount != null,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(s.save) }
        },
        dismissButton = {
            TextButton(onClick = onClose) { Text(s.cancel) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveDocumentLine(
    line: DocumentLineWithProduct?,
    packages: List<PackageEntity>,
    selectedPackage: PackageEntity?,
    seriesOverride: SeriesOverride?,
    actionsEnabled: Boolean,
    showActions: Boolean,
    manualSeriesEnabled: Boolean,
    allowOverPlan: Boolean,
    showPlanRemainder: Boolean,
    usePallets: Boolean,
    activeContainerId: String,
    mediaBaseUrl: String,
    showManualInput: Boolean,
    manualBarcode: String,
    onContainerChanged: (String) -> Unit,
    onOpenCamera: () -> Unit,
    onToggleManualInput: () -> Unit,
    onManualBarcodeChange: (String) -> Unit,
    onManualBarcodeSubmit: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    onOpenProductDetail: () -> Unit,
    onSelectPackage: (String?) -> Unit,
    onOpenManualSeries: () -> Unit,
    onQuickAdjust: (Double) -> Unit,
    onOpenQuantity: (() -> Unit)?,
    onAcceptRemaining: (DocumentLineWithProduct) -> Unit,
    onOpenRecount: () -> Unit,
    onSync: () -> Unit,
) {
    val s = LocalStrings.current
    Column(
        modifier = Modifier.fillMaxWidth().background(Color.White),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (usePallets && showActions) {
                OutlinedTextField(
                    value = activeContainerId,
                    onValueChange = onContainerChanged,
                    enabled = actionsEnabled,
                    label = { Text(s.palletPlaceholder) },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (line == null) {
                    Text(s.noLinesYet, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                } else {
                    val seriesFields = SeriesFields.forPolicy(line.seriesPolicy)
                    val showSeries = showActions && manualSeriesEnabled && seriesFields != SeriesFields.NONE
                    val planned = !line.plannedQtyHidden && line.plannedQty > 0.0
                    val hasConflict = line.recountRequired || line.conflictState != "NONE"
                    val accent = when {
                        hasConflict -> Color(0xFFB45309)
                        planned && line.actualQty >= line.plannedQty -> Color(0xFF047857)
                        else -> DockBg
                    }
                    val progress = if (planned) {
                        (line.actualQty / line.plannedQty).toFloat().coerceIn(0f, 1f)
                    } else if (line.actualQty > 0.0) 1f else 0f
                    Row(
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpenProductDetail),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AsyncImage(
                            model = productThumbnailUrl(mediaBaseUrl, line.skuId, line.imageHash ?: "0"),
                            contentDescription = null,
                            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFFF1F5F9)),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                line.productName,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = DockBg,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val actual = formatLineQuantity(line.actualQty, s.lang.code)
                            val amount = if (line.plannedQtyHidden) actual
                                else "$actual / ${formatLineQuantity(line.plannedQty, s.lang.code)}"
                            val cell = line.expectedCellCode ?: s.noCellShort.takeUnless { showSeries }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    listOfNotNull("$amount ${line.baseUnit}", cell).joinToString(" · "),
                                    modifier = Modifier.align(Alignment.CenterVertically),
                                    fontWeight = FontWeight.SemiBold,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (showSeries) {
                                    val batch = if (seriesOverride == null) line.plannedBatchNumber else seriesOverride.batchNumber
                                    val expiry = if (seriesOverride == null) line.plannedExpiryDate else seriesOverride.expiryDateIso
                                    CompactLineSeriesButton(
                                        fields = seriesFields,
                                        batch = batch,
                                        expiry = expiry,
                                        enabled = actionsEnabled,
                                        onClick = onOpenManualSeries,
                                        modifier = Modifier.align(Alignment.CenterVertically),
                                    )
                                }
                            }
                            LinearProgressIndicator(
                                progress = { progress },
                                color = accent,
                                trackColor = Color(0xFFE2E8F0),
                                modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(16.dp)),
                            )
                        }
                    }
                    if (onOpenQuantity != null) {
                        LineQuantityEditButton(line, actionsEnabled, onOpenQuantity)
                    }
                }
                if (showActions) {
                    DocumentScanButton(DockIcon.CAMERA, s.scanWithCamera, actionsEnabled, onOpenCamera)
                    DocumentScanButton(DockIcon.KEYBOARD, s.barcodeKeyboard, actionsEnabled, onToggleManualInput)
                }
            }
            if (line == null) {
                DarkOutlineButton(
                    onClick = onSync,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(s.refresh) }
            } else if (showActions) {
                val packagesAvailable = packages.size > 1
                if (packagesAvailable || line.recountRequired) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (packagesAvailable) {
                            val index = packages.indexOfFirst { it.packageId == selectedPackage?.packageId }.coerceAtLeast(0)
                            DarkOutlineButton(
                                onClick = { onSelectPackage(packages[(index + 1) % packages.size].packageId) },
                                enabled = actionsEnabled,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) { Text(packages[index].name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        if (line.recountRequired) {
                            DarkOutlineButton(
                                onClick = onOpenRecount,
                                enabled = actionsEnabled,
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            ) { Text(s.recountShort) }
                        }
                    }
                }
                DocumentQuantityActions(
                    line = line,
                    step = selectedPackage?.multiplier ?: 1.0,
                    actionsEnabled = actionsEnabled,
                    allowOverPlan = allowOverPlan,
                    showRemainder = showPlanRemainder && !line.plannedQtyHidden,
                    onQuickAdjust = onQuickAdjust,
                    onAcceptRemaining = { onAcceptRemaining(line) },
                )
            }
            if (showManualInput && actionsEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = manualBarcode,
                        onValueChange = onManualBarcodeChange,
                        label = { Text(s.manualBarcodePlaceholder) },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { onManualBarcodeSubmit() }),
                        modifier = Modifier.weight(1f).onFocusChanged { onInputFocusChanged(it.isFocused) },
                    )
                    DarkPrimaryButton(
                        onClick = onManualBarcodeSubmit,
                        enabled = manualBarcode.isNotBlank(),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(s.ok) }
                }
            }
        }
        HorizontalDivider(color = OutlineBorderColor)
    }
}

@Composable
private fun DocumentScanButton(icon: DockIcon, label: String, enabled: Boolean, onClick: () -> Unit) {
    DarkOutlineButton(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(0.dp),
        modifier = Modifier.size(48.dp).semantics { contentDescription = label },
    ) {
        MinimalVectorIcon(icon = icon, color = if (enabled) DockBg else Color(0xFF94A3B8), modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun LineQuantityEditButton(line: DocumentLineWithProduct, enabled: Boolean, onClick: () -> Unit) {
    val s = LocalStrings.current
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)) {
        Icon(
            imageVector = Icons.Filled.Edit,
            contentDescription = "${s.editLineQuantity} · ${line.productName}",
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun DocumentQuantityActions(
    line: DocumentLineWithProduct,
    step: Double,
    actionsEnabled: Boolean,
    allowOverPlan: Boolean,
    showRemainder: Boolean,
    onQuickAdjust: (Double) -> Unit,
    onAcceptRemaining: () -> Unit,
) {
    val s = LocalStrings.current
    val remainder = receiptRemainder(line.plannedQty, line.actualQty)
    val canIncrease = allowOverPlan || line.plannedQtyHidden || !exceedsRemainingPlan(step, line.actualQty, line.plannedQty)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DarkOutlineButton(
            onClick = { onQuickAdjust(-1.0) },
            enabled = actionsEnabled && line.actualQty > 0.0,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("decreaseLineQuantity"),
        ) { Text("−${formatLineQuantity(step, s.lang.code)}", fontWeight = FontWeight.Bold) }
        DarkPrimaryButton(
            onClick = { onQuickAdjust(1.0) },
            enabled = actionsEnabled && canIncrease,
            modifier = Modifier.weight(1.6f).heightIn(min = 48.dp).testTag("increaseLineQuantity"),
        ) {
            Text("+${formatLineQuantity(step, s.lang.code)} ${line.baseUnit}", maxLines = 1, fontWeight = FontWeight.Bold)
        }
        if (showRemainder) {
            val label = formatLineQuantity(remainder, s.lang.code)
            DarkOutlineButton(
                onClick = onAcceptRemaining,
                enabled = actionsEnabled && remainder > 0.0,
                modifier = Modifier.weight(1.1f).heightIn(min = 48.dp).testTag("fillLineToPlan")
                    .semantics { contentDescription = "${s.acceptRemainder}: $label ${line.baseUnit}" },
            ) {
                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CompactLineSeriesButton(
    fields: SeriesFields,
    batch: String?,
    expiry: String?,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalStrings.current
    val expiryOnly = fields.expiry && !fields.batch
    val value = seriesLabel(batch?.takeIf { fields.batch }, expiry?.takeIf { fields.expiry }, s)
    val label = value.ifBlank { if (expiryOnly) s.lineSeries.expiry else s.lineSeries.batch }
    val description = if (expiryOnly) s.nextExpiryChip else s.seriesChip
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = modifier
            .widthIn(max = 112.dp)
            .heightIn(min = 28.dp)
            .clip(shape)
            .border(1.dp, Color(0xFFCBD5E1), shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (value.isEmpty()) description else "$description · $value" }
            .padding(horizontal = 6.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (fields.expiry) {
            Icon(Icons.Filled.DateRange, contentDescription = null, tint = DockBg, modifier = Modifier.size(13.dp))
        }
        Text(
            label, color = DockBg, style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ManualLineSeriesPicker(
    line: DocumentLineWithProduct,
    current: SeriesOverride?,
    accepted: List<AcceptedLineSeries>,
    onSelect: (String?, String?) -> Unit,
    onDismiss: () -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
) {
    val s = LocalStrings.current
    val fields = SeriesFields.forPolicy(line.seriesPolicy)
    val expiryOnly = fields.expiry && !fields.batch
    val batch = (if (current == null) line.plannedBatchNumber else current.batchNumber)?.takeIf { fields.batch }
    val expiry = (if (current == null) line.plannedExpiryDate else current.expiryDateIso)?.takeIf { fields.expiry }
    val hasCurrent = (batch != null || expiry != null) && fields.complete(batch, expiry)
    val choices = if (hasCurrent && accepted.none { it.batch == batch && it.expiry == expiry }) {
        accepted + AcceptedLineSeries(batch, expiry, 0.0)
    } else {
        accepted
    }
    var adding by remember(line.docId, line.lineId) { mutableStateOf(false) }

    if (choices.isNotEmpty() && !adding) {
        LineSeriesSheet(
            choices = choices,
            batch = batch,
            expiry = expiry,
            unit = line.baseUnit,
            addLabel = if (expiryOnly) s.lineSeries.addExpiry else s.lineSeries.addBatch,
            onSelect = onSelect,
            onAdd = { adding = true },
            onDismiss = onDismiss,
        )
    } else {
        val closeEntry = { if (choices.isEmpty()) onDismiss() else adding = false }
        if (expiryOnly) {
            ManualExpiryPicker(
                initialExpiry = expiry.orEmpty().takeUnless { adding }.orEmpty(),
                onChoose = { onSelect(null, it) },
                onDismiss = closeEntry,
            )
        } else {
            SeriesEntryDialog(
                key = line.lineId, fields = fields, product = line.productName,
                title = s.nextSeriesTitle, confirmLabel = s.apply,
                initialBatch = batch.takeUnless { adding }, initialExpiry = expiry.takeUnless { adding },
                onConfirm = onSelect, onDismiss = closeEntry, onInputFocusChanged = onInputFocusChanged,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LineSeriesSheet(
    choices: List<AcceptedLineSeries>,
    batch: String?,
    expiry: String?,
    unit: String,
    addLabel: String,
    onSelect: (String?, String?) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalStrings.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color.White,
        contentColor = DockBg,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(s.lineSeries.choices, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Column(
                modifier = Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                choices.forEach { series ->
                    val selected = series.batch == batch && series.expiry == expiry
                    val shape = RoundedCornerShape(8.dp)
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape)
                            .background(if (selected) Color(0xFFE9F8F1) else Color.White)
                            .border(1.dp, if (selected) Color(0xFF047857) else Color(0xFFCBD5E1), shape)
                            .selectable(selected, role = Role.RadioButton) { onSelect(series.batch, series.expiry) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selected) {
                            MinimalVectorIcon(DockIcon.CHECK, Color(0xFF047857), Modifier.size(16.dp))
                        }
                        Text(
                            seriesLabel(series.batch, series.expiry, s),
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            "${formatLineQuantity(series.quantity, s.lang.code)} $unit",
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            DarkPrimaryButton(onClick = onAdd, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text(addLabel)
            }
        }
    }
}

private fun seriesLabel(batch: String?, expiry: String?, s: AppStrings): String {
    val date = expiry?.takeIf(SeriesFields::validDate)?.let { iso ->
        val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(Locale.forLanguageTag(s.lang.code))
        LocalDate.parse(iso).format(format)
    }
    return listOfNotNull(batch?.takeIf { it.isNotBlank() }, date).joinToString(" · ")
}

@Composable
private fun SeriesEntryDialog(
    key: Any, fields: SeriesFields, product: String, title: String, confirmLabel: String,
    initialBatch: String?, initialExpiry: String?, onConfirm: (String?, String?) -> Unit,
    onDismiss: () -> Unit, onInputFocusChanged: (Boolean) -> Unit,
    plannedBatch: String? = null, plannedExpiry: String? = null,
    hint: String? = null,
) {
    val s = LocalStrings.current
    var batch by remember(key) { mutableStateOf(initialBatch.orEmpty()) }
    var expiry by remember(key) { mutableStateOf(initialExpiry.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(product, fontWeight = FontWeight.Bold)
                if (hint != null) Text(hint)
                if ((fields.batch && !plannedBatch.isNullOrBlank()) || (fields.expiry && !plannedExpiry.isNullOrBlank())) {
                    TextButton(onClick = { batch = plannedBatch.orEmpty(); expiry = plannedExpiry.orEmpty() }) {
                        Text(s.plannedSeriesBtn(if (fields.batch) plannedBatch.orEmpty() else "", if (fields.expiry) plannedExpiry.orEmpty() else ""))
                    }
                }
                if (fields.batch) {
                    OutlinedTextField(value = batch, onValueChange = { batch = it },
                        label = { Text(s.batchNumberShortLabel) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().onFocusChanged { onInputFocusChanged(it.isFocused) })
                }
                if (fields.expiry) {
                    ExpiryCalendarField(expiry, { expiry = it })
                    if (fields == SeriesFields.OPTIONAL && expiry.isNotBlank()) {
                        TextButton(onClick = { expiry = "" }) { Text(s.clearExpiry) }
                    }
                }
            }
        },
        confirmButton = {
            DarkPrimaryButton(
                onClick = { onConfirm(batch.trim().takeIf { fields.batch && it.isNotEmpty() },
                    expiry.takeIf { fields.expiry && it.isNotEmpty() }) },
                enabled = fields.complete(batch, expiry), modifier = Modifier.height(38.dp),
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s.cancel) } },
    )
}

@Composable
private fun ExpiryCalendarField(isoDate: String, onSelect: (String) -> Unit) {
    CalendarField(isoDate, LocalStrings.current.expiryFieldLabel, onSelect)
}

@Composable
private fun CalendarField(isoDate: String, label: String, onSelect: (String) -> Unit) {
    val context = LocalContext.current
    val locale = Locale.forLanguageTag(LocalStrings.current.lang.code)
    val selected = isoDate.takeIf(SeriesFields::validDate)?.let(LocalDate::parse)
    val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
    OutlinedButton(onClick = {
        createDatePicker(context, locale, selected, onSelect).show()
    }, modifier = Modifier.fillMaxWidth()) {
        Text(listOfNotNull(label, selected?.format(formatter)).joinToString(" · "))
    }
}

@Composable
private fun ManualExpiryPicker(
    initialExpiry: String,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val locale = Locale.forLanguageTag(LocalStrings.current.lang.code)
    val chooseDate by rememberUpdatedState(onChoose)
    val dismiss by rememberUpdatedState(onDismiss)
    DisposableEffect(context, locale, initialExpiry) {
        val selected = initialExpiry.takeIf(SeriesFields::validDate)?.let(LocalDate::parse)
        var confirmed = false
        val dialog = createDatePicker(context, locale, selected) {
            confirmed = true
            chooseDate(it)
        }
        dialog.setOnDismissListener { if (!confirmed) dismiss() }
        dialog.show()
        onDispose {
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
    }
}

private fun createDatePicker(
    context: Context,
    locale: Locale,
    selected: LocalDate?,
    onSelect: (String) -> Unit,
): DatePickerDialog {
    val day = selected ?: LocalDate.now()
    val themed = ContextThemeWrapper(context, android.R.style.Theme_Material_Light_Dialog_Alert)
    themed.applyOverrideConfiguration(Configuration().apply { setLocale(locale) })
    return DatePickerDialog(themed, { _, year, month, date ->
        onSelect(LocalDate.of(year, month + 1, date).toString())
    }, day.year, day.monthValue - 1, day.dayOfMonth)
}

@Composable
private fun ProductDetailDialog(
    line: DocumentLineWithProduct,
    packages: List<PackageEntity>,
    selectedPackage: PackageEntity?,
    seriesOverride: SeriesOverride?,
    mediaBaseUrl: String,
    onSelectPackage: (String?) -> Unit,
    onOpenManualSeries: (() -> Unit)?,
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
                    val thumbnail = productThumbnailUrl(mediaBaseUrl, line.skuId, line.imageHash ?: "0")
                    var unavailable by remember(thumbnail) { mutableStateOf(false) }
                    if (unavailable) {
                        Text(
                            s.productPhotoUnavailable,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    } else {
                        AsyncImage(
                            model = thumbnail,
                            contentDescription = line.productName,
                            modifier = Modifier.size(140.dp),
                            onError = { unavailable = true },
                        )
                    }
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
                    !line.plannedBatchNumber.isNullOrBlank() || !line.plannedExpiryDate.isNullOrBlank() -> s.plannedSeriesInfo(line.plannedBatchNumber.orEmpty(), line.plannedExpiryDate)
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
                if (line.seriesPolicy != "NONE" && onOpenManualSeries != null) {
                    DarkOutlineButton(
                        onClick = onOpenManualSeries,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(s.editCreateSeriesBtn) }
                }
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
    editQuantityEnabled: Boolean,
    onClick: () -> Unit,
    onEditQuantity: (() -> Unit)?,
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
            modifier = Modifier.padding(start = 8.dp, end = if (onEditQuantity == null) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = productThumbnailUrl(mediaBaseUrl, line.skuId, line.imageHash ?: "0"),
                contentDescription = line.productName,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0xFFF1F5F9)),
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f).padding(vertical = 6.dp)) {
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
            Column(modifier = Modifier.widthIn(max = 96.dp), horizontalAlignment = Alignment.End) {
                Text(
                    if (line.plannedQtyHidden) formatLineQuantity(line.actualQty, s.lang.code)
                    else "${formatLineQuantity(line.actualQty, s.lang.code)} / ${formatLineQuantity(line.plannedQty, s.lang.code)}",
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
            if (onEditQuantity != null) {
                LineQuantityEditButton(line, editQuantityEnabled, onEditQuantity)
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
                    model = productThumbnailUrl(mediaBaseUrl, banner.skuId),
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

@Composable
private fun ConnectionTestLayout(
    offline: Boolean,
    onToggle: () -> Unit,
    onOpenLanguage: (() -> Unit)?,
    onSignInOnline: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val strings = LocalStrings.current
    val showOfflineNotice = offline || onSignInOnline != null
    val background = if (showOfflineNotice) Color(0xFF78350F) else Color(0xFF0F172A)
    val actionLabel = when {
        offline -> strings.reconnectAction
        onSignInOnline != null -> strings.offlineShift.signInOnline
        else -> strings.disconnectAction
    }
    Column(Modifier.fillMaxSize().background(background).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (showOfflineNotice) {
                Text(
                    text = if (offline) strings.offlineSimulationActive else strings.offlineShift.title,
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            TextButton(onClick = if (offline) onToggle else onSignInOnline ?: onToggle) {
                Text(actionLabel, color = Color.White)
            }
            if (onOpenLanguage != null) {
                TextButton(
                    onClick = onOpenLanguage,
                    modifier = Modifier.semantics { contentDescription = strings.languageMenuTitle },
                ) {
                    MinimalVectorIcon(DockIcon.GLOBE, DockAccent, Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.lang.shortLabel, color = Color.White)
                }
            }
        }
        Surface(modifier = Modifier.fillMaxSize()) { content() }
    }
}
