package com.example.data.updater

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.data.model.UpdateInfo
import com.example.data.model.UpdateState
import com.example.data.remote.VersionJsonDto
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class AppUpdater(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val versionAdapter = moshi.adapter(VersionJsonDto::class.java)

    private val updatesDir: File
        get() = File(context.cacheDir, "updates").apply { if (!exists()) mkdirs() }

    suspend fun checkForUpdates(repoInput: String, token: String): UpdateState = withContext(Dispatchers.IO) {
        val repo = repoInput.trim().trim('/')
        if (repo.isBlank() || repo == "USUARIO/REPOSITORIO" || !repo.contains("/")) {
            return@withContext UpdateState.Error(
                "Configura tu repositorio GitHub (ej. usuario/repo) en Ajustes para buscar actualizaciones."
            )
        }

        val info = fetchFromVersionJson(repo, token)
            ?: fetchFromLatestRelease(repo, token)
            ?: fetchFromReleasesList(repo, token)
            ?: return@withContext UpdateState.Error(
                "No se encontraron releases compatibles en $repo."
            )

        val currentCode = BuildConfig.VERSION_CODE
        val currentSha = BuildConfig.BUILD_SHA
        val isNewerByCode = info.versionCode > currentCode
        val isDifferentCommitSameOrHigher =
            info.versionCode == currentCode &&
                info.buildSha.isNotBlank() &&
                currentSha != "local" &&
                !info.buildSha.equals(currentSha, ignoreCase = true)

        if (isNewerByCode || isDifferentCommitSameOrHigher) {
            UpdateState.Available(info)
        } else {
            UpdateState.UpToDate("${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_SHA})")
        }
    }

    private fun fetchFromVersionJson(repo: String, token: String): UpdateInfo? = runCatching {
        val req = Request.Builder()
            .url("https://github.com/$repo/releases/latest/download/version.json")
            .applyGitHubHeaders(token)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@use null
            val dto = versionAdapter.fromJson(res.body?.string().orEmpty()) ?: return@use null
            val apkUrl = dto.apkUrl ?: "https://github.com/$repo/releases/latest/download/app-debug.apk"
            UpdateInfo(
                versionCode = dto.versionCode,
                versionName = dto.versionName,
                buildSha = dto.buildSha,
                apkUrl = apkUrl,
                releaseNotes = dto.releaseNotes ?: "Nueva versión disponible.",
                expectedSha256 = dto.sha256,
                source = "version.json"
            )
        }
    }.getOrNull()

    private fun fetchFromLatestRelease(repo: String, token: String): UpdateInfo? = runCatching {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases/latest")
            .applyGitHubHeaders(token)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@use null
            val json = JSONObject(res.body?.string().orEmpty())
            parseGitHubReleaseJson(json, repo, "releases/latest")
        }
    }.getOrNull()

    private fun fetchFromReleasesList(repo: String, token: String): UpdateInfo? = runCatching {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases?per_page=5")
            .applyGitHubHeaders(token)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@use null
            val array = JSONArray(res.body?.string().orEmpty())
            for (i in 0 until array.length()) {
                val parsed = parseGitHubReleaseJson(array.getJSONObject(i), repo, "releases?per_page=5")
                if (parsed != null) return@use parsed
            }
            null
        }
    }.getOrNull()

    private fun parseGitHubReleaseJson(json: JSONObject, repo: String, source: String): UpdateInfo? {
        val tagName = json.optString("tag_name")
        val body = json.optString("body").ifBlank { "Actualización disponible en GitHub." }
        val assets = json.optJSONArray("assets") ?: return null
        var apkUrl: String? = null
        var versionJsonUrl: String? = null

        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            val dlUrl = asset.optString("browser_download_url")
            if (name.equals("version.json", ignoreCase = true)) {
                versionJsonUrl = dlUrl
            } else if (name.endsWith(".apk", ignoreCase = true) && apkUrl == null) {
                apkUrl = dlUrl
            }
        }

        if (!versionJsonUrl.isNullOrBlank()) {
            runCatching {
                val req = Request.Builder().url(versionJsonUrl).build()
                client.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val dto = versionAdapter.fromJson(res.body?.string().orEmpty())
                        if (dto != null) {
                            return UpdateInfo(
                                versionCode = dto.versionCode,
                                versionName = dto.versionName,
                                buildSha = dto.buildSha,
                                apkUrl = dto.apkUrl ?: apkUrl ?: return null,
                                releaseNotes = dto.releaseNotes ?: body,
                                expectedSha256 = dto.sha256,
                                source = source
                            )
                        }
                    }
                }
            }
        }

        if (apkUrl == null) return null
        val versionParts = tagName.removePrefix("v").split("-")
        val versionName = versionParts.firstOrNull().orEmpty().ifBlank { tagName }
        val sha = versionParts.getOrNull(1).orEmpty()
        val inferredCode = versionName.filter { it.isDigit() }.toIntOrNull() ?: (BuildConfig.VERSION_CODE + 1)

        return UpdateInfo(
            versionCode = inferredCode,
            versionName = versionName,
            buildSha = sha,
            apkUrl = apkUrl,
            releaseNotes = body,
            source = source
        )
    }

    suspend fun downloadAndVerifyApk(
        info: UpdateInfo,
        token: String,
        onProgress: (Int) -> Unit
    ): UpdateState = withContext(Dispatchers.IO) {
        cleanOldApks()
        val targetFile = File(updatesDir, "pulso-update-${info.versionCode}.apk")

        val downloadError = runCatching {
            val req = Request.Builder()
                .url(info.apkUrl)
                .applyGitHubHeaders(token, acceptJson = false)
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    throw IllegalStateException("No se pudo descargar el APK (HTTP ${res.code})")
                }
                val body = res.body ?: throw IllegalStateException("Archivo de actualización vacío")
                val total = body.contentLength()
                var readTotal = 0L
                FileOutputStream(targetFile).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(8192)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            out.write(buffer, 0, read)
                            readTotal += read
                            if (total > 0) {
                                onProgress(((readTotal * 100) / total).toInt().coerceIn(0, 100))
                            }
                        }
                    }
                }
            }
        }.exceptionOrNull()

        if (downloadError != null) {
            targetFile.delete()
            return@withContext UpdateState.Error(downloadError.localizedMessage ?: "Error de descarga")
        }

        verifyApk(targetFile, info)
    }

    private fun verifyApk(apkFile: File, info: UpdateInfo): UpdateState {
        if (!apkFile.exists() || apkFile.length() < 1024L) {
            apkFile.delete()
            return UpdateState.Error("El APK descargado está dañado o incompleto.")
        }

        val pm = context.packageManager
        val archiveInfo = getPackageArchiveInfoCompat(pm, apkFile.absolutePath)
            ?: run {
                apkFile.delete()
                return UpdateState.Error("El archivo descargado no es un paquete APK válido.")
            }

        if (archiveInfo.packageName != context.packageName) {
            apkFile.delete()
            return UpdateState.Error(
                "El paquete descargado (${archiveInfo.packageName}) no coincide con Pulso Media."
            )
        }

        val archiveVersionCode = getVersionCodeCompat(archiveInfo)
        val installedVersionCode = BuildConfig.VERSION_CODE.toLong()
        if (archiveVersionCode < installedVersionCode) {
            apkFile.delete()
            return UpdateState.Error("La compilación descargada es anterior a la versión instalada.")
        }

        val installedSha = getInstalledSigningSha256(pm)
        val archiveSha = getArchiveSigningSha256(pm, apkFile.absolutePath)

        if (!installedSha.isNullOrBlank() && !archiveSha.isNullOrBlank() &&
            !installedSha.equals(archiveSha, ignoreCase = true)
        ) {
            return UpdateState.SignatureConflict(
                apkPath = apkFile.absolutePath,
                info = info,
                installedSha256 = installedSha,
                downloadedSha256 = archiveSha
            )
        }

        return if (canInstallPackages()) {
            UpdateState.ReadyToInstall(apkFile.absolutePath, info)
        } else {
            UpdateState.AwaitingInstallPermission(apkFile.absolutePath, info)
        }
    }

    fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createInstallPermissionIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            createAppInfoIntent()
        }
    }

    fun createAppInfoIntent(): Intent {
        return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun launchInstaller(apkPath: String): Result<Unit> = runCatching {
        val apkFile = File(apkPath)
        require(apkFile.exists()) { "No se encontró el archivo APK descargado." }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    suspend fun saveApkToPublicDownloads(apkPath: String, fileName: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val source = File(apkPath)
            require(source.exists()) { "No se encontró el archivo APK." }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/PulsoMedia")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("No se pudo crear el archivo en Descargas.")
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(source).use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri.toString()
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "PulsoMedia")
                if (!dir.exists()) dir.mkdirs()
                val dest = File(dir, fileName)
                source.copyTo(dest, overwrite = true)
                dest.absolutePath
            }
        }
    }

    fun cleanOldApks() {
        runCatching {
            updatesDir.listFiles()?.forEach { file ->
                if (file.name.endsWith(".apk")) file.delete()
            }
        }
    }

    private fun Request.Builder.applyGitHubHeaders(token: String, acceptJson: Boolean = true): Request.Builder {
        header("User-Agent", "PulsoMedia-Android/${BuildConfig.VERSION_NAME}")
        if (acceptJson) header("Accept", "application/vnd.github+json")
        if (token.isNotBlank()) header("Authorization", "Bearer $token")
        return this
    }

    @Suppress("DEPRECATION")
    private fun getPackageArchiveInfoCompat(pm: PackageManager, path: String): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(path, flags)
        }
    }

    @Suppress("DEPRECATION")
    private fun getVersionCodeCompat(info: PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledSigningSha256(pm: PackageManager): String? = runCatching {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(context.packageName, flags)
        }
        extractFirstCertSha256(info)
    }.getOrNull()

    private fun getArchiveSigningSha256(pm: PackageManager, path: String): String? = runCatching {
        val info = getPackageArchiveInfoCompat(pm, path) ?: return null
        extractFirstCertSha256(info)
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun extractFirstCertSha256(info: PackageInfo): String? {
        val bytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
        } else {
            info.signatures?.firstOrNull()?.toByteArray()
        } ?: return null

        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString(":") { "%02X".format(it) }
    }
}
