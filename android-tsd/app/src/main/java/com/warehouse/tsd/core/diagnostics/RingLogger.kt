package com.warehouse.tsd.core.diagnostics

import java.time.Instant
import java.util.ArrayDeque

/**
 * Кольцевой буфер диагностических логов ТСД (последние 250 событий).
 * Отправляется в Warehouse BFF по кнопке «Логи» для быстрого разбора полевых проблем на складе.
 */
object RingLogger {
    private const val MAX_LINES = 250
    private val buffer = ArrayDeque<String>(MAX_LINES)

    @Synchronized
    fun log(tag: String, message: String) {
        if (buffer.size >= MAX_LINES) {
            buffer.removeFirst()
        }
        buffer.addLast("${Instant.now()} [$tag] $message")
    }

    @Synchronized
    fun exportText(): String = buffer.joinToString("\n")
}
