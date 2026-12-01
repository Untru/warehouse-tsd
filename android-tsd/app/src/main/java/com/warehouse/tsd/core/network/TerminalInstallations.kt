package com.warehouse.tsd.core.network

import android.content.Context
import android.util.AtomicFile
import com.warehouse.tsd.core.auth.AuthRepository
import com.warehouse.tsd.core.mdm.MdmConfig
import okhttp3.Interceptor
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

internal const val TSD_INSTALL_HEADER = "X-TSD-Install"
internal const val TSD_KEY_HEADER = "X-TSD-Key"

// The key is never included in the public identity or a generated toString.
class TerminalInstallation internal constructor(val id: String, internal val key: String) {
    fun registrationCode() = TerminalRegistrationCode(id, AuthRepository.sha256Hex(key))
}

data class TerminalRegistrationCode(val id: String, val fingerprint: String) {
    fun copyText(): String = "$id\n$fingerprint"
}

internal fun canonicalTerminalUrl(value: String): HttpUrl? =
    (value.trim().trimEnd('/') + "/").toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }

internal fun terminalRequestMatches(base: HttpUrl, request: HttpUrl): Boolean =
    base.scheme == request.scheme && base.host == request.host && base.port == request.port &&
        request.encodedPath.startsWith(base.encodedPath)

internal fun terminalIdentityInterceptor(identityFor: (HttpUrl) -> TerminalInstallation?): Interceptor =
    Interceptor { chain ->
        val original = chain.request()
        val request = original.newBuilder().removeHeader(TSD_INSTALL_HEADER).removeHeader(TSD_KEY_HEADER)
        identityFor(original.url)?.let { identity ->
            request.header(TSD_INSTALL_HEADER, identity.id)
            request.header(TSD_KEY_HEADER, identity.key)
        }
        chain.proceed(request.build())
    }

internal fun MdmConfig.isDirectTerminalEndpoint(): Boolean =
    httpBasicUser.isNotBlank() || canonicalTerminalUrl(apiBaseUrl)?.pathSegments?.contains("hs") == true

internal fun terminalContextId(base: HttpUrl, installId: String, operatorId: String): String =
    AuthRepository.sha256Hex("$base\n$installId\n$operatorId")

/** Installation identity is device-local and independent of the operator session. */
class TerminalInstallations(context: Context) {
    private val directory = File(context.noBackupFilesDir, "terminal-installations")
    private val identities = mutableMapOf<HttpUrl, TerminalInstallation?>()

    @Synchronized
    fun supported(config: MdmConfig): TerminalInstallation? {
        val base = directBase(config) ?: return null
        return identities.getOrPut(base) { readIdentity(base) }
    }

    @Synchronized
    fun enable(config: MdmConfig): TerminalInstallation {
        val base = requireNotNull(directBase(config))
        return supported(config) ?: createIdentity(base)
    }

    suspend fun negotiate(config: MdmConfig, api: BffApiService): TerminalInstallation? {
        if (!config.isDirectTerminalEndpoint()) return null
        supported(config)?.let { return it }
        val version = try {
            api.terminalPing().terminalSyncVersion
        } catch (error: HttpException) {
            if (error.code() in setOf(404, 405)) return null
            throw error
        }
        return if (version >= 2) enable(config) else null
    }

    fun requestIdentity(config: MdmConfig, request: HttpUrl): TerminalInstallation? {
        val base = directBase(config) ?: return null
        if (!terminalRequestMatches(base, request)) return null
        return supported(config)
    }

    fun contextId(config: MdmConfig, operatorId: String): String? {
        val base = directBase(config) ?: return null
        val identity = supported(config) ?: return null
        return terminalContextId(base, identity.id, operatorId)
    }

    private fun directBase(config: MdmConfig): HttpUrl? =
        canonicalTerminalUrl(config.apiBaseUrl)?.takeIf { config.isDirectTerminalEndpoint() }

    private fun identityFile(base: HttpUrl): AtomicFile =
        AtomicFile(File(directory, AuthRepository.sha256Hex(base.toString())))

    private fun readIdentity(base: HttpUrl): TerminalInstallation? = try {
        val values = identityFile(base).readFully().decodeToString().lines()
        require(values.size == 2 && UUID.fromString(values[0]).toString() == values[0])
        require(Base64.getUrlDecoder().decode(values[1]).size == SECRET_SIZE)
        TerminalInstallation(values[0], values[1])
    } catch (_: java.io.FileNotFoundException) {
        null
    }

    private fun createIdentity(base: HttpUrl): TerminalInstallation {
        val bytes = ByteArray(SECRET_SIZE).also(SecureRandom()::nextBytes)
        val identity = TerminalInstallation(UUID.randomUUID().toString(), Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
        val file = identityFile(base)
        val output = file.startWrite()
        try {
            output.write("${identity.id}\n${identity.key}".encodeToByteArray())
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        identities[base] = identity
        return identity
    }

    private companion object {
        const val SECRET_SIZE = 32
    }
}
