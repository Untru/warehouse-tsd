package com.warehouse.tsd.feature.receiving

import com.warehouse.tsd.core.database.DocumentEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentListOrderTest {
    @Test
    fun inclusiveDateRangeKeepsLegacyDocumentsInUnfilteredList() {
        val document = task("0002", "2026-12-02 16:34:12")
        val legacy = task("0001", null)
        assertTrue(document.inDocumentDateRange("2026-12-02", "2026-12-02"))
        assertTrue(document.inDocumentDateRange("2026-12-01", ""))
        assertFalse(document.inDocumentDateRange("", "2026-12-01"))
        assertTrue(legacy.inDocumentDateRange("", ""))
        assertFalse(legacy.inDocumentDateRange("2026-12-02", ""))
    }

    @Test
    fun dateSortUsesTimeAndKeepsUndatedItemsLast() {
        val legacy = task("0001", null)
        val early = task("0003", "2026-12-02 08:00:00")
        val late = task("0002", "2026-12-02 09:00:00")
        val documents = listOf(legacy, early, late)
        assertEquals(listOf(late, early, legacy), documents.sortedWith(DocumentSort.NEWEST.comparator))
        assertEquals(listOf(early, late, legacy), documents.sortedWith(DocumentSort.OLDEST.comparator))
        assertEquals(listOf(legacy, late, early), documents.sortedWith(DocumentSort.NUMBER.comparator))
    }

    private fun task(number: String, date: String?) = DocumentEntity(
        docId = number,
        docNumber = number,
        docType = "RECEIVING",
        status = "NEW",
        counterpartyName = null,
        documentDate = date,
    )
}