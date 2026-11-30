package com.warehouse.tsd.core.network

import com.warehouse.tsd.core.diagnostics.RingLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Потоковый SSE-клиент (Server-Sent Events) к Warehouse BFF (/api/v1/events/stream).
 * Автоматически переподключается при обрыве Wi-Fi на складе и уведомляет ViewModel
 * об обновлениях совместной приёмки от других кладовщиков или из 1С.
 */
class SseEventStream {

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // бесконечное чтение для SSE-потока
        .build()

    fun observeEvents(baseUrlProvider: () -> String): Flow<String> = flow {
        var backoffMs = 2_000L
        while (currentCoroutineContext().isActive) {
            val base = baseUrlProvider().trimEnd('/')
            val url = "$base/events/stream"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "text/event-stream")
                .build()

            try {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        RingLogger.log("SSE", "HTTP ${resp.code} from $url")
                        delay(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                        return@use
                    }
                    backoffMs = 2_000L
                    RingLogger.log("SSE", "Connected to $url")
                    val source = resp.body?.source() ?: return@use
                    var currentEvent = "message"
                    while (currentCoroutineContext().isActive && !source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                            line.startsWith("data:") -> {
                                if (currentEvent != "connected") {
                                    emit(currentEvent)
                                }
                            }
                            line.isEmpty() -> currentEvent = "message"
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                RingLogger.log("SSE", "Disconnected (${e.javaClass.simpleName}): retry in ${backoffMs}ms")
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
    }.flowOn(Dispatchers.IO)
}
