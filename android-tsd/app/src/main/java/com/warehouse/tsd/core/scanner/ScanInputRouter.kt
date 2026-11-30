package com.warehouse.tsd.core.scanner

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.warehouse.tsd.core.mdm.MdmConfig
import com.warehouse.tsd.core.mdm.ScannerInputMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Приёмник аппаратных Broadcast Intent от сканеров ТСД
 * (Zebra DataWedge, Honeywell, Urovo, Newland, Атол Smart).
 */
class BroadcastScannerAdapter(
    private val context: Context,
    private val onScan: (ScanEvent) -> Unit,
) {
    private var registered = false
    private var currentAction: String = ""
    private var dataExtraKey: String = ""
    private var symbologyExtraKey: String = ""

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent == null || intent.action != currentAction) return

            val rawString = intent.getStringExtra(dataExtraKey)
                ?: intent.getByteArrayExtra(dataExtraKey)?.decodeToString()
                // Распространённые запасные ключи на Urovo / Newland / Honeywell
                ?: intent.getStringExtra("barcode_string")
                ?: intent.getStringExtra("SCAN_BARCODE1")
                ?: intent.getStringExtra("data")
                ?: return

            val cleaned = rawString.trimEnd('\r', '\n')
            if (cleaned.isEmpty()) return

            val symbology = intent.getStringExtra(symbologyExtraKey)
                ?: intent.getStringExtra("barcode_type")
                ?: intent.getStringExtra("SCAN_BARCODE_TYPE_NAME")

            onScan(
                ScanEvent(
                    rawData = cleaned,
                    symbology = symbology,
                    source = ScanSource.BROADCAST_INTENT,
                )
            )
        }
    }

    fun start(action: String, dataExtra: String, symbologyExtra: String) {
        stop()
        if (action.isBlank()) return
        currentAction = action
        dataExtraKey = dataExtra
        symbologyExtraKey = symbologyExtra

        val filter = IntentFilter(action)
        // RECEIVER_EXPORTED обязателен на Android 13+, т.к. broadcast шлёт системная служба сканера
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        registered = true
    }

    fun stop() {
        if (registered) {
            runCatching { context.unregisterReceiver(receiver) }
            registered = false
        }
    }
}

/**
 * Единая точка входа для всех способов сканирования и ввода штрихкода:
 * Broadcast Intent + Keyboard Wedge/HID + ручной ввод с клавиатуры + камера ML Kit.
 */
class ScanInputRouter(
    context: Context,
    private val deduplicationGuard: DeduplicationGuard = DeduplicationGuard(),
) {
    private val _events = MutableSharedFlow<ScanEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<ScanEvent> = _events.asSharedFlow()

    private val broadcastAdapter = BroadcastScannerAdapter(context, ::emitIfAccepted)
    val keyEventAdapter = KeyEventScannerAdapter(onScan = ::emitIfAccepted)

    fun applyConfig(config: MdmConfig) {
        val enableBroadcast = config.scannerInputMode == ScannerInputMode.BROADCAST ||
            config.scannerInputMode == ScannerInputMode.BOTH_AUTO
        val enableHid = config.scannerInputMode == ScannerInputMode.KEYBOARD_WEDGE ||
            config.scannerInputMode == ScannerInputMode.BOTH_AUTO

        if (enableBroadcast) {
            broadcastAdapter.start(
                action = config.scannerIntentAction,
                dataExtra = config.scannerDataExtra,
                symbologyExtra = config.scannerSymbologyExtra,
            )
        } else {
            broadcastAdapter.stop()
        }

        keyEventAdapter.updateSettings(
            enabled = enableHid,
            terminatorKey = config.hidTerminatorKey,
            interCharTimeoutMs = config.hidInterCharTimeoutMs,
        )
    }

    fun submitManualInput(rawBarcode: String) {
        val trimmed = rawBarcode.trim()
        if (trimmed.isEmpty()) return
        emitIfAccepted(
            ScanEvent(
                rawData = trimmed,
                symbology = "MANUAL",
                source = ScanSource.MANUAL_INPUT,
            )
        )
    }

    fun submitCameraScan(rawBarcode: String, symbology: String? = null) {
        val trimmed = rawBarcode.trim()
        if (trimmed.isEmpty()) return
        emitIfAccepted(
            ScanEvent(
                rawData = trimmed,
                symbology = symbology,
                source = ScanSource.CAMERA_MLKIT,
            )
        )
    }

    fun setManualInputFocused(focused: Boolean) {
        keyEventAdapter.isManualInputActive = focused
    }

    fun release() {
        broadcastAdapter.stop()
    }

    private fun emitIfAccepted(event: ScanEvent) {
        if (deduplicationGuard.shouldAccept(event)) {
            _events.tryEmit(event)
        }
    }
}
