package com.warehouse.tsd.core.print

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZplLabelBuilderTest {

    @Test
    fun `builds valid UTF-8 product label with series and sanitized control chars`() {
        val zpl = ZplLabelBuilder.buildProductLabel(
            name = "Болт ^М8х40 ~оцинк",
            article = "ART-1042",
            barcode = "4607001234567",
            characteristic = "Цинк 40мм",
            batchNumber = "B-2026-11",
            expiryDate = "2027-06-01",
            copies = 3,
        )

        assertTrue(zpl.startsWith("^XA\n"))
        assertTrue(zpl.contains("^CI28"))
        assertTrue(zpl.contains("ART-1042"))
        assertTrue(zpl.contains("4607001234567"))
        assertTrue(zpl.contains("B-2026-11"))
        assertTrue(zpl.contains("2027-06-01"))
        assertTrue(zpl.contains("^PQ3"))
        assertTrue(zpl.trimEnd().endsWith("^XZ"))
        assertFalse(zpl.contains("^М8х40"))
        assertFalse(zpl.contains("~оцинк"))
    }

    @Test
    fun `builds pallet label with Code128 and QR code`() {
        val zpl = ZplLabelBuilder.buildPalletLabel(
            containerId = "PALLET-42",
            docNumber = "ПР-0001482",
            counterparty = "ООО Склад",
            itemsSummary = "Болт М8 x20",
            copies = 2,
        )

        assertTrue(zpl.startsWith("^XA\n"))
        assertTrue(zpl.contains("ПАЛЕТА: PALLET-42"))
        assertTrue(zpl.contains("^BCN,130,Y,N,N^FDPALLET-42^FS"))
        assertTrue(zpl.contains("^BQN,2,6^FDQA,PALLET-42|ПР-0001482^FS"))
        assertTrue(zpl.contains("^PQ2"))
        assertTrue(zpl.trimEnd().endsWith("^XZ"))
    }
}
