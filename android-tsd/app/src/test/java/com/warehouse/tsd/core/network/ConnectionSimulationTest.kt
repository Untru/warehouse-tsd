package com.warehouse.tsd.core.network

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ConnectionSimulationTest {
    @Test
    fun disconnectInterruptsOpenBodyAndBlocksNewCallsUntilReconnect() {
        val finishStream = CountDownLatch(1)
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val receivedPaths = CompletableFuture.supplyAsync {
            listOf("/stream", "/next").map { expected ->
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val reader = socket.getInputStream().bufferedReader()
                    val path = reader.readLine().split(" ")[1]
                    while (!reader.readLine().isNullOrEmpty()) {
                        // Consume the remaining request headers.
                    }
                    val output = socket.getOutputStream()
                    output.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nA".toByteArray())
                    output.flush()
                    if (expected == "/stream") {
                        finishStream.await(10, TimeUnit.SECONDS)
                    } else {
                        output.write(66)
                    }
                    path
                }
            }
        }
        val url = "http://127.0.0.1:${server.localPort}"
        val stream = ConnectionSimulation.newClientBuilder().build()
            .newCall(Request.Builder().url("$url/stream").build())
        val api = ConnectionSimulation.newClientBuilder().build()
        val request = Request.Builder().url("$url/next").build()
        try {
            stream.execute().use { response ->
                val body = checkNotNull(response.body).byteStream()
                assertEquals(65, body.read())
                ConnectionSimulation.updateTransport(true)
                assertTrue(stream.isCanceled())
                assertThrows(IOException::class.java) { body.read() }
                assertThrows(SimulatedConnectionLoss::class.java) { api.newCall(request).execute().close() }
            }
            finishStream.countDown()
            ConnectionSimulation.updateTransport(false)
            api.newCall(request).execute().use { assertEquals("AB", it.body?.string()) }
            assertEquals(listOf("/stream", "/next"), receivedPaths.get(5, TimeUnit.SECONDS))
        } finally {
            finishStream.countDown()
            ConnectionSimulation.updateTransport(false)
            server.close()
        }
    }
}
