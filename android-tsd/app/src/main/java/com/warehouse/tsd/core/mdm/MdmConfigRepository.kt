package com.warehouse.tsd.core.mdm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.RestrictionsManager
import android.os.Build
import android.os.Bundle
import androidx.enterprise.feedback.KeyedAppState
import androidx.enterprise.feedback.KeyedAppStatesReporter
import com.warehouse.tsd.core.diagnostics.RingLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI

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
    val httpBasicUser: String = "",
    val httpBasicPassword: String = "",
    val warehouseId: String = "MAIN-WH-01",
    val scannerInputMode: ScannerInputMode = ScannerInputMode.BOTH_AUTO,
    val scannerIntentAction: String = "com.warehouse.tsd.SCAN",
    val scannerDataExtra: String = "com.symbol.datawedge.data_string",
    val scannerSymbologyExtra: String = "com.symbol.datawedge.label_type",
    val hidInterCharTimeoutMs: Long = 50L,
    val hidTerminatorKey: HidTerminatorKey = HidTerminatorKey.ENTER,
    val syncIntervalSec: Int = 30,
    val offlinePinTimeoutMin: Int = 20,
    val appLanguage: String = "ru",
    val isManagedByMdm: Boolean = false,
)

data class MdmParseResult(
    val config: MdmConfig,
    val validationErrors: Map<String, String> = emptyMap(),
)

/**
 * Чистый валидатор/парсер Managed Configurations (без Android-зависимостей — покрыт JVM-тестами).
 * Защищает от пустых строк из форм MDM, битых URL и некорректных enum/числовых значений.
 */
object MdmConfigParser {

    fun parse(rawValues: Map<String, Any?>, defaults: MdmConfig = MdmConfig()): MdmParseResult {
        val errors = linkedMapOf<String, String>()

        fun nonBlankString(key: String, fallback: String): String {
            val raw = (rawValues[key] as? String)?.trim()
            return if (!raw.isNullOrEmpty()) raw else fallback
        }

        fun positiveInt(key: String, fallback: Int): Int {
            val v = rawValues[key]
            return when (v) {
                is Int -> v
                is Long -> v.toInt()
                is String -> v.trim().toIntOrNull() ?: fallback
                else -> fallback
            }
        }

        val rawUrl = (rawValues["api_base_url"] as? String)?.trim()
        val apiBaseUrl = if (rawUrl.isNullOrEmpty()) {
            defaults.apiBaseUrl
        } else if (isValidHttpUrl(rawUrl)) {
            rawUrl.trimEnd('/')
        } else {
            errors["api_base_url"] = "Некорректный URL '$rawUrl' (требуется http:// или https://)"
            defaults.apiBaseUrl
        }

        val rawMode = (rawValues["scanner_input_mode"] as? String)?.trim()
        val scannerMode = if (rawMode.isNullOrEmpty()) {
            defaults.scannerInputMode
        } else {
            runCatching { ScannerInputMode.valueOf(rawMode.uppercase()) }.getOrElse {
                errors["scanner_input_mode"] = "Неизвестный режим '$rawMode', применён ${defaults.scannerInputMode}"
                defaults.scannerInputMode
            }
        }

        val rawTerm = (rawValues["hid_terminator_key"] as? String)?.trim()
        val terminator = if (rawTerm.isNullOrEmpty()) {
            defaults.hidTerminatorKey
        } else {
            runCatching { HidTerminatorKey.valueOf(rawTerm.uppercase()) }.getOrElse {
                errors["hid_terminator_key"] = "Неизвестный терминатор '$rawTerm', применён ${defaults.hidTerminatorKey}"
                defaults.hidTerminatorKey
            }
        }

        val hidTimeout = positiveInt("hid_inter_char_timeout_ms", defaults.hidInterCharTimeoutMs.toInt())
            .toLong()
            .coerceIn(20L, 250L)
        val syncInterval = positiveInt("sync_interval_sec", defaults.syncIntervalSec).coerceAtLeast(10)
        val pinTimeout = positiveInt("offline_pin_timeout_min", defaults.offlinePinTimeoutMin).coerceAtLeast(1)

        val cfg = MdmConfig(
            apiBaseUrl = apiBaseUrl,
            deviceToken = nonBlankString("device_token", defaults.deviceToken),
            httpBasicUser = (rawValues["http_basic_user"] as? String)?.trim() ?: defaults.httpBasicUser,
            httpBasicPassword = (rawValues["http_basic_password"] as? String) ?: defaults.httpBasicPassword,
            warehouseId = nonBlankString("warehouse_id", defaults.warehouseId),
            scannerInputMode = scannerMode,
            scannerIntentAction = nonBlankString("scanner_intent_action", defaults.scannerIntentAction),
            scannerDataExtra = nonBlankString("scanner_data_extra", defaults.scannerDataExtra),
            scannerSymbologyExtra = nonBlankString("scanner_symbology_extra", defaults.scannerSymbologyExtra),
            hidInterCharTimeoutMs = hidTimeout,
            hidTerminatorKey = terminator,
            syncIntervalSec = syncInterval,
            offlinePinTimeoutMin = pinTimeout,
            appLanguage = nonBlankString("app_language", defaults.appLanguage).lowercase(),
            isManagedByMdm = true,
        )
        return MdmParseResult(config = cfg, validationErrors = errors)
    }

