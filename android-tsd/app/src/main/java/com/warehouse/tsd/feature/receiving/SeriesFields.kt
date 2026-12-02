package com.warehouse.tsd.feature.receiving

import java.time.LocalDate

internal enum class SeriesFields(val batch: Boolean, val expiry: Boolean) {
    NONE(false, false),
    OPTIONAL(true, true),
    REQUIRED_BATCH(true, false),
    REQUIRED_EXPIRY(false, true),
    REQUIRED_BATCH_AND_EXPIRY(true, true);

    fun complete(number: String?, date: String?): Boolean {
        if (!date.isNullOrBlank() && expiry && !validDate(date)) return false
        return this == OPTIONAL || ((!batch || !number.isNullOrBlank()) && (!expiry || !date.isNullOrBlank()))
    }

    companion object {
        fun forPolicy(value: String) = entries.find { it.name == value } ?: NONE

        fun validDate(value: String): Boolean =
            value.length == 10 && runCatching {
                val day = LocalDate.parse(value)
                day.year in 1..9999 && day.toString() == value
            }.getOrDefault(false)
    }
}
