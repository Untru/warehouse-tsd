package com.warehouse.tsd.core.update

import org.junit.Assert.assertEquals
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
}
