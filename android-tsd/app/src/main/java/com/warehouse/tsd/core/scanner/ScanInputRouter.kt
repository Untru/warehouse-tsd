package com.warehouse.tsd.core.scanner

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import com.warehouse.tsd.core.diagnostics.RingLogger
import com.warehouse.tsd.core.mdm.MdmConfig
import com.warehouse.tsd.core.mdm.ScannerInputMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Приёмник аппаратных Broadcast Intent от сканеров ТСД
 * (Urovo DT40/DT50/RT40, Zebra DataWedge, Honeywell, Newland, Атол Smart, Chainway).
 *
 * Регистрирует одновременно настроенный action (из MDM/настроек) и стандартные
 * заводские интенты промышленных ТСД, чтобы сканер работал «из коробки».
 */
class BroadcastScannerAdapter(
    private val context: Context,
    private val onScan: (ScanEvent) -> Unit,
) {
    private var registered = false
    private var registeredActions: Set<String> = emptySet()
    private var dataExtraKey: String = ""
    private var symbologyExtraKey: String = ""

    companion object {
        private const val TAG = "TsdScanner"

        /**
         * Стандартные Broadcast Intent Actions популярных ТСД:
         * - Urovo (Android 9/10/11/13): android.intent.ACTION_DECODE_DATA, scan.rcv.message, com.ubx.datawedge.SCAN
         * - Zebra DataWedge: com.symbol.datawedge.api.RESULT_ACTION
         * - Honeywell: com.honeywell.decode.intent.action.EDIT_DATA
         * - Newland: nlscan.action.SCANNER_RESULT
         * - Атол Smart / Chainway / PointMobile: com.android.server.scannerservice.broadcast,
         *   com.xcheng.scanner.action.BARCODE_DECODING_BROADCAST
         */
        val KNOWN_VENDOR_ACTIONS: List<String> = listOf(
            "com.warehouse.tsd.SCAN",
            "android.intent.ACTION_DECODE_DATA",
            "scan.rcv.message",
            "com.ubx.datawedge.SCAN",
            "com.symbol.datawedge.api.RESULT_ACTION",
            "com.honeywell.decode.intent.action.EDIT_DATA",
            "nlscan.action.SCANNER_RESULT",
            "com.android.server.scannerservice.broadcast",
            "com.xcheng.scanner.action.BARCODE_DECODING_BROADCAST",
        )

        private val FALLBACK_STRING_EXTRAS = listOf(
            "barcode_string",                 // Urovo DT40 / DT50 / RT40 (стандарт)
            "com.symbol.datawedge.data_string", // Zebra DataWedge
            "SCAN_BARCODE1",                  // Newland
            "data",                           // Honeywell / общий
            "scannerdata",                    // Chainway / Атол
            "value",                          // CipherLab / общий
            "EXTRA_BARCODE_DECODING_DATA",    // Атол Smart
            "barcode",                        // иногда строка на некоторых прошивках
        )

        private val FALLBACK_BYTE_EXTRAS = listOf(
            "barcode",                        // Urovo raw byte[] (с длиной в extra "length")
            "barocode",                       // Историческая опечатка в старых прошивках Urovo
            "com.symbol.datawedge.decode_data",
        )

        internal fun extractBarcodeString(intent: Intent, primaryKey: String): String? {
            if (primaryKey.isNotBlank()) {
                intent.getStringExtra(primaryKey)?.takeIf { it.isNotEmpty() }?.let { return it }
                intent.getByteArrayExtra(primaryKey)?.let { bytes ->
                    val len = intent.getIntExtra("length", bytes.size).coerceIn(0, bytes.size)
                    if (len > 0) return String(bytes, 0, len, Charsets.UTF_8)
                }
            }
            for (key in FALLBACK_STRING_EXTRAS) {
                intent.getStringExtra(key)?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            for (key in FALLBACK_BYTE_EXTRAS) {
                intent.getByteArrayExtra(key)?.let { bytes ->
                    val len = intent.getIntExtra("length", bytes.size).coerceIn(0, bytes.size)
                    if (len > 0) return String(bytes, 0, len, Charsets.UTF_8)
                }
            }
            return null
        }

        internal fun extractSymbology(intent: Intent, primaryKey: String): String? {
            if (primaryKey.isNotBlank()) {
                intent.getStringExtra(primaryKey)?.takeIf { it.isNotBlank() }?.let { return it }
            }
            return intent.getStringExtra("barcode_type")
                ?: intent.getStringExtra("SCAN_BARCODE_TYPE_NAME")
                ?: intent.getStringExtra("com.symbol.datawedge.label_type")
                ?: intent.getStringExtra("codeId")
                ?: intent.extras?.get("barcodeType")?.toString()
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action !in registeredActions) return

            val keys = intent.extras?.keySet()?.joinToString(",") ?: "none"
            val rawString = extractBarcodeString(intent, dataExtraKey)
            if (rawString.isNullOrEmpty()) {
                RingLogger.log("SCAN", "Broadcast $action без данных (keys=$keys)")
                Log.w(TAG, "Broadcast $action had no barcode extra (keys=$keys)")
                return
            }

            val cleaned = rawString.trimEnd('\r', '\n')
            if (cleaned.isEmpty()) return

            val symbology = extractSymbology(intent, symbologyExtraKey)
            RingLogger.log("SCAN", "Intent $action -> '$cleaned' (sym=${symbology ?: "-"}, keys=$keys)")
            Log.d(TAG, "Received scan via $action: '$cleaned' (sym=$symbology)")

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
        val actions = linkedSetOf<String>()
        if (action.isNotBlank()) {
            // Поддерживаем также список через запятую/точку с запятой
            action.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { actions += it }
        }
        actions.addAll(KNOWN_VENDOR_ACTIONS)

        registeredActions = actions
        dataExtraKey = dataExtra.trim()
        symbologyExtraKey = symbologyExtra.trim()

        val filter = IntentFilter().apply {
            actions.forEach { addAction(it) }
        }
        // RECEIVER_EXPORTED обязателен на Android 13+, т.к. broadcast шлёт системная служба сканера
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        registered = true
        RingLogger.log("SCAN", "Broadcast listener активен (${actions.size} actions, primary=$action, extra=$dataExtraKey)")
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
