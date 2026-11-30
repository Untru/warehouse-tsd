package com.warehouse.tsd.core.mdm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MdmConfigParserTest {

    @Test
    fun `parses valid MDM managed configuration with zero errors`() {
        val raw = mapOf(
            "api_base_url" to "https://tsd-bff.warehouse.local/api/v1/",
            "device_token" to "PROD-ZEBRA-TC26-07",
            "warehouse_id" to "WH-NORTH-02",
            "scanner_input_mode" to "BROADCAST",
            "scanner_intent_action" to "android.intent.ACTION_DECODE_DATA",
            "scanner_data_extra" to "barcode_string",
            "scanner_symbology_extra" to "barcode_type",
            "hid_inter_char_timeout_ms" to 65,
            "hid_terminator_key" to "TAB",
            "sync_interval_sec" to 45,
            "offline_pin_timeout_min" to 15,
        )

        val res = MdmConfigParser.parse(raw)
        assertTrue(res.validationErrors.isEmpty())
        assertTrue(res.config.isManagedByMdm)
        assertEquals("https://tsd-bff.warehouse.local/api/v1", res.config.apiBaseUrl)
        assertEquals("PROD-ZEBRA-TC26-07", res.config.deviceToken)
        assertEquals("WH-NORTH-02", res.config.warehouseId)
        assertEquals(ScannerInputMode.BROADCAST, res.config.scannerInputMode)
        assertEquals(HidTerminatorKey.TAB, res.config.hidTerminatorKey)
        assertEquals(65L, res.config.hidInterCharTimeoutMs)
        assertEquals(45, res.config.syncIntervalSec)
        assertEquals(15, res.config.offlinePinTimeoutMin)
    }

    @Test
    fun `falls back safely on blank strings and clamps out-of-range numeric values`() {
        val defaults = MdmConfig()
        val raw = mapOf(
            "api_base_url" to "   ",
            "device_token" to "",
            "warehouse_id" to " ",
            "hid_inter_char_timeout_ms" to 5,
            "sync_interval_sec" to 2,
            "offline_pin_timeout_min" to 0,
        )

        val res = MdmConfigParser.parse(raw, defaults)
        assertTrue(res.validationErrors.isEmpty())
        assertEquals(defaults.apiBaseUrl, res.config.apiBaseUrl)
        assertEquals(defaults.deviceToken, res.config.deviceToken)
        assertEquals(defaults.warehouseId, res.config.warehouseId)
        assertEquals(20L, res.config.hidInterCharTimeoutMs)
        assertEquals(10, res.config.syncIntervalSec)
        assertEquals(1, res.config.offlinePinTimeoutMin)
    }

    @Test
    fun `reports validation errors for invalid URL and unknown scanner mode`() {
        val raw = mapOf(
            "api_base_url" to "ftp://bad-host/api",
            "scanner_input_mode" to "LASER_MAGIC",
            "hid_terminator_key" to "SPACE",
        )

        val res = MdmConfigParser.parse(raw)
        assertTrue(res.validationErrors.containsKey("api_base_url"))
        assertTrue(res.validationErrors.containsKey("scanner_input_mode"))
        assertTrue(res.validationErrors.containsKey("hid_terminator_key"))
        assertEquals(MdmConfig().apiBaseUrl, res.config.apiBaseUrl)
        assertEquals(ScannerInputMode.BOTH_AUTO, res.config.scannerInputMode)
        assertEquals(HidTerminatorKey.ENTER, res.config.hidTerminatorKey)
    }
}
