package com.warehouse.tsd.core.sync

import android.content.Context
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import com.warehouse.tsd.BuildConfig
import com.warehouse.tsd.WarehouseTsdApplication
import com.warehouse.tsd.core.auth.AuthRepository
import com.warehouse.tsd.core.auth.OperatorSession
import com.warehouse.tsd.core.database.BarcodeEntity
import com.warehouse.tsd.core.database.CharacteristicEntity
import com.warehouse.tsd.core.database.DocumentEntity
import com.warehouse.tsd.core.database.DocumentLineEntity
import com.warehouse.tsd.core.database.FreeOperationEntity
import com.warehouse.tsd.core.database.OperatorEntity
import com.warehouse.tsd.core.database.PackageEntity
import com.warehouse.tsd.core.database.PendingCompletionEntity
import com.warehouse.tsd.core.database.ProductEntity
import com.warehouse.tsd.core.database.SyncMetaEntity
import com.warehouse.tsd.core.database.TerminalSnapshotChunk
import com.warehouse.tsd.core.database.TerminalSyncState
import com.warehouse.tsd.core.database.WarehouseDatabase
import com.warehouse.tsd.core.database.cacheKey
import com.warehouse.tsd.core.diagnostics.RingLogger
import com.warehouse.tsd.core.gs1.Gs1Parser
import com.warehouse.tsd.core.mdm.MdmConfig
import com.warehouse.tsd.core.mdm.MdmConfigRepository
import com.warehouse.tsd.core.network.ApiErrorDto
import com.warehouse.tsd.core.network.BffApiService
import com.warehouse.tsd.core.database.RECEIPT_REMAINDER_SOURCE
import com.warehouse.tsd.core.network.BffClientFactory
import com.warehouse.tsd.core.network.productThumbnailUrl
import com.warehouse.tsd.core.network.CompleteDocumentRequestDto
import com.warehouse.tsd.core.network.DeviceLogPayloadDto
import com.warehouse.tsd.core.network.DiscrepancyDto
import com.warehouse.tsd.core.network.FreeOperationItemDto
import com.warehouse.tsd.core.network.FreeOperationPayloadDto
import com.warehouse.tsd.core.network.LookupResponseDto
import com.warehouse.tsd.core.network.LookupStockByCellDto
import com.warehouse.tsd.core.network.PrintLabelRequestDto
import com.warehouse.tsd.core.network.PrintLabelResponseDto
import com.warehouse.tsd.core.network.ProductDto
import com.warehouse.tsd.core.network.PushEventsRequestDto
import com.warehouse.tsd.core.network.RecountRequestDto
import com.warehouse.tsd.core.network.ReportShortageRequestDto
import com.warehouse.tsd.core.network.ScanEventPayloadDto
import com.warehouse.tsd.core.network.StaleParticipantDto
import com.warehouse.tsd.core.network.SyncFreeOpsRequestDto
import com.warehouse.tsd.core.network.TransferRequestDto
import com.warehouse.tsd.core.network.TransferResponseDto
import com.warehouse.tsd.core.network.WarehouseDocumentDto
import com.warehouse.tsd.core.network.BarcodeDto
import com.warehouse.tsd.core.network.CharacteristicDto
import com.warehouse.tsd.core.network.PackageDto
import com.warehouse.tsd.core.network.OperatorAccessSnapshot
import com.warehouse.tsd.core.network.TerminalAckRequestDto
import com.warehouse.tsd.core.network.TerminalInstallations
import com.warehouse.tsd.core.network.TerminalPageDto
import com.warehouse.tsd.core.network.isDirectTerminalEndpoint
import com.warehouse.tsd.ui.i18n.stringsForCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.builtins.ListSerializer
import retrofit2.HttpException
import java.io.ByteArrayOutputStream
import java.time.Instant

sealed class CompleteResult {
    data class Completed(val external1cRef: String, val receiptNumber: String? = null) : CompleteResult()
    data object QueuedOffline : CompleteResult()
    data class NeedsConfirmation(
        val discrepancies: List<DiscrepancyDto>,
        val staleParticipants: List<StaleParticipantDto> = emptyList(),
        val message: String,
    ) : CompleteResult()
    data class Error(val message: String) : CompleteResult()
}

data class SyncSummary(
    val syncedEvents: Int = 0,
    val updatedDocuments: Int = 0,
    val error: String? = null,
    val sessionExpired: Boolean = false,
)

/**
 * Offline-first движок синхронизации:
 * 1) Выгрузка накопленных ScanEvents из Room Outbox (идемпотентно по UUID eventId),
 * 2) Инкрементальная загрузка каталога, операторов и приёмок (bootstrap / delta),
 * 3) Подключение к совместной приёмке (join) и завершение документа с передачей в 1С (complete).
 */
