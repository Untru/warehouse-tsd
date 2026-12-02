package com.warehouse.tsd.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "products",
    indices = [Index("article"), Index("name")]
)
data class ProductEntity(
    @PrimaryKey val skuId: String,
    val article: String,
    val name: String,
    val baseUnit: String,
    val trackExpiry: Boolean = false,
    val trackMarking: Boolean = false,
    val seriesPolicy: String = "NONE",
    val imageHash: String? = null,
    val deleted: Boolean = false,
)

@Entity(
    tableName = "product_characteristics",
    indices = [Index("skuId")],
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["skuId"],
            childColumns = ["skuId"],
            onDelete = ForeignKey.CASCADE,
        )
    ]
)
data class CharacteristicEntity(
    @PrimaryKey val characteristicId: String,
    val skuId: String,
    val name: String,
    val code: String? = null,
)

@Entity(
    tableName = "product_packages",
    indices = [Index("skuId")],
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["skuId"],
            childColumns = ["skuId"],
            onDelete = ForeignKey.CASCADE,
        )
    ]
)
data class PackageEntity(
    @PrimaryKey val packageId: String,
    val skuId: String,
    val name: String,
    val multiplier: Double = 1.0,
    val isDefault: Boolean = false,
)

@Entity(
    tableName = "barcodes",
    indices = [Index("skuId")],
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["skuId"],
            childColumns = ["skuId"],
            onDelete = ForeignKey.CASCADE,
        )
    ]
)
data class BarcodeEntity(
    @PrimaryKey val barcode: String,
    val skuId: String,
    val characteristicId: String? = null,
    val packageId: String? = null,
    val multiplier: Double = 1.0,
    val unitName: String = "шт",
)

@Entity(tableName = "operators")
data class OperatorEntity(
    @PrimaryKey val operatorId: String,
    val displayName: String,
    val role: String,
    val badgeSha256: String,
    val pinArgon2Hash: String,
    val active: Boolean = true,
    val allowedWarehousesCsv: String = "",
    val allowedOrganizationsCsv: String = "",
    val allowedDocTypesCsv: String = "",
    val accessRulesJson: String? = null,
    @ColumnInfo(defaultValue = "''") val connectionBase: String = "",
)

@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey val docId: String,
    val docNumber: String,
    val docType: String,
    val status: String,
    val warehouseId: String = "",
    val warehouseName: String? = null,
    val organizationId: String? = null,
    val organizationName: String? = null,
    val assignedOperatorId: String? = null,
    val counterpartyName: String?,
    val allowUnexpectedSku: Boolean = true,
    val allowOverReceipt: Boolean = false,
    val blindCount: Boolean = false,
    val usePallets: Boolean = false,
    val external1cRef: String? = null,
    val version: Long = 1L,
    val activeOperatorsCsv: String = "",
    @ColumnInfo(defaultValue = "''") val terminalCacheKey: String = "",
    val documentDate: String? = null,
    val previousReceiptNumber: String? = null,
    @ColumnInfo(defaultValue = "0") val nativePickingAvailable: Boolean = false,
    val nativePickingReason: String? = null,
)

@Entity(
    tableName = "document_lines",
    indices = [Index("docId"), Index("skuId")],
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["docId"],
            childColumns = ["docId"],
            onDelete = ForeignKey.CASCADE,
        )
    ]
)
data class DocumentLineEntity(
    @PrimaryKey val lineId: String,
    val docId: String,
    val skuId: String,
    val articleFallback: String = "",
    val productNameFallback: String = "",
    val baseUnitFallback: String = "шт",
    val seriesPolicyFallback: String = "NONE",
    val imageHashFallback: String? = null,
    val characteristicId: String? = null,
    val characteristicName: String? = null,
    val expectedCellCode: String? = null,
    val routeOrder: Int = 0,
    val expectedExpiryDate: String? = null,
    val plannedBatchNumber: String? = null,
    val plannedExpiryDate: String? = null,
    val seriesSummary: String = "",
    val shortageReported: Boolean = false,
    val plannedQtyHidden: Boolean = false,
    val recountRequired: Boolean = false,
    val recountBy: String? = null,
    val plannedQty: Double,
    val actualQty: Double,
    val conflictState: String = "NONE",
)

@Entity(tableName = "sync_meta")
data class SyncMetaEntity(
    @PrimaryKey val key: String = "catalog_cursor",
    val cursorValue: Long = 0L,
)

