package com.warehouse.tsd.core.database

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class TerminalMigrationTest {
    private val earlyColumns = mapOf(
        "scan_events_outbox" to listOf("eventId", "docId", "operatorId", "terminalContext"),
        "pending_completions_outbox" to listOf("docId", "terminalContext"),
        "documents" to listOf("docId", "warehouseId"),
        "terminal_sync_state" to listOf("id", "contextId", "scope", "warehouseId"),
    )
    private val finalColumns = mapOf(
        "scan_events_outbox" to listOf("warehouseId", "reviewReason"),
        "pending_completions_outbox" to listOf("warehouseId", "legacyOperatorId", "legacyReviewRead"),
        "documents" to listOf("terminalCacheKey"),
        "terminal_sync_state" to listOf("ownsLegacyQueue"),
    )

    @Test
    fun earlyVersionTwelveKeepsQueuesAndResetsOnlyIncomingSnapshotProgress() {
        val database = RecordingDatabase(earlyColumns)
        terminalSchemaMigration("saved-operator").migrate(database.api)
        finalColumns.forEach { (table, columns) ->
            columns.forEach { column ->
                assertTrue(database.statements.any { it.startsWith("ALTER TABLE $table ADD COLUMN $column ") })
            }
        }
        assertTrue(database.statements.any { it.startsWith("UPDATE terminal_sync_state") && "ready = 0" in it })
        assertTrue(database.statements.any { it.startsWith("UPDATE pending_completions_outbox SET legacyOperatorId") })
        assertTrue(database.statements.any { it == "DELETE FROM terminal_snapshot_chunks" })
        assertFalse(database.statements.any { it.startsWith("DROP ") })
        assertFalse(database.statements.any { it.startsWith("DELETE ") && it != "DELETE FROM terminal_snapshot_chunks" })
        assertEquals(listOf("saved-operator"), database.boundValues.single())
    }

    @Test
    fun finalVersionTwelveAndFreshlyMigratedVersionElevenNeedNoDataChanges() {
        val complete = earlyColumns.mapValues { (table, columns) -> columns + finalColumns.getValue(table) }
        val database = RecordingDatabase(complete)
        val legacyToTwelve = terminalMigration("saved-operator")
        val twelveToThirteen = terminalSchemaMigration("saved-operator")
        assertEquals(11, legacyToTwelve.startVersion)
        assertEquals(legacyToTwelve.endVersion, twelveToThirteen.startVersion)
        assertEquals(13, twelveToThirteen.endVersion)
        twelveToThirteen.migrate(database.api)
        assertTrue(database.statements.isEmpty())
        assertEquals(earlyColumns.keys, database.inspected.toSet())
    }

    @Test
    fun partialVersionTwelveDoesNotRecreateExistingColumnsOrResetValidSnapshotState() {
        val partial = earlyColumns.mapValues { (table, columns) ->
            columns + finalColumns.getValue(table).filterNot { it == "reviewReason" }
        }
        val database = RecordingDatabase(partial)
        terminalSchemaMigration(null).migrate(database.api)
        assertEquals(listOf("ALTER TABLE scan_events_outbox ADD COLUMN reviewReason TEXT"), database.statements)
    }

    private class RecordingDatabase(private val tables: Map<String, List<String>>) {
        val statements = mutableListOf<String>()
        val inspected = mutableListOf<String>()
        val boundValues = mutableListOf<List<*>>()

        val api = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader, arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, arguments ->
            val args = arguments.orEmpty()
            when (method.name) {
                "query" -> {
                    val table = requireNotNull(Regex("PRAGMA table_info\\(\"([^\"]+)\"\\)").matchEntire(args[0] as String))
                        .groupValues[1]
                    inspected += table
                    cursor(tables.getValue(table))
                }
                "execSQL" -> {
                    statements += args[0] as String
                    if (args.size > 1) boundValues.add((args[1] as Array<*>).toList())
                    null
                }
                else -> error("Unexpected database method ${method.name}")
            }
        } as SupportSQLiteDatabase

        private fun cursor(columns: List<String>): Cursor {
            val iterator = columns.iterator()
            var current = ""
            return Proxy.newProxyInstance(Cursor::class.java.classLoader, arrayOf(Cursor::class.java)) { _, method, _ ->
                when (method.name) {
                    "getColumnIndexOrThrow" -> 0
                    "moveToNext" -> iterator.hasNext().also { if (it) current = iterator.next() }
                    "getString" -> current
                    "close" -> null
                    else -> error("Unexpected cursor method ${method.name}")
                }
            } as Cursor
        }
    }
}
