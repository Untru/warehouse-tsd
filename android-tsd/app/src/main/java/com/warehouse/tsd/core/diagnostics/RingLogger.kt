package com.warehouse.tsd.core.diagnostics

import android.util.Log
import java.time.Instant
import java.util.ArrayDeque

/**
 * Кольцевой буфер диагностических логов ТСД (последние 250 событий).
 * Дублируется в Android Logcat (тег WarehouseTsd), отображается прямо на экране ТСД
 * и отправляется в Warehouse BFF по кнопке «Логи».
 */
object RingLogger {
    private const val MAX_LINES = 250
    private val buffer = ArrayDeque<String>(MAX_LINES)

    @Synchronized
    fun log(tag: String, message: String) {
        if (buffer.size >= MAX_LINES) {
            buffer.removeFirst()
        }
        val ts = Instant.now().toString().substringAfter('T').substringBefore('.')
        buffer.addLast("$ts [$tag] $message")
        // runCatching защищает JVM unit-тесты, где android.util.Log не замокан
        runCatching { Log.i("WarehouseTsd", "[$tag] $message") }
    }

    @Synchronized
    fun recentLines(limit: Int = 120): List<String> = buffer.toList().takeLast(limit).reversed()

    @Synchronized
    fun exportText(): String = buffer.joinToString("\n")
}
