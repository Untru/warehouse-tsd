package com.warehouse.tsd.core.database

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

@Entity(tableName = "pending_completions_outbox")
data class PendingCompletionEntity(
    @PrimaryKey val docId: String,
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

private const val UNRESOLVED_RECEIPT = """
    (EXISTS (SELECT 1 FROM scan_events_outbox e WHERE e.docId = documents.docId
             AND e.syncStatus NOT IN ('SYNCED', 'REVIEWED'))
     OR EXISTS (SELECT 1 FROM pending_completions_outbox c WHERE c.docId = documents.docId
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

    @Query("SELECT cursorValue FROM sync_meta WHERE `key` = 'catalog_cursor' LIMIT 1")
    suspend fun getSyncCursor(): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveSyncCursor(meta: SyncMetaEntity)

    @Query("SELECT * FROM operators WHERE badgeSha256 = :badgeSha256 AND active = 1 LIMIT 1")
    suspend fun findActiveOperatorByBadgeHash(badgeSha256: String): OperatorEntity?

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

    @Query("SELECT EXISTS(SELECT 1 FROM scan_events_outbox WHERE docId = :docId AND syncStatus NOT IN ('SYNCED', 'REVIEWED'))")
    suspend fun hasUnconfirmedScans(docId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM scan_events_outbox WHERE docId = :docId AND syncStatus = 'PENDING')")
    suspend fun hasPendingScans(docId: String): Boolean

    @Query("UPDATE scan_events_outbox SET syncStatus = 'REVIEWED' WHERE docId = :docId AND syncStatus IN ('REJECTED','CONFLICT','DUPLICATE_CIS','QUARANTINED')")
    suspend fun markRejectedScansReviewed(docId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM documents WHERE docId = :docId AND $UNRESOLVED_RECEIPT)")
    suspend fun hasUnresolvedReceipt(docId: String): Boolean

    @Query("""
        SELECT COALESCE(NULLIF(l.productNameFallback, ''), p.name, e.rawBarcode) AS label,
               e.qtyDelta AS quantity, e.syncStatus AS status
        FROM scan_events_outbox e LEFT JOIN document_lines l ON l.lineId = e.lineId
        LEFT JOIN products p ON p.skuId = e.skuId
        WHERE e.docId = :docId AND e.syncStatus NOT IN ('SYNCED', 'REVIEWED')
        UNION ALL SELECT lastError, NULL, syncStatus FROM pending_completions_outbox
        WHERE docId = :docId AND syncStatus NOT IN ('SYNCED', 'REVIEWED')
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

    @Query("UPDATE pending_completions_outbox SET syncStatus = 'REVIEWED' WHERE docId = :docId AND syncStatus IN ('FAILED','PENDING')")
    suspend fun acknowledgeUnsentCompletion(docId: String)

    @Query("SELECT status FROM documents WHERE docId = :docId")
    suspend fun documentStatus(docId: String): String?

    @Query("SELECT * FROM documents WHERE docId = :docId LIMIT 1")
    fun observeDocument(docId: String): Flow<DocumentEntity?>

    @Query(
        """
        SELECT l.lineId, l.docId, l.skuId, l.characteristicId,
               COALESCE(l.characteristicName, c.name) AS characteristicName,
               COALESCE(NULLIF(p.article, ''), l.articleFallback, l.skuId) AS article,
               COALESCE(NULLIF(p.name, ''), l.productNameFallback, l.skuId) AS productName,
               COALESCE(NULLIF(p.baseUnit, ''), l.baseUnitFallback, 'шт') AS baseUnit,
               COALESCE(NULLIF(NULLIF(l.seriesPolicyFallback, 'NONE'), ''), NULLIF(p.seriesPolicy, ''), 'NONE') AS seriesPolicy,
               COALESCE(p.imageHash, l.imageHashFallback) AS imageHash,
               l.expectedCellCode, l.routeOrder, l.expectedExpiryDate,
               l.plannedBatchNumber, l.plannedExpiryDate, l.seriesSummary,
               l.shortageReported, l.plannedQtyHidden, l.recountRequired, l.recountBy,
               l.plannedQty, l.actualQty, l.conflictState
        FROM document_lines l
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
        SELECT l.lineId, l.docId, l.skuId, l.characteristicId,
               COALESCE(l.characteristicName, c.name) AS characteristicName,
               COALESCE(NULLIF(p.article, ''), l.articleFallback, l.skuId) AS article,
               COALESCE(NULLIF(p.name, ''), l.productNameFallback, l.skuId) AS productName,
               COALESCE(NULLIF(p.baseUnit, ''), l.baseUnitFallback, 'шт') AS baseUnit,
               COALESCE(NULLIF(NULLIF(l.seriesPolicyFallback, 'NONE'), ''), NULLIF(p.seriesPolicy, ''), 'NONE') AS seriesPolicy,
               COALESCE(p.imageHash, l.imageHashFallback) AS imageHash,
               l.expectedCellCode, l.routeOrder, l.expectedExpiryDate,
               l.plannedBatchNumber, l.plannedExpiryDate, l.seriesSummary,
               l.shortageReported, l.plannedQtyHidden, l.recountRequired, l.recountBy,
               l.plannedQty, l.actualQty, l.conflictState
        FROM document_lines l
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

    @Query("SELECT * FROM pending_completions_outbox WHERE syncStatus = 'PENDING' ORDER BY queuedAtEpochMs ASC")
    suspend fun getPendingCompletions(): List<PendingCompletionEntity>

    @Query("SELECT * FROM pending_completions_outbox WHERE docId = :docId LIMIT 1")
    suspend fun getPendingCompletionForDoc(docId: String): PendingCompletionEntity?

    @Query("UPDATE pending_completions_outbox SET syncStatus = :status, lastError = :error WHERE docId = :docId")
    suspend fun updatePendingCompletionStatus(docId: String, status: String, error: String? = null)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFreeOperation(op: FreeOperationEntity)

    @Query("SELECT * FROM free_operations_outbox WHERE operatorId = :operatorId ORDER BY createdAtEpochMs DESC LIMIT 50")
    fun observeFreeOperations(operatorId: String): Flow<List<FreeOperationEntity>>

    @Query("SELECT * FROM free_operations_outbox WHERE operatorId = :operatorId AND syncStatus = 'PENDING' ORDER BY createdAtEpochMs ASC")
    suspend fun getPendingFreeOperations(operatorId: String): List<FreeOperationEntity>

    @Query("UPDATE free_operations_outbox SET syncStatus = :status, serverDraftId = :draftId, lastError = :error WHERE opId = :opId")
    suspend fun updateFreeOperationSyncStatus(opId: String, status: String, draftId: String?, error: String?)

    @Query(
        """
        SELECT (SELECT COUNT(*) FROM scan_events_outbox WHERE syncStatus = 'PENDING')
             + (SELECT COUNT(*) FROM pending_completions_outbox WHERE syncStatus = 'PENDING')
             + (SELECT COUNT(*) FROM free_operations_outbox WHERE syncStatus = 'PENDING')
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

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertScanEvent(event: ScanEventEntity)

    @Query("SELECT * FROM scan_events_outbox WHERE syncStatus = 'PENDING' ORDER BY scannedAtEpochMs ASC LIMIT :limit")
    suspend fun getPendingEvents(limit: Int = 100): List<ScanEventEntity>

    @Query("UPDATE scan_events_outbox SET syncStatus = :status WHERE eventId = :eventId")
    suspend fun updateEventSyncStatus(eventId: String, status: String)

    @Query("""
        SELECT l.* FROM document_lines l JOIN documents d ON d.docId = l.docId
        WHERE l.docId = :docId AND l.lineId = :lineId AND d.docType = 'RECEIVING'
          AND d.status IN ('NEW','IN_PROGRESS')
          AND d.blindCount = 0 AND l.plannedQtyHidden = 0
    """)
    suspend fun receivableLine(docId: String, lineId: String): DocumentLineEntity?

    @Transaction
    suspend fun recordRemaining(event: ScanEventEntity): Double {
        val line = receivableLine(event.docId, requireNotNull(event.lineId)) ?: return 0.0
        val remaining = receiptRemainder(line.plannedQty, line.actualQty)
        val quantity = remaining
        if (quantity <= 0.0 || quantity > event.qtyDelta || event.skuId != line.skuId || event.characteristicId != line.characteristicId) return 0.0
        insertScanEvent(event.copy(qtyDelta = quantity))
        upsertDocumentLines(listOf(line.copy(actualQty = line.plannedQty, conflictState = "NONE")))
        return quantity
    }

    @Transaction
    suspend fun recordOfflineScan(
        event: ScanEventEntity,
        line: DocumentLineEntity,
    ): Boolean {
        if (event.docId.startsWith("plan-")) {
            val status = documentStatus(event.docId)
            if (status == null || status in setOf("ARCHIVED", "COMPLETED", "COMPLETED_OFFLINE", "RECEIPT_REVIEW")) return false
        }
        insertScanEvent(event)
        upsertDocumentLines(listOf(line))
        return true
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
    ],
    version = 11,
    exportSchema = false,
)
abstract class WarehouseDatabase : RoomDatabase() {
    abstract fun warehouseDao(): WarehouseDao
}
