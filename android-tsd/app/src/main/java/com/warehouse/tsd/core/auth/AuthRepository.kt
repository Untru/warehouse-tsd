package com.warehouse.tsd.core.auth

import android.content.Context
import com.warehouse.tsd.core.database.DocumentEntity
import com.warehouse.tsd.core.database.OperatorEntity
import com.warehouse.tsd.core.database.WarehouseDao
import com.warehouse.tsd.core.mdm.MdmConfigRepository
import com.warehouse.tsd.core.network.BadgeLoginRequestDto
import com.warehouse.tsd.core.network.BffClientFactory
import com.warehouse.tsd.core.network.ConnectionSimulation
import com.warehouse.tsd.core.network.OperatorAccessRule
import com.warehouse.tsd.core.network.OperatorAccessSnapshot
import com.warehouse.tsd.core.network.SimulatedConnectionLoss
import com.warehouse.tsd.core.network.TerminalInstallations
import com.warehouse.tsd.core.network.canonicalTerminalUrl
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import retrofit2.HttpException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest

data class OperatorSession(
    val operatorId: String,
    val displayName: String,
    val role: String,
    val accessToken: String?,
    val refreshToken: String?,
    val isOfflineLogin: Boolean = false,
    val allowedWarehouses: List<String> = emptyList(),
    val allowedOrganizations: List<String> = emptyList(),
    val allowedDocTypes: List<String> = emptyList(),
    val accessRules: List<OperatorAccessRule>? = null,
    val connectionBase: String = "",
) {
    /**
     * Проверяет права текущего сотрудника на документ (склад, организация, тип операции и персональное назначение).
     * Новые серверы передают группы прав. Для прежнего протокола сохраняются плоские фильтры.
     */
    fun canAccessDocument(doc: DocumentEntity): Boolean {
        if (role == "ADMIN") return true
        if (!doc.assignedOperatorId.isNullOrBlank() && doc.assignedOperatorId != operatorId && role != "SHIFT_LEAD") {
            return false
        }
        accessRules?.let { rules ->
            return rules.any { it.allows(doc.docType, doc.warehouseId, doc.organizationId) }
        }
        if (allowedWarehouses.isNotEmpty() && doc.warehouseId.isNotBlank() && doc.warehouseId !in allowedWarehouses) {
            return false
        }
        if (allowedOrganizations.isNotEmpty() && !doc.organizationId.isNullOrBlank() && doc.organizationId !in allowedOrganizations) {
            return false
        }
        if (allowedDocTypes.isNotEmpty() && doc.docType.isNotBlank() && doc.docType !in allowedDocTypes) {
            return false
        }
        return true
    }

    fun canAccessFreeOps(warehouse: String): Boolean {
        if (role == "ADMIN") return true
        accessRules?.let { rules -> return rules.any { it.allows("FREE_OPS", warehouse, null) } }
        if (allowedDocTypes.isEmpty()) return true
        return "FREE_OPS" in allowedDocTypes || "INVENTORY" in allowedDocTypes
    }
}

sealed class LoginResult {
    data class Success(val session: OperatorSession) : LoginResult()
    data class Failure(val message: String) : LoginResult()
    data object BlockedBySimulation : LoginResult()
}

/**
 * Авторизация оператора по бейджу + PIN:
 * 1) Онлайн через BFF (/api/v1/auth/badge-login -> JWT),
 * 2) При отсутствии сети — оффлайн-проверка по синхронизированной таблице operators в Room.
 */
