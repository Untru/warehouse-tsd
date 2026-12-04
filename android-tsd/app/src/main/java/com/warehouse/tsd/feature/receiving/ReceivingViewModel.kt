package com.warehouse.tsd.feature.receiving

import androidx.lifecycle.ViewModel
import com.warehouse.tsd.ui.i18n.AppStrings
import com.warehouse.tsd.ui.i18n.stringsForCode
import androidx.lifecycle.viewModelScope
import com.warehouse.tsd.core.auth.AuthRepository
import com.warehouse.tsd.core.auth.LoginResult
import com.warehouse.tsd.core.auth.OperatorSession
import com.warehouse.tsd.core.database.AcceptedLineSeries
import com.warehouse.tsd.core.database.BarcodeLookupResult
import com.warehouse.tsd.core.database.DocumentEntity
import com.warehouse.tsd.core.database.DocumentLineEntity
import com.warehouse.tsd.core.database.DocumentLineWithProduct
import com.warehouse.tsd.core.database.FreeOperationEntity
import com.warehouse.tsd.core.database.PackageEntity
import com.warehouse.tsd.core.database.ScanEventEntity
import com.warehouse.tsd.core.database.TerminalOperationIssue
import com.warehouse.tsd.core.database.WarehouseDao
import com.warehouse.tsd.core.database.cacheKey
import com.warehouse.tsd.core.diagnostics.RingLogger
import com.warehouse.tsd.core.feedback.FeedbackType
import com.warehouse.tsd.core.feedback.WarehouseFeedbackManager
import com.warehouse.tsd.core.gs1.Gs1Parser
import com.warehouse.tsd.core.gs1.ParsedBarcode
import com.warehouse.tsd.core.mdm.MdmConfig
import com.warehouse.tsd.core.mdm.MdmConfigRepository
import com.warehouse.tsd.core.network.BffClientFactory
import com.warehouse.tsd.core.network.OperatorAccessSnapshot
import com.warehouse.tsd.core.network.canonicalTerminalUrl
import com.warehouse.tsd.core.network.isDirectTerminalEndpoint
import com.warehouse.tsd.core.network.DiscrepancyDto
import com.warehouse.tsd.core.network.FreeOperationItemDto
import com.warehouse.tsd.core.network.PrintLabelRequestDto
import com.warehouse.tsd.core.network.ConnectionSimulation
import com.warehouse.tsd.core.network.SseEventStream
import com.warehouse.tsd.core.network.StaleParticipantDto
import kotlinx.serialization.builtins.ListSerializer
import com.warehouse.tsd.core.print.ZplLabelBuilder
import com.warehouse.tsd.core.scanner.ScanEvent
import com.warehouse.tsd.core.scanner.ScanInputRouter
import com.warehouse.tsd.core.scanner.ScanSource
import com.warehouse.tsd.core.sync.CompleteResult
import com.warehouse.tsd.core.sync.SyncManager
import com.warehouse.tsd.core.update.AppUpdateInfoDto
import com.warehouse.tsd.core.update.InstallLaunchResult
import com.warehouse.tsd.core.update.OtaUpdateManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import com.warehouse.tsd.core.database.RECEIPT_REMAINDER_SOURCE
import com.warehouse.tsd.core.database.receiptRemainder
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

data class LastScanBanner(
    val barcode: String,
    val productName: String?,
    val skuId: String?,
    val source: ScanSource,
    val statusText: String,
    val isError: Boolean,
    val isWarning: Boolean = false,
)

data class SeriesPrompt(
    val productName: String,
    val policy: String,
    val batch: String?,
    val expiry: String?,
    val removing: Boolean = false,
    val accept: suspend (String?, String?) -> Unit,
    val acceptedSeries: List<AcceptedLineSeries> = emptyList(),
    val reductions: List<AcceptedLineSeries> = emptyList(),
)

data class CompletionWarning(
    val discrepancies: List<DiscrepancyDto> = emptyList(),
    val staleParticipants: List<StaleParticipantDto> = emptyList(),
    val message: String = "",
    val errorMessage: String? = null,
)

data class RecountPrompt(
    val lineId: String,
    val productName: String,
    val currentActual: Double,
)

data class SeriesOverride(
    val batchNumber: String? = null,
    val expiryDateIso: String? = null,
    val isNew: Boolean = true,
)

data class ManualSeriesSelection(
    val docId: String,
    val lineId: String,
    val accepted: List<AcceptedLineSeries>,
)

data class Phase4UiOverlay(
    val recountPrompt: RecountPrompt? = null,
    val zplPreviewTitle: String? = null,
    val zplPreviewText: String? = null,
    val manualSeriesSelection: ManualSeriesSelection? = null,
    val lookupSkuId: String? = null,
    val lookupImageHash: String? = null,
    val lookupProductName: String? = null,
)

data class ActiveItemSelection(
    val selectedLineId: String? = null,
    val availablePackages: List<PackageEntity> = emptyList(),
    val selectedPackageId: String? = null,
    val seriesOverride: SeriesOverride? = null,
)

data class OtaUiState(
    val availableUpdate: AppUpdateInfoDto? = null,
    val isChecking: Boolean = false,
    val downloadProgress: Int? = null,
    val statusText: String? = null,
    val downloadedApkPath: String? = null,
)

data class FreeOpsUiState(
    val isOpen: Boolean = false,
    val opType: String = "WRITE_OFF", // WRITE_OFF, STOCK_IN, MIS_SORT, ADHOC_COUNT
    val sectionCode: String = "",
    val reason: String = "",
    val comment: String = "",
    val draftItems: List<FreeOperationItemDto> = emptyList(),
    val savedHistory: List<FreeOperationEntity> = emptyList(),
    val statusMessage: String? = null,
    val statusIsError: Boolean = false,
    val savingOperationId: String? = null,
    val latestSavedOperationId: String? = null,
) {
    val needsMisSortPair: Boolean
        get() = opType == "MIS_SORT" && (draftItems.size != 2 ||
            draftItems.map { it.misSortDirection }.toSet() != setOf("OUT", "IN") ||
            draftItems.distinctBy { it.skuId to it.characteristicId }.size != 2)

    val canSave: Boolean
        get() = savingOperationId == null && draftItems.isNotEmpty() && !needsMisSortPair
}

data class ReceivingUiState(
    val session: OperatorSession? = null,
    val documents: List<DocumentEntity> = emptyList(),
    val activeDocument: DocumentEntity? = null,
    val lines: List<DocumentLineWithProduct> = emptyList(),
    val pendingOutboxCount: Int = 0,
    val mdmConfig: MdmConfig = MdmConfig(),
    val lastScan: LastScanBanner? = null,
    val loginError: String? = null,
    val scannedBadge: String? = null,
    val syncStatusText: String? = null,
    val isBusy: Boolean = false,
    val isCompletingDocument: Boolean = false,
    val activeContainerId: String = "",
    val pendingSeriesPrompt: SeriesPrompt? = null,
    val completionWarning: CompletionWarning? = null,
    val activeToolModal: String? = null, // "LOOKUP" | "TRANSFER"
    val toolResultText: String? = null,
    val phase4Overlay: Phase4UiOverlay = Phase4UiOverlay(),
    val activeSelection: ActiveItemSelection = ActiveItemSelection(),
    val otaState: OtaUiState = OtaUiState(),
    val freeOps: FreeOpsUiState = FreeOpsUiState(),
    val warehouseId: String = "",
    val workspaceAvailable: Boolean = false,
    val terminalContextId: String? = null,
    val terminalRegistrationId: String? = null,
    val terminalRegistrationMessage: String? = null,
    val terminalOperationIssues: List<TerminalOperationIssue> = emptyList(),
) {
    val activeLine: DocumentLineWithProduct?
        get() = lines.firstOrNull { it.lineId == activeSelection.selectedLineId }
            ?: lines.firstOrNull { !it.plannedQtyHidden && it.actualQty < it.plannedQty }
            ?: lines.firstOrNull()

    val activePackage: PackageEntity?
        get() = activeSelection.availablePackages.firstOrNull { it.packageId == activeSelection.selectedPackageId }
            ?: activeSelection.availablePackages.firstOrNull { it.isDefault }
            ?: activeSelection.availablePackages.firstOrNull()
}

