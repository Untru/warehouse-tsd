package com.warehouse.tsd.core.scanner

import android.view.KeyEvent
import com.warehouse.tsd.core.mdm.HidTerminatorKey

/**
 * Чистая state-machine для распознавания ввода от аппаратного клавиатурного сканера
 * (Keyboard Wedge / Bluetooth HID) по скорости поступления символов и терминатору (Enter/Tab).
 *
 * Не привязана к Android View/TextField, поэтому тестируется обычными JVM unit-тестами.
 */
class KeyEventScannerBuffer(
    private val minLength: Int = 3,
    private val interCharTimeoutMs: Long = 60L,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val buffer = StringBuilder()
    private var lastCharTimeMs: Long = 0L

    fun onChar(ch: Char, nowMs: Long = clock()) {
        if (buffer.isNotEmpty() && (nowMs - lastCharTimeMs) > interCharTimeoutMs) {
            buffer.clear()
        }
        buffer.append(ch)
        lastCharTimeMs = nowMs
    }

    fun onTerminator(nowMs: Long = clock()): String? {
        val result = if (buffer.length >= minLength && (nowMs - lastCharTimeMs) <= interCharTimeoutMs * 2) {
            buffer.toString().trim()
        } else {
            null
        }
        buffer.clear()
        lastCharTimeMs = 0L
        return result?.takeIf { it.length >= minLength }
    }

    fun clear() {
        buffer.clear()
        lastCharTimeMs = 0L
    }
}

/**
 * Адаптер перехвата KeyEvent на уровне Activity.dispatchKeyEvent.
 * Работает без необходимости держать фокус в каком-либо TextField.
 * Если открыт ручной ввод (isManualInputActive = true), события передаются стандартно в Compose.
 */
class KeyEventScannerAdapter(
    private val onScan: (ScanEvent) -> Unit,
    private var enabled: Boolean = true,
    private var terminatorKey: HidTerminatorKey = HidTerminatorKey.ENTER,
    interCharTimeoutMs: Long = 60L,
) {
    private var buffer = KeyEventScannerBuffer(interCharTimeoutMs = interCharTimeoutMs)

    @Volatile
    var isManualInputActive: Boolean = false

    fun updateSettings(enabled: Boolean, terminatorKey: HidTerminatorKey, interCharTimeoutMs: Long) {
        this.enabled = enabled
        this.terminatorKey = terminatorKey
        this.buffer = KeyEventScannerBuffer(interCharTimeoutMs = interCharTimeoutMs)
    }

    /**
     * @return true, если событие перехвачено как часть аппаратного HID-скана.
     */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!enabled || isManualInputActive) return false
        if (event.action != KeyEvent.ACTION_DOWN) return false

        val isTerminator = when (terminatorKey) {
            HidTerminatorKey.ENTER -> event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
            HidTerminatorKey.TAB -> event.keyCode == KeyEvent.KEYCODE_TAB
        }

        if (isTerminator) {
            val barcode = buffer.onTerminator()
            if (barcode != null) {
                onScan(
                    ScanEvent(
                        rawData = barcode,
                        symbology = null,
                        source = ScanSource.KEYBOARD_WEDGE,
                    )
                )
                return true
            }
            return false
        }

        // Игнорируем модификаторы и системные кнопки (громкость, Back, Home)
        if (event.isSystem || event.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || event.keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT) {
            return false
        }

        val unicodeChar = event.unicodeChar
        if (unicodeChar > 0) {
            val ch = unicodeChar.toChar()
            // Пассивно накапливаем символы, НЕ блокируя передачу в TextField (для физической клавиатуры ПК/ТСД)
            if (!ch.isISOControl() || ch == '\u001D') {
                buffer.onChar(ch)
            }
        }
        return false
    }
}
