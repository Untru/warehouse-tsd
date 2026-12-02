package com.warehouse.tsd.feature.receiving

import com.warehouse.tsd.core.database.AcceptedLineSeries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun manualQuantityAcceptsZeroAndDecimalsAndRejectsInvalidInput() {
        assertEquals(0.0, parseLineQuantity("0")!!, 0.0)
        assertEquals(0.125, parseLineQuantity(" 0,125 ")!!, 0.000001)
        assertEquals(12.5, parseLineQuantity("12.5")!!, 0.000001)
        for (value in listOf("", "-1", "NaN", "Infinity", "2,2.5", "1e3", "0.0000001", "9999999999999999")) {
            assertNull(parseLineQuantity(value))
        }
    }

    @Test
    fun settingAnAbsoluteQuantityProducesOnlyTheDifference() {
        val target = 5.0
        assertEquals(1.0, quantityDelta(target, 4.0), 0.0)
        assertEquals(-1.0, quantityDelta(target, 6.0), 0.0)
        assertEquals(0.0, quantityDelta(target, target), 0.0)
        assertEquals(0.2, quantityDelta(0.3, 0.1), 0.0)
    }

    @Test
    fun aFractionalPlanRejectsAnOverageAndAllowsACorrection() {
        assertTrue(exceedsRemainingPlan(1.0, 0.0, 0.2))
        assertFalse(exceedsRemainingPlan(0.2, 0.1, 0.3))
        assertFalse(exceedsRemainingPlan(-0.2, 1.0, 0.2))
    }

    @Test
    fun absoluteReductionPreservesTheBatchesAndCannotRemoveUntrackedQuantity() {
        val newer = AcceptedLineSeries(null, "2026-12-04", 0.1)
        val older = AcceptedLineSeries(null, "2026-12-03", 0.2)
        val accepted = listOf(newer, older)
        assertEquals(listOf(newer, older), allocateSeriesReduction(0.3, accepted))
        assertEquals(listOf(newer, older.copy(quantity = 0.05)), allocateSeriesReduction(0.15, accepted))
        assertNull(allocateSeriesReduction(0.31, accepted))
    }

    @Test
    fun displayUsesTheSameDecimalSeparatorAsTheOperatorLanguage() {
        assertEquals("0,2", formatLineQuantity(0.2, "ru"))
        assertEquals("0,2", formatLineQuantity(0.2, "ro"))
        assertEquals("0.2", formatLineQuantity(0.2, "en"))
    }
}
