package com.warehouse.tsd.core.network

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

internal class SimulatedConnectionLoss : IOException("Simulated connection loss")

object ConnectionSimulation {
    private const val PREFS = "connection_simulation"
    private const val OFFLINE = "offline"
    private val simulatedOffline = MutableStateFlow(false)
    val offline = simulatedOffline.asStateFlow()

    // OkHttp may return headers before an SSE stream or an APK download has finished.
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val client = OkHttpClient.Builder()
        .eventListener(object : EventListener() {
            override fun callStart(call: Call) {
                activeCalls.add(call)
                if (simulatedOffline.value) call.cancel()
            }

            override fun callEnd(call: Call) {
                activeCalls.remove(call)
            }

            override fun callFailed(call: Call, ioe: IOException) {
                activeCalls.remove(call)
            }
        })
        .addInterceptor { chain ->
            if (simulatedOffline.value) throw SimulatedConnectionLoss()
            chain.proceed(chain.request())
        }
        .build()

    fun newClientBuilder(): OkHttpClient.Builder = client.newBuilder()

    fun restore(context: Context) {
        updateTransport(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(OFFLINE, false))
    }

    fun setOffline(context: Context, enabled: Boolean) {
        updateTransport(enabled)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(OFFLINE, enabled).apply()
    }

    internal fun updateTransport(enabled: Boolean) {
        simulatedOffline.value = enabled
        if (enabled) activeCalls.forEach { it.cancel() }
    }
}
