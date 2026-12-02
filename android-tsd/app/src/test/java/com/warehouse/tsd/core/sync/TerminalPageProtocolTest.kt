package com.warehouse.tsd.core.sync

import com.warehouse.tsd.core.database.TerminalSyncState
import com.warehouse.tsd.core.network.TerminalPageDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalPageProtocolTest {
    @Test
    fun savedPageMustBeAcknowledgedBeforeNextRequestAfterRestart() {
        val state = TerminalSyncState(contextId = "base-install-operator").acceptPage(page(reset = true))
        val restored = state.copy()
        assertEquals("batch-1", restored.pendingBatchId)
        assertThrows(IllegalStateException::class.java) { restored.pageRequest() }
        assertEquals("batch-1", restored.acknowledgePendingPage().pageRequest().batchId)
    }

    @Test
    fun snapshotOpensOnlyOnLastPageEvenIfDeltaAlreadyExists() {
        val first = TerminalSyncState(contextId = "device").acceptPage(page(reset = true)).acknowledgePendingPage()
        assertFalse(first.ready)
        assertEquals(1, first.snapshotPageCount)

        val second = first.acceptPage(page(batch = "batch-2")).acknowledgePendingPage()
        assertFalse(second.ready)
        assertEquals(2, second.snapshotPageCount)

        val last = second.acceptPage(page(batch = "batch-3", complete = true))
        assertFalse(last.ready)
        assertEquals(0, last.snapshotPageCount)
        assertEquals("batch-3", last.pendingBatchId)
        val catchUp = last.acknowledgePendingPage().acceptPage(
            TerminalPageDto(scope = "epoch-1", batchId = "delta-1", hasMore = true, warehouseId = "warehouse"),
        )
        assertFalse(catchUp.ready)
        val ready = catchUp.acknowledgePendingPage().acceptPage(
            TerminalPageDto(scope = "epoch-1", batchId = "delta-2", warehouseId = "warehouse"),
        )
        assertTrue(ready.ready)
        assertTrue(ready.acknowledgePendingPage().acceptPage(
            TerminalPageDto(scope = "epoch-1", batchId = "delta-3", hasMore = true, warehouseId = "warehouse"),
        ).ready)
    }

    @Test
    fun emptyPollKeepsConfirmedPositionAndVisibility() {
        val ready = TerminalSyncState(contextId = "device")
            .acceptPage(page(reset = true, complete = true))
            .acknowledgePendingPage()
        val empty = ready.acceptPage(TerminalPageDto(scope = "epoch-1", batchId = "", warehouseId = "warehouse"))
        assertEquals(ready, empty)
    }

    @Test
    fun differentEpochIsAcceptedOnlyWithNewSnapshot() {
        val ready = TerminalSyncState(contextId = "device")
            .acceptPage(page(reset = true, complete = true))
            .acknowledgePendingPage()
        assertThrows(IllegalArgumentException::class.java) {
            ready.acceptPage(TerminalPageDto(scope = "epoch-2", batchId = "", warehouseId = "other"))
        }
        val next = ready.acceptPage(page(reset = true).copy(scope = "epoch-2", warehouseId = "other"))
        assertFalse(next.ready)
        assertEquals("", next.acknowledgedBatchId)
        assertEquals("epoch-2", next.scope)
    }

    @Test
    fun lostLocalDatabaseCannotContinueAnOldSnapshot() {
        val fresh = TerminalSyncState(contextId = "unchanged-installation")
        assertEquals("", fresh.pageRequest().scope)
        assertEquals("", fresh.pageRequest().batchId)
        assertThrows(IllegalArgumentException::class.java) { fresh.acceptPage(page()) }
    }

    @Test
    fun temporaryOfflineCompletionFailuresKeepTheItemQueued() {
        for (status in listOf(408, 425, 429, 500, 502, 503, 504)) {
            assertTrue(temporaryCompletionFailure(status))
        }
        for (status in listOf(200, 400, 401, 403, 404, 409, 422)) {
            assertFalse(temporaryCompletionFailure(status))
        }
    }

    @Test
    fun stagedMigrationIsBoundToLegacyBaseRatherThanAnotherInstallContext() {
        val storedBase = "http://warehouse/old/hs/tsd/v1/"
        assertTrue(canAdoptLegacyQueue(storedBase, storedBase))
        assertFalse(canAdoptLegacyQueue(storedBase, "http://warehouse/other/hs/tsd/v1/"))
        assertFalse(canAdoptLegacyQueue("", ""))
    }

    @Test
    fun changedWarehouseAndClosedTaskAreReviewableFinalResults() {
        assertEquals("REJECTED", scanAcknowledgementStatus("CONFLICT_WAREHOUSE_CHANGED", "CONFLICT_WAREHOUSE_CHANGED"))
        assertEquals("REJECTED", scanAcknowledgementStatus("REJECTED", "CONFLICT_WAREHOUSE_CHANGED"))
        assertEquals("QUARANTINED", scanAcknowledgementStatus("QUARANTINED_DOC_CLOSED", "QUARANTINED_DOC_CLOSED"))
        assertEquals("PENDING", scanAcknowledgementStatus("IN_PROGRESS", "IN_PROGRESS"))
    }

    private fun page(batch: String = "batch-1", reset: Boolean = false, complete: Boolean = false) =
        TerminalPageDto(
            scope = "epoch-1", batchId = batch, reset = reset, snapshot = true,
            snapshotComplete = complete, hasMore = !complete || batch == "batch-3", warehouseId = "warehouse",
        )
}
