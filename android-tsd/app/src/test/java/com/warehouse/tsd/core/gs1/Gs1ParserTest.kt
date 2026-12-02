package com.warehouse.tsd.core.gs1

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Gs1ParserTest {

    @Test
    fun `parses plain EAN-13 without marking as GS1`() {
        val parsed = Gs1Parser.parse("4607001234567")
        assertFalse(parsed.isGs1)
        assertTrue(parsed.lookupCandidates.contains("4607001234567"))
        assertTrue(parsed.lookupCandidates.contains("04607001234567"))
    }

    @Test
    fun `matches UPC-A 12-digit and EAN-13 with leading zero interchangeably`() {
        val upc = Gs1Parser.parse("711719825821")
        assertTrue(upc.lookupCandidates.contains("711719825821"))
        assertTrue(upc.lookupCandidates.contains("0711719825821"))

        val ean = Gs1Parser.parse("0711719825821")
        assertTrue(ean.lookupCandidates.contains("0711719825821"))
        assertTrue(ean.lookupCandidates.contains("711719825821"))
    }

    @Test
    fun `parses Honest Sign GS1 DataMatrix with AIM prefix and FNC1`() {
        val gs = '\u001D'
        val raw = "]d2010460700987654321ABC1234567${gs}91EE06${gs}92dGVzdA=="
        val parsed = Gs1Parser.parse(raw)

        assertTrue(parsed.isGs1)
        assertEquals("04607009876543", parsed.gtin)
        assertEquals("ABC1234567", parsed.serialOrCis)
        assertTrue(parsed.lookupCandidates.contains("04607009876543"))
        assertTrue(parsed.lookupCandidates.contains("4607009876543"))
    }

    @Test
    fun `parses GS1-128 with GTIN, expiry date and batch number`() {
        val raw = "]C101046070012345671727053110LOT-42"
        val parsed = Gs1Parser.parse(raw)

        assertTrue(parsed.isGs1)
        assertEquals("04607001234567", parsed.gtin)
        assertEquals("2027-05-31", parsed.expiryDateIso)
        assertEquals("LOT-42", parsed.batchNumber)
    }
    @Test
    fun `expiry without a day uses month end and impossible dates are rejected`() {
        assertEquals("2028-02-29", Gs1Parser.parse("010978599022202117280200").expiryDateIso)
        assertEquals(null, Gs1Parser.parse("010978599022202117270231").expiryDateIso)
    }
}