    internal fun isValidHttpUrl(raw: String): Boolean {
        return runCatching {
            val uri = URI(raw)
            val scheme = uri.scheme?.lowercase()
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }
}

/**
 * Читает Managed Configurations (Headwind MDM / Android Enterprise) через RestrictionsManager,
 * отслеживает горячие обновления (ACTION_APPLICATION_RESTRICTIONS_CHANGED)
 * и отправляет обратную связь о статусе применения в MDM (KeyedAppStatesReporter).
 */
class MdmConfigRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("tsd_local_config", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(readAndReportEffectiveConfig())
    val config: StateFlow<MdmConfig> = _config.asStateFlow()

    private val restrictionsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_APPLICATION_RESTRICTIONS_CHANGED) {
                _config.value = readAndReportEffectiveConfig()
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
        _config.value = readAndReportEffectiveConfig()
    }

    fun stopObserving() {
        runCatching { context.unregisterReceiver(restrictionsReceiver) }
    }

    fun updateLocalOverride(transform: (MdmConfig) -> MdmConfig) {
        val updated = transform(_config.value)
        prefs.edit()
            .putString("api_base_url", updated.apiBaseUrl)
            .putString("device_token", updated.deviceToken)
            .putString("http_basic_user", updated.httpBasicUser)
            .putString("http_basic_password", updated.httpBasicPassword)
            .putString("warehouse_id", updated.warehouseId)
            .putString("scanner_input_mode", updated.scannerInputMode.name)
            .putString("scanner_intent_action", updated.scannerIntentAction)
            .putString("scanner_data_extra", updated.scannerDataExtra)
            .putString("app_language", updated.appLanguage)
            .apply()
        _config.value = updated
    }

    fun updateAppLanguage(languageCode: String) {
        val normalized = languageCode.trim().lowercase().ifBlank { "ru" }
        prefs.edit().putString("app_language", normalized).apply()
        _config.value = _config.value.copy(appLanguage = normalized)
    }