@Entity(
    tableName = "scan_events_outbox",
    indices = [Index("syncStatus"), Index("docId")]
)
data class ScanEventEntity(
    @ColumnInfo(defaultValue = "''") val terminalContext: String = "",
    val warehouseId: String? = null,
    val reviewReason: String? = null,
    val lineId: String? = null,
    @PrimaryKey val eventId: String,
    val docId: String,
    val operatorId: String,
    val deviceId: String,
    val skuId: String?,
    val characteristicId: String? = null,
    val packageId: String? = null,
    val packageQty: Double? = null,
    val rawBarcode: String,
    val gtin: String? = null,
    val serialOrCis: String? = null,
    val batchNumber: String? = null,
    val expiryDateIso: String? = null,
    val containerId: String? = null,
    val qtyDelta: Double,
    val source: String,
    val scannedAtEpochMs: Long,
    val syncStatus: String = "PENDING", // PENDING, SYNCED, CONFLICT, DUPLICATE_CIS, QUARANTINED
)

@Entity(tableName = "pending_completions_outbox", primaryKeys = ["docId", "terminalContext"])
data class PendingCompletionEntity(
    val docId: String,
    @ColumnInfo(defaultValue = "''") val terminalContext: String = "",
    val warehouseId: String? = null,
    val legacyOperatorId: String? = null,
    val legacyReviewRead: Boolean = false,
    val acceptDiscrepancies: Boolean = false,
    val forceWithStaleParticipants: Boolean = false,
    val comment: String = "",
    val queuedAtEpochMs: Long,
    val syncStatus: String = "PENDING", // PENDING, SYNCED, FAILED
    val lastError: String? = null,
)

@Entity(
    tableName = "free_operations_outbox",
    indices = [Index("syncStatus"), Index("createdAtEpochMs")]
)
data class FreeOperationEntity(
    @ColumnInfo(defaultValue = "''") val terminalContext: String = "",
    @ColumnInfo(defaultValue = "''") val terminalWarehouseId: String = "",
    @PrimaryKey val opId: String,
    val opType: String, // WRITE_OFF, STOCK_IN, MIS_SORT, ADHOC_COUNT
    val sectionCode: String = "",
    val reason: String = "",
    val comment: String = "",
    val operatorId: String,
    val deviceId: String,
    val itemsJson: String,
    val createdAtEpochMs: Long,
    val syncStatus: String = "PENDING", // PENDING, SYNCED, REJECTED
    val serverDraftId: String? = null,
    val lastError: String? = null,
)

@Entity(tableName = "terminal_sync_state")
data class TerminalSyncState(
    @PrimaryKey val id: Int = 1,
    val contextId: String,
    val scope: String = "",
    val acknowledgedBatchId: String = "",
    val pendingBatchId: String = "",
    val warehouseId: String = "",
    val accessJson: String? = null,
    val ready: Boolean = false,
    val snapshotPageCount: Int = 0,
    val ownsLegacyQueue: Boolean = false,
)

internal val TerminalSyncState.cacheKey get() = "$contextId:$scope"

@Entity(tableName = "terminal_snapshot_chunks", primaryKeys = ["pageNumber", "chunkNumber"])
data class TerminalSnapshotChunk(val pageNumber: Int, val chunkNumber: Int, val payload: ByteArray)

data class PendingLineQuantity(val lineId: String, val quantity: Double)

data class TerminalOperationIssue(val id: String, val kind: String, val reason: String, val contextId: String)

data class BarcodeLookupResult(
    val skuId: String,
    val characteristicId: String?,
    val packageId: String?,
    val article: String,
    val name: String,
    val baseUnit: String,
    val seriesPolicy: String,
    val imageHash: String?,
    val multiplier: Double,
    val unitName: String,
)

data class DocumentLineWithProduct(
    val terminalCacheKey: String = "",
    val lineId: String,
    val docId: String,
    val skuId: String,
    val characteristicId: String?,
    val characteristicName: String?,
    val article: String,
    val productName: String,
    val baseUnit: String,
    val seriesPolicy: String,
    val imageHash: String?,
    val expectedCellCode: String?,
    val routeOrder: Int,
    val expectedExpiryDate: String?,
    val plannedBatchNumber: String?,
    val plannedExpiryDate: String?,
    val seriesSummary: String,
    val shortageReported: Boolean,
    val plannedQtyHidden: Boolean,
    val recountRequired: Boolean,
    val recountBy: String?,
    val plannedQty: Double,
    val actualQty: Double,
    val conflictState: String,
)

internal const val RECEIPT_REMAINDER_SOURCE = "RECEIPT_REMAINDER"

internal fun receiptRemainder(planned: Double, actual: Double): Double =
    (planned.toBigDecimal() - actual.toBigDecimal()).setScale(6, java.math.RoundingMode.HALF_UP).toDouble().coerceAtLeast(0.0)

data class ReceiptReviewEntry(val label: String?, val quantity: Double?, val status: String)

data class AcceptedLineSeries(val batch: String?, val expiry: String?, val quantity: Double)

private const val CURRENT_TERMINAL = "COALESCE((SELECT contextId FROM terminal_sync_state WHERE id = 1), '')"