class AuthRepository(
    context: Context,
    private val dao: WarehouseDao,
    private val mdmRepo: MdmConfigRepository,
    private val installations: TerminalInstallations,
    private val deviceId: String = "ANDROID-TSD-01",
) {
    private val prefs = context.getSharedPreferences(SESSION_PREFS, Context.MODE_PRIVATE)
    private val badgeHistory = context.getSharedPreferences("tsd_badge_history", Context.MODE_PRIVATE)
    private val initialBase = endpoint(mdmRepo.config.value.apiBaseUrl)
    private val migration = context.getSharedPreferences("tsd_auth_migration", Context.MODE_PRIVATE)
    private val _session = MutableStateFlow(loadSavedSession())
    val legacyQueueBase = migration.getString("base", null) ?: initialBase
    init {
        if (!migration.contains("base")) {
            migration.edit().putString("base", legacyQueueBase).apply()
        }
    }
    val session: StateFlow<OperatorSession?> = _session.asStateFlow()

    fun lastSuccessfulBadge(apiBaseUrl: String): String? =
        badgeHistory.getString(endpoint(apiBaseUrl), null)

    suspend fun login(badgeCode: String, pin: String): LoginResult {
        val badge = badgeCode.trim()
        val pinClean = pin.trim()
        if (badge.isEmpty() || pinClean.length < 4) {
            return LoginResult.Failure("Введите код бейджа и PIN (от 4 цифр)")
        }

        val cfg = mdmRepo.config.value
        val api = BffClientFactory.create(
            baseUrl = cfg.apiBaseUrl,
            deviceTokenProvider = { cfg.deviceToken },
            accessTokenProvider = { null },
            basicUserProvider = { cfg.httpBasicUser },
            basicPasswordProvider = { cfg.httpBasicPassword },
            terminalIdentity = { installations.requestIdentity(cfg, it) },
        )

        val base = endpoint(cfg.apiBaseUrl)
        val badgeHash = sha256Hex(badge)
        val expectedPinDigest = sha256Hex("offline-pin-v1:$badge:$pinClean")

        return try {
            if (ConnectionSimulation.offline.value) throw SimulatedConnectionLoss()
            val installation = installations.negotiate(cfg, api)
            val response = api.badgeLogin(
                BadgeLoginRequestDto(badgeCode = badge, pin = pinClean, deviceId = installation?.id ?: deviceId)
            )
            val newSession = OperatorSession(
                operatorId = response.operator.operatorId,
                displayName = response.operator.displayName,
                role = response.operator.role,
                accessToken = response.accessToken,
                refreshToken = response.refreshToken,
                isOfflineLogin = false,
                allowedWarehouses = response.operator.allowedWarehouses,
                allowedOrganizations = response.operator.allowedOrganizations,
                allowedDocTypes = response.operator.allowedDocTypes,
                accessRules = response.operator.accessRules,
                connectionBase = base,
            )
            if (endpoint(mdmRepo.config.value.apiBaseUrl) != base) {
                return LoginResult.Failure("Адрес сервера изменился. Войдите ещё раз.")
            }
            if (installation != null) {
                dao.upsertOperators(listOf(OperatorEntity(
                    operatorId = newSession.operatorId,
                    displayName = newSession.displayName,
                    role = newSession.role,
                    badgeSha256 = badgeHash,
                    pinArgon2Hash = expectedPinDigest,
                    allowedWarehousesCsv = newSession.allowedWarehouses.joinToString(","),
                    allowedOrganizationsCsv = newSession.allowedOrganizations.joinToString(","),
                    allowedDocTypesCsv = newSession.allowedDocTypes.joinToString(","),
                    accessRulesJson = newSession.accessRules?.let { BffClientFactory.json.encodeToString(it) },
                    connectionBase = base,
                )))
            } else {
                newSession.accessRules?.let {
                    dao.updateOperatorAccess(newSession.operatorId, newSession.role, BffClientFactory.json.encodeToString(it))
                }
            }
            badgeHistory.edit().putString(base, badge).apply()
            saveSession(newSession)
            LoginResult.Success(newSession)
        } catch (networkOrHttpError: Exception) {
            if (networkOrHttpError is CancellationException) throw networkOrHttpError
            if (networkOrHttpError is HttpException || networkOrHttpError !is java.io.IOException) {
                return LoginResult.Failure("Ошибка входа: ${networkOrHttpError.message}")
            }
            val blockedBySimulation = networkOrHttpError is SimulatedConnectionLoss || ConnectionSimulation.offline.value
            // При недоступной сети используем последний синхронизированный профиль.
            if (endpoint(mdmRepo.config.value.apiBaseUrl) != base) {
                return LoginResult.Failure("Адрес сервера изменился. Войдите ещё раз.")
            }
            val localOp = dao.findActiveOperatorByBadgeHash(badgeHash, base, allowLegacy = base == legacyQueueBase)
            if (localOp != null && localOp.pinArgon2Hash == expectedPinDigest) {
                val offlineSession = OperatorSession(
                    operatorId = localOp.operatorId,
                    displayName = localOp.displayName,
                    role = localOp.role,
                    accessToken = null,
                    refreshToken = null,
                    isOfflineLogin = true,
                    allowedWarehouses = splitCsv(localOp.allowedWarehousesCsv),
                    allowedOrganizations = splitCsv(localOp.allowedOrganizationsCsv),
                    allowedDocTypes = splitCsv(localOp.allowedDocTypesCsv),
                    accessRules = decodeRules(localOp.accessRulesJson),
                    connectionBase = base,
                )
                badgeHistory.edit().putString(base, badge).apply()
                saveSession(offlineSession)
                LoginResult.Success(offlineSession)
            } else if (blockedBySimulation) {
                LoginResult.BlockedBySimulation
            } else {
                LoginResult.Failure("Ошибка входа: ${networkOrHttpError.message ?: "проверьте бейдж, PIN и связь с сервером"}")
            }
        }
    }

    suspend fun applyAccess(snapshot: OperatorAccessSnapshot) {
        dao.updateOperatorAccess(snapshot.operatorId, snapshot.role, BffClientFactory.json.encodeToString(snapshot.accessRules))
        publishAccess(snapshot)
    }

    fun publishAccess(snapshot: OperatorAccessSnapshot) {
        val current = _session.value ?: return
        if (current.operatorId == snapshot.operatorId &&
            (current.role != snapshot.role || current.accessRules != snapshot.accessRules)
        ) {
            saveSession(current.copy(role = snapshot.role, accessRules = snapshot.accessRules))
        }
    }

    fun logout() {
        prefs.edit().clear().apply()
        _session.value = null
    }

    private fun saveSession(s: OperatorSession) {
        prefs.edit()
            .putString("operatorId", s.operatorId)
            .putString("connectionBase", s.connectionBase)
            .putString("displayName", s.displayName)
            .putString("role", s.role)
            .putString("accessToken", s.accessToken)
            .putString("refreshToken", s.refreshToken)
            .putBoolean("isOfflineLogin", s.isOfflineLogin)
            .putString("allowedWarehousesCsv", s.allowedWarehouses.joinToString(","))
            .putString("allowedOrganizationsCsv", s.allowedOrganizations.joinToString(","))
            .putString("accessRules", s.accessRules?.let { BffClientFactory.json.encodeToString(it) })
            .putString("allowedDocTypesCsv", s.allowedDocTypes.joinToString(","))
            .apply()
        _session.value = s
    }

    private fun loadSavedSession(): OperatorSession? {
        val opId = prefs.getString("operatorId", null) ?: return null
        return OperatorSession(
            operatorId = opId,
            connectionBase = prefs.getString("connectionBase", null) ?: initialBase,
            displayName = prefs.getString("displayName", opId) ?: opId,
            role = prefs.getString("role", "RECEIVER") ?: "RECEIVER",
            accessToken = prefs.getString("accessToken", null),
            refreshToken = prefs.getString("refreshToken", null),
            isOfflineLogin = prefs.getBoolean("isOfflineLogin", false),
            allowedWarehouses = splitCsv(prefs.getString("allowedWarehousesCsv", "")),
            allowedOrganizations = splitCsv(prefs.getString("allowedOrganizationsCsv", "")),
            accessRules = decodeRules(prefs.getString("accessRules", null)),
            allowedDocTypes = splitCsv(prefs.getString("allowedDocTypesCsv", "")),
        )
    }

    companion object {
        internal const val SESSION_PREFS = "tsd_auth_session"

        internal fun endpoint(url: String): String = canonicalTerminalUrl(url)?.toString() ?: url.trim().trimEnd('/')

        private fun decodeRules(value: String?): List<OperatorAccessRule>? =
            value?.let { BffClientFactory.json.decodeFromString<List<OperatorAccessRule>>(it) }

        fun splitCsv(csv: String?): List<String> =
            csv.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }

        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
