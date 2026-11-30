package com.warehouse.tsd.core.scanner

enum class ScanSource {
    BROADCAST_INTENT,
    KEYBOARD_WEDGE,
    MANUAL_INPUT,
    CAMERA_MLKIT,
}

data class ScanEvent(
    val rawData: String,
    val symbology: String? = null,
    val source: ScanSource,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Защищает от двойного срабатывания одного физического скана, когда на ТСД
 * одновременно включены Broadcast Intent и Keyboard Wedge (эмуляция клавиатуры).
 *
 * Повторный скан того же товара тем же источником (или позже окна windowMs) пропускается.
 */
class DeduplicationGuard(
    private val windowMs: Long = 220L,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private var lastRawData: String? = null
    private var lastSource: ScanSource? = null
    private var lastTimestampMs: Long = 0L

    @Synchronized
    fun shouldAccept(event: ScanEvent): Boolean {
        val now = if (event.timestampMs > 0L) event.timestampMs else clock()
        val normalized = event.rawData.trim()
        if (normalized.isEmpty()) return false

        // Ручной ввод всегда принимается явно
        if (event.source == ScanSource.MANUAL_INPUT) {
            record(normalized, event.source, now)
            return true
        }

        val isCrossHardwareChannel =
            (lastSource == ScanSource.BROADCAST_INTENT && event.source == ScanSource.KEYBOARD_WEDGE) ||
                (lastSource == ScanSource.KEYBOARD_WEDGE && event.source == ScanSource.BROADCAST_INTENT)

        if (isCrossHardwareChannel && normalized == lastRawData && (now - lastTimestampMs) <= windowMs) {
            return false
        }

        record(normalized, event.source, now)
        return true
    }

    private fun record(data: String, source: ScanSource, timestampMs: Long) {
        lastRawData = data
        lastSource = source
        lastTimestampMs = timestampMs
    }
}
