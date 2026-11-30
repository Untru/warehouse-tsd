package com.warehouse.tsd.core.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerCoreTest {

    @Test
    fun `HID buffer accepts rapid scanner keystrokes ended with terminator`() {
        val buffer = KeyEventScannerBuffer(minLength = 4, interCharTimeoutMs = 50L)
        var t = 1000L
        "4607001234567".forEach { ch ->
            buffer.onChar(ch, nowMs = t)
            t += 12L
        }
        assertEquals("4607001234567", buffer.onTerminator(nowMs = t + 10L))
    }

    @Test
    fun `HID buffer resets on slow human typing`() {
        val buffer = KeyEventScannerBuffer(minLength = 4, interCharTimeoutMs = 50L)
        buffer.onChar('4', nowMs = 1000L)
        buffer.onChar('6', nowMs = 1200L) // > 50ms -> reset
        buffer.onChar('0', nowMs = 1400L) // > 50ms -> reset
        assertNull(buffer.onTerminator(nowMs = 1420L))
    }

    @Test
    fun `DeduplicationGuard blocks simultaneous Broadcast and Keyboard Wedge duplicate`() {
        val guard = DeduplicationGuard(windowMs = 220L)
        val first = ScanEvent("4607001234567", source = ScanSource.BROADCAST_INTENT, timestampMs = 1000L)
        val duplicateHid = ScanEvent("4607001234567", source = ScanSource.KEYBOARD_WEDGE, timestampMs = 1080L)
        val legitimateRepeat = ScanEvent("4607001234567", source = ScanSource.BROADCAST_INTENT, timestampMs = 1150L)
        val manualSameCode = ScanEvent("4607001234567", source = ScanSource.MANUAL_INPUT, timestampMs = 1160L)

        assertTrue(guard.shouldAccept(first))
        assertFalse(guard.shouldAccept(duplicateHid))
        assertTrue(guard.shouldAccept(legitimateRepeat))
        assertTrue(guard.shouldAccept(manualSameCode))
    }
}
