package com.warehouse.tsd.core.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.warehouse.tsd.BuildConfig
import com.warehouse.tsd.core.diagnostics.RingLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.warehouse.tsd.core.network.ConnectionSimulation
import okhttp3.HttpUrl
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
 * OTA-обновление приложения по локальной сети (Wi-Fi / LAN) напрямую с сервера Warehouse BFF.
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

    suspend fun checkForUpdate(apiBaseUrl: String, deviceToken: String): AppUpdateInfoDto? =
        withContext(Dispatchers.IO) {
            val url = apiBaseUrl.trimEnd('/') + "/app/update"
            val req = Request.Builder()
                .url(url)
                .header("X-Device-Token", deviceToken)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} при проверке обновлений")
                }
                val body = resp.body?.string().orEmpty()
                val dto = json.decodeFromString(AppUpdateInfoDto.serializer(), body)
                RingLogger.log("OTA", "Checked $url -> available=${dto.available}, remote=${dto.versionCode} (${dto.versionName}), local=${BuildConfig.VERSION_CODE}")
                if (dto.available && dto.versionCode > BuildConfig.VERSION_CODE) dto else null
            }
        }

    suspend fun downloadApk(
        apiBaseUrl: String,
        deviceToken: String,
        update: AppUpdateInfoDto,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val downloadFullUrl = resolveDownloadUrl(apiBaseUrl, update.downloadUrl)
        val req = Request.Builder()
            .url(downloadFullUrl)
            .header("X-Device-Token", deviceToken)
            .get()
            .build()

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Очищаем старые APK из кэша
        updatesDir.listFiles()?.forEach { it.delete() }
        val targetFile = File(updatesDir, "warehouse-tsd-v${update.versionCode}.apk")

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} при скачивании APK")
            }
            val body = resp.body ?: throw IllegalStateException("Пустой ответ при скачивании APK")
            val totalBytes = body.contentLength().takeIf { it > 0 } ?: update.sizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastPct = -1

            body.byteStream().use { input ->
                FileOutputStream(targetFile).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }

            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (update.sha256.isNotBlank() && !actualSha.equals(update.sha256, ignoreCase = true)) {
                targetFile.delete()
                throw IllegalStateException("Ошибка целостности SHA-256 APK (ожидалось ${update.sha256.take(12)}, получено ${actualSha.take(12)})")
            }
            RingLogger.log("OTA", "Downloaded ${targetFile.name} ($downloaded bytes, sha256=${actualSha.take(12)})")
            onProgress(100)
            targetFile
        }
    }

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