@OptIn(ExperimentalCoroutinesApi::class)
class ReceivingViewModel(
    private val dao: WarehouseDao,
    private val scanRouter: ScanInputRouter,
    private val mdmRepo: MdmConfigRepository,
    private val authRepo: AuthRepository,
    private val syncManager: SyncManager,
    private val feedback: WarehouseFeedbackManager,
    private val otaManager: OtaUpdateManager? = null,
    private val deviceId: String = "ANDROID-TSD-01",
) : ViewModel() {

    private val activeDocId = MutableStateFlow<String?>(null)
    private val lastScan = MutableStateFlow<LastScanBanner?>(null)
    private val loginError = MutableStateFlow<String?>(null)
    private val scannedBadge = MutableStateFlow<String?>(null)
    private val syncStatusText = MutableStateFlow<((AppStrings) -> String)?>(null)
    private val isBusy = MutableStateFlow(false)
    private val isCompletingDocument = MutableStateFlow(false)
    private val documentActionsBlocked: Boolean
        get() = isBusy.value || isCompletingDocument.value || phase4Overlay.value.manualSeriesSelection != null
    private val activeContainerId = MutableStateFlow("")
    private val pendingSeriesPrompt = MutableStateFlow<SeriesPrompt?>(null)
    private val completionWarning = MutableStateFlow<CompletionWarning?>(null)
    private val activeToolModal = MutableStateFlow<String?>(null)
    private val toolResultText = MutableStateFlow<String?>(null)
    private val phase4Overlay = MutableStateFlow(Phase4UiOverlay())
    private val selectedLineId = MutableStateFlow<String?>(null)
    private val selectedPackageId = MutableStateFlow<String?>(null)
    private val activeSeriesOverride = MutableStateFlow<SeriesOverride?>(null)
    private val otaState = MutableStateFlow(OtaUiState())
    private val _otaCheckNotices = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val otaCheckNotices = _otaCheckNotices.asSharedFlow()
    private var notifyOtaCheckResult = false
    private val freeOpsDraft = MutableStateFlow(FreeOpsUiState())
    private val freeOperationScans = Mutex()

    private data class WorkspaceAccess(
        val session: OperatorSession?,
        val visible: Boolean,
        val warehouseId: String,
        val contextId: String?,
        val cacheKey: String = "",
    )

    private val workspace = combine(authRepo.session, mdmRepo.config, dao.observeTerminalSyncState()) { session, config, state ->
        if (session == null || !syncManager.isCurrentEndpoint(config, session)) {
            return@combine WorkspaceAccess(null, false, "", null)
        }
        val expected = syncManager.terminalContext(config, session)
        if (expected == null && state == null) return@combine WorkspaceAccess(session, true, config.warehouseId, null)
        if (expected == null || state?.contextId != expected || !state.ready) {
            return@combine WorkspaceAccess(session, false, "", expected)
        }
        val rules = state.accessJson?.let { BffClientFactory.json.decodeFromString<OperatorAccessSnapshot>(it) }
        val effective = if (rules == null) session else session.copy(role = rules.role, accessRules = rules.accessRules)
        WorkspaceAccess(effective, true, state.warehouseId, expected, state.cacheKey)
    }

    private val operatorFreeOperations = authRepo.session.flatMapLatest { session ->
        if (session == null) flowOf(emptyList()) else dao.observeFreeOperations(session.operatorId)
    }

    private val freeOpsFlow = combine(freeOpsDraft, operatorFreeOperations) { draft, history ->
        draft.copy(savedHistory = history)
    }

    private val activeDocFlow = activeDocId.flatMapLatest { id ->
        if (id == null) flowOf(null) else combine(dao.observeDocument(id), workspace) { doc, access ->
            if (doc == null || !access.visible || doc.terminalCacheKey != access.cacheKey ||
                access.session?.canAccessDocument(doc) != true ||
                (access.contextId != null && doc.warehouseId != access.warehouseId) || doc.status == "ARCHIVED" ||
                (doc.docId.startsWith("plan-") && doc.status in setOf("COMPLETED", "RECEIPT_REVIEW"))) {
                if (activeDocId.value == id) closeDocumentScreen()
                null
            } else {
                doc
            }
        }
    }

    private val activeLinesFlow = activeDocId.flatMapLatest { id ->
        if (id == null) flowOf(emptyList()) else dao.observeDocumentLines(id)
    }

    private val activeLinePackagesFlow = combine(activeLinesFlow, selectedLineId) { lines, selId ->
        val line = lines.firstOrNull { it.lineId == selId }
            ?: lines.firstOrNull { !it.plannedQtyHidden && it.actualQty < it.plannedQty }
            ?: lines.firstOrNull()
        line?.skuId
    }.distinctUntilChanged().flatMapLatest { sku ->
        if (sku == null) flowOf(emptyList()) else dao.observePackagesForSku(sku)
    }

    private val activeSelectionFlow = combine(
        selectedLineId,
        activeLinePackagesFlow,
        selectedPackageId,
        activeSeriesOverride,
    ) { selLine, pkgs, selPkg, serOv ->
        ActiveItemSelection(
            selectedLineId = selLine,
            availablePackages = pkgs,
            selectedPackageId = selPkg,
            seriesOverride = serOv,
        )
    }

    val uiState: StateFlow<ReceivingUiState> = combine(
        combine(workspace, dao.observeDocuments(), activeDocFlow, activeLinesFlow) { s, docs, cur, lines ->
            Quad(s, docs, cur, lines)
        },
        combine(dao.observePendingOutboxCount(), mdmRepo.config, lastScan, loginError,
            combine(syncManager.registrationNotice, dao.observeTerminalOperationIssues()) { notice, failures ->
                notice to failures
            },
        ) { outbox, cfg, scan, lErr, terminal ->
            UiSource(outbox, cfg, scan, lErr, terminal.first, terminal.second)
        },
        combine(syncStatusText, isBusy, isCompletingDocument, scannedBadge, activeContainerId) { status, busy, completing, badge, container ->
            DocumentStatus(status, busy, completing, badge, container)
        },
        combine(pendingSeriesPrompt, completionWarning, activeToolModal, toolResultText) { sp, cw, tool, res ->
            Quad(sp, cw, tool, res)
        },
        combine(phase4Overlay, activeSelectionFlow, otaState, freeOpsFlow) { p4, sel, ota, free ->
            Quad(p4, sel, ota, free)
        },
    ) { a, b, c, d, p4SelOtaFree ->
        val access = a.first
        val session = access.session?.takeIf { syncManager.isCurrentEndpoint(b.config, it) }
        fun canShow(doc: DocumentEntity): Boolean = access.visible && doc.terminalCacheKey == access.cacheKey &&
            session?.canAccessDocument(doc) == true &&
            (access.contextId == null || doc.warehouseId == access.warehouseId)
        val visibleDocs = a.second.filter(::canShow)
        val visibleDocument = a.third?.takeIf(::canShow)
        ReceivingUiState(
            session = session,
            documents = visibleDocs,
            activeDocument = visibleDocument,
            lines = if (visibleDocument == null) emptyList() else a.fourth.filter {
                it.docId == visibleDocument.docId && it.terminalCacheKey == access.cacheKey
            },
            pendingOutboxCount = if (access.visible) b.outbox else 0,
            mdmConfig = b.config,
            lastScan = b.scan.takeIf { access.visible },
            loginError = b.loginError,
            syncStatusText = c.status?.invoke(stringsForCode(b.config.appLanguage)),
            isBusy = c.busy || c.completing,
            isCompletingDocument = c.completing,
            scannedBadge = c.scannedBadge,
            activeContainerId = c.containerId,
            pendingSeriesPrompt = d.first,
            completionWarning = d.second,
            activeToolModal = d.third,
            toolResultText = d.fourth,
            phase4Overlay = p4SelOtaFree.first,
            activeSelection = p4SelOtaFree.second,
            otaState = p4SelOtaFree.third,
            freeOps = if (access.visible) p4SelOtaFree.fourth else FreeOpsUiState(),
            warehouseId = access.warehouseId,
            workspaceAvailable = access.visible && session != null,
            terminalContextId = access.contextId,
            terminalRegistrationId = syncManager.registrationId(b.config),
            terminalRegistrationMessage = b.registration?.takeIf { it.contextId == access.contextId }?.message,
            terminalOperationIssues = if (access.visible) b.failures.filter { it.contextId == access.contextId }
                else emptyList(),
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ReceivingUiState(mdmConfig = mdmRepo.config.value),
    )

    private val localScanWrite = Mutex()
    private val quantityAdjustment = Mutex()
    private val sseStream = SseEventStream()
    private val lastActivityEpochMs = MutableStateFlow(System.currentTimeMillis())

    init {
        viewModelScope.launch {
            combine(authRepo.session, mdmRepo.config) { session, cfg -> session to cfg }.collect { (session, cfg) ->
                if (session != null && !syncManager.isCurrentEndpoint(cfg, session)) {
                    logoutWithNotice("Адрес сервера изменился. Войдите ещё раз.")
                }
            }
        }
        viewModelScope.launch {
            var previousCache: String? = null
            workspace.map { it.cacheKey to it.visible }.distinctUntilChanged().collect { (cache, visible) ->
                val hasNewCache = previousCache != null && previousCache != cache
                previousCache = cache
                if (!visible || hasNewCache) {
                    closeDocumentScreen()
                    freeOpsDraft.value = FreeOpsUiState()
                    activeToolModal.value = null
                    toolResultText.value = null
                    phase4Overlay.value = Phase4UiOverlay()
                    completionWarning.value = null
                }
            }
        }
        viewModelScope.launch {
            scanRouter.events.collect { event ->
                recordUserActivity()
                RingLogger.log("SCAN", "${event.source}: ${event.rawData}")
                if (authRepo.session.value == null) {
                    scannedBadge.value = event.rawData.trim()
                    feedback.play(FeedbackType.SCAN_OK)
                    loginError.value = null
                } else if (activeToolModal.value == "LOOKUP") {
                    runLookup(event.rawData)
                } else if (freeOpsDraft.value.isOpen) {
                    addFreeOpBarcode(event.rawData)
                } else if (activeDocId.value != null) {
                    if (pendingSeriesPrompt.value != null) {
                        feedback.play(FeedbackType.SCAN_ERROR)
                    } else {
                        processReceivingScan(event)
                    }
                }
            }
        }

        // Живое обновление совместной приёмки по SSE (только в режиме BFF; в прямом режиме 1С с Basic Auth используется периодический delta-опрос)
        viewModelScope.launch {
            combine(authRepo.session, mdmRepo.config, ConnectionSimulation.offline) { session, cfg, offline ->
                cfg.apiBaseUrl.takeIf { !offline && !cfg.isDirectTerminalEndpoint() && !session?.accessToken.isNullOrBlank() }
            }.distinctUntilChanged().flatMapLatest { url ->
                if (url == null) flowOf() else sseStream.observeEvents { url }
            }.collect { eventName ->
                RingLogger.log("SSE", "Event received: $eventName -> syncing")
                if (eventName == "app_update_available") {
                    checkForOtaUpdate(manual = false)
                } else {
                    syncManager.syncAll()
                }
            }
        }

        // Restore or begin the delivery session immediately after updating the application.
        if (mdmRepo.config.value.isDirectTerminalEndpoint() && !authRepo.session.value?.accessToken.isNullOrBlank()) {
            syncNow()
        }

        // Тихая проверка OTA-обновления APK при запуске приложения
        checkForOtaUpdate(manual = false)

        viewModelScope.launch {
            syncManager.planConfirmations.collect { confirmation ->
                val session = authRepo.session.value ?: return@collect
                val config = mdmRepo.config.value
                if (session.operatorId == confirmation.operatorId && syncManager.isCurrentEndpoint(config, session) &&
                    syncManager.terminalContext(config, session).orEmpty() == confirmation.contextId) {
                    syncStatusText.value = {
                        if (confirmation.shipment) it.shipment.completedWithOrder(confirmation.number)
                        else it.receiptCompleted(confirmation.number)
                    }
                }
            }
        }

        // Периодическая фоновая синхронизация по интервалу из MDM (sync_interval_sec)
        viewModelScope.launch {
            combine(authRepo.session, mdmRepo.config) { s, cfg ->
                (s != null && !s.accessToken.isNullOrBlank()) to cfg.syncIntervalSec.coerceAtLeast(10)
            }.distinctUntilChanged().collectLatest { (canSync, intervalSec) ->
                if (!canSync) return@collectLatest
                while (isActive) {
                    delay(intervalSec * 1_000L)
                    RingLogger.log("MDM-SYNC", "Periodic sync every ${intervalSec}s")
                    syncManager.syncAll()
                }
            }
        }

        // Автоблокировка смены по простою согласно политике MDM (offline_pin_timeout_min)
        viewModelScope.launch {
            combine(authRepo.session, mdmRepo.config, lastActivityEpochMs) { s, cfg, ts ->
                Triple(s != null, cfg.offlinePinTimeoutMin.coerceAtLeast(1), ts)
            }.collectLatest { (isLoggedIn, timeoutMin, _) ->
                if (!isLoggedIn) return@collectLatest
                delay(timeoutMin * 60_000L)
                RingLogger.log("MDM-LOCK", "Idle timeout reached (${timeoutMin}m) -> locking session")
                logoutWithNotice("Сессия заблокирована по простою ($timeoutMin мин). Отсканируйте бейдж.")
            }
        }
    }

    fun recordUserActivity() {
        lastActivityEpochMs.value = System.currentTimeMillis()
    }

    private fun logoutWithNotice(notice: String) {
        scannedBadge.value = null
        authRepo.logout()
        activeDocId.value = null
        lastScan.value = null
        loginError.value = notice
    }

    fun sendDiagnosticLogs() {
        viewModelScope.launch {
            isBusy.value = true
            val ok = syncManager.uploadDiagnosticLogs()
            syncStatusText.value = { if (ok) "Логи ТСД отправлены на сервер" else "Не удалось отправить логи (нет сети)" }
            isBusy.value = false
        }
    }

    fun openToolModal(tool: String?) {
        activeToolModal.value = tool
        toolResultText.value = null
        phase4Overlay.value = phase4Overlay.value.copy(
            lookupSkuId = null, lookupImageHash = null, lookupProductName = null,
        )
    }

    fun runLookup(code: String) {
        if (code.isBlank()) return
        viewModelScope.launch {
            isBusy.value = true
            val res = syncManager.lookupCode(code)
            res.onSuccess { dto ->
                val strings = stringsForCode(mdmRepo.config.value.appLanguage)
                feedback.play(FeedbackType.SCAN_OK)
                phase4Overlay.value = phase4Overlay.value.copy(
                    lookupSkuId = dto.product?.skuId,
                    lookupImageHash = dto.product?.imageHash,
                    lookupProductName = dto.product?.name,
                )
                val language = strings.lang.code
                toolResultText.value = if (dto.type == "CELL") {
                    val itemsTxt = dto.items.joinToString("\n") {
                        "• ${it.productName} · ${formatLineQuantity(it.qty, language)} ${it.baseUnit}" +
                            (it.expiryDate?.let { d -> " (до $d)" } ?: "")
                    }.ifBlank { "Ячейка пуста" }
                    "Ячейка ${dto.cellCode} (${dto.zone})\n$itemsTxt"
                } else if (dto.type == "PRODUCT_OFFLINE") {
                    val infoTxt = dto.stockByCell.joinToString("\n") { "• ${it.cellCode}" }
                    "${dto.product?.name} (${dto.product?.article})\nЕИ: ${dto.product?.baseUnit}\n$infoTxt"
                } else {
                    val unit = dto.product?.baseUnit.orEmpty()
                    val warehouses = dto.stockByWarehouse?.joinToString("\n") {
                        "• ${it.warehouseName} · ${formatLineQuantity(it.qty, language)} $unit".trimEnd()
                    }?.ifBlank { strings.lookupNoWarehouseStock }
                    val locations = warehouses ?: dto.stockByCell.joinToString("\n") {
                        "• ${it.cellCode} · ${formatLineQuantity(it.qty, language)}" +
                            (it.expiryDate?.let { d -> " (FEFO до $d)" } ?: "")
                    }.ifBlank { strings.lookupNoBinStock }
                    val total = "${strings.lookupTotal} · ${formatLineQuantity(dto.totalQty, language)} $unit".trimEnd()
                    "${dto.product?.name} (${dto.product?.article})\n$total\n$locations"
                }
            }.onFailure { err ->
                feedback.play(FeedbackType.SCAN_ERROR)
                phase4Overlay.value = phase4Overlay.value.copy(
                    lookupSkuId = null, lookupImageHash = null, lookupProductName = null,
                )
                toolResultText.value = "Ошибка поиска: ${err.message}"
            }
            isBusy.value = false
        }
    }

    fun runTransfer(fromCell: String, toCell: String, rawBarcode: String, qty: Double) {
        viewModelScope.launch {
            isBusy.value = true
            val res = syncManager.transferStock(fromCell, toCell, rawBarcode, qty)
            res.onSuccess { dto ->
                feedback.play(FeedbackType.SCAN_OK)
                toolResultText.value = "Перемещено ${dto.qty}: ${dto.fromCell} → ${dto.toCell} (${dto.movementId})"
            }.onFailure { err ->
                feedback.play(FeedbackType.SCAN_ERROR)
                toolResultText.value = "Ошибка перемещения: ${err.message}"
            }
            isBusy.value = false
        }
    }

    fun reportShortage(lineId: String) {
        val doc = uiState.value.activeDocument?.takeIf { it.docId == activeDocId.value } ?: return
        if (documentActionsBlocked || doc.docType != "SHIPPING" || !doc.canEditLines(mdmRepo.config.value)) return
        val docId = doc.docId
        viewModelScope.launch {
            isBusy.value = true
            val ok = syncManager.reportLineShortage(docId, lineId)
            feedback.play(if (ok) FeedbackType.OVER_RECEIPT_WARNING else FeedbackType.SCAN_ERROR)
            lastScan.value = LastScanBanner(
                barcode = lineId,
                productName = if (ok) "Недостача в ячейке" else "Ошибка отправки",
                skuId = null,
                source = ScanSource.MANUAL_INPUT,
                statusText = if (ok) "Сигнал «Пустая ячейка» отправлен диспетчеру" else "Сервер не подтвердил недостачу",
                isError = !ok,
                isWarning = ok,
            )
            isBusy.value = false
        }
    }

    fun openRecountPrompt(line: DocumentLineWithProduct) {
        phase4Overlay.value = phase4Overlay.value.copy(
            recountPrompt = RecountPrompt(
                lineId = line.lineId,
                productName = line.productName,
                currentActual = line.actualQty,
            )
        )
    }

    fun dismissRecountPrompt() {
        phase4Overlay.value = phase4Overlay.value.copy(recountPrompt = null)
    }

    fun confirmRecount(countedQty: Double) {
        val docId = activeDocId.value ?: return
        val prompt = phase4Overlay.value.recountPrompt ?: return
        viewModelScope.launch {
            isBusy.value = true
            val res = syncManager.submitLineRecount(docId, prompt.lineId, countedQty)
            res.onSuccess {
                phase4Overlay.value = phase4Overlay.value.copy(recountPrompt = null)
                feedback.play(FeedbackType.SCAN_OK)
                lastScan.value = LastScanBanner(
                    barcode = prompt.lineId,
                    productName = prompt.productName,
                    skuId = null,
                    source = ScanSource.MANUAL_INPUT,
                    statusText = "Контрольный пересчёт (Recount) сохранён: $countedQty",
                    isError = false,
                )
            }.onFailure { err ->
                feedback.play(FeedbackType.SCAN_ERROR)
                lastScan.value = LastScanBanner(
                    barcode = prompt.lineId,
                    productName = "Ошибка Recount",
                    skuId = null,
                    source = ScanSource.MANUAL_INPUT,
                    statusText = err.message ?: "Не удалось сохранить пересчёт",
                    isError = true,
                )
            }
            isBusy.value = false
        }
    }

    fun printProductZpl(line: DocumentLineWithProduct) {
        viewModelScope.launch {
            isBusy.value = true
            val serverRes = syncManager.printLabel(
                PrintLabelRequestDto(labelType = "PRODUCT", skuId = line.skuId, copies = 1)
            )
            val (title, zpl) = serverRes.fold(
                onSuccess = { "ZPL товара (${it.mode})" to it.zpl },
                onFailure = {
                    val localZpl = ZplLabelBuilder.buildProductLabel(
                        name = line.productName,
                        article = line.article,
                        barcode = line.article,
                        characteristic = line.characteristicName,
                        copies = 1,
                    )
                    "ZPL товара (Оффлайн Bluetooth/SPP)" to localZpl
                },
            )
            phase4Overlay.value = phase4Overlay.value.copy(zplPreviewTitle = title, zplPreviewText = zpl)
            feedback.play(FeedbackType.SCAN_OK)
            isBusy.value = false
        }
    }

    fun printPalletZpl() {
        val doc = uiState.value.activeDocument ?: return
        val container = activeContainerId.value.trim().ifEmpty { "PAL-${doc.docNumber}" }
        viewModelScope.launch {
            isBusy.value = true
            val serverRes = syncManager.printLabel(
                PrintLabelRequestDto(
                    labelType = "PALLET",
                    containerId = container,
                    docNumber = doc.docNumber,
                    counterparty = doc.counterpartyName,
                    copies = 1,
                )
            )
            val (title, zpl) = serverRes.fold(
                onSuccess = { "ZPL палеты $container (${it.mode})" to it.zpl },
                onFailure = {
                    val localZpl = ZplLabelBuilder.buildPalletLabel(
                        containerId = container,
                        docNumber = doc.docNumber,
                        counterparty = doc.counterpartyName.orEmpty(),
                        copies = 1,
                    )
                    "ZPL палеты $container (Оффлайн)" to localZpl
                },
            )
            phase4Overlay.value = phase4Overlay.value.copy(zplPreviewTitle = title, zplPreviewText = zpl)
            feedback.play(FeedbackType.SCAN_OK)
            isBusy.value = false
        }
    }

    fun dismissZplPreview() {
        phase4Overlay.value = phase4Overlay.value.copy(zplPreviewTitle = null, zplPreviewText = null)
    }

    fun updateServerSettings(settings: MdmConfig): Boolean =
        applyServerSettings(settings, allowActiveShift = false)

    fun updateShiftConnectionSettings(settings: MdmConfig): Boolean =
        applyServerSettings(settings, allowActiveShift = true)

    private fun applyServerSettings(settings: MdmConfig, allowActiveShift: Boolean): Boolean {
        val current = mdmRepo.config.value
        if (current.isManagedByMdm) return true
        val shiftActive = authRepo.session.value != null
        if (isBusy.value || (shiftActive && !allowActiveShift)) return false

        val endpoint = canonicalTerminalUrl(settings.apiBaseUrl)?.toString()?.trimEnd('/') ?: return false
        val updated = current.copy(
            apiBaseUrl = endpoint,
            deviceToken = settings.deviceToken.trim(),
            httpBasicUser = settings.httpBasicUser.trim(),
            httpBasicPassword = settings.httpBasicPassword,
            scannerInputMode = settings.scannerInputMode,
            scannerIntentAction = settings.scannerIntentAction.trim().ifBlank { current.scannerIntentAction },
            scannerDataExtra = settings.scannerDataExtra.trim().ifBlank { current.scannerDataExtra },
        )
        if (updated == current) return true

        val connectionChanged = !updated.sameServerConnection(current)
        if (connectionChanged) {
            otaState.value = OtaUiState(isChecking = otaState.value.isChecking)
        }
        mdmRepo.updateLocalOverride { updated }
        if (connectionChanged && shiftActive) logout()
        return true
    }

    fun setAppLanguage(languageCode: String) {
        mdmRepo.updateAppLanguage(languageCode)
        RingLogger.log("I18N", "Language switched to $languageCode")
    }

    fun checkForOtaUpdate(manual: Boolean = true) {
        val manager = otaManager ?: return
        viewModelScope.launch {
            val previous = otaState.value
            if (previous.downloadProgress != null) return@launch
            if (manual) notifyOtaCheckResult = true
            if (previous.isChecking) return@launch

            otaState.value = previous.copy(isChecking = true)
            val cfg = mdmRepo.config.value
            try {
                val remote = manager.checkForUpdate(cfg)
                val current = mdmRepo.config.value
                if (!cfg.sameServerConnection(current)) return@launch
                val previousUpdate = previous.availableUpdate
                otaState.value = if (remote != null && previousUpdate != null &&
                    previousUpdate.versionCode == remote.versionCode && previousUpdate.sha256 == remote.sha256
                ) {
                    previous.copy(availableUpdate = remote)
                } else OtaUiState(availableUpdate = remote)
                if (remote == null && notifyOtaCheckResult) {
                    _otaCheckNotices.tryEmit(stringsForCode(current.appLanguage).otaCurrentVersion)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                RingLogger.log("OTA", "Update check failed: ${error.message}")
                val current = mdmRepo.config.value
                if (notifyOtaCheckResult && cfg.sameServerConnection(current)) {
                    _otaCheckNotices.tryEmit(stringsForCode(current.appLanguage).otaCheckFailed)
                }
            } finally {
                otaState.value = otaState.value.copy(isChecking = false)
                notifyOtaCheckResult = false
            }
        }
    }

    private fun MdmConfig.sameServerConnection(other: MdmConfig): Boolean =
        AuthRepository.endpoint(apiBaseUrl) == AuthRepository.endpoint(other.apiBaseUrl) &&
            deviceToken == other.deviceToken &&
            httpBasicUser == other.httpBasicUser &&
            httpBasicPassword == other.httpBasicPassword

    fun downloadAndInstallOta() {
        val manager = otaManager ?: return
        val update = otaState.value.availableUpdate ?: return
        if (otaState.value.isChecking || otaState.value.downloadProgress != null) return
        val cachedPath = otaState.value.downloadedApkPath
        if (!cachedPath.isNullOrBlank()) {
            val existing = File(cachedPath)
            if (existing.exists() && existing.length() > 0) {
                val res = manager.launchInstall(existing)
                otaState.value = otaState.value.copy(
                    statusText = if (res == InstallLaunchResult.NEEDS_PERMISSION) {
                        "Разрешите установку из этого источника 1 раз, затем нажмите «Установить» снова"
                    } else {
                        "Запущена установка v${update.versionName}..."
                    },
                )
                return
            }
        }

        viewModelScope.launch {
            val cfg = mdmRepo.config.value
            otaState.value = otaState.value.copy(
                downloadProgress = 0,
                statusText = "Скачивание v${update.versionName}...",
            )
            runCatching {
                manager.downloadApk(cfg, update) { pct ->
                    otaState.value = otaState.value.copy(
                        downloadProgress = pct,
                        statusText = "Скачивание v${update.versionName}: $pct%",
                    )
                }
            }.onSuccess { apkFile ->
                val res = manager.launchInstall(apkFile)
                otaState.value = otaState.value.copy(
                    downloadProgress = null,
                    downloadedApkPath = apkFile.absolutePath,
                    statusText = if (res == InstallLaunchResult.NEEDS_PERMISSION) {
                        "APK проверен (SHA-256 OK). Включите разрешение на установку и нажмите «Установить»"
                    } else {
                        "APK проверен (SHA-256 OK). Подтвердите установку на экране"
                    },
                )
            }.onFailure { err ->
                feedback.play(FeedbackType.SCAN_ERROR)
                otaState.value = otaState.value.copy(
                    downloadProgress = null,
                    statusText = "Ошибка скачивания OTA: ${err.message}",
                )
            }
        }
    }

    fun setActiveContainerId(containerId: String) {
        activeContainerId.value = containerId
    }

    fun loginByBadge(badgeCode: String, pin: String) {
        if (isBusy.value || authRepo.session.value != null) return
        recordUserActivity()
        viewModelScope.launch {
            isBusy.value = true
            loginError.value = null
            try {
                when (val res = authRepo.login(badgeCode, pin)) {
                    is LoginResult.Success -> {
                        scannedBadge.value = null
                        feedback.play(FeedbackType.SCAN_OK)
                        syncNow()
                    }
                    is LoginResult.Failure -> {
                        feedback.play(FeedbackType.SCAN_ERROR)
                        loginError.value = res.message
                    }
                    LoginResult.BlockedBySimulation -> feedback.play(FeedbackType.SCAN_ERROR)
                }
            } finally {
                isBusy.value = false
            }
        }
    }

    fun logout() {
        scannedBadge.value = null
        authRepo.logout()
        activeDocId.value = null
        freeOpsDraft.value = FreeOpsUiState()
        lastScan.value = null
    }

    // --- Свободные оффлайн-операции (Списание, Оприходование, Пересорт, Пересчёт участка) ---

    fun openFreeOps() {
        val state = uiState.value
        if (!state.workspaceAvailable || state.session?.canAccessFreeOps(state.warehouseId) != true) return
        freeOpsDraft.value = freeOpsDraft.value.copy(isOpen = true, statusMessage = null)
    }

    fun closeFreeOps() {
        freeOpsDraft.value = freeOpsDraft.value.copy(isOpen = false)
    }

    fun setFreeOpType(opType: String) {
        val draft = freeOpsDraft.value
        if (draft.savingOperationId != null || draft.opType == opType) return
        if (draft.draftItems.isNotEmpty() && (draft.opType == "MIS_SORT" || opType == "MIS_SORT")) {
            showFreeOperationError(stringsForCode(mdmRepo.config.value.appLanguage).freeOperations.finishDraftBeforeTypeChange)
            return
        }
        freeOpsDraft.value = draft.copy(opType = opType, statusMessage = null, latestSavedOperationId = null)
    }

    fun updateFreeOpFields(sectionCode: String, reason: String, comment: String) {
        val draft = freeOpsDraft.value
        if (draft.savingOperationId != null) return
        freeOpsDraft.value = draft.copy(
            sectionCode = sectionCode,
            reason = reason,
            comment = comment,
        )
    }

    fun addFreeOpBarcode(rawInput: String) {
        val trimmed = rawInput.trim()
        val session = authRepo.session.value ?: return
        val draft = freeOpsDraft.value
        if (trimmed.isEmpty() || draft.savingOperationId != null) return
        recordUserActivity()
        viewModelScope.launch {
            freeOperationScans.withLock { appendFreeOperationScan(trimmed, session.operatorId, draft.opType) }
        }
    }

    private suspend fun appendFreeOperationScan(trimmed: String, operatorId: String, operationType: String) {
        val parsed = Gs1Parser.parse(trimmed)
        val lookup = dao.findByBarcodes(parsed.lookupCandidates)
            ?: dao.findByArticleOrSku(trimmed)
            ?: dao.searchProductsOffline(trimmed).firstOrNull()?.let { p ->
                BarcodeLookupResult(
                    skuId = p.skuId,
                    characteristicId = null,
                    packageId = null,
                    article = p.article,
                    name = p.name,
                    baseUnit = p.baseUnit,
                    seriesPolicy = p.seriesPolicy,
                    imageHash = p.imageHash,
                    multiplier = 1.0,
                    unitName = p.baseUnit,
                )
            }

        val cur = freeOpsDraft.value
        if (!cur.isOpen || cur.opType != operationType || cur.savingOperationId != null ||
            authRepo.session.value?.operatorId != operatorId) return
        val strings = stringsForCode(mdmRepo.config.value.appLanguage)
        if (lookup == null) {
            showFreeOperationError(strings.scanBarcodeLookupMiss)
            return
        }

        val delta = lookup.multiplier.coerceAtLeast(1.0)
        val batch = parsed.batchNumber
        val expiry = parsed.expiryDateIso
        val existingIdx = cur.draftItems.indexOfFirst {
            it.skuId == lookup.skuId && it.characteristicId == lookup.characteristicId &&
                it.batchNumber == batch && it.expiryDate == expiry
        }
        val updatedItems = if (existingIdx >= 0) {
            cur.draftItems.mapIndexed { idx, it ->
                if (idx == existingIdx) it.copy(qty = it.qty + delta) else it
            }
        } else {
            if (cur.opType == "MIS_SORT" && (cur.draftItems.size >= 2 ||
                    cur.draftItems.any { it.skuId == lookup.skuId && it.characteristicId == lookup.characteristicId })) {
                showFreeOperationError(strings.freeOperations.misSortPairRequired)
                return
            }
            val direction = if (cur.opType == "MIS_SORT") {
                if (cur.draftItems.any { it.misSortDirection == "OUT" }) "IN" else "OUT"
            } else null
            val item = FreeOperationItemDto(
                skuId = lookup.skuId,
                article = lookup.article,
                productName = lookup.name,
                barcode = trimmed,
                baseUnit = lookup.baseUnit,
                qty = delta,
                batchNumber = batch,
                expiryDate = expiry,
                characteristicId = lookup.characteristicId,
                misSortDirection = direction,
            )
            if (direction == "IN") cur.draftItems + item else listOf(item) + cur.draftItems
        }
        feedback.play(FeedbackType.SCAN_OK)
        freeOpsDraft.value = cur.copy(
            draftItems = updatedItems,
            statusMessage = "+${formatLineQuantity(delta, strings.lang.code)} ${lookup.baseUnit} · ${lookup.name}",
            statusIsError = false,
            latestSavedOperationId = null,
        )
    }

    fun adjustFreeOpItemQty(index: Int, delta: Double) {
        val cur = freeOpsDraft.value
        if (cur.savingOperationId != null) return
        val item = cur.draftItems.getOrNull(index) ?: return
        val newQty = item.qty + delta
        val updated = if (newQty <= 0.0) {
            cur.draftItems.filterIndexed { i, _ -> i != index }
        } else {
            cur.draftItems.mapIndexed { i, it -> if (i == index) it.copy(qty = newQty) else it }
        }
        freeOpsDraft.value = cur.copy(draftItems = updated)
    }

    fun removeFreeOpItem(index: Int) {
        val cur = freeOpsDraft.value
        if (cur.savingOperationId != null) return
        freeOpsDraft.value = cur.copy(draftItems = cur.draftItems.filterIndexed { i, _ -> i != index })
    }

    fun saveFreeOperationOffline() {
        val cur = freeOpsDraft.value
        val state = uiState.value
        val session = state.session ?: return
        if (!state.workspaceAvailable || !session.canAccessFreeOps(state.warehouseId) || !cur.canSave) return
        val opId = UUID.randomUUID().toString()
        freeOpsDraft.value = cur.copy(savingOperationId = opId, statusMessage = null)
        viewModelScope.launch {
            val accepted = try {
                val itemsJson = BffClientFactory.json.encodeToString(
                    ListSerializer(FreeOperationItemDto.serializer()),
                    cur.draftItems,
                )
                dao.savePendingFreeOperation(
                    FreeOperationEntity(
                        terminalContext = state.terminalContextId.orEmpty(),
                        terminalWarehouseId = state.warehouseId.takeIf { state.terminalContextId != null }.orEmpty(),
                        opId = opId,
                        opType = cur.opType,
                        sectionCode = cur.sectionCode.trim(),
                        reason = cur.reason.trim(),
                        comment = cur.comment.trim(),
                        operatorId = session.operatorId,
                        deviceId = deviceId,
                        itemsJson = itemsJson,
                        createdAtEpochMs = System.currentTimeMillis(),
                    )
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            }
            val current = freeOpsDraft.value
            if (!accepted) {
                if (current.savingOperationId == opId) {
                    freeOpsDraft.value = current.copy(savingOperationId = null)
                    showFreeOperationError(stringsForCode(mdmRepo.config.value.appLanguage).freeOperations.saveFailed)
                }
                return@launch
            }
            feedback.play(FeedbackType.DOC_COMPLETED)
            RingLogger.log("FREE-OPS", "Saved offline ${cur.opType} ($opId, ${cur.draftItems.size} items)")
            if (current.savingOperationId == opId) {
                freeOpsDraft.value = current.copy(
                    draftItems = emptyList(),
                    comment = "",
                    latestSavedOperationId = opId,
                    savingOperationId = null,
                    statusMessage = null,
                    statusIsError = false,
                )
            }
            syncManager.scheduleBackgroundOutboxFlush()
        }
    }

    private fun showFreeOperationError(message: String) {
        feedback.play(FeedbackType.SCAN_ERROR)
        freeOpsDraft.value = freeOpsDraft.value.copy(statusMessage = message, statusIsError = true)
    }

    fun syncNow() {
        viewModelScope.launch {
            isBusy.value = true
            val statusBeforeSync = syncStatusText.value
            val res = syncManager.syncAll()
            if (res.sessionExpired) {
                activeDocId.value = null
                lastScan.value = null
                loginError.value = res.error
                syncStatusText.value = null
            } else {
                val error = res.error
                if (error != null || syncStatusText.value === statusBeforeSync) {
                    syncStatusText.value = if (error == null) {
                        { strings -> strings.syncSuccess(res.syncedEvents, res.updatedDocuments) }
                    } else {
                        { strings -> strings.syncFailure(error) }
                    }
                }
                if (res.error == null) {
                    checkForOtaUpdate(manual = false)
                }
            }
            isBusy.value = false
        }
    }

    fun reviewTerminalOperation(issue: TerminalOperationIssue) {
        val session = authRepo.session.value ?: return
        val config = mdmRepo.config.value
        if (!syncManager.isCurrentEndpoint(config, session) ||
            syncManager.terminalContext(config, session) != issue.contextId) return
        viewModelScope.launch {
            if (!dao.isReadyTerminalContext(issue.contextId)) return@launch
            when (issue.kind) {
                "SCAN" -> dao.reviewTerminalScan(issue.id, issue.contextId)
                "COMPLETE" -> dao.reviewTerminalCompletion(issue.id, issue.contextId)
                "LEGACY_COMPLETE" -> dao.reviewUnassignedLegacyCompletion(issue.id, issue.contextId)
            }
        }
    }

    fun receiptReview(docId: String) = dao.observeReceiptReview(docId)

    fun acknowledgeReceiptReview(docId: String) {
        viewModelScope.launch { dao.acknowledgeReceiptReview(docId) }
    }

    fun openDocument(docId: String) {
        if (uiState.value.documents.none { it.docId == docId }) return
        dismissManualSeriesDialog()
        activeDocId.value = docId
        selectedLineId.value = null
        selectedPackageId.value = null
        activeSeriesOverride.value = null
        lastScan.value = null
        viewModelScope.launch {
            if (!syncManager.joinDocument(docId) && activeDocId.value == docId) {
                closeDocumentScreen()
                syncStatusText.value = { "Задание недоступно. Обновите список." }
            }
        }
    }

    fun closeDocumentScreen() {
        dismissManualSeriesDialog()
        cancelSeriesPrompt()
        completionWarning.value = null
        activeDocId.value = null
        selectedLineId.value = null
        selectedPackageId.value = null
        activeSeriesOverride.value = null
        lastScan.value = null
    }

    fun selectLine(lineId: String) {
        if (selectedLineId.value != lineId) {
            dismissManualSeriesDialog()
            selectedLineId.value = lineId
            selectedPackageId.value = null
            activeSeriesOverride.value = null
        }
    }

    fun selectPackage(packageId: String?) {
        selectedPackageId.value = packageId
    }

    fun openManualSeriesDialog() {
        val state = uiState.value
        val doc = state.activeDocument ?: return
        val line = state.activeLine ?: return
        val operatorId = state.session?.operatorId ?: return
        val fields = SeriesFields.forPolicy(line.seriesPolicy)
        if (documentActionsBlocked || pendingSeriesPrompt.value != null || fields == SeriesFields.NONE ||
            !doc.canEditLines(state.mdmConfig) || doc.isDirectShipment(state.mdmConfig)) return

        viewModelScope.launch {
            val accepted = dao.acceptedLineSeries(doc.docId, line.lineId).filter { series ->
                val batch = series.batch?.takeIf { fields.batch }
                val expiry = series.expiry?.takeIf { fields.expiry }
                (batch != null || expiry != null) && fields.complete(batch, expiry)
            }
            if (activeDocId.value != doc.docId || uiState.value.activeLine?.lineId != line.lineId ||
                authRepo.session.value?.operatorId != operatorId || documentActionsBlocked ||
                pendingSeriesPrompt.value != null) return@launch
            phase4Overlay.value = phase4Overlay.value.copy(
                manualSeriesSelection = ManualSeriesSelection(doc.docId, line.lineId, accepted),
            )
        }
    }

    fun dismissManualSeriesDialog() {
        if (phase4Overlay.value.manualSeriesSelection != null) {
            phase4Overlay.value = phase4Overlay.value.copy(manualSeriesSelection = null)
        }
    }

    fun applyManualSeries(batchNumber: String?, expiryDateIso: String?) {
        val selection = phase4Overlay.value.manualSeriesSelection ?: return
        val line = uiState.value.activeLine ?: return
        if (activeDocId.value != selection.docId || line.lineId != selection.lineId) return

        val fields = SeriesFields.forPolicy(line.seriesPolicy)
        val batch = batchNumber?.trim()?.takeIf { fields.batch && it.isNotEmpty() }
        val expiry = expiryDateIso?.trim()?.takeIf { fields.expiry && it.isNotEmpty() }
        if (!fields.complete(batch, expiry)) return
        selectLine(line.lineId)
        activeSeriesOverride.value = if (batch == null && expiry == null) null else SeriesOverride(batch, expiry)
        dismissManualSeriesDialog()
    }

    fun acceptRemaining(line: DocumentLineWithProduct) {
        val state = uiState.value
        val doc = state.activeDocument ?: return
        val session = state.session ?: return
        val quantity = receiptRemainder(line.plannedQty, line.actualQty)
        if (!doc.canEditLines(state.mdmConfig) || documentActionsBlocked || pendingSeriesPrompt.value != null ||
            state.activeLine?.lineId != line.lineId || line.docId != doc.docId ||
            line.plannedQtyHidden || quantity <= 0.0) return
        if (doc.docType == "SHIPPING") {
            adjustLineQuantity(line, line.plannedQty, setTotal = true, fillPlan = true)
            return
        }
        recordUserActivity()
        selectedLineId.value = line.lineId
        val series = activeSeriesOverride.value
        val container = activeContainerId.value.trim().takeIf { doc.usePallets && it.isNotEmpty() }
        viewModelScope.launch {
            withReceivingSeries(line.productName, line.seriesPolicy,
                if (series == null) line.plannedBatchNumber else series.batchNumber,
                if (series == null) line.plannedExpiryDate else series.expiryDateIso) { batch, expiry ->
                if (activeDocId.value != doc.docId || selectedLineId.value != line.lineId ||
                    authRepo.session.value?.operatorId != session.operatorId) return@withReceivingSeries
                val event = ScanEventEntity(
                    terminalContext = state.terminalContextId.orEmpty(),
                    warehouseId = doc.warehouseId.takeIf { state.terminalContextId != null },
                    lineId = line.lineId, eventId = UUID.randomUUID().toString(), docId = doc.docId,
                    operatorId = session.operatorId, deviceId = deviceId, skuId = line.skuId,
                    characteristicId = line.characteristicId, rawBarcode = line.article.ifBlank { line.skuId },
                    batchNumber = batch, expiryDateIso = expiry, containerId = container, qtyDelta = quantity,
                    source = RECEIPT_REMAINDER_SOURCE, scannedAtEpochMs = System.currentTimeMillis(),
                )
                val accepted = localScanWrite.withLock {
                    if (!documentActionsBlocked && activeDocId.value == doc.docId && selectedLineId.value == line.lineId &&
                        authRepo.session.value?.operatorId == session.operatorId) dao.recordRemaining(event) else 0.0
                }
                if (accepted > 0.0) {
                    if (activeDocId.value == doc.docId) {
                        lastScan.value = LastScanBanner(
                            event.rawBarcode, line.productName, line.skuId, ScanSource.MANUAL_INPUT,
                            "+${formatLineQuantity(accepted, state.mdmConfig.appLanguage)} ${line.baseUnit}", false,
                        )
                    }
                    feedback.play(FeedbackType.SCAN_OK)
                    flushRecordedScan()
                }
            }
        }
    }

    fun quickAdjustActiveLine(sign: Double) {
        val state = uiState.value
        val line = state.activeLine ?: return
        val pack = state.activePackage
        adjustLineQuantity(line, (pack?.multiplier ?: 1.0) * sign, pack)
    }

    fun enterLineQuantity(lineId: String, quantity: Double) {
        if (!quantity.isFinite() || quantity < 0.0) return
        val line = uiState.value.lines.firstOrNull { it.lineId == lineId } ?: return
        selectLine(lineId)
        adjustLineQuantity(line, quantity, setTotal = true)
    }

    private fun adjustLineQuantity(
        line: DocumentLineWithProduct,
        amount: Double,
        pack: PackageEntity? = null,
        setTotal: Boolean = false,
        fillPlan: Boolean = false,
    ) {
        val state = uiState.value
        val operatorId = state.session?.operatorId ?: return
        val doc = state.activeDocument?.takeIf { it.docId == line.docId } ?: return
        if (!amount.isFinite() || !doc.canEditLines(state.mdmConfig) || documentActionsBlocked ||
            pendingSeriesPrompt.value != null) return
        val nativePicking = doc.isDirectShipment(state.mdmConfig)
        recordUserActivity()
        if (selectedLineId.value == null) selectedLineId.value = line.lineId
        val series = activeSeriesOverride.value
        val raw = line.article.ifBlank { line.skuId }
        val event = ScanEvent(raw, source = ScanSource.MANUAL_INPUT)
        val lookup = BarcodeLookupResult(
            skuId = line.skuId, characteristicId = line.characteristicId, packageId = pack?.packageId,
            article = line.article, name = line.productName, baseUnit = line.baseUnit, seriesPolicy = line.seriesPolicy,
            imageHash = line.imageHash, multiplier = pack?.multiplier ?: 1.0, unitName = line.baseUnit,
        )
        viewModelScope.launch {
            quantityAdjustment.withLock {
                if (documentActionsBlocked || pendingSeriesPrompt.value != null || activeDocId.value != line.docId ||
                    selectedLineId.value != line.lineId) return@withLock
                val current = dao.findDocumentLines(line.docId, line.skuId, line.characteristicId)
                    .firstOrNull { it.lineId == line.lineId } ?: return@launch
                if (fillPlan && current.plannedQty != amount) {
                    showLineProblem(line, stringsForCode(state.mdmConfig.appLanguage).quantityChanged)
                    return@launch
                }
                val quantity = if (setTotal) quantityDelta(amount, current.actualQty) else amount
                if (quantity == 0.0 || (fillPlan && quantity < 0.0)) return@launch
                if (!doc.allowOverReceipt && !current.plannedQtyHidden &&
                    exceedsRemainingPlan(quantity, current.actualQty, current.plannedQty)) {
                    showLineProblem(line, stringsForCode(state.mdmConfig.appLanguage).quantityOutsidePlan)
                    return@launch
                }

                val fields = SeriesFields.forPolicy(line.seriesPolicy)
                val batch = if (series == null) line.plannedBatchNumber else series.batchNumber
                val expiry = if (series == null) line.plannedExpiryDate else series.expiryDateIso
                val removing = quantity < 0
                val knownSeries = if (!nativePicking && removing && (fields.batch || fields.expiry)) {
                    dao.acceptedLineSeries(line.docId, line.lineId)
                } else emptyList()
                val applyAdjustment: suspend (String?, String?, List<AcceptedLineSeries>) -> Unit =
                    { selectedBatch, selectedExpiry, reductions ->
                    val recorded = localScanWrite.withLock {
                        if (documentActionsBlocked || activeDocId.value != line.docId || selectedLineId.value != line.lineId ||
                            authRepo.session.value?.operatorId != operatorId) return@withLock false
                        if (setTotal) {
                            val latest = dao.findDocumentLines(line.docId, line.skuId, line.characteristicId)
                                .firstOrNull { it.lineId == line.lineId } ?: return@withLock false
                            if (latest.actualQty != current.actualQty || (fillPlan && latest.plannedQty != current.plannedQty)) {
                                showLineProblem(line, stringsForCode(state.mdmConfig.appLanguage).quantityChanged)
                                return@withLock false
                            }
                        }
                        val currentSeries = if (removing && knownSeries.isNotEmpty() && reductions.isEmpty()) {
                            dao.acceptedLineSeries(line.docId, line.lineId).firstOrNull {
                                it.batch == selectedBatch && it.expiry == selectedExpiry
                            }
                        } else null
                        val available = if (removing && knownSeries.isNotEmpty() && reductions.isEmpty()) currentSeries?.quantity ?: 0.0
                            else Double.POSITIVE_INFINITY
                        val delta = clampLineRemoval(quantity, available)
                        if (setTotal && kotlin.math.abs(delta - quantity) > 1e-9) {
                            showLineProblem(line, stringsForCode(state.mdmConfig.appLanguage).quantityChanged)
                            return@withLock false
                        }
                        recordScan(line.docId, line.lineId, event, ParsedBarcode(raw, isGs1 = false), lookup,
                            delta, selectedBatch, selectedExpiry, fromChosenLine = true,
                            expectedActualQty = current.actualQty.takeIf { setTotal }, reductions = reductions)
                    }
                    if (recorded) viewModelScope.launch { flushRecordedScan() }
                }
                val applySingle: suspend (String?, String?) -> Unit = { selectedBatch, selectedExpiry ->
                    applyAdjustment(selectedBatch, selectedExpiry, emptyList())
                }
                if (nativePicking) {
                    applySingle(null, null)
                } else if (knownSeries.isEmpty()) {
                    withReceivingSeries(line.productName, line.seriesPolicy, batch, expiry, removing, applySingle)
                } else {
                    val candidates = knownSeries.filter { !setTotal || it.quantity + 1e-9 >= -quantity }
                    val selected = candidates.firstOrNull { it.batch == batch && it.expiry == expiry }
                        ?: candidates.singleOrNull()
                    when {
                        candidates.isEmpty() -> {
                            val reductions = allocateSeriesReduction(-quantity, knownSeries)
                            if (reductions == null) {
                                showLineProblem(line, stringsForCode(state.mdmConfig.appLanguage).quantityReduceBySeries)
                            } else {
                                pendingSeriesPrompt.value = SeriesPrompt(
                                    line.productName, line.seriesPolicy, batch, expiry, removing = true,
                                    accept = { _, _ -> applyAdjustment(null, null, reductions) },
                                    reductions = reductions,
                                )
                            }
                        }
                        selected != null -> applySingle(selected.batch, selected.expiry)
                        else -> pendingSeriesPrompt.value = SeriesPrompt(
                            line.productName, line.seriesPolicy, batch, expiry, true, applySingle, candidates,
                        )
                    }
                }
            }
        }
    }

    fun submitManualBarcode(rawBarcode: String) {
        scanRouter.submitManualInput(rawBarcode)
    }

    fun submitCameraBarcode(rawBarcode: String, symbology: String?) {
        recordUserActivity()
        scanRouter.submitCameraScan(rawBarcode, symbology)
    }

    fun setManualInputFocused(focused: Boolean) {
        scanRouter.setManualInputFocused(focused)
    }

    fun cancelSeriesPrompt() {
        pendingSeriesPrompt.value = null
    }

    fun confirmSeriesPrompt(batchNumber: String?, expiryDateIso: String?) {
        val prompt = pendingSeriesPrompt.value ?: return
        if (prompt.reductions.isEmpty() && !SeriesFields.forPolicy(prompt.policy).complete(batchNumber, expiryDateIso)) return
        if (prompt.acceptedSeries.isNotEmpty() &&
            prompt.acceptedSeries.none { it.batch == batchNumber && it.expiry == expiryDateIso }) return
        pendingSeriesPrompt.value = null
        viewModelScope.launch {
            prompt.accept(batchNumber?.trim()?.takeIf { it.isNotEmpty() }, expiryDateIso?.trim()?.takeIf { it.isNotEmpty() })
        }
    }

    fun dismissDiscrepanciesDialog() {
        if (!isCompletingDocument.value) completionWarning.value = null
    }

    fun dismissLastScan() {
        lastScan.value = null
    }

    fun completeActiveDocument(acceptDiscrepancies: Boolean, comment: String = "") {
        val doc = uiState.value.activeDocument?.takeIf { it.docId == activeDocId.value } ?: return
        if (documentActionsBlocked || !doc.canEditLines(mdmRepo.config.value)) return
        val docId = doc.docId
        isCompletingDocument.value = true
        completionWarning.value = completionWarning.value?.copy(errorMessage = null)
        viewModelScope.launch {
            try {
                if (!localScanWrite.withLock { activeDocId.value == docId }) return@launch
                handleCompletion(doc, syncManager.completeDocument(docId, acceptDiscrepancies, comment))
            } finally {
                isCompletingDocument.value = false
            }
        }
    }

    private suspend fun handleCompletion(doc: DocumentEntity, res: CompleteResult) {
        val docId = doc.docId
        val strings = stringsForCode(mdmRepo.config.value.appLanguage)
        val completedTitle = if (doc.docType == "SHIPPING") strings.shipment.completed else strings.documentCompleted
        val shipmentPlan = docId.startsWith("ship-")
        val plannedDocument = docId.startsWith("plan-") || shipmentPlan
        val closedBySync = plannedDocument && res is CompleteResult.Completed && activeDocId.value == null
        if (activeDocId.value != docId && !closedBySync) return
        when (res) {
            is CompleteResult.Completed -> {
                completionWarning.value = null
                feedback.play(FeedbackType.DOC_COMPLETED)
                if (plannedDocument) {
                    closeDocumentScreen()
                    syncStatusText.value = {
                        if (shipmentPlan) it.shipment.completedWithOrder(res.external1cRef.takeUnless { ref -> ref == "ALREADY_COMPLETED" })
                        else it.receiptCompleted(res.receiptNumber)
                    }
                    syncManager.syncAll()
                } else {
                    lastScan.value = LastScanBanner(
                        barcode = docId,
                        productName = completedTitle,
                        skuId = null,
                        source = ScanSource.MANUAL_INPUT,
                        statusText = res.external1cRef.takeUnless { it == "ALREADY_COMPLETED" }.orEmpty(),
                        isError = false,
                    )
                }
            }
            CompleteResult.QueuedOffline -> {
                completionWarning.value = null
                feedback.play(FeedbackType.DOC_COMPLETED)
                syncStatusText.value = { it.completionQueued }
                closeDocumentScreen()
            }
            is CompleteResult.NeedsConfirmation -> {
                feedback.play(FeedbackType.OVER_RECEIPT_WARNING)
                completionWarning.value = CompletionWarning(
                    discrepancies = res.discrepancies,
                    staleParticipants = res.staleParticipants,
                    message = res.message,
                )
            }
            is CompleteResult.Error -> {
                feedback.play(FeedbackType.SCAN_ERROR)
                val warning = completionWarning.value
                if (warning != null) {
                    completionWarning.value = warning.copy(errorMessage = res.message)
                    return
                }
                lastScan.value = LastScanBanner(
                    barcode = docId,
                    productName = strings.completionFailed,
                    skuId = null,
                    source = ScanSource.MANUAL_INPUT,
                    statusText = res.message,
                    isError = true,
                )
            }
        }
    }

    private suspend fun processReceivingScan(event: ScanEvent) {
        val docId = activeDocId.value ?: return
        val doc = uiState.value.activeDocument?.takeIf { it.docId == docId } ?: return
        if (documentActionsBlocked || !doc.canEditLines(mdmRepo.config.value)) return
        val operatorId = authRepo.session.value?.operatorId ?: return
        val nativePicking = doc.isDirectShipment(mdmRepo.config.value)
        val parsed = Gs1Parser.parse(event.rawData)
        val lookup = dao.findByBarcodes(parsed.lookupCandidates)
            ?: dao.findByArticleOrSku(event.rawData.trim())

        if (lookup == null) {
            RingLogger.log("SCAN-MISS", "raw='${event.rawData}' src=${event.source} candidates=${parsed.lookupCandidates}")
            feedback.play(FeedbackType.SCAN_ERROR)
            val strings = stringsForCode(mdmRepo.config.value.appLanguage)
            lastScan.value = LastScanBanner(
                barcode = event.rawData,
                productName = "${strings.scanLookupMiss}: ${event.rawData}",
                skuId = null,
                source = event.source,
                statusText = if (event.source == ScanSource.MANUAL_INPUT) strings.scanManualLookupMiss
                    else strings.scanBarcodeLookupMiss,
                isError = true,
            )
            return
        }
        RingLogger.log("SCAN-MATCH", "raw='${event.rawData}' -> sku=${lookup.skuId} (${lookup.name}) x${lookup.multiplier}")

        if (activeDocId.value != docId) return
        val candidates = dao.findDocumentLines(docId, lookup.skuId, lookup.characteristicId)
        val matching = candidates.filter { line ->
            val policy = line.scanSeriesPolicy(lookup, nativePicking)
            val fields = SeriesFields.forPolicy(policy)
            (!fields.batch || parsed.batchNumber == null || line.plannedBatchNumber == null || line.plannedBatchNumber == parsed.batchNumber) &&
                (!fields.expiry || parsed.expiryDateIso == null || line.plannedExpiryDate == null || line.plannedExpiryDate == parsed.expiryDateIso)
        }
        val existingLine = matching.singleOrNull() ?: matching.find { it.lineId == selectedLineId.value }
        if (candidates.isNotEmpty() && existingLine == null) {
            feedback.play(FeedbackType.SCAN_ERROR)
            lastScan.value = LastScanBanner(event.rawData, lookup.name, lookup.skuId, event.source,
                "Выберите строку плана с нужными назначением и серией", true)
            return
        }
        // Переключаем Hero-карточку на отсканированную позицию!
        if (existingLine != null && selectedLineId.value != existingLine.lineId) {
            selectedLineId.value = existingLine.lineId
            selectedPackageId.value = null
            activeSeriesOverride.value = null
        }

        // Учитываем выбранную на Hero-карточке упаковку, если сам ШК не задаёт короб/упаковку
        val activePkg = if (uiState.value.activeLine?.skuId == lookup.skuId) uiState.value.activePackage else null
        val effectiveMultiplier = if (lookup.multiplier > 1.0) lookup.multiplier else (activePkg?.multiplier ?: lookup.multiplier)
        val delta = effectiveMultiplier
        val strings = stringsForCode(mdmRepo.config.value.appLanguage)
        if (existingLine != null && !doc.allowOverReceipt && !existingLine.plannedQtyHidden &&
            exceedsRemainingPlan(delta, existingLine.actualQty, existingLine.plannedQty)) {
            feedback.play(FeedbackType.SCAN_ERROR)
            lastScan.value = LastScanBanner(event.rawData, lookup.name, lookup.skuId, event.source, strings.quantityOutsidePlan, true)
            return
        }

        // Разбираем серию: приоритет 1) GS1-штрихкод -> 2) выбранная/созданная вручную -> 3) плановая из приёмки
        val overrideSeries = activeSeriesOverride.value?.takeIf { chosen ->
            (parsed.batchNumber == null || chosen.batchNumber == null || parsed.batchNumber == chosen.batchNumber) &&
                (parsed.expiryDateIso == null || chosen.expiryDateIso == null || parsed.expiryDateIso == chosen.expiryDateIso)
        }
        val effBatch = parsed.batchNumber ?: if (overrideSeries == null) existingLine?.plannedBatchNumber else overrideSeries.batchNumber
        val effExpiry = parsed.expiryDateIso ?: if (overrideSeries == null) existingLine?.plannedExpiryDate else overrideSeries.expiryDateIso

        val policy = existingLine?.scanSeriesPolicy(lookup, nativePicking) ?: lookup.seriesPolicy
        val accept: suspend (String?, String?) -> Unit = { batch, expiry ->
            val recorded = localScanWrite.withLock {
                if (activeDocId.value != docId || authRepo.session.value?.operatorId != operatorId ||
                    (existingLine != null && selectedLineId.value != existingLine.lineId)) return@withLock false
                recordScan(docId, existingLine?.lineId, event, parsed, lookup, delta, batch, expiry)
            }
            if (recorded) flushRecordedScan()
        }
        if (nativePicking) {
            val fields = SeriesFields.forPolicy(policy)
            accept(parsed.batchNumber?.takeIf { fields.batch }, parsed.expiryDateIso?.takeIf { fields.expiry })
        } else {
            withReceivingSeries(lookup.name, policy, effBatch, effExpiry, accept = accept)
        }
    }

    private fun DocumentLineEntity.scanSeriesPolicy(lookup: BarcodeLookupResult, nativePicking: Boolean): String =
        if (nativePicking) seriesPolicyFallback else
            seriesPolicyFallback.takeUnless { it.isEmpty() || it == "NONE" } ?: lookup.seriesPolicy

    private suspend fun withReceivingSeries(
        productName: String, policy: String, batch: String?, expiry: String?,
        removing: Boolean = false,
        accept: suspend (String?, String?) -> Unit,
    ) {
        val fields = SeriesFields.forPolicy(policy)
        val number = batch?.takeIf { fields.batch && it.isNotBlank() }
        val day = expiry?.takeIf { fields.expiry && SeriesFields.validDate(it) }
        if (!fields.complete(number, day)) {
            pendingSeriesPrompt.value = SeriesPrompt(productName, policy, number, day, removing, accept)
        } else {
            accept(number, day)
        }
    }

    private suspend fun recordScan(
        docId: String, lineId: String?, event: ScanEvent, parsed: ParsedBarcode, lookup: BarcodeLookupResult, explicitQty: Double?,
        batchOverride: String?, expiryOverride: String?, fromChosenLine: Boolean = false,
        expectedActualQty: Double? = null, reductions: List<AcceptedLineSeries> = emptyList(),
    ): Boolean {
        val state = uiState.value
        val session = state.session ?: return false
        val activeDoc = state.activeDocument?.takeIf { it.docId == docId } ?: return false
        if (documentActionsBlocked || !activeDoc.canEditLines(state.mdmConfig)) return false
        val strings = stringsForCode(state.mdmConfig.appLanguage)

        val activePkg = uiState.value.activePackage.takeIf {
            !fromChosenLine && uiState.value.activeLine?.skuId == lookup.skuId
        }
        val effPkgId = if (lookup.multiplier > 1.0) lookup.packageId else (activePkg?.packageId ?: lookup.packageId)
        val effMult = if (lookup.multiplier > 1.0) lookup.multiplier else (activePkg?.multiplier ?: lookup.multiplier)
        val requestedDelta = explicitQty ?: effMult
        val candidates = dao.findDocumentLines(docId, lookup.skuId, lookup.characteristicId)
        val existingLine = candidates.find { it.lineId == lineId }

        if (expectedActualQty != null && existingLine?.actualQty != expectedActualQty) {
            feedback.play(FeedbackType.SCAN_ERROR)
            lastScan.value = LastScanBanner(event.rawData, lookup.name, lookup.skuId, event.source, strings.quantityChanged, true)
            return false
        }
        if (existingLine == null && (lineId != null || candidates.isNotEmpty() || !activeDoc.allowUnexpectedSku)) {
            feedback.play(FeedbackType.SCAN_ERROR)
            lastScan.value = LastScanBanner(event.rawData, lookup.name, lookup.skuId, event.source, "Позиция не выбрана в плане", true)
            return false
        }
        val delta = if (fromChosenLine) clampLineRemoval(requestedDelta, existingLine?.actualQty ?: 0.0)
            else requestedDelta
        if (delta == 0.0) return false
        if (existingLine != null && !activeDoc.allowOverReceipt && !existingLine.plannedQtyHidden &&
            exceedsRemainingPlan(delta, existingLine.actualQty, existingLine.plannedQty)) {
            feedback.play(FeedbackType.SCAN_ERROR)
            lastScan.value = LastScanBanner(event.rawData, lookup.name, lookup.skuId, event.source, strings.quantityOutsidePlan, true)
            return false
        }
        val newActual = quantityDelta(existingLine?.actualQty ?: 0.0, -delta).coerceAtLeast(0.0)
        val isBlindLine = existingLine?.plannedQtyHidden == true
        val planned = existingLine?.plannedQty ?: 0.0
        val conflict = when {
            isBlindLine -> "NONE"
            existingLine == null || planned == 0.0 -> "UNEXPECTED_SKU"
            newActual > planned -> "OVER_RECEIPT"
            else -> "NONE"
        }

        val updatedLine = existingLine?.copy(
            actualQty = newActual,
            conflictState = conflict,
        ) ?: DocumentLineEntity(
            lineId = "UNEXP-${UUID.randomUUID()}",
            docId = docId,
            skuId = lookup.skuId,
            articleFallback = lookup.article,
            productNameFallback = lookup.name,
            baseUnitFallback = lookup.baseUnit,
            seriesPolicyFallback = lookup.seriesPolicy,
            imageHashFallback = lookup.imageHash,
            characteristicId = lookup.characteristicId,
            plannedQty = 0.0,
            actualQty = newActual,
            conflictState = "UNEXPECTED_SKU",
        )
        selectedLineId.value = updatedLine.lineId

        val container = if (activeDoc.usePallets) {
            activeContainerId.value.trim().takeIf { it.isNotEmpty() }
        } else null
        val outboxEvent = ScanEventEntity(
            terminalContext = state.terminalContextId.orEmpty(),
            warehouseId = activeDoc.warehouseId.takeIf { state.terminalContextId != null },
            lineId = existingLine?.lineId,
            eventId = UUID.randomUUID().toString(),
            docId = docId,
            operatorId = session.operatorId,
            deviceId = deviceId,
            skuId = lookup.skuId,
            characteristicId = lookup.characteristicId,
            packageId = effPkgId,
            packageQty = if (effPkgId != null && effMult > 0) delta / effMult else null,
            rawBarcode = event.rawData,
            gtin = parsed.gtin,
            serialOrCis = parsed.serialOrCis,
            batchNumber = batchOverride,
            expiryDateIso = expiryOverride,
            containerId = container,
            qtyDelta = delta,
            source = event.source.name,
            scannedAtEpochMs = event.timestampMs,
            syncStatus = "PENDING",
        )

        val activeSession = authRepo.session.value
        if (activeSession?.operatorId != session.operatorId ||
            !syncManager.isCurrentEndpoint(mdmRepo.config.value, session)) {
            if (activeDocId.value == docId) closeDocumentScreen()
            feedback.play(FeedbackType.SCAN_ERROR)
            return false
        }
        val events = if (reductions.isEmpty()) listOf(outboxEvent) else reductions.map { reduction ->
            outboxEvent.copy(
                eventId = UUID.randomUUID().toString(),
                batchNumber = reduction.batch,
                expiryDateIso = reduction.expiry,
                qtyDelta = -reduction.quantity,
            )
        }
        if (!dao.recordOfflineScans(events, updatedLine, existingLine?.actualQty)) {
            feedback.play(FeedbackType.SCAN_ERROR)
            lastScan.value = LastScanBanner(event.rawData, lookup.name, lookup.skuId, event.source, strings.quantityChanged, true)
            return false
        }

        val isWarning = conflict != "NONE"
        val displayActual = formatLineQuantity(newActual, strings.lang.code)
        val displayPlan = formatLineQuantity(planned, strings.lang.code)
        val displayDelta = (if (delta > 0.0) "+" else "") + formatLineQuantity(delta, strings.lang.code)
        feedback.play(if (isWarning) FeedbackType.OVER_RECEIPT_WARNING else FeedbackType.SCAN_OK)
        lastScan.value = LastScanBanner(
            barcode = event.rawData,
            productName = lookup.name,
            skuId = lookup.skuId,
            source = event.source,
            statusText = when {
                expectedActualQty != null -> "${strings.actualQtyLabel}: $displayActual ${lookup.unitName}"
                isBlindLine -> "Подсчитано $displayDelta ${lookup.unitName} (факт $displayActual, слепой)"
                conflict == "OVER_RECEIPT" -> "${strings.conflictOverage}: $displayDelta ${lookup.unitName} ($displayActual / $displayPlan)"
                conflict == "UNEXPECTED_SKU" -> "${strings.conflictUnexpectedSku}: $displayDelta ${lookup.unitName}"
                activeDoc.docType == "SHIPPING" -> "${strings.pickedLabel}: $displayActual / $displayPlan ${lookup.unitName}"
                else -> "Принято $displayDelta ${lookup.unitName} (факт $displayActual / $displayPlan)"
            },
            isError = false,
            isWarning = isWarning,
        )

        return true
    }

    private fun showLineProblem(line: DocumentLineWithProduct, message: String) {
        feedback.play(FeedbackType.SCAN_ERROR)
        lastScan.value = LastScanBanner(
            line.article, line.productName, line.skuId, ScanSource.MANUAL_INPUT, message, isError = true,
        )
    }

    private suspend fun flushRecordedScan() {
        val pushed = runCatching { syncManager.pushPendingOutbox() }.getOrElse { -1 }
        if (pushed < 0) {
            syncManager.scheduleBackgroundOutboxFlush()
        }
    }
}

private data class UiSource(
    val outbox: Int,
    val config: MdmConfig,
    val scan: LastScanBanner?,
    val loginError: String?,
    val registration: SyncManager.RegistrationNotice?,
    val failures: List<TerminalOperationIssue>,
)

private data class DocumentStatus(
    val status: ((AppStrings) -> String)?,
    val busy: Boolean,
    val completing: Boolean,
    val scannedBadge: String?,
    val containerId: String,
)

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
