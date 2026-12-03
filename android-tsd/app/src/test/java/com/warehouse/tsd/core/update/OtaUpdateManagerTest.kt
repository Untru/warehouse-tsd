package com.warehouse.tsd.core.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OtaUpdateManagerTest {

    @Test
    fun `resolves relative downloadUrl against apiBaseUrl origin`() {
        assertEquals(
            "http://192.168.1.81:8080/api/v1/app/download",
            OtaUpdateManager.resolveDownloadUrl("http://192.168.1.81:8080/api/v1", "/api/v1/app/download"),
        )
        assertEquals(
            "https://tsd.company.ro/api/v1/app/download",
            OtaUpdateManager.resolveDownloadUrl("https://tsd.company.ro/api/v1/", "/api/v1/app/download"),
        )
        assertEquals(
            "https://cdn.example.com/app.apk",
            OtaUpdateManager.resolveDownloadUrl("http://192.168.1.81:8080/api/v1", "https://cdn.example.com/app.apk"),
        )
    }

    @Test
    fun `resolves download inside configured 1C publication`() {
        val base = "https://tsd.example.com/warehouse/hs/tsd/v1"
        assertEquals(
            "$base/app/download?versionCode=27",
            OtaUpdateManager.resolveDirectDownloadUrl(base, "app/download?versionCode=27").toString(),
        )
        assertThrows(IllegalArgumentException::class.java) {
            OtaUpdateManager.resolveDirectDownloadUrl(base, "../app/download")
        }
        assertThrows(IllegalArgumentException::class.java) {
            OtaUpdateManager.resolveDirectDownloadUrl(base, "https://other.example.com/app.apk")
        }
    }
}