private const val UNRESOLVED_RECEIPT = """
    (EXISTS (SELECT 1 FROM scan_events_outbox e WHERE e.docId = documents.docId AND e.terminalContext = $CURRENT_TERMINAL
             AND e.syncStatus NOT IN ('SYNCED', 'REVIEWED'))
     OR EXISTS (SELECT 1 FROM pending_completions_outbox c WHERE c.docId = documents.docId AND c.terminalContext = $CURRENT_TERMINAL
                AND c.syncStatus NOT IN ('SYNCED', 'REVIEWED')))
"""

private const val WORKING_DOCUMENT =
    "status != 'ARCHIVED' AND (docId NOT LIKE 'plan-%' OR status != 'COMPLETED')"

@Dao
interface WarehouseDao {

    // @Upsert (ON CONFLICT DO UPDATE) вместо REPLACE — критично, т.к. REPLACE вызывает DELETE + ON DELETE CASCADE
    // и стирает штрихкоды/упаковки/характеристики при дельта-обновлении товара (например, при загрузке фото)!
    @Upsert
    suspend fun upsertProducts(items: List<ProductEntity>)

    @Upsert
    suspend fun upsertCharacteristics(items: List<CharacteristicEntity>)

    @Upsert
    suspend fun upsertPackages(items: List<PackageEntity>)

    @Upsert
    suspend fun upsertBarcodes(items: List<BarcodeEntity>)

    @Query("UPDATE operators SET role = :role, accessRulesJson = :rules WHERE operatorId = :operatorId")
    suspend fun updateOperatorAccess(operatorId: String, role: String, rules: String)

