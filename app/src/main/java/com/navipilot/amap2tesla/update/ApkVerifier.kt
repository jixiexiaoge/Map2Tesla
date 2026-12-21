package com.navipilot.amap2tesla.update

import android.content.Context
import android.content.pm.PackageManager
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object ApkVerifier {
    private const val BEFORE_VERIFICATION = 99

    suspend fun copyVerified(
        input: InputStream,
        file: File,
        total: Long,
        expectedDigest: String?,
        onProgress: (Int) -> Unit,
    ) {
        val digest = MessageDigest.getInstance("SHA-256")
        var downloaded = 0L
        var lastPercent = 0
        file.outputStream().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                downloaded += read
                check(downloaded <= total) { "下载文件超过官方大小" }
                digest.update(buffer, 0, read)
                output.write(buffer, 0, read)
                val pct = ((downloaded * 100L) / total).toInt().coerceAtMost(BEFORE_VERIFICATION)
                if (pct != lastPercent) {
                    lastPercent = pct
                    onProgress(pct)
                }
            }
        }
        verifyDownload(total, file.length(), expectedDigest, digest.digest())
    }

    fun verifyDownload(expected: Long, actual: Long, digest: String?, sha256: ByteArray) {
        check(expected > 0 && expected == actual) { "安装包大小不匹配：$actual / $expected" }
        val checksum = sha256.joinToString("") { "%02x".format(it) }
        check("sha256:$checksum".equals(digest, ignoreCase = true)) { "缺少官方摘要或安装包校验不通过" }
    }

    @Suppress("DEPRECATION")
    fun verifyPackage(context: Context, file: File, version: String) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val candidate = checkNotNull(pm.getPackageArchiveInfo(file.absolutePath, flags)) { "无法解析安装包" }
        check(candidate.packageName == context.packageName) { "安装包应用名不匹配" }
        check(candidate.versionName == version && candidate.longVersionCode > installed.longVersionCode) {
            "安装包版本不匹配"
        }
        val signers = installed.signingInfo?.apkContentsSigners?.toSet()
        check(!signers.isNullOrEmpty() && signers == candidate.signingInfo?.apkContentsSigners?.toSet()) {
            "安装包签名与当前应用不一致"
        }
    }
}
