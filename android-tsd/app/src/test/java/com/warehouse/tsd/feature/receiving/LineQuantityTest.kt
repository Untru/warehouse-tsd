package com.warehouse.tsd.feature.receiving

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LineQuantityTest {
    @Test
    fun subtractionCannotBecomeAnAdditionOrDropBelowZero() {
        var received = 1.2
        repeat(100) {
            val delta = clampLineRemoval(-1.0, received)
            received += delta
        }
        assertEquals(0.0, received, 0.000001)
        assertEquals(-0.2, clampLineRemoval(-1.0, 0.2), 0.000001)
        assertEquals(1.0, clampLineRemoval(1.0, 0.0), 0.000001)
    }

    @Test
    fun manualQuantityAcceptsDecimalCommaAndRejectsNonPositiveOrNonFiniteValues() {
        assertEquals(0.125, parseLineQuantity(" 0,125 ")!!, 0.000001)
        assertEquals(12.5, parseLineQuantity("12.5")!!, 0.000001)
        for (value in listOf("", "0", "-1", "NaN", "Infinity", "2,2.5")) {
            assertNull(parseLineQuantity(value))
        }
    }
}