    @Upsert
    suspend fun upsertOperators(items: List<OperatorEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDocuments(items: List<DocumentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDocumentLines(items: List<DocumentLineEntity>)

    @Query("DELETE FROM document_lines WHERE docId = :docId")
    suspend fun deleteDocumentLines(docId: String)

    @Transaction
    suspend fun replaceDocumentAndLines(doc: DocumentEntity, lines: List<DocumentLineEntity>) {
        if (doc.docId.startsWith("plan-")) {
            if (doc.status == "COMPLETED" && hasUnresolvedReceipt(doc.docId)) {
                updateDocumentLocalStatus(doc.docId, "RECEIPT_REVIEW")
                return
            }
            if (doc.status != "COMPLETED" && (documentStatus(doc.docId) == "COMPLETED" || hasPendingScans(doc.docId))) return
        }
        upsertDocuments(listOf(doc))
        deleteDocumentLines(doc.docId)
        if (lines.isNotEmpty()) {
            upsertDocumentLines(lines)
        }
    }

    @Query("SELECT warehouseId FROM documents WHERE docId = :docId")
    suspend fun documentWarehouse(docId: String): String?

    @Query("SELECT version FROM documents WHERE docId = :docId")
    suspend fun documentVersion(docId: String): Long?

    @Query("""
        SELECT lineId, SUM(qtyDelta) AS quantity FROM scan_events_outbox
        WHERE docId = :docId AND lineId IS NOT NULL AND syncStatus = 'PENDING'
          AND terminalContext = $CURRENT_TERMINAL
        GROUP BY lineId
    """)
    suspend fun pendingLineQuantities(docId: String): List<PendingLineQuantity>

    @Transaction
    suspend fun replaceTerminalDocumentAndLines(doc: DocumentEntity, lines: List<DocumentLineEntity>) {
        if ((documentVersion(doc.docId) ?: Long.MIN_VALUE) > doc.version) return
        val pending = pendingLineQuantities(doc.docId).associate { it.lineId to it.quantity }
        val currentLines = if (pending.isEmpty()) lines else lines.map { line ->
            val additional = pending[line.lineId] ?: return@map line
            line.copy(actualQty = (line.actualQty + additional).coerceAtLeast(0.0))
        }
        val effectiveDoc = if (doc.status == "COMPLETED" && doc.docId.startsWith("plan-") &&
            hasUnresolvedReceipt(doc.docId)) doc.copy(status = "RECEIPT_REVIEW") else doc
        upsertDocuments(listOf(effectiveDoc))
        deleteDocumentLines(doc.docId)
        if (currentLines.isNotEmpty()) upsertDocumentLines(currentLines)
    }

    @Query("SELECT * FROM documents WHERE docId = :docId LIMIT 1")
    suspend fun getDocument(docId: String): DocumentEntity?

    @Query("""
        UPDATE documents SET status = :status, activeOperatorsCsv = :operators, previousReceiptNumber = :previousReceipt,
            nativePickingAvailable = :pickingAvailable, nativePickingReason = :pickingReason
        WHERE docId = :docId
    """)
    suspend fun updateTerminalCommandDocument(
        docId: String, status: String, operators: String, previousReceipt: String?,
        pickingAvailable: Boolean, pickingReason: String?,
    )

    @Query("""
        UPDATE document_lines SET actualQty = :actualQty, conflictState = :conflictState,
            seriesSummary = :seriesSummary, shortageReported = :shortageReported,
            recountRequired = :recountRequired, recountBy = :recountBy,
            seriesPolicyFallback = COALESCE(:terminalSeriesPolicy, seriesPolicyFallback)
        WHERE docId = :docId AND lineId = :lineId
    """)
    suspend fun updateTerminalLineFacts(
        docId: String, lineId: String, actualQty: Double, conflictState: String, seriesSummary: String,
        shortageReported: Boolean, recountRequired: Boolean, recountBy: String?, terminalSeriesPolicy: String?,
    )

    @Transaction
    suspend fun mergeTerminalCommandResult(doc: DocumentEntity, lines: List<DocumentLineEntity>) {
        val current = getDocument(doc.docId) ?: return
        if (doc.terminalCacheKey != current.terminalCacheKey || doc.warehouseId != current.warehouseId) return
        val status = when {
            doc.status == "COMPLETED" && doc.docId.startsWith("plan-") && hasUnresolvedReceipt(doc.docId) ->
                "RECEIPT_REVIEW"
            doc.status != "COMPLETED" && current.status in setOf("ARCHIVED", "COMPLETED", "RECEIPT_REVIEW") -> current.status
            else -> doc.status
        }
        updateTerminalCommandDocument(
            doc.docId, status, doc.activeOperatorsCsv, doc.previousReceiptNumber,
            doc.nativePickingAvailable, doc.nativePickingReason,
        )
        val pending = pendingLineQuantities(doc.docId).associate { it.lineId to it.quantity }
        for (line in lines) {
            updateTerminalLineFacts(
                doc.docId, line.lineId, (line.actualQty + (pending[line.lineId] ?: 0.0)).coerceAtLeast(0.0),
                line.conflictState, line.seriesSummary, line.shortageReported, line.recountRequired, line.recountBy,
                line.seriesPolicyFallback.takeIf { doc.nativePickingAvailable },
            )
        }
    }

    @Query("SELECT cursorValue FROM sync_meta WHERE `key` = 'catalog_cursor' LIMIT 1")
    suspend fun getSyncCursor(): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSyncCursor(meta: SyncMetaEntity)

    @Query("""
        SELECT * FROM operators WHERE badgeSha256 = :badgeSha256 AND active = 1
          AND (connectionBase = :connectionBase OR (:allowLegacy AND connectionBase = ''))
        LIMIT 1
    """)
    suspend fun findActiveOperatorByBadgeHash(
        badgeSha256: String, connectionBase: String, allowLegacy: Boolean,
    ): OperatorEntity?

    @Query(
        """
        SELECT p.skuId, b.characteristicId, b.packageId, p.article, p.name, p.baseUnit,
               p.seriesPolicy, p.imageHash, b.multiplier, b.unitName
        FROM barcodes b
        INNER JOIN products p ON p.skuId = b.skuId
        WHERE b.barcode IN (:candidates) AND p.deleted = 0
        LIMIT 1
        """
    )
    suspend fun findByBarcodes(candidates: List<String>): BarcodeLookupResult?

    @Query(
        """
        SELECT p.skuId, NULL AS characteristicId, NULL AS packageId, p.article, p.name, p.baseUnit,
               p.seriesPolicy, p.imageHash, 1.0 AS multiplier, p.baseUnit AS unitName
        FROM products p
        WHERE (p.article = :code OR p.skuId = :code) AND p.deleted = 0
        LIMIT 1
        """
    )
    suspend fun findByArticleOrSku(code: String): BarcodeLookupResult?

    @Query("SELECT * FROM documents WHERE $WORKING_DOCUMENT ORDER BY docNumber DESC")
    fun observeDocuments(): Flow<List<DocumentEntity>>

    @Query("""
        UPDATE documents SET status = CASE
            WHEN docId LIKE 'plan-%' AND $UNRESOLVED_RECEIPT THEN 'RECEIPT_REVIEW'
            ELSE 'ARCHIVED' END
        WHERE docType = 'RECEIVING' AND status != 'ARCHIVED' AND docId NOT IN (:activeIds)
          AND (status != 'COMPLETED' OR (docId LIKE 'plan-%' AND $UNRESOLVED_RECEIPT))
          AND (docId LIKE 'plan-%' OR NOT $UNRESOLVED_RECEIPT)
    """)
    suspend fun archiveMissingReceipts(activeIds: List<String>)

    @Query("SELECT EXISTS(SELECT 1 FROM scan_events_outbox WHERE docId = :docId AND terminalContext = $CURRENT_TERMINAL AND syncStatus NOT IN ('SYNCED', 'REVIEWED'))")
    suspend fun hasUnconfirmedScans(docId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM scan_events_outbox WHERE docId = :docId AND terminalContext = $CURRENT_TERMINAL AND syncStatus = 'PENDING')")
    suspend fun hasPendingScans(docId: String): Boolean

    @Query("UPDATE scan_events_outbox SET syncStatus = 'REVIEWED' WHERE docId = :docId AND terminalContext = $CURRENT_TERMINAL AND syncStatus IN ('REJECTED','CONFLICT','DUPLICATE_CIS','QUARANTINED')")
    suspend fun markRejectedScansReviewed(docId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM documents WHERE docId = :docId AND $UNRESOLVED_RECEIPT)")
    suspend fun hasUnresolvedReceipt(docId: String): Boolean

    @Query("""
        SELECT COALESCE(NULLIF(l.productNameFallback, ''), p.name, e.rawBarcode) AS label,
               e.qtyDelta AS quantity, e.syncStatus AS status
        FROM scan_events_outbox e LEFT JOIN document_lines l ON l.lineId = e.lineId
        LEFT JOIN products p ON p.skuId = e.skuId
        WHERE e.docId = :docId AND e.terminalContext = $CURRENT_TERMINAL AND e.syncStatus NOT IN ('SYNCED', 'REVIEWED')
        UNION ALL SELECT lastError, NULL, syncStatus FROM pending_completions_outbox
        WHERE docId = :docId AND terminalContext = $CURRENT_TERMINAL AND syncStatus NOT IN ('SYNCED', 'REVIEWED')
    """)
    fun observeReceiptReview(docId: String): Flow<List<ReceiptReviewEntry>>

    @Transaction
    suspend fun markAlreadyCompleted(docId: String) {
        updatePendingCompletionStatus(docId, "SYNCED", null)
        val needsReview = docId.startsWith("plan-") && hasUnresolvedReceipt(docId)
        updateDocumentLocalStatus(docId, if (needsReview) "RECEIPT_REVIEW" else "COMPLETED")
    }

    @Transaction
    suspend fun acknowledgeReceiptReview(docId: String) {
        if (documentStatus(docId) != "RECEIPT_REVIEW" || hasPendingScans(docId)) return
        markRejectedScansReviewed(docId)
        acknowledgeUnsentCompletion(docId)
        updateDocumentLocalStatus(docId, "ARCHIVED")
    }

    @Query("UPDATE pending_completions_outbox SET syncStatus = 'REVIEWED' WHERE docId = :docId AND terminalContext = $CURRENT_TERMINAL AND syncStatus IN ('FAILED','PENDING')")
    suspend fun acknowledgeUnsentCompletion(docId: String)

    @Query("SELECT status FROM documents WHERE docId = :docId")
    suspend fun documentStatus(docId: String): String?

    @Query("SELECT * FROM documents WHERE docId = :docId LIMIT 1")
    fun observeDocument(docId: String): Flow<DocumentEntity?>

    @Query(
        """
        SELECT d.terminalCacheKey, l.lineId, l.docId, l.skuId, l.characteristicId,
               COALESCE(l.characteristicName, c.name) AS characteristicName,
               COALESCE(NULLIF(p.article, ''), l.articleFallback, l.skuId) AS article,
               COALESCE(NULLIF(p.name, ''), l.productNameFallback, l.skuId) AS productName,
               COALESCE(NULLIF(p.baseUnit, ''), l.baseUnitFallback, 'шт') AS baseUnit,
               CASE WHEN d.nativePickingAvailable THEN l.seriesPolicyFallback
                    ELSE COALESCE(NULLIF(NULLIF(l.seriesPolicyFallback, 'NONE'), ''), NULLIF(p.seriesPolicy, ''), 'NONE')
               END AS seriesPolicy,
               COALESCE(p.imageHash, l.imageHashFallback) AS imageHash,
               l.expectedCellCode, l.routeOrder, l.expectedExpiryDate,
               l.plannedBatchNumber, l.plannedExpiryDate, l.seriesSummary,
               l.shortageReported, l.plannedQtyHidden, l.recountRequired, l.recountBy,
               l.plannedQty, l.actualQty, l.conflictState
        FROM document_lines l
        JOIN documents d ON d.docId = l.docId
        LEFT JOIN products p ON p.skuId = l.skuId
        LEFT JOIN product_characteristics c ON c.characteristicId = l.characteristicId
        WHERE l.docId = :docId
        ORDER BY l.routeOrder ASC, l.lineId ASC
        """
    )
    fun observeDocumentLines(docId: String): Flow<List<DocumentLineWithProduct>>

    @Query("SELECT * FROM product_packages WHERE skuId = :skuId ORDER BY multiplier ASC")
    fun observePackagesForSku(skuId: String): Flow<List<PackageEntity>>

    @Query("SELECT * FROM product_packages WHERE skuId = :skuId ORDER BY multiplier ASC")
    suspend fun getPackagesForSku(skuId: String): List<PackageEntity>

    @Query("SELECT * FROM barcodes WHERE skuId = :skuId")
    suspend fun getBarcodesForSku(skuId: String): List<BarcodeEntity>

    @Query(
        """
        SELECT * FROM products
        WHERE deleted = 0 AND (name LIKE '%' || :q || '%' OR article LIKE '%' || :q || '%' OR skuId LIKE '%' || :q || '%')
        ORDER BY name ASC
        LIMIT 30
        """
    )
    suspend fun searchProductsOffline(q: String): List<ProductEntity>

    @Query(
        """
        SELECT d.terminalCacheKey, l.lineId, l.docId, l.skuId, l.characteristicId,
               COALESCE(l.characteristicName, c.name) AS characteristicName,
               COALESCE(NULLIF(p.article, ''), l.articleFallback, l.skuId) AS article,
               COALESCE(NULLIF(p.name, ''), l.productNameFallback, l.skuId) AS productName,
               COALESCE(NULLIF(p.baseUnit, ''), l.baseUnitFallback, 'шт') AS baseUnit,
               CASE WHEN d.nativePickingAvailable THEN l.seriesPolicyFallback
                    ELSE COALESCE(NULLIF(NULLIF(l.seriesPolicyFallback, 'NONE'), ''), NULLIF(p.seriesPolicy, ''), 'NONE')
               END AS seriesPolicy,
               COALESCE(p.imageHash, l.imageHashFallback) AS imageHash,
               l.expectedCellCode, l.routeOrder, l.expectedExpiryDate,
               l.plannedBatchNumber, l.plannedExpiryDate, l.seriesSummary,
               l.shortageReported, l.plannedQtyHidden, l.recountRequired, l.recountBy,
               l.plannedQty, l.actualQty, l.conflictState
        FROM document_lines l
        JOIN documents d ON d.docId = l.docId
        LEFT JOIN products p ON p.skuId = l.skuId
        LEFT JOIN product_characteristics c ON c.characteristicId = l.characteristicId
        WHERE l.docId = :docId
        ORDER BY l.routeOrder ASC, l.lineId ASC
        """
    )
    suspend fun getDocumentLinesOnce(docId: String): List<DocumentLineWithProduct>

    @Query("UPDATE documents SET status = :status WHERE docId = :docId")
    suspend fun updateDocumentLocalStatus(docId: String, status: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPendingCompletion(item: PendingCompletionEntity)

    @Query("SELECT * FROM pending_completions_outbox WHERE terminalContext = $CURRENT_TERMINAL AND syncStatus = 'PENDING' ORDER BY queuedAtEpochMs ASC")
    suspend fun getPendingCompletions(): List<PendingCompletionEntity>

    @Query("SELECT * FROM pending_completions_outbox WHERE docId = :docId AND terminalContext = $CURRENT_TERMINAL LIMIT 1")
    suspend fun getPendingCompletionForDoc(docId: String): PendingCompletionEntity?

    @Query("UPDATE pending_completions_outbox SET syncStatus = :status, lastError = :error WHERE docId = :docId AND terminalContext = $CURRENT_TERMINAL")
    suspend fun updatePendingCompletionStatus(docId: String, status: String, error: String? = null)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFreeOperation(op: FreeOperationEntity)

    @Query("SELECT * FROM free_operations_outbox WHERE operatorId = :operatorId AND terminalContext = $CURRENT_TERMINAL ORDER BY createdAtEpochMs DESC LIMIT 50")
    fun observeFreeOperations(operatorId: String): Flow<List<FreeOperationEntity>>

    @Query("SELECT * FROM free_operations_outbox WHERE operatorId = :operatorId AND terminalContext = $CURRENT_TERMINAL AND syncStatus = 'PENDING' ORDER BY createdAtEpochMs ASC")
    suspend fun getPendingFreeOperations(operatorId: String): List<FreeOperationEntity>

    @Query("UPDATE free_operations_outbox SET syncStatus = :status, serverDraftId = :draftId, lastError = :error WHERE opId = :opId")
    suspend fun updateFreeOperationSyncStatus(opId: String, status: String, draftId: String?, error: String?)

    @Query(
        """
        SELECT (SELECT COUNT(*) FROM scan_events_outbox WHERE terminalContext = $CURRENT_TERMINAL AND syncStatus = 'PENDING')
             + (SELECT COUNT(*) FROM pending_completions_outbox WHERE terminalContext = $CURRENT_TERMINAL AND syncStatus = 'PENDING')
             + (SELECT COUNT(*) FROM free_operations_outbox WHERE terminalContext = $CURRENT_TERMINAL AND syncStatus = 'PENDING')
        """
    )
    fun observePendingOutboxCount(): Flow<Int>

    @Query(
        """
        SELECT * FROM document_lines
        WHERE docId = :docId AND skuId = :skuId
          AND COALESCE(characteristicId, '') = COALESCE(:characteristicId, '')
        ORDER BY routeOrder, lineId
        """
    )
    suspend fun findDocumentLines(docId: String, skuId: String, characteristicId: String? = null): List<DocumentLineEntity>

    @Query("""
        SELECT batchNumber AS batch, expiryDateIso AS expiry, ROUND(SUM(qtyDelta), 6) AS quantity
        FROM scan_events_outbox
        WHERE docId = :docId AND lineId = :lineId AND terminalContext = $CURRENT_TERMINAL
          AND syncStatus IN ('PENDING', 'SYNCED')
        GROUP BY batchNumber, expiryDateIso
        HAVING ROUND(SUM(qtyDelta), 6) > 0
        ORDER BY MAX(scannedAtEpochMs) DESC, batchNumber, expiryDateIso
    """)
    suspend fun acceptedLineSeries(docId: String, lineId: String): List<AcceptedLineSeries>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertScanEvent(event: ScanEventEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertScanEvents(events: List<ScanEventEntity>)

    @Query("SELECT actualQty FROM document_lines WHERE docId = :docId AND lineId = :lineId")
    suspend fun documentLineActualQuantity(docId: String, lineId: String): Double?

    @Query("SELECT * FROM scan_events_outbox WHERE terminalContext = $CURRENT_TERMINAL AND syncStatus = 'PENDING' ORDER BY scannedAtEpochMs ASC LIMIT :limit")
    suspend fun getPendingEvents(limit: Int = 100): List<ScanEventEntity>

    @Query("UPDATE scan_events_outbox SET syncStatus = :status, reviewReason = :reason WHERE eventId = :eventId")
    suspend fun updateEventSyncStatus(eventId: String, status: String, reason: String? = null)

    @Query("""
        SELECT l.* FROM document_lines l JOIN documents d ON d.docId = l.docId
        WHERE l.docId = :docId AND l.lineId = :lineId AND d.docType = 'RECEIVING'
          AND d.status IN ('NEW','IN_PROGRESS')
          AND d.blindCount = 0 AND l.plannedQtyHidden = 0
    """)
    suspend fun receivableLine(docId: String, lineId: String): DocumentLineEntity?

    @Transaction
    suspend fun recordRemaining(event: ScanEventEntity): Double {
        if (!canWriteTerminalDocument(event.terminalContext, event.docId)) return 0.0
        val line = receivableLine(event.docId, requireNotNull(event.lineId)) ?: return 0.0
        val remaining = receiptRemainder(line.plannedQty, line.actualQty)
        val quantity = remaining
        if (quantity <= 0.0 || quantity > event.qtyDelta || event.skuId != line.skuId || event.characteristicId != line.characteristicId) return 0.0
        insertScanEvent(event.copy(qtyDelta = quantity))
        upsertDocumentLines(listOf(line.copy(actualQty = line.plannedQty, conflictState = "NONE")))
        return quantity
    }

    @Transaction
    suspend fun recordOfflineScans(
        events: List<ScanEventEntity>,
        line: DocumentLineEntity,
        expectedActualQty: Double?,
    ): Boolean {
        val first = events.first()
        if (!canWriteTerminalDocument(first.terminalContext, line.docId)) return false
        if (documentStatus(line.docId) !in setOf("NEW", "IN_PROGRESS")) return false
        if (documentLineActualQuantity(line.docId, line.lineId) != expectedActualQty) return false
        insertScanEvents(events)
        upsertDocumentLines(listOf(line))
        return true
    }
    @Query("""
        SELECT eventId AS id, 'SCAN' AS kind, COALESCE(reviewReason, syncStatus) AS reason, terminalContext AS contextId
        FROM scan_events_outbox
        WHERE terminalContext = $CURRENT_TERMINAL AND terminalContext != ''
          AND syncStatus IN ('REJECTED','CONFLICT','DUPLICATE_CIS','QUARANTINED')
        UNION ALL
        SELECT docId AS id, 'COMPLETE' AS kind, COALESCE(lastError, 'FAILED') AS reason, terminalContext AS contextId
        FROM pending_completions_outbox
        WHERE terminalContext = $CURRENT_TERMINAL AND terminalContext != '' AND syncStatus = 'FAILED'
        UNION ALL
        SELECT c.docId AS id, 'LEGACY_COMPLETE' AS kind, 'LEGACY_OWNER_UNKNOWN' AS reason, t.contextId AS contextId
        FROM pending_completions_outbox c JOIN terminal_sync_state t ON t.id = 1
        WHERE c.terminalContext = '' AND c.legacyOperatorId IS NULL AND c.legacyReviewRead = 0
          AND c.syncStatus = 'PENDING' AND t.ownsLegacyQueue = 1
    """)
    fun observeTerminalOperationIssues(): Flow<List<TerminalOperationIssue>>

    @Query("""
        UPDATE scan_events_outbox SET syncStatus = 'REVIEWED'
        WHERE eventId = :id AND terminalContext = :contextId AND terminalContext = $CURRENT_TERMINAL
          AND syncStatus IN ('REJECTED','CONFLICT','DUPLICATE_CIS','QUARANTINED')
    """)
    suspend fun reviewTerminalScan(id: String, contextId: String)

    @Query("""
        UPDATE pending_completions_outbox SET syncStatus = 'REVIEWED'
        WHERE docId = :id AND terminalContext = :contextId AND terminalContext = $CURRENT_TERMINAL AND syncStatus = 'FAILED'
    """)
    suspend fun reviewTerminalCompletion(id: String, contextId: String)

    @Query("""
        UPDATE pending_completions_outbox SET legacyReviewRead = 1
        WHERE docId = :id AND terminalContext = '' AND legacyOperatorId IS NULL
          AND EXISTS (SELECT 1 FROM terminal_sync_state WHERE id = 1 AND contextId = :contextId
                      AND ownsLegacyQueue = 1 AND ready = 1)
    """)
    suspend fun reviewUnassignedLegacyCompletion(id: String, contextId: String)

    @Query("SELECT * FROM terminal_sync_state WHERE id = 1")
    suspend fun getTerminalSyncState(): TerminalSyncState?

    @Query("SELECT * FROM terminal_sync_state WHERE id = 1")
    fun observeTerminalSyncState(): Flow<TerminalSyncState?>

    @Upsert
    suspend fun saveTerminalSyncState(state: TerminalSyncState)

    @Query("DELETE FROM terminal_sync_state")
    suspend fun clearTerminalSyncState()

    @Query("DELETE FROM terminal_snapshot_chunks")
    suspend fun clearTerminalSnapshot()

    @Insert
    suspend fun saveTerminalSnapshotChunks(chunks: List<TerminalSnapshotChunk>)

    @Query("SELECT payload FROM terminal_snapshot_chunks WHERE pageNumber = :pageNumber ORDER BY chunkNumber")
    suspend fun readTerminalSnapshotPage(pageNumber: Int): List<ByteArray>

    @Query("DELETE FROM documents WHERE docId IN (:docIds)")
    suspend fun removeTerminalDocuments(docIds: List<String>)

    @Query("DELETE FROM documents")
    suspend fun clearDocuments()

    @Query("DELETE FROM products")
    suspend fun clearProducts()

    @Query("DELETE FROM sync_meta WHERE `key` = 'catalog_cursor'")
    suspend fun clearLegacyCursor()

    @Query("UPDATE scan_events_outbox SET terminalContext = :contextId WHERE terminalContext = '' AND operatorId = :operatorId")
    suspend fun assignLegacyScans(contextId: String, operatorId: String)

    @Query("""
        UPDATE pending_completions_outbox SET terminalContext = :contextId
        WHERE terminalContext = '' AND legacyOperatorId = :operatorId
          AND NOT EXISTS (SELECT 1 FROM pending_completions_outbox c
                          WHERE c.docId = pending_completions_outbox.docId AND c.terminalContext = :contextId)
    """)
    suspend fun assignLegacyCompletions(contextId: String, operatorId: String)

    @Query("""
        UPDATE free_operations_outbox SET terminalContext = :contextId, terminalWarehouseId = :warehouseId
        WHERE terminalContext = '' AND operatorId = :operatorId
    """)
    suspend fun assignLegacyFreeOperations(contextId: String, operatorId: String, warehouseId: String)

    @Query("""
        SELECT EXISTS(SELECT 1 FROM documents d JOIN terminal_sync_state t ON t.id = 1
                      WHERE d.docId = :docId AND t.contextId = :contextId AND t.ready = 1
                        AND d.terminalCacheKey = (t.contextId || ':' || t.scope)
                        AND d.status NOT IN ('ARCHIVED', 'COMPLETED', 'COMPLETED_OFFLINE', 'RECEIPT_REVIEW'))
    """)
    suspend fun hasReadyTerminalDocument(contextId: String, docId: String): Boolean

    suspend fun canWriteTerminalDocument(contextId: String, docId: String): Boolean =
        if (contextId.isEmpty()) getTerminalSyncState() == null else hasReadyTerminalDocument(contextId, docId)

    @Query("""
        SELECT EXISTS(SELECT 1 FROM terminal_sync_state WHERE id = 1 AND contextId = :contextId AND ready = 1)
    """)
    suspend fun isReadyTerminalContext(contextId: String): Boolean

    @Transaction
    suspend fun savePendingFreeOperation(item: FreeOperationEntity): Boolean {
        val allowed = if (item.terminalContext.isEmpty()) getTerminalSyncState() == null
            else isReadyTerminalContext(item.terminalContext)
        if (allowed) upsertFreeOperation(item)
        return allowed
    }

}

@Database(
    entities = [
        ProductEntity::class,
        CharacteristicEntity::class,
        PackageEntity::class,
        BarcodeEntity::class,
        OperatorEntity::class,
        DocumentEntity::class,
        DocumentLineEntity::class,
        SyncMetaEntity::class,
        ScanEventEntity::class,
        PendingCompletionEntity::class,
        FreeOperationEntity::class,
        TerminalSyncState::class,
        TerminalSnapshotChunk::class,
    ],
    version = 15,
    exportSchema = false,
)
abstract class WarehouseDatabase : RoomDatabase() {
    abstract fun warehouseDao(): WarehouseDao
}
