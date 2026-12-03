package com.warehouse.tsd.core.network

import com.warehouse.tsd.core.mdm.MdmConfig
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalInstallationsTest {
    @Test
    fun installationHeadersAreScopedToPublicationAndOrigin() {
        val base = requireNotNull(canonicalTerminalUrl("http://warehouse:8080/qa/hs/tsd/v1"))
        assertTrue(terminalRequestMatches(base, "http://warehouse:8080/qa/hs/tsd/v1/terminal/sync/page".toHttpUrl()))
        assertFalse(terminalRequestMatches(base, "http://warehouse:8080/qa/hs/tsd/v10/terminal/sync/page".toHttpUrl()))
        assertFalse(terminalRequestMatches(base, "http://warehouse:8080/prod/hs/tsd/v1/ping".toHttpUrl()))
        assertFalse(terminalRequestMatches(base, "http://other:8080/qa/hs/tsd/v1/ping".toHttpUrl()))
        assertFalse(terminalRequestMatches(base, "https://warehouse:8080/qa/hs/tsd/v1/ping".toHttpUrl()))
        assertFalse(MdmConfig().isDirectTerminalEndpoint())
        assertTrue(MdmConfig(apiBaseUrl = base.toString()).isDirectTerminalEndpoint())
    }

    @Test
    fun cacheContextSeparatesBaseInstallationAndOperator() {
        val base = requireNotNull(canonicalTerminalUrl("http://warehouse/qa/hs/tsd/v1"))
        val equivalent = requireNotNull(canonicalTerminalUrl(" http://WAREHOUSE/qa/hs/tsd/v1/ "))
        val original = terminalContextId(base, "install-a", "operator-a")
        assertEquals(original, terminalContextId(equivalent, "install-a", "operator-a"))
        assertNotEquals(original, terminalContextId(base, "install-b", "operator-a"))
        assertNotEquals(original, terminalContextId(base, "install-a", "operator-b"))
        assertNotEquals(original, terminalContextId(base.resolve("/prod/hs/tsd/v1/")!!, "install-a", "operator-a"))
    }

    @Test
    fun terminalRequestStillCarriesTheInstallationIdAndKey() {
        val installation = TerminalInstallation("test-installation", "test-key")
        val client = OkHttpClient.Builder()
            .addInterceptor(terminalIdentityInterceptor { installation })
            .addInterceptor { chain ->
                val request = chain.request()
                assertEquals(installation.id, request.header(TSD_INSTALL_HEADER))
                assertEquals(installation.key, request.header(TSD_KEY_HEADER))
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("".toResponseBody())
                    .build()
            }
            .build()
        val request = Request.Builder().url("https://warehouse/qa/hs/tsd/v1/ping").build()

        client.newCall(request).execute().use { response -> assertTrue(response.isSuccessful) }
    }
}