class SyncManager(
    private val context: Context,
    private val database: WarehouseDatabase,
    private val mdmRepo: MdmConfigRepository,
    private val authRepo: AuthRepository,
    private val installations: TerminalInstallations,
) {
    private val dao = database.warehouseDao()
    // A delayed join or delta must never overwrite a newer scan acknowledgement or receipt round.
    private val documentExchange = Mutex()

    private data class ExchangeRun(val config: MdmConfig, val session: OperatorSession)
    private data class FreeOpsDelivery(val sent: Int, val retryMessage: String? = null)

    private class ExchangeContextChanged : CancellationException("Operator or server changed during sync")

    data class RegistrationNotice(val contextId: String, val message: String)

    private val _registrationNotice = MutableStateFlow<RegistrationNotice?>(null)
    val registrationNotice = _registrationNotice.asStateFlow()
    data class PlanConfirmation(val operatorId: String, val contextId: String, val number: String?, val shipment: Boolean)
    private val _planConfirmations = MutableSharedFlow<PlanConfirmation>(extraBufferCapacity = 8)
    val planConfirmations = _planConfirmations.asSharedFlow()

    fun registrationId(config: MdmConfig): String? = installations.supported(config)?.id

    fun terminalContext(config: MdmConfig, session: OperatorSession): String? =
        installations.contextId(config, session.operatorId)

    fun isCurrentEndpoint(config: MdmConfig, session: OperatorSession): Boolean =
        session.connectionBase == AuthRepository.endpoint(config.apiBaseUrl)

    private fun currentRun(): ExchangeRun? {
        val session = authRepo.session.value ?: return null
        val config = mdmRepo.config.value
        return ExchangeRun(config, session).takeIf { isCurrentEndpoint(config, session) }
    }

    private fun checkRun(run: ExchangeRun) {
        val current = currentRun()
        if (current == null || current.session.operatorId != run.session.operatorId ||
            current.session.accessToken != run.session.accessToken ||
            current.session.connectionBase != run.session.connectionBase ||
            current.config.isDirectTerminalEndpoint() != run.config.isDirectTerminalEndpoint()) {
            throw ExchangeContextChanged()
        }
    }

    private fun api(run: ExchangeRun? = currentRun()): BffApiService {
        val cfg = run?.config ?: mdmRepo.config.value
        return BffClientFactory.create(
            baseUrl = cfg.apiBaseUrl,
            deviceTokenProvider = { cfg.deviceToken },
            accessTokenProvider = { run?.session?.accessToken },
            basicUserProvider = { cfg.httpBasicUser },
            basicPasswordProvider = { cfg.httpBasicPassword },
            terminalIdentity = { installations.requestIdentity(cfg, it) },
        )
    }

    fun scheduleBackgroundOutboxFlush() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<OutboxSyncWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "warehouse_outbox_sync",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    suspend fun syncAll(): SyncSummary = documentExchange.withLock {
        val run = currentRun()
            ?: return SyncSummary(error = "Адрес сервера изменился. Войдите ещё раз.")
        if (run.session.accessToken.isNullOrBlank()) {
            return SyncSummary(error = "Оффлайн-сессия: войдите онлайн для синхронизации")
        }
        val service = api(run)
        var terminalContextId: String? = null
        return try {
            installations.negotiate(run.config, service)
            checkRun(run)
            terminalContextId = terminalContext(run.config, run.session)
            prepareContext(run, terminalContextId)
            val freeOps = if (terminalContextId == null || dao.isReadyTerminalContext(terminalContextId)) {
                pushPendingFreeOperations(run, service)
            } else null
            val documentsAndScans = if (terminalContextId != null) {
                val updated = pullTerminalPages(run, service, terminalContextId)
                _registrationNotice.value = null
                val pushed = flushOutbox(run, service)
                SyncSummary(syncedEvents = pushed, updatedDocuments = updated)
            } else {
                val pushed = flushOutbox(run, service)
                val updated = pullLegacyCatalogAndDocs(run, service)
                SyncSummary(syncedEvents = pushed, updatedDocuments = updated)
            }
            val delivered = freeOps ?: pushPendingFreeOperations(run, service)
            documentsAndScans.copy(
                syncedEvents = documentsAndScans.syncedEvents + delivered.sent,
                error = delivered.retryMessage,
            )
        } catch (_: ExchangeContextChanged) {
            SyncSummary()
        } catch (http: HttpException) {
            try {
                checkRun(run)
            } catch (_: ExchangeContextChanged) {
                return SyncSummary()
            }
            val error = http.apiError()
            if (terminalContextId != null && error?.code == "TERMINAL_PENDING") {
                hideTerminalContext(run, terminalContextId)
                val message = error.message ?: "Терминал ожидает регистрации администратором."
                _registrationNotice.value = RegistrationNotice(terminalContextId, message)
                return SyncSummary(error = message)
            }
            when (http.code()) {
                401 -> {
                    RingLogger.log("AUTH", "HTTP 401 during sync -> forcing logout")
                    authRepo.logout()
                    SyncSummary(error = "Сессия устарела — войдите по бейджу заново", sessionExpired = true)
                }
                403 -> {
                    if (terminalContextId != null) {
                        hideTerminalContext(run, terminalContextId)
                        _registrationNotice.value = null
                    }
                    SyncSummary(error = error?.message ?: "Ошибка сервера: HTTP 403")
                }
                else -> SyncSummary(error = "Ошибка сервера: HTTP ${http.code()}")
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            SyncSummary(error = e.message ?: "Ошибка связи с сервером")
        }
    }

    suspend fun pushPendingOutbox(): Int = documentExchange.withLock {
        val run = currentRun() ?: return@withLock 0
        if (run.session.accessToken.isNullOrBlank()) return@withLock 0
        val contextId = terminalContext(run.config, run.session)
        if (contextId != null && !dao.isReadyTerminalContext(contextId)) return@withLock 0
        if (contextId == null && dao.getTerminalSyncState() != null) return@withLock 0
        flushOutbox(run, api(run))
    }

    private suspend fun flushOutbox(run: ExchangeRun, service: BffApiService): Int {
        var totalSent = 0
        while (true) {
            checkRun(run)
            val pending = dao.getPendingEvents(limit = 200)
            if (pending.isEmpty()) break
            val payload = PushEventsRequestDto(
                events = pending.map { e ->
                    ScanEventPayloadDto(
                        warehouseId = e.warehouseId.takeIf { e.terminalContext.isNotEmpty() },
                        eventId = e.eventId,
                        lineId = e.lineId,
                        docId = e.docId,
                        operatorId = e.operatorId,
                        deviceId = e.deviceId,
                        skuId = e.skuId,
                        characteristicId = e.characteristicId,
                        packageId = e.packageId,
                        packageQty = e.packageQty,
                        rawBarcode = e.rawBarcode,
                        gtin = e.gtin,
                        serialOrCis = e.serialOrCis,
                        batchNumber = e.batchNumber,
                        expiryDate = e.expiryDateIso,
                        containerId = e.containerId,
                        qtyDelta = e.qtyDelta,
                        source = if (e.source == RECEIPT_REMAINDER_SOURCE) "MANUAL_INPUT" else e.source,
                        fillRemaining = e.source == RECEIPT_REMAINDER_SOURCE,
                        scannedAt = Instant.ofEpochMilli(e.scannedAtEpochMs).toString(),
                    )
                }
            )
            val res = service.pushEvents(payload)
            checkRun(run)
            var progressed = false
            val requestedIds = pending.mapTo(mutableSetOf()) { it.eventId }
            for (ack in res.acks) {
                if (ack.eventId !in requestedIds) continue
                val reason = ack.code ?: ack.status
                val mappedStatus = scanAcknowledgementStatus(ack.status, reason)
                if (mappedStatus == "SYNCED" || mappedStatus == "CONFLICT") totalSent++
                if (mappedStatus != "PENDING") progressed = true
                dao.updateEventSyncStatus(ack.eventId, mappedStatus, reason.takeIf { mappedStatus !in setOf("SYNCED", "PENDING") })
            }
            for (doc in res.updatedDocuments) {
                // Only the delivery channel may introduce a v2 task to this cache.
                if (terminalContext(run.config, run.session) == null || dao.documentStatus(doc.docId) != null) {
                    saveDocumentDto(doc)
                }
            }
            if (!progressed) break
        }

        // Выгружаем оффлайн-завершения заданий (после отправки сканов!)
        totalSent += pushPendingCompletions(run, service)
        return totalSent
    }

    private suspend fun pushPendingCompletions(run: ExchangeRun, service: BffApiService): Int {
        val pendingCompletions = dao.getPendingCompletions()
        if (pendingCompletions.isEmpty()) return 0
        var flushed = 0
        for (item in pendingCompletions) {
            checkRun(run)
            val shipmentPlan = item.docId.startsWith("ship-")
            val directPlan = item.docId.startsWith("plan-") || shipmentPlan
            if (run.config.isDirectTerminalEndpoint() && !directPlan) {
                val message = stringsForCode(run.config.appLanguage).finishShipmentOnline
                dao.updatePendingCompletionStatus(item.docId, "FAILED", message)
                if (dao.documentStatus(item.docId) == "COMPLETED_OFFLINE") {
                    val current = service.joinDocument(item.docId)
                    checkRun(run)
                    saveDocumentDto(current)
                }
                continue
            }
            if (directPlan &&
                (dao.hasPendingScans(item.docId) ||
                    (dao.documentStatus(item.docId) != null &&
                        (dao.hasUnconfirmedScans(item.docId) || dao.documentStatus(item.docId) == "RECEIPT_REVIEW")))) continue
            try {
                val res = service.completeDocument(
                    docId = item.docId,
                    request = CompleteDocumentRequestDto(
                        warehouseId = item.warehouseId.takeIf { item.terminalContext.isNotEmpty() },
                        acceptDiscrepancies = item.acceptDiscrepancies,
                        forceWithStaleParticipants = item.forceWithStaleParticipants,
                        comment = item.comment,
                    ),
                )
                checkRun(run)
                dao.updatePendingCompletionStatus(item.docId, "SYNCED", null)
                res.document?.takeIf { dao.documentStatus(item.docId) != null }?.let { saveDocumentDto(it) }
                if (directPlan) {
                    val orderNumber = if (shipmentPlan) res.external1cDocRef else res.receiptNumber
                    _planConfirmations.emit(
                        PlanConfirmation(run.session.operatorId, item.terminalContext, orderNumber, shipmentPlan),
                    )
                }
                RingLogger.log("SYNC", "Offline completion flushed for ${item.docId} -> ${res.external1cDocRef}")
                flushed++
            } catch (http: HttpException) {
                checkRun(run)
                val parsed = http.apiError()
                if (http.code() == 409 && parsed?.code == "ALREADY_COMPLETED") {
                    dao.markAlreadyCompleted(item.docId)
                    flushed++
                } else if (http.code() == 401 || parsed?.code == "TERMINAL_PENDING" ||
                    temporaryCompletionFailure(http.code())) {
                    throw http
                } else {
                    // Серверный бизнес-отказ (например, RBAC 403 или конфликт расхождений) — фиксируем ошибку
                    val reason = if (item.terminalContext.isEmpty()) parsed?.message ?: "HTTP ${http.code()}"
                        else parsed?.code ?: "FAILED"
                    dao.updatePendingCompletionStatus(item.docId, "FAILED", reason)
                    RingLogger.log("SYNC", "Offline completion ${item.docId} rejected: ${parsed?.message ?: http.code()}")
                }
            }
        }
        return flushed
    }

    private suspend fun pushPendingFreeOperations(run: ExchangeRun, service: BffApiService): FreeOpsDelivery {
        checkRun(run)
        val operationsByWarehouse = dao.getPendingFreeOperations(run.session.operatorId)
            .groupBy { it.terminalWarehouseId.ifBlank { run.config.warehouseId } }
        var sent = 0
        var retryMessage: String? = null
        for ((warehouse, operations) in operationsByWarehouse) {
            val delivery = sendFreeOperations(run, service, warehouse, operations)
            sent += delivery.sent
            if (retryMessage == null) retryMessage = delivery.retryMessage
        }
        return FreeOpsDelivery(sent, retryMessage)
    }

    private suspend fun sendFreeOperations(
        run: ExchangeRun, service: BffApiService, warehouse: String, pendingOps: List<FreeOperationEntity>,
    ): FreeOpsDelivery {
        checkRun(run)
        val payloads = pendingOps.map { op ->
            val items = runCatching {
                BffClientFactory.json.decodeFromString(ListSerializer(FreeOperationItemDto.serializer()), op.itemsJson)
            }.getOrDefault(emptyList())
            FreeOperationPayloadDto(
                clientOpId = op.opId,
                opType = op.opType,
                sectionCode = op.sectionCode,
                reason = op.reason,
                comment = op.comment,
                createdAt = Instant.ofEpochMilli(op.createdAtEpochMs).toString(),
                items = items,
            )
        }
        val request = SyncFreeOpsRequestDto(warehouseId = warehouse, operations = payloads, retryAware = true)
        val res = try {
            service.syncFreeOperations(request)
        } catch (error: HttpException) {
            checkRun(run)
            val apiError = error.apiError()
            val accessChanged = error.code() == 401 ||
                apiError?.code in setOf("TERMINAL_PENDING", "TERMINAL_INACTIVE", "TERMINAL_SCOPE_CHANGED")
            val rejection = !accessChanged && error.code() in setOf(400, 403, 422)
            val message = apiError?.message?.takeIf { it.isNotBlank() } ?: "HTTP ${error.code()}"
            for (op in pendingOps) {
                dao.updateFreeOperationSyncStatus(op.opId, if (rejection) "REJECTED" else "PENDING", null, message)
            }
            if (accessChanged) throw error
            return FreeOpsDelivery(0, message.takeUnless { rejection })
        }
        checkRun(run)
        var synced = 0
        var retryMessage: String? = null
        val acknowledgements = res.acks.associateBy { it.clientOpId }
        for (op in pendingOps) {
            val ack = acknowledgements[op.opId]
            val mapped = when (ack?.status) {
                "ACCEPTED", "DUPLICATE" -> {
                    synced++
                    "SYNCED"
                }
                "REJECTED" -> "REJECTED"
                else -> "PENDING"
            }
            val error = when (mapped) {
                "SYNCED" -> null
                "REJECTED" -> ack?.message?.takeIf { it.isNotBlank() } ?: "REJECTED"
                else -> ack?.message?.takeIf { it.isNotBlank() } ?: "UNCONFIRMED"
            }
            if (mapped == "PENDING" && retryMessage == null) retryMessage = error
            dao.updateFreeOperationSyncStatus(
                opId = op.opId,
                status = mapped,
                draftId = ack?.draftId?.takeIf { it.isNotBlank() },
                error = error,
            )
        }
        RingLogger.log("FREE-OPS", "Flushed ${synced}/${pendingOps.size} offline free operations")
        return FreeOpsDelivery(synced, retryMessage)
    }

    private suspend fun pullLegacyCatalogAndDocs(run: ExchangeRun, service: BffApiService): Int {
        val cfg = run.config
        val currentCursor = dao.getSyncCursor() ?: 0L
        val delta = if (currentCursor == 0L) service.getBootstrap(cfg.warehouseId)
            else service.getDelta(cfg.warehouseId, currentCursor)
        checkRun(run)
        delta.operatorAccess?.let { authRepo.applyAccess(it) }
        saveCatalog(delta.products, delta.characteristics, delta.packages, delta.barcodes)
        if (delta.operators.isNotEmpty()) {
            dao.upsertOperators(
                delta.operators.map { o ->
                    OperatorEntity(
                        operatorId = o.operatorId,
                        displayName = o.displayName,
                        role = o.role,
                        badgeSha256 = o.badgeSha256,
                        pinArgon2Hash = o.pinArgon2Hash,
                        active = o.active,
                        allowedWarehousesCsv = o.allowedWarehouses.joinToString(","),
                        allowedOrganizationsCsv = o.allowedOrganizations.joinToString(","),
                        allowedDocTypesCsv = o.allowedDocTypes.joinToString(","),
                        accessRulesJson = o.accessRules?.let { BffClientFactory.json.encodeToString(it) },
                        connectionBase = run.session.connectionBase,
                    )
                }
            )
        }
        for (doc in delta.documents) {
            saveDocumentDto(doc)
        }
        if (delta.receivingPlanSnapshot) {
            dao.archiveMissingReceipts(delta.documents.filter { it.docType == "RECEIVING" }.map { it.docId })
        }
        dao.saveSyncCursor(SyncMetaEntity(cursorValue = delta.cursor))
        return delta.documents.size
    }

    private suspend fun saveCatalog(
        products: List<ProductDto>, characteristics: List<CharacteristicDto>,
        packages: List<PackageDto>, barcodes: List<BarcodeDto>,
    ) {
        if (products.isNotEmpty()) {
            dao.upsertProducts(
                products.map { p ->
                    ProductEntity(
                        skuId = p.skuId,
                        article = p.article,
                        name = p.name,
                        baseUnit = p.baseUnit,
                        trackExpiry = p.trackExpiry,
                        trackMarking = p.trackMarking,
                        seriesPolicy = p.seriesPolicy,
                        imageHash = p.imageHash,
                        deleted = p.deleted,
                    )
                }
            )
        }
        if (characteristics.isNotEmpty()) {
            dao.upsertCharacteristics(
                characteristics.map { c ->
                    CharacteristicEntity(
                        characteristicId = c.characteristicId,
                        skuId = c.skuId,
                        name = c.name,
                        code = c.code,
                    )
                }
            )
        }
        if (packages.isNotEmpty()) {
            dao.upsertPackages(
                packages.map { pk ->
                    PackageEntity(
                        packageId = pk.packageId,
                        skuId = pk.skuId,
                        name = pk.name,
                        multiplier = pk.multiplier,
                        isDefault = pk.isDefault,
                    )
                }
            )
        }
        if (barcodes.isNotEmpty()) {
            dao.upsertBarcodes(
                barcodes.map { b ->
                    BarcodeEntity(
                        barcode = b.barcode,
                        skuId = b.skuId,
                        characteristicId = b.characteristicId,
                        packageId = b.packageId,
                        multiplier = b.multiplier,
                        unitName = b.unitName,
                    )
                }
            )
        }
    }

    private suspend fun prepareContext(run: ExchangeRun, contextId: String?) = database.withTransaction {
        checkRun(run)
        val previous = dao.getTerminalSyncState()
        val ownsLegacyQueue = canAdoptLegacyQueue(authRepo.legacyQueueBase, run.session.connectionBase)
        if (previous?.contextId == contextId) {
            if (previous != null && previous.ownsLegacyQueue != ownsLegacyQueue) {
                if (ownsLegacyQueue) adoptLegacyQueue(run, previous.contextId)
                dao.saveTerminalSyncState(previous.copy(ownsLegacyQueue = ownsLegacyQueue))
            }
            return@withTransaction
        }
        if (contextId != null && ownsLegacyQueue) {
            adoptLegacyQueue(run, contextId)
        }
        dao.clearDocuments()
        dao.clearProducts()
        dao.clearLegacyCursor()
        dao.clearTerminalSnapshot()
        if (contextId == null) dao.clearTerminalSyncState()
        else dao.saveTerminalSyncState(TerminalSyncState(contextId = contextId, ownsLegacyQueue = ownsLegacyQueue))
    }

    private suspend fun adoptLegacyQueue(run: ExchangeRun, contextId: String) {
        dao.assignLegacyScans(contextId, run.session.operatorId)
        dao.assignLegacyFreeOperations(contextId, run.session.operatorId, run.config.warehouseId)
        dao.assignLegacyCompletions(contextId, run.session.operatorId)
    }

    private suspend fun hideTerminalContext(run: ExchangeRun, contextId: String): TerminalSyncState =
        database.withTransaction {
            checkRun(run)
            val previous = checkNotNull(dao.getTerminalSyncState())
            check(previous.contextId == contextId)
            val state = TerminalSyncState(contextId = contextId, ownsLegacyQueue = previous.ownsLegacyQueue)
            dao.clearTerminalSnapshot()
            dao.saveTerminalSyncState(state)
            state
        }

    private suspend fun pullTerminalPages(run: ExchangeRun, service: BffApiService, contextId: String): Int {
        var state = requireNotNull(dao.getTerminalSyncState())
        var updated = 0
        var resetAttempted = false
        while (true) {
            checkRun(run)
            try {
                state = acknowledgePending(run, service, state)
                val envelope = service.terminalPage(state.pageRequest())
                val page = downloadTerminalPage(envelope, service::terminalPart, context.cacheDir) { checkRun(run) }
                checkRun(run)
                val applied = applyTerminalPage(run, state, page)
                state = applied.first
                updated += applied.second
                page.operatorAccess?.let { authRepo.publishAccess(it) }
                state = acknowledgePending(run, service, state)
                if (!page.hasMore) return updated
            } catch (error: HttpException) {
                if (error.code() != 409 || error.apiError()?.code != "SYNC_RESET") throw error
                state = hideTerminalContext(run, contextId)
                if (resetAttempted) throw error
                resetAttempted = true
            }
        }
    }

    private suspend fun acknowledgePending(
        run: ExchangeRun, service: BffApiService, state: TerminalSyncState,
    ): TerminalSyncState {
        if (state.pendingBatchId.isEmpty()) return state
        checkRun(run)
        service.terminalAck(TerminalAckRequestDto(state.scope, state.pendingBatchId))
        return database.withTransaction {
            checkRun(run)
            check(dao.getTerminalSyncState() == state)
            state.acknowledgePendingPage().also { dao.saveTerminalSyncState(it) }
        }
    }

    private suspend fun applyTerminalPage(
        run: ExchangeRun, previous: TerminalSyncState, page: TerminalPageDto,
    ): Pair<TerminalSyncState, Int> = database.withTransaction {
        checkRun(run)
        check(dao.getTerminalSyncState() == previous)
        val snapshot = page.operatorAccess
        require(snapshot == null || snapshot.operatorId == run.session.operatorId) { "Unexpected operator in terminal page" }
        var current = previous.acceptPage(page)
        if (snapshot != null) {
            val rules = BffClientFactory.json.encodeToString(snapshot.accessRules)
            dao.updateOperatorAccess(snapshot.operatorId, snapshot.role, rules)
            current = current.copy(accessJson = BffClientFactory.json.encodeToString(snapshot))
        } else if (page.reset) {
            current = current.copy(accessJson = null)
        }
        if (page.reset) dao.clearTerminalSnapshot()
        val updated = when {
            !page.snapshot -> applyTerminalContent(page, current.cacheKey)
            !page.snapshotComplete -> {
                stageTerminalPage(if (page.reset) 0 else previous.snapshotPageCount, page)
                0
            }
            else -> {
                dao.clearDocuments()
                dao.clearProducts()
                var count = 0
                val stagedPages = if (page.reset) 0 else previous.snapshotPageCount
                repeat(stagedPages) { pageNumber ->
                    val bytes = ByteArrayOutputStream()
                    dao.readTerminalSnapshotPage(pageNumber).forEach { bytes.write(it) }
                    check(bytes.size() > 0)
                    val staged = BffClientFactory.json.decodeFromString<TerminalPageDto>(bytes.toString(Charsets.UTF_8.name()))
                    count += applyTerminalContent(staged, current.cacheKey)
                }
                dao.clearTerminalSnapshot()
                count + applyTerminalContent(page, current.cacheKey)
            }
        }
        dao.saveTerminalSyncState(current)
        current to updated
    }

    private suspend fun stageTerminalPage(pageNumber: Int, page: TerminalPageDto) {
        val bytes = BffClientFactory.json.encodeToString(page).encodeToByteArray()
        val slices = generateSequence(0) { next -> (next + 128 * 1024).takeIf { it < bytes.size } }
        val chunks = slices.mapIndexed { index, offset ->
            TerminalSnapshotChunk(pageNumber, index, bytes.copyOfRange(offset, minOf(offset + 128 * 1024, bytes.size)))
        }.toList()
        dao.saveTerminalSnapshotChunks(chunks)
    }

    private suspend fun applyTerminalContent(page: TerminalPageDto, cacheKey: String): Int {
        saveCatalog(page.products, page.characteristics, page.packages, page.barcodes)
        page.removedIds.chunked(500).forEach { dao.removeTerminalDocuments(it) }
        for (document in page.documents) {
            require(document.warehouseId == page.warehouseId) { "Terminal page contains another warehouse" }
            saveDocumentDto(document, terminalCacheKey = cacheKey)
        }
        return page.documents.size
    }

    private fun HttpException.apiError(): ApiErrorDto? = runCatching {
        val body = response()?.errorBody()?.source() ?: return null
        body.request(Long.MAX_VALUE)
        BffClientFactory.json.decodeFromString<ApiErrorDto>(body.buffer.clone().readUtf8())
    }.getOrNull()

    suspend fun joinDocument(docId: String): Boolean = documentExchange.withLock {
        val run = currentRun() ?: return false
        val contextId = terminalContext(run.config, run.session).orEmpty()
        if (!dao.canWriteTerminalDocument(contextId, docId)) return false
        return try {
            checkRun(run)
            if (run.session.isOfflineLogin) return true
            val doc = api(run).joinDocument(docId)
            checkRun(run)
            saveDocumentDto(doc)
            prefetchDocumentImages(doc.lines.map { it.skuId }.distinct())
            true
        } catch (_: ExchangeContextChanged) {
            false
        } catch (e: HttpException) {
            e.code() !in setOf(401, 403, 404, 409)
        } catch (_: java.io.IOException) {
            true
        }
    }

    /**
     * Заранее прогревает дисковый кэш Coil 3 лёгкими WebP-миниатюрами (160x160)
     * всех товаров накладной, чтобы фото открывались мгновенно в мёртвых зонах Wi-Fi.
     */
    fun prefetchDocumentImages(skuIds: List<String>) {
        val base = mdmRepo.config.value.apiBaseUrl
        val loader = SingletonImageLoader.get(context)
        skuIds.forEach { skuId ->
            val req = ImageRequest.Builder(context)
                .data(productThumbnailUrl(base, skuId))
                .build()
            loader.enqueue(req)
        }
        RingLogger.log("MEDIA", "Prefetched ${skuIds.size} WebP thumbnails")
    }

    suspend fun uploadDiagnosticLogs(): Boolean = runCatching {
        api().uploadDiagnostics(
            DeviceLogPayloadDto(
                operatorId = authRepo.session.value?.operatorId,
                appVersion = BuildConfig.VERSION_NAME,
                logText = RingLogger.exportText().ifBlank { "No events recorded yet" },
            )
        )
        true
    }.getOrDefault(false)

    suspend fun reportLineShortage(docId: String, lineId: String): Boolean = runCatching {
        documentExchange.withLock {
            val run = checkedDocumentRun(docId)
            val document = api(run).reportShortage(docId, lineId, ReportShortageRequestDto())
            checkRun(run)
            saveDocumentDto(document)
        }
        true
    }.getOrDefault(false)

    suspend fun submitLineRecount(docId: String, lineId: String, countedQty: Double): Result<WarehouseDocumentDto> =
        try {
            val updated = documentExchange.withLock {
                val run = checkedDocumentRun(docId)
                api(run).submitLineRecount(docId, lineId, RecountRequestDto(countedQty)).also {
                    checkRun(run)
                    saveDocumentDto(it)
                }
            }
            Result.success(updated)
        } catch (http: HttpException) {
            val errBody = http.response()?.errorBody()?.string().orEmpty()
            val parsed = runCatching { BffClientFactory.json.decodeFromString<ApiErrorDto>(errBody) }.getOrNull()
            Result.failure(IllegalStateException(parsed?.message ?: "Ошибка пересчёта (HTTP ${http.code()})"))
        } catch (e: Exception) {
            Result.failure(e)
        }

    private suspend fun checkedDocumentRun(docId: String): ExchangeRun {
        val run = currentRun() ?: throw ExchangeContextChanged()
        val contextId = terminalContext(run.config, run.session).orEmpty()
        check(dao.canWriteTerminalDocument(contextId, docId)) { "Задание больше недоступно на этом терминале" }
        checkRun(run)
        return run
    }

    private suspend fun checkedWorkspaceRun(): ExchangeRun {
        val run = currentRun() ?: throw ExchangeContextChanged()
        val contextId = terminalContext(run.config, run.session)
        val ready = if (contextId == null) dao.getTerminalSyncState() == null else dao.isReadyTerminalContext(contextId)
        check(ready) { "Дождитесь синхронизации терминала" }
        checkRun(run)
        return run
    }

    suspend fun printLabel(request: PrintLabelRequestDto): Result<PrintLabelResponseDto> = runCatching {
        api(checkedWorkspaceRun()).printLabel(request)
    }

    suspend fun lookupCode(code: String): Result<LookupResponseDto> {
        val trimmed = code.trim()
        val run = runCatching { checkedWorkspaceRun() }.getOrElse { return Result.failure(it) }
        val online = runCatching { api(run).lookupCode(trimmed).also { checkRun(run) } }
        if (online.exceptionOrNull() is ExchangeContextChanged) return online
        if (online.isSuccess) return online
        val serverError = online.exceptionOrNull() as? HttpException
        if (serverError != null && serverError.code() != 404) {
            val message = serverError.apiError()?.message ?: "HTTP ${serverError.code()}"
            return Result.failure(IllegalStateException(message, serverError))
        }

        // Оффлайн-fallback: ищем товар в локальной Room БД (штрихкоды, артикул, наименование)
        val parsed = Gs1Parser.parse(trimmed)
        val local = dao.findByBarcodes(parsed.lookupCandidates)
            ?: dao.findByArticleOrSku(trimmed)
            ?: dao.searchProductsOffline(trimmed).firstOrNull()?.let { p ->
                com.warehouse.tsd.core.database.BarcodeLookupResult(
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

        if (local != null) {
            val pkgs = dao.getPackagesForSku(local.skuId)
            val bcs = dao.getBarcodesForSku(local.skuId)
            val infoLines = mutableListOf<LookupStockByCellDto>()
            if (bcs.isNotEmpty()) {
                infoLines += LookupStockByCellDto(
                    cellCode = "ШК: ${bcs.joinToString(", ") { it.barcode }}",
                    qty = 0.0,
                )
            }
            if (pkgs.isNotEmpty()) {
                infoLines += LookupStockByCellDto(
                    cellCode = "Упаковки: ${pkgs.joinToString(", ") { "${it.name} (×${it.multiplier})" }}",
                    qty = 0.0,
                )
            }
            infoLines += LookupStockByCellDto(
                cellCode = "Серии: ${local.seriesPolicy} • (локальная база ТСД, оффлайн)",
                qty = 0.0,
            )
            return Result.success(
                LookupResponseDto(
                    type = "PRODUCT_OFFLINE",
                    product = ProductDto(
                        skuId = local.skuId,
                        article = local.article,
                        name = local.name,
                        baseUnit = local.baseUnit,
                        seriesPolicy = local.seriesPolicy,
                        imageHash = local.imageHash,
                    ),
                    totalQty = 0.0,
                    stockByCell = infoLines,
                )
            )
        }
        return online
    }

    suspend fun transferStock(fromCell: String, toCell: String, rawBarcode: String, qty: Double): Result<TransferResponseDto> =
        runCatching {
            api(checkedWorkspaceRun()).transferStock(
                TransferRequestDto(
                    fromCell = fromCell.trim(),
                    toCell = toCell.trim(),
                    rawBarcode = rawBarcode.trim(),
                    qty = qty,
                )
            )
        }

    suspend fun completeDocument(
        docId: String,
        acceptDiscrepancies: Boolean,
        comment: String = "",
    ): CompleteResult = documentExchange.withLock {
        val run = currentRun() ?: return CompleteResult.Error("Сессия или сервер изменились")
        val contextId = terminalContext(run.config, run.session).orEmpty()
        if (!dao.canWriteTerminalDocument(contextId, docId)) {
            return CompleteResult.Error("Задание больше недоступно на этом терминале")
        }
        val service = api(run)
        val originalWarehouse = if (contextId.isEmpty()) null else dao.documentWarehouse(docId)
        val doc = dao.getDocument(docId)
        val nativeShipment = run.config.isDirectTerminalEndpoint() && doc?.docType == "SHIPPING"
        val shipmentPlan = nativeShipment && docId.startsWith("ship-")
        val legacyShipment = nativeShipment && !shipmentPlan
        val strings = stringsForCode(run.config.appLanguage)
        if (nativeShipment && doc?.nativePickingAvailable != true) {
            return CompleteResult.Error(doc?.nativePickingReason ?: strings.directShipmentHint)
        }
        val requiresVerifiedScans = docId.startsWith("plan-") || nativeShipment
        if (!run.session.accessToken.isNullOrBlank()) {
            try {
                flushOutbox(run, service)
                if (requiresVerifiedScans && dao.hasUnconfirmedScans(docId)) {
                    if (dao.hasPendingScans(docId)) {
                        return CompleteResult.Error("Ожидается подтверждение сканов. Повторите синхронизацию.")
                    }
                    val current = service.joinDocument(docId)
                    checkRun(run)
                    saveDocumentDto(current)
                    if (current.status == "COMPLETED") {
                        return CompleteResult.Error("Этап уже завершён. Проверьте неотправленные операции в списке заданий.")
                    }
                    dao.markRejectedScansReviewed(docId)
                    return CompleteResult.Error("Часть сканов отклонена. Проверьте подтверждённое количество и завершите задание ещё раз.")
                }
                val res = service.completeDocument(
                    docId = docId,
                    request = CompleteDocumentRequestDto(
                        warehouseId = originalWarehouse,
                        acceptDiscrepancies = acceptDiscrepancies,
                        forceWithStaleParticipants = acceptDiscrepancies,
                        comment = comment,
                    ),
                )
                checkRun(run)
                dao.updatePendingCompletionStatus(docId, "SYNCED", null)
                res.document?.let { saveDocumentDto(it) }
                return CompleteResult.Completed(res.external1cDocRef, res.receiptNumber)
            } catch (http: HttpException) {
                if (http.code() == 409) {
                    val errBody = http.response()?.errorBody()?.string().orEmpty()
                    val parsed = runCatching { BffClientFactory.json.decodeFromString<ApiErrorDto>(errBody) }.getOrNull()
                    if (parsed?.code == "CONFLICT_WAREHOUSE_CHANGED") {
                        return CompleteResult.Error("Склад задания изменился")
                    }
                    if (docId.startsWith("plan-") && parsed?.code == "DOC_CLOSED") {
                        dao.markAlreadyCompleted(docId)
                        return CompleteResult.Error(parsed.message ?: "Этап уже завершён")
                    }
                    if (parsed?.code == "ALREADY_COMPLETED") {
                        dao.markAlreadyCompleted(docId)
                        return CompleteResult.Completed("ALREADY_COMPLETED")
                    }
                    val discs = parsed?.details?.discrepancies.orEmpty()
                    val stale = parsed?.details?.staleParticipants.orEmpty()
                    if (discs.isNotEmpty() || stale.isNotEmpty()) {
                        return CompleteResult.NeedsConfirmation(discs, stale, parsed?.message ?: "Требуется подтверждение")
                    }
                    return CompleteResult.Error(parsed?.message ?: "Конфликт завершения (409)")
                } else if (legacyShipment || !temporaryCompletionFailure(http.code())) {
                    return CompleteResult.Error(http.apiError()?.message ?: "Ошибка сервера: HTTP ${http.code()}")
                }
            } catch (_: ExchangeContextChanged) {
                return CompleteResult.Error("Сессия или сервер изменились")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (networkErr: Exception) {
                if (legacyShipment) return CompleteResult.Error(strings.finishShipmentOnline)
                RingLogger.log("OFFLINE-COMPLETE", "Network unavailable for $docId (${networkErr.message}) -> queuing offline")
            }
        }
        if (legacyShipment) return CompleteResult.Error(strings.finishShipmentOnline)

        // Оффлайн-завершение задания: проверяем расхождения локально по Room и ставим в Outbox!
        val lines = dao.getDocumentLinesOnce(docId)
        if (docId.startsWith("plan-") && lines.none { it.actualQty > 0 }) {
            return CompleteResult.Error("Сначала примите товар")
        }
        if (shipmentPlan && lines.none { it.actualQty > 0 }) {
            return CompleteResult.Error(strings.shipment.pickBeforeShipping)
        }
        val localDiscrepancies = lines.mapNotNull { l ->
            if (l.plannedQtyHidden) return@mapNotNull null
            val diff = l.actualQty - l.plannedQty
            if (kotlin.math.abs(diff) < 0.0001) return@mapNotNull null
            val state = when {
                l.plannedQty == 0.0 && l.actualQty > 0.0 -> "UNEXPECTED_SKU"
                diff < 0.0 -> "SHORTAGE"
                else -> "OVER_RECEIPT"
            }
            DiscrepancyDto(
                skuId = l.skuId,
                article = l.article,
                productName = l.productName,
                plannedQty = l.plannedQty,
                actualQty = l.actualQty,
                conflictState = state,
            )
        }
        if (!acceptDiscrepancies && localDiscrepancies.isNotEmpty()) {
            return CompleteResult.NeedsConfirmation(
                discrepancies = localDiscrepancies,
                staleParticipants = emptyList(),
                message = "Нет связи с сервером. Обнаружены расхождения — подтвердите завершение на ТСД (уйдёт в очередь отправки).",
            )
        }

        checkRun(run)
        dao.upsertPendingCompletion(
            PendingCompletionEntity(
                docId = docId,
                terminalContext = contextId,
                warehouseId = originalWarehouse,
                legacyOperatorId = run.session.operatorId,
                acceptDiscrepancies = acceptDiscrepancies,
                forceWithStaleParticipants = acceptDiscrepancies,
                comment = comment,
                queuedAtEpochMs = System.currentTimeMillis(),
                syncStatus = "PENDING",
            )
        )
        dao.updateDocumentLocalStatus(docId, "COMPLETED_OFFLINE")
        scheduleBackgroundOutboxFlush()
        RingLogger.log("OFFLINE-COMPLETE", "Queued offline completion for $docId (acceptDisc=$acceptDiscrepancies)")
        return CompleteResult.QueuedOffline
    }

    private suspend fun saveDocumentDto(dto: WarehouseDocumentDto, terminalCacheKey: String? = null) {
        val localContext = dao.getTerminalSyncState()
        if (terminalCacheKey == null && localContext != null &&
            (!localContext.ready || localContext.warehouseId != dto.warehouseId)) return
        val cacheKey = terminalCacheKey ?: localContext?.cacheKey
        val participants = dto.activeOperatorNames.ifEmpty { dto.activeOperators }.joinToString(", ")
        val pendingCompletion = dao.getPendingCompletionForDoc(dto.docId)
        val effectiveStatus = if (dto.status != "COMPLETED" && pendingCompletion?.syncStatus == "PENDING") {
            "COMPLETED_OFFLINE"
        } else {
            dto.status
        }
        val docEntity = DocumentEntity(
            docId = dto.docId,
            docNumber = dto.docNumber,
            docType = dto.docType,
            status = effectiveStatus,
            warehouseId = dto.warehouseId,
            warehouseName = dto.warehouseName,
            organizationId = dto.organizationId,
            organizationName = dto.organizationName,
            assignedOperatorId = dto.assignedOperatorId,
            counterpartyName = dto.counterpartyName,
            allowUnexpectedSku = dto.allowUnexpectedSku,
            allowOverReceipt = dto.allowOverReceipt,
            blindCount = dto.blindCount,
            usePallets = dto.usePallets,
            external1cRef = dto.external1cRef,
            version = dto.version,
            activeOperatorsCsv = participants,
            documentDate = dto.documentDate,
            previousReceiptNumber = dto.previousReceiptNumber,
            nativePickingAvailable = dto.nativePickingAvailable,
            nativePickingReason = dto.nativePickingReason,
            terminalCacheKey = cacheKey.orEmpty(),
        )
        val lineEntities = dto.lines.map { l ->
            val seriesTxt = l.seriesBreakdown.joinToString("; ") { s ->
                val tag = if (s.isNewSeries) "★" else ""
                val b = s.batchNumber ?: "—"
                val e = s.expiryDate?.let { " до $it" } ?: ""
                "$tag$b$e (${s.qty})"
            }
            DocumentLineEntity(
                lineId = l.lineId,
                docId = dto.docId,
                skuId = l.skuId,
                articleFallback = l.article,
                productNameFallback = l.productName,
                baseUnitFallback = l.baseUnit,
                seriesPolicyFallback = l.seriesPolicy,
                imageHashFallback = l.imageHash,
                characteristicId = l.characteristicId,
                characteristicName = l.characteristicName,
                expectedCellCode = l.expectedCellId,
                routeOrder = l.routeOrder,
                expectedExpiryDate = l.expectedExpiryDate,
                plannedBatchNumber = l.plannedBatchNumber,
                plannedExpiryDate = l.plannedExpiryDate,
                seriesSummary = seriesTxt,
                shortageReported = l.shortageReported,
                plannedQtyHidden = l.plannedQtyHidden,
                recountRequired = l.recountRequired,
                recountBy = l.recountBy,
                plannedQty = l.plannedQty ?: 0.0,
                actualQty = l.actualQty,
                conflictState = l.conflictState,
            )
        }
        when {
            terminalCacheKey != null -> dao.replaceTerminalDocumentAndLines(docEntity, lineEntities)
            cacheKey != null -> dao.mergeTerminalCommandResult(docEntity, lineEntities)
            else -> dao.replaceDocumentAndLines(docEntity, lineEntities)
        }
    }
}

class OutboxSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? WarehouseTsdApplication ?: return Result.failure()
        val summary = app.syncManager.syncAll()
        return if (summary.error == null) Result.success() else Result.retry()
    }
}
