package com.navipilot.amap2tesla.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class GitHubReleaseInfo(
    val versionName: String,
    val tagName: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkFileName: String?,
    val apkSizeBytes: Long,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: GitHubReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

object GitHubUpdateManager {
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/jixiexiaoge/map2tesla/releases/latest"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000

    suspend fun checkForUpdate(currentVersion: String): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            runCatching {
                val connection = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "Map2Tesla-Android/$currentVersion")
                }
                val code = connection.responseCode
                if (code !in 200..299) {
                    error("GitHub API 返回 HTTP $code")
                }
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val release = parseRelease(json, Build.SUPPORTED_ABIS.toList())
                if (isRemoteNewer(currentVersion, release.versionName)) {
                    UpdateCheckResult.UpdateAvailable(release)
                } else {
                    UpdateCheckResult.UpToDate(currentVersion)
                }
            }.getOrElse { error ->
                UpdateCheckResult.Error(error.message ?: "检查更新失败，请检查网络")
            }
        }

    suspend fun downloadApk(
        context: Context,
        release: GitHubReleaseInfo,
        onProgress: (percent: Int) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val downloadUrl = release.apkDownloadUrl ?: error("该版本未附带 APK 文件")
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val safeName = (release.apkFileName ?: "map2tesla-${release.versionName}.apk")
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val targetFile = File(updatesDir, safeName)
            val tmpFile = File(updatesDir, "$safeName.part")

            val candidates = buildCandidateDownloadUrls(downloadUrl)
            var lastError: Throwable? = null
            var succeeded = false
            for (candidateUrl in candidates) {
                if (tmpFile.exists()) tmpFile.delete()
                val attempt = runCatching {
                    val connection = (URL(candidateUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = true
                        connectTimeout = CONNECT_TIMEOUT_MS
                        readTimeout = 30_000
                        setRequestProperty("User-Agent", "Map2Tesla-Android")
                    }
                    try {
                        val code = connection.responseCode
                        if (code !in 200..299) error("下载失败：HTTP $code")
                        val total = connection.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
                        var downloaded = 0L
                        var lastPercent = -1
                        connection.inputStream.use { input ->
                            FileOutputStream(tmpFile).use { output ->
                                val buffer = ByteArray(16 * 1024)
                                while (true) {
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    output.write(buffer, 0, read)
                                    downloaded += read
                                    if (total > 0L) {
                                        val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                        if (pct != lastPercent) {
                                            lastPercent = pct
                                            onProgress(pct)
                                        }
                                    }
                                }
                                output.flush()
                            }
                        }
                        if (tmpFile.length() < 100_000L) {
                            error("下载文件不完整（${tmpFile.length()} B）")
                        }
                    } finally {
                        connection.disconnect()
                    }
                }
                if (attempt.isSuccess) {
                    succeeded = true
                    break
                } else {
                    lastError = attempt.exceptionOrNull()
                }
            }
            if (!succeeded) {
                if (tmpFile.exists()) tmpFile.delete()
                throw IllegalStateException(
                    "直连与加速镜像均下载失败（${lastError?.message ?: "网络异常"}），可点击下方「浏览器打开下载页」手动下载",
                    lastError,
                )
            }
            if (targetFile.exists()) targetFile.delete()
            check(tmpFile.renameTo(targetFile)) { "保存安装包失败" }
            onProgress(100)
            targetFile
        }
    }

    fun openReleasePage(context: Context, release: GitHubReleaseInfo): Boolean {
        val url = release.htmlUrl.ifBlank {
            release.apkDownloadUrl ?: "https://github.com/jixiexiaoge/Map2Tesla/releases/latest"
        }
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    internal fun buildCandidateDownloadUrls(rawUrl: String): List<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return emptyList()
        val result = mutableListOf(trimmed)
        if (trimmed.startsWith("https://github.com/", ignoreCase = true)) {
            for (prefix in GITHUB_MIRROR_PREFIXES) {
                result += "$prefix$trimmed"
            }
        }
        return result
    }

    private val GITHUB_MIRROR_PREFIXES = listOf(
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "https://mirror.ghproxy.com/",
    )

    fun installApk(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(settingsIntent) }
            return false
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(installIntent)
        return true
    }

    internal fun parseRelease(json: JSONObject, supportedAbis: List<String>): GitHubReleaseInfo {
        val tagName = json.optString("tag_name").trim()
        val versionName = tagName.removePrefix("v").removePrefix("V")
        val releaseNotes = json.optString("body").trim()
        val htmlUrl = json.optString("html_url").trim()
        val assets = json.optJSONArray("assets")
        val apkAssets = buildList {
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name")
                    val url = asset.optString("browser_download_url")
                    if (name.endsWith(".apk", ignoreCase = true) && url.isNotBlank()) {
                        add(Triple(name, url, asset.optLong("size", 0L)))
                    }
                }
            }
        }
        val chosen = selectBestApkAsset(apkAssets, supportedAbis)

        return GitHubReleaseInfo(
            versionName = versionName,
            tagName = tagName,
            releaseNotes = releaseNotes,
            htmlUrl = htmlUrl,
            apkDownloadUrl = chosen?.second,
            apkFileName = chosen?.first,
            apkSizeBytes = chosen?.third ?: 0L,
        )
    }

    internal fun selectBestApkAsset(
        apkAssets: List<Triple<String, String, Long>>,
        supportedAbis: List<String>,
    ): Triple<String, String, Long>? {
        val preferredAbi = supportedAbis.firstOrNull().orEmpty().lowercase()
        return apkAssets.firstOrNull { (name, _, _) ->
            val lower = name.lowercase()
            when {
                preferredAbi.contains("arm64") -> lower.contains("arm64")
                preferredAbi.contains("armeabi") -> lower.contains("armeabi") || lower.contains("armv7")
                else -> false
            }
        } ?: apkAssets.firstOrNull { (name, _, _) ->
            val lower = name.lowercase()
            lower.contains("universal") || (!lower.contains("arm64") && !lower.contains("armeabi") && !lower.contains("armv7"))
        } ?: apkAssets.firstOrNull()
    }

    internal fun isRemoteNewer(currentVersion: String, remoteVersion: String): Boolean {
        val cur = parseVersionParts(currentVersion)
        val rem = parseVersionParts(remoteVersion)
        val maxLen = maxOf(cur.size, rem.size)
        for (i in 0 until maxLen) {
            val c = cur.getOrElse(i) { 0 }
            val r = rem.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        return false
    }

    private fun parseVersionParts(raw: String): List<Int> {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .split('.')
            .map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
    }
}
