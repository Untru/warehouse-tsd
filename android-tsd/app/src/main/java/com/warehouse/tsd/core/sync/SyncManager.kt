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
import com.warehouse.tsd.core.database.OperatorEntity
import com.warehouse.tsd.core.database.PackageEntity
import com.warehouse.tsd.core.database.ProductEntity
import com.warehouse.tsd.core.database.SyncMetaEntity
import com.warehouse.tsd.core.database.WarehouseDao
import com.warehouse.tsd.core.diagnostics.RingLogger
import com.warehouse.tsd.core.mdm.MdmConfigRepository
import com.warehouse.tsd.core.network.ApiErrorDto
import com.warehouse.tsd.core.network.BffApiService
import com.warehouse.tsd.core.network.BffClientFactory
import com.warehouse.tsd.core.network.CompleteDocumentRequestDto
import com.warehouse.tsd.core.network.DeviceLogPayloadDto
import com.warehouse.tsd.core.network.DiscrepancyDto
import com.warehouse.tsd.core.network.LookupResponseDto
import com.warehouse.tsd.core.network.PrintLabelRequestDto
import com.warehouse.tsd.core.network.PrintLabelResponseDto
import com.warehouse.tsd.core.network.PushEventsRequestDto
import com.warehouse.tsd.core.network.RecountRequestDto
import com.warehouse.tsd.core.network.ReportShortageRequestDto
import com.warehouse.tsd.core.network.ScanEventPayloadDto
import com.warehouse.tsd.core.network.StaleParticipantDto
import com.warehouse.tsd.core.network.TransferRequestDto
import com.warehouse.tsd.core.network.TransferResponseDto
import com.warehouse.tsd.core.network.WarehouseDocumentDto
import retrofit2.HttpException
import java.time.Instant

sealed class CompleteResult {
    data class Completed(val external1cRef: String) : CompleteResult()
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
    private fun api(): BffApiService {
        val cfg = mdmRepo.config.value
        return BffClientFactory.create(
            baseUrl = cfg.apiBaseUrl,
            deviceTokenProvider = { cfg.deviceToken },
            accessTokenProvider = { authRepo.session.value?.accessToken },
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

    suspend fun syncAll(): SyncSummary {
        if (authRepo.session.value?.accessToken.isNullOrBlank()) {
            return SyncSummary(error = "Оффлайн-сессия: войдите онлайн для синхронизации")
        }
        return try {
            val pushed = pushPendingOutbox()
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

    suspend fun pushPendingOutbox(): Int {
        val pending = dao.getPendingEvents(limit = 200)
        if (pending.isEmpty()) return 0

        val payload = PushEventsRequestDto(
            events = pending.map { e ->
                ScanEventPayloadDto(
                    eventId = e.eventId,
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
                    source = e.source,
                    scannedAt = Instant.ofEpochMilli(e.scannedAtEpochMs).toString(),
                )
            }
        )
        val res = api().pushEvents(payload)
        var okCount = 0
        for (ack in res.acks) {
            val mappedStatus = when (ack.status) {
                "ACCEPTED", "DUPLICATE" -> {
                    okCount++
                    "SYNCED"
                }
                "CONFLICT_OVER_RECEIPT", "CONFLICT_UNEXPECTED_SKU" -> {
                    okCount++
                    "CONFLICT"
                }
                "DUPLICATE_CIS" -> "DUPLICATE_CIS"
                "QUARANTINED_DOC_CLOSED" -> "QUARANTINED"
                else -> "PENDING"
            }
            dao.updateEventSyncStatus(ack.eventId, mappedStatus)
        }
        for (doc in res.updatedDocuments) {
            saveDocumentDto(doc)
        }
        return okCount
    }

    suspend fun pullCatalogAndDocs(): Int {
        val cfg = mdmRepo.config.value
        val currentCursor = dao.getSyncCursor() ?: 0L
        val delta = if (currentCursor == 0L) {
            api().getBootstrap(cfg.warehouseId)
        } else {
            api().getDelta(cfg.warehouseId, currentCursor)
        }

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
                    )
                }
            )
        }
        for (doc in delta.documents) {
            saveDocumentDto(doc)
        }
        dao.saveSyncCursor(SyncMetaEntity(cursorValue = delta.cursor))
        return delta.documents.size
    }

    suspend fun joinDocument(docId: String) {
        runCatching {
            val doc = api().joinDocument(docId)
            saveDocumentDto(doc)
            prefetchDocumentImages(doc.lines.map { it.skuId }.distinct())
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
        val updated = api().reportShortage(docId, lineId, ReportShortageRequestDto())
        saveDocumentDto(updated)
        true
    }.getOrDefault(false)

    suspend fun submitLineRecount(docId: String, lineId: String, countedQty: Double): Result<WarehouseDocumentDto> =
        try {
            val updated = api().submitLineRecount(docId, lineId, RecountRequestDto(countedQty))
            saveDocumentDto(updated)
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

    suspend fun lookupCode(code: String): Result<LookupResponseDto> = runCatching {
        api().lookupCode(code.trim())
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
    ): CompleteResult {
        return try {
            pushPendingOutbox()
            val res = api().completeDocument(
                docId = docId,
                request = CompleteDocumentRequestDto(
                    acceptDiscrepancies = acceptDiscrepancies,
                    forceWithStaleParticipants = acceptDiscrepancies,
                    comment = comment,
                ),
            )
            res.document?.let { saveDocumentDto(it) }
            CompleteResult.Completed(res.external1cDocRef)
        } catch (http: HttpException) {
            if (http.code() == 409) {
                val errBody = http.response()?.errorBody()?.string().orEmpty()
                val parsed = runCatching { BffClientFactory.json.decodeFromString<ApiErrorDto>(errBody) }.getOrNull()
                val discs = parsed?.details?.discrepancies.orEmpty()
                val stale = parsed?.details?.staleParticipants.orEmpty()
                if (discs.isNotEmpty() || stale.isNotEmpty()) {
                    CompleteResult.NeedsConfirmation(discs, stale, parsed?.message ?: "Требуется подтверждение")
                } else {
                    CompleteResult.Error(parsed?.message ?: "Конфликт завершения (409)")
                }
            } else {
                CompleteResult.Error("Ошибка сервера: HTTP ${http.code()}")
            }
        } catch (e: Exception) {
            CompleteResult.Error(e.message ?: "Нет связи с сервером для завершения приёмки")
        }
    }

    private suspend fun saveDocumentDto(dto: WarehouseDocumentDto) {
        val participants = dto.activeOperatorNames.ifEmpty { dto.activeOperators }.joinToString(", ")
        val docEntity = DocumentEntity(
            docId = dto.docId,
            docNumber = dto.docNumber,
            docType = dto.docType,
            status = dto.status,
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