    private fun readAndReportEffectiveConfig(): MdmConfig {
        val savedLocalLang = prefs.getString("app_language", null)?.takeIf { it.isNotBlank() }
        val manager = context.getSystemService(Context.RESTRICTIONS_SERVICE) as? RestrictionsManager
        val bundle = manager?.applicationRestrictions
        if (bundle != null && !bundle.isEmpty) {
            val parsed = MdmConfigParser.parse(bundleToMap(bundle))
            reportEnterpriseFeedback(parsed)
            return if (savedLocalLang != null) parsed.config.copy(appLanguage = savedLocalLang) else parsed.config
        }

        val defaults = MdmConfig()
        val modeRaw = prefs.getString("scanner_input_mode", defaults.scannerInputMode.name) ?: defaults.scannerInputMode.name
        return defaults.copy(
            apiBaseUrl = prefs.getString("api_base_url", defaults.apiBaseUrl)?.takeIf { it.isNotBlank() } ?: defaults.apiBaseUrl,
            deviceToken = prefs.getString("device_token", defaults.deviceToken)?.takeIf { it.isNotBlank() } ?: defaults.deviceToken,
            httpBasicUser = prefs.getString("http_basic_user", defaults.httpBasicUser) ?: defaults.httpBasicUser,
            httpBasicPassword = prefs.getString("http_basic_password", defaults.httpBasicPassword) ?: defaults.httpBasicPassword,
            warehouseId = prefs.getString("warehouse_id", defaults.warehouseId)?.takeIf { it.isNotBlank() } ?: defaults.warehouseId,
            scannerInputMode = runCatching { ScannerInputMode.valueOf(modeRaw) }.getOrDefault(defaults.scannerInputMode),
            scannerIntentAction = prefs.getString("scanner_intent_action", defaults.scannerIntentAction)?.takeIf { it.isNotBlank() }
                ?: defaults.scannerIntentAction,
            scannerDataExtra = prefs.getString("scanner_data_extra", defaults.scannerDataExtra)?.takeIf { it.isNotBlank() }
                ?: defaults.scannerDataExtra,
            appLanguage = savedLocalLang ?: defaults.appLanguage,
            isManagedByMdm = false,
        )
    }

    @Suppress("DEPRECATION")
    private fun bundleToMap(bundle: Bundle): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        for (k in bundle.keySet()) {
            out[k] = bundle.get(k)
        }
        return out
    }

    /**
     * Отправляет keyed app states обратно в MDM-консоль (Android Enterprise App Feedback).
     */
    private fun reportEnterpriseFeedback(result: MdmParseResult) {
        val cfg = result.config
        val errs = result.validationErrors
        runCatching {
            val states = mutableListOf<KeyedAppState>()

            val urlErr = errs["api_base_url"]
            states += KeyedAppState.builder()
                .setKey("api_base_url")
                .setSeverity(if (urlErr == null) KeyedAppState.SEVERITY_INFO else KeyedAppState.SEVERITY_ERROR)
                .setMessage(urlErr ?: "Applied: ${cfg.apiBaseUrl}")
                .setData(cfg.apiBaseUrl)
                .build()

            states += KeyedAppState.builder()
                .setKey("warehouse_id")
                .setSeverity(KeyedAppState.SEVERITY_INFO)
                .setMessage("Applied warehouse: ${cfg.warehouseId}")
                .setData(cfg.warehouseId)
                .build()

            val scanErr = errs["scanner_input_mode"] ?: errs["hid_terminator_key"]
            states += KeyedAppState.builder()
                .setKey("scanner_config")
                .setSeverity(if (scanErr == null) KeyedAppState.SEVERITY_INFO else KeyedAppState.SEVERITY_ERROR)
                .setMessage(scanErr ?: "Mode=${cfg.scannerInputMode}, action=${cfg.scannerIntentAction}, hid=${cfg.hidInterCharTimeoutMs}ms")
                .setData(cfg.scannerInputMode.name)
                .build()

            states += KeyedAppState.builder()
                .setKey("sync_and_security")
                .setSeverity(KeyedAppState.SEVERITY_INFO)
                .setMessage("syncInterval=${cfg.syncIntervalSec}s, idleLock=${cfg.offlinePinTimeoutMin}m")
                .setData("${cfg.syncIntervalSec}:${cfg.offlinePinTimeoutMin}")
                .build()

            val reporter = KeyedAppStatesReporter.create(context.applicationContext)
            if (errs.isNotEmpty()) {
                reporter.setStatesImmediate(states, null)
            } else {
                reporter.setStates(states, null)
            }
            RingLogger.log("MDM", "Feedback sent (${states.size} states, errors=${errs.size})")
        }
    }
}
