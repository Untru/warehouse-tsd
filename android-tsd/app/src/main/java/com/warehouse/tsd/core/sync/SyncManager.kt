package com.warehouse.tsd.core.sync

import android.content.Context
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
import com.warehouse.tsd.core.database.WarehouseDao
import com.warehouse.tsd.core.diagnostics.RingLogger
import com.warehouse.tsd.core.gs1.Gs1Parser
import com.warehouse.tsd.core.mdm.MdmConfigRepository
import com.warehouse.tsd.core.network.ApiErrorDto
import com.warehouse.tsd.core.network.BffApiService
import com.warehouse.tsd.core.database.RECEIPT_REMAINDER_SOURCE
import com.warehouse.tsd.core.network.BffClientFactory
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.builtins.ListSerializer
import retrofit2.HttpException
import java.time.Instant

sealed class CompleteResult {
    data class Completed(val external1cRef: String) : CompleteResult()
    data class QueuedOffline(val message: String) : CompleteResult()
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
    private val dao: WarehouseDao,
    private val mdmRepo: MdmConfigRepository,
    private val authRepo: AuthRepository,
) {
    // A delayed join or delta must never overwrite a newer scan acknowledgement or receipt round.
    private val documentExchange = Mutex()

    private fun api(operatorToken: String? = authRepo.session.value?.accessToken): BffApiService {
        val cfg = mdmRepo.config.value
        return BffClientFactory.create(
            baseUrl = cfg.apiBaseUrl,
            deviceTokenProvider = { cfg.deviceToken },
            accessTokenProvider = { operatorToken },
            basicUserProvider = { cfg.httpBasicUser },
            basicPasswordProvider = { cfg.httpBasicPassword },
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
        if (authRepo.session.value?.accessToken.isNullOrBlank()) {
            return SyncSummary(error = "Оффлайн-сессия: войдите онлайн для синхронизации")
        }
        return try {
            val pushed = flushOutbox()
            val updatedDocs = pullCatalogAndDocs()
            SyncSummary(syncedEvents = pushed, updatedDocuments = updatedDocs)
        } catch (http: HttpException) {
            if (http.code() == 401) {
                RingLogger.log("AUTH", "HTTP 401 during sync -> forcing logout")
                authRepo.logout()
                SyncSummary(error = "Сессия устарела — войдите по бейджу заново", sessionExpired = true)
            } else {
                SyncSummary(error = "Ошибка сервера: HTTP ${http.code()}")
            }
        } catch (e: Exception) {
            SyncSummary(error = e.message ?: "Ошибка связи с сервером")
        }
    }

    suspend fun pushPendingOutbox(): Int = documentExchange.withLock { flushOutbox() }

    private suspend fun flushOutbox(): Int {
        var totalSent = 0
        while (true) {
            val pending = dao.getPendingEvents(limit = 200)
            if (pending.isEmpty()) break
            val payload = PushEventsRequestDto(
                events = pending.map { e ->
                    ScanEventPayloadDto(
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
            val res = api().pushEvents(payload)
            var progressed = false
            val requestedIds = pending.mapTo(mutableSetOf()) { it.eventId }
            for (ack in res.acks) {
                if (ack.eventId !in requestedIds) continue
                val mappedStatus = when (ack.status) {
                    "ACCEPTED", "DUPLICATE" -> {
                        totalSent++
                        "SYNCED"
                    }
                    "CONFLICT_OVER_RECEIPT", "CONFLICT_UNEXPECTED_SKU" -> {
                        totalSent++
                        "CONFLICT"
                    }
                    "REJECTED" -> "REJECTED"
                    "DUPLICATE_CIS" -> "DUPLICATE_CIS"
                    "QUARANTINED_DOC_CLOSED" -> "QUARANTINED"
                    else -> "PENDING"
                }
                if (mappedStatus != "PENDING") progressed = true
                dao.updateEventSyncStatus(ack.eventId, mappedStatus)
            }
            for (doc in res.updatedDocuments) {
                saveDocumentDto(doc)
            }
            if (!progressed) break
        }

        // Выгружаем оффлайн-завершения заданий (после отправки сканов!)
        totalSent += pushPendingCompletions()
        // Выгружаем черновики свободных оффлайн-операций
        totalSent += pushPendingFreeOperations()
        return totalSent
    }

    private suspend fun pushPendingCompletions(): Int {
        val pendingCompletions = dao.getPendingCompletions()
        if (pendingCompletions.isEmpty()) return 0
        var flushed = 0
        for (item in pendingCompletions) {
            if (item.docId.startsWith("plan-") &&
                (dao.hasUnconfirmedScans(item.docId) || dao.documentStatus(item.docId) == "RECEIPT_REVIEW")) continue
            try {
                val res = api().completeDocument(
                    docId = item.docId,
                    request = CompleteDocumentRequestDto(
                        acceptDiscrepancies = item.acceptDiscrepancies,
                        forceWithStaleParticipants = item.forceWithStaleParticipants,
                        comment = item.comment,
                    ),
                )
                dao.updatePendingCompletionStatus(item.docId, "SYNCED", null)
                res.document?.let { saveDocumentDto(it) }
                RingLogger.log("SYNC", "Offline completion flushed for ${item.docId} -> ${res.external1cDocRef}")
                flushed++
            } catch (http: HttpException) {
                val errBody = http.response()?.errorBody()?.string().orEmpty()
                val parsed = runCatching { BffClientFactory.json.decodeFromString<ApiErrorDto>(errBody) }.getOrNull()
                if (http.code() == 409 && parsed?.code == "ALREADY_COMPLETED") {
                    dao.markAlreadyCompleted(item.docId)
                    flushed++
                } else if (http.code() == 401) {
                    throw http
                } else {
                    // Серверный бизнес-отказ (например, RBAC 403 или конфликт расхождений) — фиксируем ошибку
                    dao.updatePendingCompletionStatus(item.docId, "FAILED", parsed?.message ?: "HTTP ${http.code()}")
                    RingLogger.log("SYNC", "Offline completion ${item.docId} rejected: ${parsed?.message ?: http.code()}")
                }
            }
        }
        return flushed
    }

    suspend fun pushPendingFreeOperations(): Int {
        val session = authRepo.session.value ?: return 0
        val token = session.accessToken ?: return 0
        val pendingOps = dao.getPendingFreeOperations(session.operatorId)
        if (pendingOps.isEmpty()) return 0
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
        val request = SyncFreeOpsRequestDto(warehouseId = mdmRepo.config.value.warehouseId, operations = payloads)
        val res = try {
            api(token).syncFreeOperations(request)
        } catch (error: HttpException) {
            if (error.code() != 403) throw error
            for (op in pendingOps) {
                dao.updateFreeOperationSyncStatus(op.opId, "REJECTED", null, "Нет права на свободные операции")
            }
            return 0
        }
        var synced = 0
        for (ack in res.acks) {
            val mapped = when (ack.status) {
                "ACCEPTED", "DUPLICATE" -> {
                    synced++
                    "SYNCED"
                }
                else -> "REJECTED"
            }
            dao.updateFreeOperationSyncStatus(
                opId = ack.clientOpId,
                status = mapped,
                draftId = ack.draftId.takeIf { it.isNotBlank() },
                error = if (mapped == "REJECTED") ack.message else null,
            )
        }
        RingLogger.log("FREE-OPS", "Flushed ${synced}/${pendingOps.size} offline free operations")
        return synced
    }

    private suspend fun pullCatalogAndDocs(): Int {
        val cfg = mdmRepo.config.value
        val currentCursor = dao.getSyncCursor() ?: 0L
        val delta = if (currentCursor == 0L) {
            api().getBootstrap(cfg.warehouseId)
        } else {
            api().getDelta(cfg.warehouseId, currentCursor)
        }

        delta.operatorAccess?.let { authRepo.applyAccess(it) }
        if (delta.products.isNotEmpty()) {
            dao.upsertProducts(
                delta.products.map { p ->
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
        if (delta.characteristics.isNotEmpty()) {
            dao.upsertCharacteristics(
                delta.characteristics.map { c ->
                    CharacteristicEntity(
                        characteristicId = c.characteristicId,
                        skuId = c.skuId,
                        name = c.name,
                        code = c.code,
                    )
                }
            )
        }
        if (delta.packages.isNotEmpty()) {
            dao.upsertPackages(
                delta.packages.map { pk ->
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
        if (delta.barcodes.isNotEmpty()) {
            dao.upsertBarcodes(
                delta.barcodes.map { b ->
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

    suspend fun joinDocument(docId: String): Boolean = documentExchange.withLock {
        return try {
            val doc = api().joinDocument(docId)
            saveDocumentDto(doc)
            prefetchDocumentImages(doc.lines.map { it.skuId }.distinct())
            true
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
        val base = mdmRepo.config.value.apiBaseUrl.trimEnd('/')
        val loader = SingletonImageLoader.get(context)
        skuIds.forEach { skuId ->
            val req = ImageRequest.Builder(context)
                .data("$base/media/$skuId/thumb.webp")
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
            saveDocumentDto(api().reportShortage(docId, lineId, ReportShortageRequestDto()))
        }
        true
    }.getOrDefault(false)

    suspend fun submitLineRecount(docId: String, lineId: String, countedQty: Double): Result<WarehouseDocumentDto> =
        try {
            val updated = documentExchange.withLock {
                api().submitLineRecount(docId, lineId, RecountRequestDto(countedQty)).also { saveDocumentDto(it) }
            }
            Result.success(updated)
        } catch (http: HttpException) {
            val errBody = http.response()?.errorBody()?.string().orEmpty()
            val parsed = runCatching { BffClientFactory.json.decodeFromString<ApiErrorDto>(errBody) }.getOrNull()
            Result.failure(IllegalStateException(parsed?.message ?: "Ошибка пересчёта (HTTP ${http.code()})"))
        } catch (e: Exception) {
            Result.failure(e)
        }

    suspend fun printLabel(request: PrintLabelRequestDto): Result<PrintLabelResponseDto> = runCatching {
        api().printLabel(request)
    }

    suspend fun lookupCode(code: String): Result<LookupResponseDto> {
        val trimmed = code.trim()
        val online = runCatching { api().lookupCode(trimmed) }
        if (online.isSuccess) return online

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
            api().transferStock(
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
        val hasOnlineToken = !authRepo.session.value?.accessToken.isNullOrBlank()
        if (hasOnlineToken) {
            try {
                flushOutbox()
                if (docId.startsWith("plan-") && dao.hasUnconfirmedScans(docId)) {
                    if (dao.hasPendingScans(docId)) {
                        return CompleteResult.Error("Ожидается подтверждение сканов. Повторите синхронизацию.")
                    }
                    val current = api().joinDocument(docId)
                    saveDocumentDto(current)
                    if (current.status == "COMPLETED") {
                        return CompleteResult.Error("Этап уже завершён. Проверьте неотправленные операции в списке заданий.")
                    }
                    dao.markRejectedScansReviewed(docId)
                    return CompleteResult.Error("Часть сканов отклонена. Проверьте подтверждённое количество и завершите задание ещё раз.")
                }
                val res = api().completeDocument(
                    docId = docId,
                    request = CompleteDocumentRequestDto(
                        acceptDiscrepancies = acceptDiscrepancies,
                        forceWithStaleParticipants = acceptDiscrepancies,
                        comment = comment,
                    ),
                )
                dao.updatePendingCompletionStatus(docId, "SYNCED", null)
                res.document?.let { saveDocumentDto(it) }
                return CompleteResult.Completed(res.external1cDocRef)
            } catch (http: HttpException) {
                if (http.code() == 409) {
                    val errBody = http.response()?.errorBody()?.string().orEmpty()
                    val parsed = runCatching { BffClientFactory.json.decodeFromString<ApiErrorDto>(errBody) }.getOrNull()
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
                } else {
                    return CompleteResult.Error("Ошибка сервера: HTTP ${http.code()}")
                }
            } catch (networkErr: Exception) {
                RingLogger.log("OFFLINE-COMPLETE", "Network unavailable for $docId (${networkErr.message}) -> queuing offline")
            }
        }

        // Оффлайн-завершение задания: проверяем расхождения локально по Room и ставим в Outbox!
        val lines = dao.getDocumentLinesOnce(docId)
        if (docId.startsWith("plan-") && lines.none { it.actualQty > 0 }) {
            return CompleteResult.Error("Сначала примите товар")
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

        dao.upsertPendingCompletion(
            PendingCompletionEntity(
                docId = docId,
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
        return CompleteResult.QueuedOffline("Завершено на ТСД (оффлайн). Отправится на сервер автоматически при появлении сети.")
    }

    private suspend fun saveDocumentDto(dto: WarehouseDocumentDto) {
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
        dao.replaceDocumentAndLines(docEntity, lineEntities)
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
