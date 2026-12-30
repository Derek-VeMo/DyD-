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
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    private val versionAdapter = moshi.adapter(VersionJsonDto::class.java)

    private val updatesDir: File
        get() = File(context.cacheDir, "updates").apply { if (!exists()) mkdirs() }

    suspend fun checkForUpdates(repoInput: String, token: String): UpdateState = withContext(Dispatchers.IO) {
        val repo = repoInput.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .trim('/')
            .removeSuffix(".git")

        if (repo.isBlank() || repo == "USUARIO/REPOSITORIO" || !repo.contains("/")) {
            return@withContext UpdateState.Error(
                "Configura tu repositorio GitHub (ej. Derek-VeMo/DyD-) en Ajustes."
            )
        }

        val diagnostics = mutableListOf<String>()
        var releaseCountSeen: Int? = null

        val info = (if (token.isBlank()) fetchFromVersionJson(repo, diagnostics) else null)
            ?: fetchFromLatestRelease(repo, token, diagnostics)
            ?: fetchFromReleasesList(repo, token, diagnostics) { count -> releaseCountSeen = count }
            ?: return@withContext UpdateState.Error(
                diagnoseUpdateFailure(repo, token, diagnostics, releaseCountSeen)
            )

        val installedVersionCode = getInstalledVersionCode()
        val installedVersionName = getInstalledVersionName()
        val currentSha = BuildConfig.BUILD_SHA.trim()

        val isNewerByCode = info.versionCode > installedVersionCode
        val isNewerByName = compareVersionNames(info.versionName, installedVersionName) > 0
        val isDifferentCommit =
            info.buildSha.isNotBlank() &&
                currentSha.isNotBlank() &&
                !currentSha.equals("local", ignoreCase = true) &&
                !info.buildSha.equals(currentSha, ignoreCase = true) &&
                !info.buildSha.startsWith(currentSha, ignoreCase = true) &&
                !currentSha.startsWith(info.buildSha, ignoreCase = true)

        // When running a fresh local build (versionCode=1, sha=local), any CI release is considered newer
        val isFirstUpgradeFromLocal = installedVersionCode <= 1 && info.versionCode >= 1000

        if (isNewerByCode || isNewerByName || isFirstUpgradeFromLocal || (info.versionCode == installedVersionCode && isDifferentCommit)) {
            UpdateState.Available(info)
        } else {
            val label = if (currentSha.isNotBlank()) "$installedVersionName ($currentSha)" else installedVersionName
            UpdateState.UpToDate(label)
        }
    }

    private fun fetchFromVersionJson(
        repo: String,
        diagnostics: MutableList<String>
    ): UpdateInfo? = runCatching {
        val ts = System.currentTimeMillis()
        // Do NOT send Accept: application/vnd.github+json to raw download redirect URLs
        val req = Request.Builder()
            .url("https://github.com/$repo/releases/latest/download/version.json?t=$ts")
            .header("User-Agent", "PulsoMedia-Android/${BuildConfig.VERSION_NAME}")
            .header("Cache-Control", "no-cache")
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                diagnostics.add("version.json HTTP ${res.code}")
                return@use null
            }
            val body = res.body?.string().orEmpty()
            val dto = versionAdapter.fromJson(body) ?: run {
                diagnostics.add("version.json inválido")
                return@use null
            }
            val apkUrl = dto.apkUrl?.takeIf { it.isNotBlank() }
                ?: "https://github.com/$repo/releases/latest/download/app-debug.apk"
            UpdateInfo(
                versionCode = dto.versionCode,
                versionName = dto.versionName,
                buildSha = dto.buildSha,
                apkUrl = apkUrl,
                releaseNotes = dto.releaseNotes?.takeIf { it.isNotBlank() } ?: "Nueva versión disponible.",
                expectedSha256 = dto.sha256,
                source = "version.json"
            )
        }
    }.onFailure {
        diagnostics.add("version.json: ${it.localizedMessage ?: "sin red"}")
    }.getOrNull()

    private fun fetchFromLatestRelease(
        repo: String,
        token: String,
        diagnostics: MutableList<String>
    ): UpdateInfo? = runCatching {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases/latest")
            .applyGitHubApiHeaders(token)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                diagnostics.add("latest HTTP ${res.code}")
                return@use null
            }
            val json = JSONObject(res.body?.string().orEmpty())
            parseGitHubReleaseJson(json, token, "releases/latest")
        }
    }.onFailure {
        diagnostics.add("latest: ${it.localizedMessage ?: "sin red"}")
    }.getOrNull()

    private fun fetchFromReleasesList(
        repo: String,
        token: String,
        diagnostics: MutableList<String>,
        onReleaseCount: (Int) -> Unit = {}
    ): UpdateInfo? = runCatching {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases?per_page=10")
            .applyGitHubApiHeaders(token)
            .build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                diagnostics.add("releases HTTP ${res.code}")
                return@use null
            }
            val array = JSONArray(res.body?.string().orEmpty())
            onReleaseCount(array.length())
            for (i in 0 until array.length()) {
                val release = array.getJSONObject(i)
                if (release.optBoolean("draft", false)) continue
                val parsed = parseGitHubReleaseJson(release, token, "releases?per_page=10")
                if (parsed != null) return@use parsed
            }
            null
        }
    }.onFailure {
        diagnostics.add("releases: ${it.localizedMessage ?: "sin red"}")
    }.getOrNull()

    private fun diagnoseUpdateFailure(
        repo: String,
        token: String,
        diagnostics: List<String>,
        releaseCountSeen: Int?
    ): String {
        val repoStatusCode = runCatching {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$repo")
                .applyGitHubApiHeaders(token)
                .build()
            client.newCall(req).execute().use { it.code }
        }.getOrNull()

        val summary = when {
            repoStatusCode == 404 && token.isBlank() ->
                "GitHub devolvió HTTP 404 para $repo. Si el repositorio es privado, hazlo público en GitHub o agrega un Token de GitHub en Ajustes (permiso Contents: Read). Si es público, revisa que el nombre sea exacto."
            repoStatusCode == 404 && token.isNotBlank() ->
                "No se encontró $repo con el token actual (HTTP 404). Verifica el nombre del repositorio y que el token tenga permiso Contents: Read."
            repoStatusCode == 401 ->
                "GitHub rechazó el token (HTTP 401). Genera uno nuevo con permiso Contents: Read y vuelve a guardarlo en Ajustes."
            repoStatusCode == 403 ->
                "GitHub bloqueó la consulta (HTTP 403). Es posible que se haya alcanzado el límite temporal de peticiones o que el token no tenga permisos."
            repoStatusCode == 200 && releaseCountSeen == 0 ->
                "El repositorio $repo es accesible, pero aún no tiene releases publicados. Revisa la pestaña Actions en GitHub."
            repoStatusCode == 200 && (releaseCountSeen ?: 0) > 0 ->
                "Se encontraron releases en $repo, pero ninguno contiene un archivo .apk descargable."
            else ->
                "No se encontraron releases compatibles en $repo."
        }

        val detail = diagnostics.distinct().take(3).joinToString(" • ")
        return if (detail.isNotBlank()) "$summary\nDetalle: $detail" else summary
    }

    private fun parseGitHubReleaseJson(json: JSONObject, token: String, source: String): UpdateInfo? {
        val tagName = json.optString("tag_name")
        val body = json.optString("body").ifBlank { "Actualización disponible en GitHub." }
        val assets = json.optJSONArray("assets") ?: return null

        var apkUrl: String? = null
        var apkApiUrl: String? = null
        var versionJsonUrl: String? = null
        var versionJsonApiUrl: String? = null

        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name")
            val dlUrl = asset.optString("browser_download_url")
            val apiUrl = asset.optString("url")
            if (name.equals("version.json", ignoreCase = true)) {
                versionJsonUrl = dlUrl
                versionJsonApiUrl = apiUrl
            } else if (name.endsWith(".apk", ignoreCase = true) && apkUrl == null) {
                apkUrl = dlUrl
                apkApiUrl = apiUrl
            }
        }

        // For private repos with token, fetch version.json via API asset URL
        val targetVersionUrl = if (token.isNotBlank() && !versionJsonApiUrl.isNullOrBlank()) {
            versionJsonApiUrl
        } else {
            versionJsonUrl
        }
        val preferredApkUrl = if (token.isNotBlank() && !apkApiUrl.isNullOrBlank()) {
            apkApiUrl
        } else {
            apkUrl
        }

        if (!targetVersionUrl.isNullOrBlank()) {
            runCatching {
                val reqBuilder = Request.Builder()
                    .url(targetVersionUrl)
                    .header("User-Agent", "PulsoMedia-Android/${BuildConfig.VERSION_NAME}")
                    .header("Cache-Control", "no-cache")
                if (token.isNotBlank() && targetVersionUrl.contains("api.github.com")) {
                    reqBuilder.header("Authorization", "Bearer $token")
                    reqBuilder.header("Accept", "application/octet-stream")
                }
                client.newCall(reqBuilder.build()).execute().use { res ->
                    if (res.isSuccessful) {
                        val dto = versionAdapter.fromJson(res.body?.string().orEmpty())
                        if (dto != null) {
                            return UpdateInfo(
                                versionCode = dto.versionCode,
                                versionName = dto.versionName,
                                buildSha = dto.buildSha,
                                apkUrl = preferredApkUrl ?: dto.apkUrl ?: return null,
                                releaseNotes = dto.releaseNotes ?: body,
                                expectedSha256 = dto.sha256,
                                source = source
                            )
                        }
                    }
                }
            }
        }

        if (preferredApkUrl == null) return null
        val versionParts = tagName.removePrefix("v").split("-")
        val versionName = versionParts.firstOrNull().orEmpty().ifBlank { tagName }
        val sha = versionParts.getOrNull(1).orEmpty()
        val inferredCode = inferVersionCodeFromName(versionName)

        return UpdateInfo(
            versionCode = inferredCode,
            versionName = versionName,
            buildSha = sha,
            apkUrl = preferredApkUrl,
            releaseNotes = body,
            source = source
        )
    }

    private fun inferVersionCodeFromName(versionName: String): Int {
        val nums = Regex("""\d+""").findAll(versionName).mapNotNull { it.value.toIntOrNull() }.toList()
        // Matches CI convention 1.0.<run> -> 1000 + <run>
        if (nums.size >= 3 && nums[0] == 1 && nums[1] == 0) {
            return 1000 + nums[2]
        }
        return if (nums.isNotEmpty()) {
            nums.fold(0) { acc, n -> acc * 100 + n }
        } else {
            BuildConfig.VERSION_CODE + 1
        }
    }

    private fun compareVersionNames(remote: String, local: String): Int {
        val r = Regex("""\d+""").findAll(remote).mapNotNull { it.value.toIntOrNull() }.toList()
        val l = Regex("""\d+""").findAll(local).mapNotNull { it.value.toIntOrNull() }.toList()
        val maxLen = maxOf(r.size, l.size)
        for (i in 0 until maxLen) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv.compareTo(lv)
        }
        return 0
    }

    suspend fun downloadAndVerifyApk(
        info: UpdateInfo,
        token: String,
        onProgress: (Int) -> Unit
    ): UpdateState = withContext(Dispatchers.IO) {
        cleanOldApks()
        val targetFile = File(updatesDir, "pulso-update-${info.versionCode}.apk")

        val downloadError = runCatching {
            val reqBuilder = Request.Builder()
                .url(info.apkUrl)
                .header("User-Agent", "PulsoMedia-Android/${BuildConfig.VERSION_NAME}")
            if (info.apkUrl.contains("api.github.com")) {
                reqBuilder.header("Accept", "application/octet-stream")
                if (token.isNotBlank()) reqBuilder.header("Authorization", "Bearer $token")
            }
            client.newCall(reqBuilder.build()).execute().use { res ->
                if (!res.isSuccessful) {
                    throw IllegalStateException("No se pudo descargar el APK (HTTP ${res.code})")
                }
                val body = res.body ?: throw IllegalStateException("Archivo de actualización vacío")
                val total = body.contentLength()
                var readTotal = 0L
                var lastReportedPct = -2
                if (total <= 0L) {
                    onProgress(-1)
                    lastReportedPct = -1
                }
                FileOutputStream(targetFile).use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(8192)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            out.write(buffer, 0, read)
                            readTotal += read
                            if (total > 0L) {
                                val pct = ((readTotal * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastReportedPct) {
                                    lastReportedPct = pct
                                    onProgress(pct)
                                }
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
        val installedVersionCode = getInstalledVersionCode().toLong()
        if (archiveVersionCode < installedVersionCode) {
            apkFile.delete()
            return UpdateState.Error("La compilación descargada es anterior a la versión instalada.")
        }

        val installedSha = getInstalledSigningSha256(pm)
        val archiveSha = getArchiveSigningSha256(pm, apkFile.absolutePath)

        if (!installedSha.isNullOrBlank() && !archiveSha.isNullOrBlank() &&
            !normalizeHex(installedSha).equals(normalizeHex(archiveSha), ignoreCase = true)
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
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(source).use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("No se pudo escribir el archivo en Descargas.")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    uri.toString()
                } catch (e: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
            } else {
                val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
                val dir = File(baseDir, "PulsoMedia")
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

    private fun Request.Builder.applyGitHubApiHeaders(token: String): Request.Builder {
        header("User-Agent", "PulsoMedia-Android/${BuildConfig.VERSION_NAME}")
        header("Accept", "application/vnd.github+json")
        header("X-GitHub-Api-Version", "2022-11-28")
        header("Cache-Control", "no-cache")
        if (token.isNotBlank()) header("Authorization", "Bearer $token")
        return this
    }

    private fun normalizeHex(hex: String): String = hex.replace(":", "").trim()

    @Suppress("DEPRECATION")
    private fun getInstalledVersionCode(): Int = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getPackageInfo(context.packageName, 0)
        }
        getVersionCodeCompat(info).toInt()
    }.getOrDefault(BuildConfig.VERSION_CODE)

    @Suppress("DEPRECATION")
    private fun getInstalledVersionName(): String = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getPackageInfo(context.packageName, 0)
        }
        info.versionName ?: BuildConfig.VERSION_NAME
    }.getOrDefault(BuildConfig.VERSION_NAME)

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
