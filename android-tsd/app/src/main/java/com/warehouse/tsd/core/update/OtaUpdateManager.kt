package com.warehouse.tsd.core.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.warehouse.tsd.BuildConfig
import com.warehouse.tsd.core.diagnostics.RingLogger
import com.warehouse.tsd.core.mdm.MdmConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.warehouse.tsd.core.network.ConnectionSimulation
import com.warehouse.tsd.core.network.canonicalTerminalUrl
import com.warehouse.tsd.core.network.isDirectTerminalEndpoint
import com.warehouse.tsd.core.network.terminalRequestMatches
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import com.warehouse.tsd.core.network.TerminalInstallation
import com.warehouse.tsd.core.network.terminalIdentityInterceptor
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
data class AppUpdateInfoDto(
    val available: Boolean = false,
    val versionCode: Int = 0,
    val versionName: String = "",
    val sha256: String = "",
    val sizeBytes: Long = 0L,
    val downloadUrl: String = "/api/v1/app/download",
    val releaseNotes: String = "",
    val updatedAt: String = "",
    val forceUpdate: Boolean = false,
)

enum class InstallLaunchResult {
    LAUNCHED,
    NEEDS_PERMISSION,
}

/**
 * Обновление приложения с настроенного сервера 1С или Warehouse BFF.
 * Проверяет /api/v1/app/update, скачивает APK в cacheDir/updates/, проверяет SHA-256
 * и запускает системный установщик Android через FileProvider.
 */
class OtaUpdateManager(
    private val context: Context,
    terminalIdentity: (HttpUrl) -> TerminalInstallation? = { null },
) {

    private val json = Json { ignoreUnknownKeys = true }

    private val client = ConnectionSimulation.newClientBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .addNetworkInterceptor(terminalIdentityInterceptor(terminalIdentity))
        .build()
    private val directClient = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun checkForUpdate(config: MdmConfig): AppUpdateInfoDto? =
        withContext(Dispatchers.IO) {
            val base = requireNotNull(canonicalTerminalUrl(config.apiBaseUrl)) { "Некорректный URL сервера" }
            val url = requireNotNull(base.resolve("app/update")).newBuilder()
                .addQueryParameter("versionCode", BuildConfig.VERSION_CODE.toString())
                .build()
            updateClient(config).newCall(updateRequest(config, url)).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} при проверке обновлений")
                }
                val body = resp.body?.string().orEmpty()
                val dto = json.decodeFromString(AppUpdateInfoDto.serializer(), body)
                RingLogger.log("OTA", "Checked version -> available=${dto.available}, remote=${dto.versionCode}, local=${BuildConfig.VERSION_CODE}")
                if (!dto.available || dto.versionCode <= BuildConfig.VERSION_CODE) return@use null
                require(dto.sizeBytes > 0 && dto.sha256.matches(Regex("[a-fA-F0-9]{64}"))) {
                    "Сервер вернул обновление без размера или контрольной суммы"
                }
                dto
            }
        }

    suspend fun downloadApk(
        config: MdmConfig,
        update: AppUpdateInfoDto,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val url = if (config.isDirectTerminalEndpoint()) {
            resolveDirectDownloadUrl(config.apiBaseUrl, update.downloadUrl)
        } else {
            resolveDownloadUrl(config.apiBaseUrl, update.downloadUrl).toHttpUrl()
        }

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Очищаем старые APK из кэша
        updatesDir.listFiles()?.forEach { it.delete() }
        val targetFile = File(updatesDir, "warehouse-tsd-v${update.versionCode}.apk")

        try {
            updateClient(config).newCall(updateRequest(config, url)).execute().use { resp ->
                check(resp.isSuccessful) { "HTTP ${resp.code} при скачивании APK" }
                val body = checkNotNull(resp.body) { "Пустой ответ при скачивании APK" }
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastPct = -1

                body.byteStream().use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            downloaded += read
                            check(downloaded <= update.sizeBytes) { "Размер APK отличается от заявленного" }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            val pct = (downloaded.toDouble() * 100 / update.sizeBytes).toInt().coerceAtMost(99)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
                check(downloaded == update.sizeBytes) { "Размер APK отличается от заявленного" }
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                check(actualSha.equals(update.sha256, ignoreCase = true)) { "Не совпадает SHA-256 APK" }
            }
            validateArchive(targetFile, update.versionCode)
            RingLogger.log("OTA", "Verified ${targetFile.name} (${update.sizeBytes} bytes)")
            onProgress(100)
            targetFile
        } catch (error: Exception) {
            targetFile.delete()
            throw error
        }
    }

    private fun updateClient(config: MdmConfig) =
        if (config.isDirectTerminalEndpoint()) directClient else client

    private fun updateRequest(config: MdmConfig, url: HttpUrl): Request {
        val request = Request.Builder().url(url).header("X-Device-Token", config.deviceToken)
        val user = config.httpBasicUser.trim()
        if (user.isNotEmpty()) {
            request.header("Authorization", Credentials.basic(user, config.httpBasicPassword))
        }
        return request.get().build()
    }

    private fun validateArchive(file: File, versionCode: Int) {
        val archive = checkNotNull(context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)) {
            "Скачанный файл не является APK"
        }
        check(archive.packageName == context.packageName && archive.installerVersionCode() == versionCode.toLong()) {
            "APK не соответствует приложению или опубликованной версии"
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.installerVersionCode(): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else versionCode.toLong()

    fun launchInstall(apkFile: File): InstallLaunchResult {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(permIntent)
            RingLogger.log("OTA", "Requested REQUEST_INSTALL_PACKAGES permission")
            return InstallLaunchResult.NEEDS_PERMISSION
        }

        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        RingLogger.log("OTA", "Launched package installer for ${apkFile.name}")
        return InstallLaunchResult.LAUNCHED
    }

    companion object {
        internal fun resolveDirectDownloadUrl(apiBaseUrl: String, downloadUrl: String): HttpUrl {
            val base = requireNotNull(canonicalTerminalUrl(apiBaseUrl)) { "Некорректный URL сервера 1С" }
            return requireNotNull(base.resolve(downloadUrl)?.takeIf { terminalRequestMatches(base, it) }) {
                "APK должен загружаться из настроенной публикации 1С"
            }
        }

        internal fun resolveDownloadUrl(apiBaseUrl: String, downloadUrl: String): String {
            if (downloadUrl.startsWith("http://") || downloadUrl.startsWith("https://")) {
                return downloadUrl
            }
            val cleanBase = apiBaseUrl.trimEnd('/')
            val origin = cleanBase.replace(Regex("/api/v\\d+$"), "")
            val rel = if (downloadUrl.startsWith("/")) downloadUrl else "/$downloadUrl"
            return origin + rel
        }
    }
}
