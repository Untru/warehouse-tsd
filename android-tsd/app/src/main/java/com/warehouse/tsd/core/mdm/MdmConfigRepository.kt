package com.warehouse.tsd.core.mdm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.RestrictionsManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ScannerInputMode {
    BROADCAST,
    KEYBOARD_WEDGE,
    BOTH_AUTO,
}

enum class HidTerminatorKey {
    ENTER,
    TAB,
}

data class MdmConfig(
    val apiBaseUrl: String = "http://10.0.2.2:8080/api/v1",
    val deviceToken: String = "DEV-TSD-TOKEN-001",
    val warehouseId: String = "MAIN-WH-01",
    val scannerInputMode: ScannerInputMode = ScannerInputMode.BOTH_AUTO,
    val scannerIntentAction: String = "com.warehouse.tsd.SCAN",
    val scannerDataExtra: String = "com.symbol.datawedge.data_string",
    val scannerSymbologyExtra: String = "com.symbol.datawedge.label_type",
    val hidInterCharTimeoutMs: Long = 50L,
    val hidTerminatorKey: HidTerminatorKey = HidTerminatorKey.ENTER,
    val syncIntervalSec: Int = 30,
    val offlinePinTimeoutMin: Int = 20,
    val isManagedByMdm: Boolean = false,
)

/**
 * Читает Managed Configurations (Headwind MDM / Android Enterprise) через RestrictionsManager.
 * Если политики MDM не заданы (стенд/разработка), сохраняет и читает локальные настройки из SharedPreferences.
 */
class MdmConfigRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("tsd_local_config", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(readEffectiveConfig())
    val config: StateFlow<MdmConfig> = _config.asStateFlow()

    private val restrictionsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED) {
                _config.value = readEffectiveConfig()
            }
        }
    }

    fun startObserving() {
        val filter = IntentFilter(Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(restrictionsReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(restrictionsReceiver, filter)
        }
        _config.value = readEffectiveConfig()
    }

    fun stopObserving() {
        runCatching { context.unregisterReceiver(restrictionsReceiver) }
    }

    fun updateLocalOverride(transform: (MdmConfig) -> MdmConfig) {
        val updated = transform(_config.value)
        prefs.edit()
            .putString("api_base_url", updated.apiBaseUrl)
            .putString("device_token", updated.deviceToken)
            .putString("warehouse_id", updated.warehouseId)
            .putString("scanner_input_mode", updated.scannerInputMode.name)
            .putString("scanner_intent_action", updated.scannerIntentAction)
            .putString("scanner_data_extra", updated.scannerDataExtra)
            .apply()
        _config.value = updated
    }

    private fun readEffectiveConfig(): MdmConfig {
        val manager = context.getSystemService(Context.RESTRICTIONS_SERVICE) as? RestrictionsManager
        val bundle = manager?.applicationRestrictions
        if (bundle != null && !bundle.isEmpty) {
            val modeRaw = bundle.getString("scanner_input_mode", ScannerInputMode.BOTH_AUTO.name)
            val terminatorRaw = bundle.getString("hid_terminator_key", HidTerminatorKey.ENTER.name)
            return MdmConfig(
                apiBaseUrl = bundle.getString("api_base_url", MdmConfig().apiBaseUrl),
                deviceToken = bundle.getString("device_token", MdmConfig().deviceToken),
                warehouseId = bundle.getString("warehouse_id", MdmConfig().warehouseId),
                scannerInputMode = runCatching { ScannerInputMode.valueOf(modeRaw) }.getOrDefault(ScannerInputMode.BOTH_AUTO),
                scannerIntentAction = bundle.getString("scanner_intent_action", MdmConfig().scannerIntentAction),
                scannerDataExtra = bundle.getString("scanner_data_extra", MdmConfig().scannerDataExtra),
                scannerSymbologyExtra = bundle.getString("scanner_symbology_extra", MdmConfig().scannerSymbologyExtra),
                hidInterCharTimeoutMs = bundle.getInt("hid_inter_char_timeout_ms", 50).toLong().coerceIn(20L, 250L),
                hidTerminatorKey = runCatching { HidTerminatorKey.valueOf(terminatorRaw) }.getOrDefault(HidTerminatorKey.ENTER),
                syncIntervalSec = bundle.getInt("sync_interval_sec", 30).coerceAtLeast(10),
                offlinePinTimeoutMin = bundle.getInt("offline_pin_timeout_min", 20).coerceAtLeast(1),
                isManagedByMdm = true,
            )
        }

        val defaults = MdmConfig()
        val modeRaw = prefs.getString("scanner_input_mode", defaults.scannerInputMode.name) ?: defaults.scannerInputMode.name
        return defaults.copy(
            apiBaseUrl = prefs.getString("api_base_url", defaults.apiBaseUrl) ?: defaults.apiBaseUrl,
            deviceToken = prefs.getString("device_token", defaults.deviceToken) ?: defaults.deviceToken,
            warehouseId = prefs.getString("warehouse_id", defaults.warehouseId) ?: defaults.warehouseId,
            scannerInputMode = runCatching { ScannerInputMode.valueOf(modeRaw) }.getOrDefault(ScannerInputMode.BOTH_AUTO),
            scannerIntentAction = prefs.getString("scanner_intent_action", defaults.scannerIntentAction) ?: defaults.scannerIntentAction,
            scannerDataExtra = prefs.getString("scanner_data_extra", defaults.scannerDataExtra) ?: defaults.scannerDataExtra,
            isManagedByMdm = false,
        )
    }
}
