package com.warehouse.tsd.core.sync

import com.warehouse.tsd.core.database.TerminalSyncState
import com.warehouse.tsd.core.network.TerminalPageDto
import com.warehouse.tsd.core.network.TerminalPageRequestDto

internal fun TerminalSyncState.pageRequest(): TerminalPageRequestDto {
    check(pendingBatchId.isEmpty())
    return TerminalPageRequestDto(scope, acknowledgedBatchId)
}

internal fun TerminalSyncState.acceptPage(page: TerminalPageDto): TerminalSyncState {
    require(page.scope.isNotBlank() && page.warehouseId.isNotBlank()) { "Incomplete terminal synchronization context" }
    require(!page.reset || page.snapshot) { "Missing terminal snapshot" }
    require(page.reset || (scope == page.scope && warehouseId == page.warehouseId)) {
        "Unexpected terminal synchronization context"
    }
    require(!page.snapshotComplete || page.snapshot) { "Unexpected terminal snapshot completion" }
    require(page.snapshot == (page.reset || snapshotPageCount > 0)) { "Unexpected terminal snapshot page" }
    require(!page.snapshot || page.snapshotComplete || page.hasMore) { "Incomplete terminal snapshot page" }
    require(page.batchId.isNotBlank() || (!page.snapshot && !page.hasMore &&
        page.documents.isEmpty() && page.removedIds.isEmpty() && page.products.isEmpty() &&
        page.characteristics.isEmpty() && page.packages.isEmpty() && page.barcodes.isEmpty())) {
        "Terminal page with data requires acknowledgement"
    }
    return copy(
        scope = page.scope,
        pendingBatchId = page.batchId,
        acknowledgedBatchId = if (page.reset) "" else acknowledgedBatchId,
        warehouseId = page.warehouseId,
        ready = if (page.snapshot) page.snapshotComplete && !page.hasMore else ready || !page.hasMore,
        snapshotPageCount = if (page.snapshot && !page.snapshotComplete) {
            if (page.reset) 1 else snapshotPageCount + 1
        } else 0,
    )
}

internal fun TerminalSyncState.acknowledgePendingPage(): TerminalSyncState {
    check(pendingBatchId.isNotBlank())
    return copy(acknowledgedBatchId = pendingBatchId, pendingBatchId = "")
}

internal fun temporaryCompletionFailure(httpStatus: Int): Boolean =
    httpStatus in setOf(408, 425, 429) || httpStatus in 500..599

internal fun canAdoptLegacyQueue(legacyBase: String, currentBase: String): Boolean =
    legacyBase.isNotBlank() && currentBase == legacyBase

internal fun scanAcknowledgementStatus(status: String, reason: String): String = when {
    reason == "CONFLICT_WAREHOUSE_CHANGED" -> "REJECTED"
    status in setOf("ACCEPTED", "DUPLICATE") -> "SYNCED"
    status in setOf("CONFLICT_OVER_RECEIPT", "CONFLICT_UNEXPECTED_SKU") -> "CONFLICT"
    status in setOf("REJECTED", "DUPLICATE_CIS") -> status
    status == "QUARANTINED_DOC_CLOSED" -> "QUARANTINED"
    else -> "PENDING"
}
