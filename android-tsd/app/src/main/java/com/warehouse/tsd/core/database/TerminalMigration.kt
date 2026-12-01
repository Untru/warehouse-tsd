package com.warehouse.tsd.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

internal fun terminalMigration(knownOperator: String?) = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE scan_events_outbox ADD COLUMN terminalContext TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE scan_events_outbox ADD COLUMN warehouseId TEXT")
        db.execSQL("ALTER TABLE scan_events_outbox ADD COLUMN reviewReason TEXT")
        db.execSQL("ALTER TABLE free_operations_outbox ADD COLUMN terminalContext TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE free_operations_outbox ADD COLUMN terminalWarehouseId TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE operators ADD COLUMN connectionBase TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE documents ADD COLUMN terminalCacheKey TEXT NOT NULL DEFAULT ''")
        db.execSQL("""
            CREATE TABLE pending_completions_scoped (
                docId TEXT NOT NULL, terminalContext TEXT NOT NULL DEFAULT '', warehouseId TEXT,
                legacyOperatorId TEXT, legacyReviewRead INTEGER NOT NULL,
                acceptDiscrepancies INTEGER NOT NULL, forceWithStaleParticipants INTEGER NOT NULL,
                comment TEXT NOT NULL, queuedAtEpochMs INTEGER NOT NULL,
                syncStatus TEXT NOT NULL, lastError TEXT,
                PRIMARY KEY (docId, terminalContext)
            )
        """.trimIndent())
        db.execSQL("""
            INSERT INTO pending_completions_scoped (
                docId, warehouseId, legacyOperatorId, legacyReviewRead, acceptDiscrepancies,
                forceWithStaleParticipants, comment, queuedAtEpochMs, syncStatus, lastError
            )
            SELECT c.docId, (SELECT NULLIF(d.warehouseId, '') FROM documents d WHERE d.docId = c.docId),
                   CASE (SELECT COUNT(DISTINCT e.operatorId) FROM scan_events_outbox e WHERE e.docId = c.docId
                              AND e.operatorId != '')
                       WHEN 1 THEN (SELECT MIN(e.operatorId) FROM scan_events_outbox e WHERE e.docId = c.docId
                                    AND e.operatorId != '')
                       WHEN 0 THEN ?
                       ELSE NULL
                   END,
                   0, c.acceptDiscrepancies, c.forceWithStaleParticipants, c.comment,
                   c.queuedAtEpochMs, c.syncStatus, c.lastError FROM pending_completions_outbox c
        """.trimIndent(), arrayOf(knownOperator))
        db.execSQL("DROP TABLE pending_completions_outbox")
        db.execSQL("ALTER TABLE pending_completions_scoped RENAME TO pending_completions_outbox")
        db.execSQL("""
            UPDATE scan_events_outbox SET warehouseId =
                (SELECT NULLIF(d.warehouseId, '') FROM documents d WHERE d.docId = scan_events_outbox.docId)
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE terminal_sync_state (
                id INTEGER NOT NULL PRIMARY KEY, contextId TEXT NOT NULL, scope TEXT NOT NULL,
                acknowledgedBatchId TEXT NOT NULL, pendingBatchId TEXT NOT NULL, warehouseId TEXT NOT NULL,
                accessJson TEXT, ready INTEGER NOT NULL, snapshotPageCount INTEGER NOT NULL,
                ownsLegacyQueue INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE terminal_snapshot_chunks (
                pageNumber INTEGER NOT NULL, chunkNumber INTEGER NOT NULL, payload BLOB NOT NULL,
                PRIMARY KEY (pageNumber, chunkNumber)
            )
        """.trimIndent())
    }
}

/** Two internal 0.11.0 builds used version 12 with different sets of columns. */
internal fun terminalSchemaMigration(knownOperator: String?) = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val scans = db.columns("scan_events_outbox")
        val completions = db.columns("pending_completions_outbox")
        val documents = db.columns("documents")
        val state = db.columns("terminal_sync_state")

        val scanWarehouseAdded = db.addColumnIfMissing(
            "scan_events_outbox", scans, "warehouseId", "TEXT",
        )
        db.addColumnIfMissing("scan_events_outbox", scans, "reviewReason", "TEXT")
        val completionWarehouseAdded = db.addColumnIfMissing(
            "pending_completions_outbox", completions, "warehouseId", "TEXT",
        )
        val completionOwnerAdded = db.addColumnIfMissing(
            "pending_completions_outbox", completions, "legacyOperatorId", "TEXT",
        )
        db.addColumnIfMissing("pending_completions_outbox", completions, "legacyReviewRead", "INTEGER NOT NULL DEFAULT 0")
        val cacheKeyAdded = db.addColumnIfMissing("documents", documents, "terminalCacheKey", "TEXT NOT NULL DEFAULT ''")
        val legacyQueueFlagAdded = db.addColumnIfMissing("terminal_sync_state", state, "ownsLegacyQueue", "INTEGER NOT NULL DEFAULT 0")

        if (scanWarehouseAdded) db.inferQueuedWarehouse("scan_events_outbox")
        if (completionWarehouseAdded) db.inferQueuedWarehouse("pending_completions_outbox")
        if (completionOwnerAdded) {
            db.execSQL("""
                UPDATE pending_completions_outbox SET legacyOperatorId =
                    CASE (SELECT COUNT(DISTINCT e.operatorId) FROM scan_events_outbox e
                          WHERE e.docId = pending_completions_outbox.docId AND e.terminalContext = '' AND e.operatorId != '')
                        WHEN 1 THEN (SELECT MIN(e.operatorId) FROM scan_events_outbox e
                                     WHERE e.docId = pending_completions_outbox.docId AND e.terminalContext = '' AND e.operatorId != '')
                        WHEN 0 THEN ?
                        ELSE NULL
                    END
                WHERE terminalContext = ''
            """.trimIndent(), arrayOf(knownOperator))
        }

        if (cacheKeyAdded || legacyQueueFlagAdded) {
            // Old page and cache markers cannot prove that a complete snapshot is visible.
            // Keep the cache and the outbox rows. Resume with a fresh authoritative snapshot.
            db.execSQL("""
                UPDATE terminal_sync_state SET scope = '', acknowledgedBatchId = '', pendingBatchId = '',
                    warehouseId = '', accessJson = NULL, ready = 0, snapshotPageCount = 0
            """.trimIndent())
            db.execSQL("DELETE FROM terminal_snapshot_chunks")
        }
    }
}

private fun SupportSQLiteDatabase.columns(table: String): Set<String> = buildSet {
    query("PRAGMA table_info(\"$table\")").use { cursor ->
        val name = cursor.getColumnIndexOrThrow("name")
        while (cursor.moveToNext()) add(cursor.getString(name))
    }
}

private fun SupportSQLiteDatabase.addColumnIfMissing(
    table: String, existing: Set<String>, column: String, definition: String,
): Boolean {
    if (column in existing) return false
    execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
    return true
}

private fun SupportSQLiteDatabase.inferQueuedWarehouse(table: String) {
    execSQL("""
        UPDATE $table SET warehouseId = (
            SELECT NULLIF(d.warehouseId, '') FROM documents d WHERE d.docId = $table.docId
        )
        WHERE ($table.terminalContext = '' AND NOT EXISTS (SELECT 1 FROM terminal_sync_state))
           OR EXISTS (SELECT 1 FROM terminal_sync_state t WHERE t.contextId = $table.terminalContext)
    """.trimIndent())
}
