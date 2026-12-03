package com.warehouse.tsd.ui.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AppStringsTest {

    @Test
    fun resolvesKnownAndFallbackLanguages() {
        assertEquals(AppLanguage.RU, AppLanguage.fromCode("ru"))
        assertEquals(AppLanguage.RO, AppLanguage.fromCode("RO"))
        assertEquals(AppLanguage.EN, AppLanguage.fromCode(" en "))
        assertEquals(AppLanguage.RU, AppLanguage.fromCode("unknown"))
        assertEquals(AppLanguage.RU, AppLanguage.fromCode(null))
    }

    @Test
    fun translatesConflictStatesAcrossLocales() {
        assertEquals("Сверх плана", stringsFor(AppLanguage.RU).formatConflict("UNEXPECTED_SKU"))
        assertEquals("Peste plan", stringsFor(AppLanguage.RO).formatConflict("UNEXPECTED_SKU"))
        assertEquals("Unexpected", stringsFor(AppLanguage.EN).formatConflict("UNEXPECTED_SKU"))
        assertNotEquals(stringsFor(AppLanguage.RU).startShift, stringsFor(AppLanguage.RO).startShift)
        assertNotEquals(stringsFor(AppLanguage.RO).startShift, stringsFor(AppLanguage.EN).startShift)
    }

    @Test
    fun translatesKnownTaskStatusCodes() {
        assertEquals("Новый", stringsFor(AppLanguage.RU).documentStatusLabel("NEW"))
        assertEquals("Nou", stringsFor(AppLanguage.RO).documentStatusLabel("NEW"))
        assertEquals("New", stringsFor(AppLanguage.EN).documentStatusLabel("NEW"))
        assertEquals("Custom status", stringsFor(AppLanguage.RU).documentStatusLabel("Custom status"))
    }
}
