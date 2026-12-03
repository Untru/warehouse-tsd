package com.warehouse.tsd.feature.receiving

import com.warehouse.tsd.core.database.DocumentEntity

internal val DocumentEntity.documentDay: String?
    get() = documentDate?.takeIf { it.length >= 10 }?.take(10)

internal fun DocumentEntity.inDocumentDateRange(from: String, to: String): Boolean {
    if (from.isEmpty() && to.isEmpty()) return true
    val day = documentDay ?: return false
    return (from.isEmpty() || day >= from) && (to.isEmpty() || day <= to)
}

internal enum class DocumentSort(val comparator: Comparator<DocumentEntity>) {
    NEWEST(
        compareBy<DocumentEntity, String?>(nullsLast(reverseOrder())) { it.documentDate }
            .thenBy { it.docNumber }
            .thenBy { it.docId },
    ),
    OLDEST(
        compareBy<DocumentEntity, String?>(nullsLast(naturalOrder())) { it.documentDate }
            .thenBy { it.docNumber }
            .thenBy { it.docId },
    ),
    NUMBER(compareBy<DocumentEntity, String>(String.CASE_INSENSITIVE_ORDER) { it.docNumber }.thenBy { it.docId }),
}
