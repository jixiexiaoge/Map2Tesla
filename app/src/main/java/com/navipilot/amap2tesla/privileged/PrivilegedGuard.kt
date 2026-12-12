package com.navipilot.amap2tesla.privileged

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.os.Process
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

internal enum class CallerDecision { ALLOW, UNVERIFIED, DENY }

/**
 * 调用方 UID 闸门（缓存 + 未命中实时重查，避免卸载重装后 UID 变更被误拒）。
 */
internal class HostUidGate(private val resolveHostUids: () -> Set<Int>) {

    @Volatile
    private var cachedHostUids: Set<Int> = emptySet()

    fun decide(callerUid: Int, selfUid: Int): CallerDecision {
        if (callerUid == selfUid || callerUid == SYSTEM_UID || callerUid == ROOT_UID) {
            return CallerDecision.ALLOW
        }
        if (matches(cachedHostUids, callerUid)) return CallerDecision.ALLOW

        val fresh = runCatching(resolveHostUids).getOrDefault(emptySet())
        cachedHostUids = fresh
        if (matches(fresh, callerUid)) return CallerDecision.ALLOW
        return if (fresh.isEmpty()) CallerDecision.UNVERIFIED else CallerDecision.DENY
    }

    private fun matches(hostUids: Set<Int>, callerUid: Int): Boolean {
        if (callerUid in hostUids) return true
        val callerAppId = callerUid % PER_USER_RANGE
        for (hostUid in hostUids) {
            if (hostUid % PER_USER_RANGE == callerAppId) return true
        }
        return false
    }

    private companion object {
        const val SYSTEM_UID = 1000
        const val ROOT_UID = 0
        const val PER_USER_RANGE = 100000
    }
}

/**
 * 有界、带超时的 `sh -c` 执行（先起读线程再 waitFor，防止大输出写满管道死锁）。
 */
internal object ShellRunner {

    class Result(val exitCode: Int, val output: String, val truncated: Boolean = false)

    fun run(command: String, timeoutSeconds: Long, maxOutputChars: Int = MAX_OUTPUT_CHARS): Result {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()

            val buffer = StringBuilder()
            val truncated = AtomicBoolean(false)
            val readerDone = AtomicBoolean(false)
            Thread {
                try {
                    BufferedReader(InputStreamReader(process.inputStream, CHARSETS_UTF8)).use { br ->
                        val chunk = CharArray(8192)
                        while (true) {
                            val read = br.read(chunk)
                            if (read < 0) break
                            synchronized(buffer) {
                                val room = maxOutputChars - buffer.length
                                if (room < read) truncated.set(true)
                                buffer.append(chunk, 0, min(room.coerceAtLeast(0), read))
                            }
                        }
                    }
                } catch (_: Throwable) {
                    // Process killed or closed stream.
                } finally {
                    readerDone.set(true)
                }
            }.apply {
                isDaemon = true
                name = "PrivilegedShellReader"
                start()
            }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(1, TimeUnit.SECONDS)
                return Result(-1, "命令超时：$command")
            }
            var waitedMs = 0
            while (!readerDone.get() && waitedMs < READER_DRAIN_TIMEOUT_MS) {
                Thread.sleep(25)
                waitedMs += 25
            }
            val output = synchronized(buffer) { buffer.toString().trim() }
            Result(process.exitValue(), output, truncated.get())
        } catch (error: Throwable) {
            Result(-1, error.rootMessage())
        }
    }

    private const val CHARSETS_UTF8 = "UTF-8"
    private const val MAX_OUTPUT_CHARS = 400_000
    private const val READER_DRAIN_TIMEOUT_MS = 1_000
}

internal fun shellSystemContext(): Context {
    val activityThread = Class.forName("android.app.ActivityThread")
    val thread = activityThread.getMethod("currentActivityThread").invoke(null)
        ?: activityThread.getMethod("systemMain").invoke(null)
    val systemBase = activityThread.getMethod("getSystemContext").invoke(thread) as Context
    val base = runCatching {
        systemBase.createPackageContext(SHELL_PACKAGE, Context.CONTEXT_IGNORE_SECURITY)
    }.getOrDefault(systemBase)
    return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
        val attributionSource = AttributionSource.Builder(Process.myUid())
            .setPackageName(SHELL_PACKAGE)
            .build()
        ShellContext(base, attributionSource)
    } else {
        LegacyShellContext(base)
    }
}

internal val HOST_PACKAGES = listOf(
    "com.jixiexiaoge.map2tesla",
    "com.jixiexiaoge.map2tesla.debug",
)
internal const val SHELL_PACKAGE = "com.android.shell"

@Suppress("DEPRECATION")
internal fun resolveHostUidsFromPackageManager(pm: android.content.pm.PackageManager): Set<Int> =
    HOST_PACKAGES.mapNotNull { pkg -> runCatching { pm.getPackageUid(pkg, 0) }.getOrNull() }.toSet()

internal class ShellContext(
    base: Context,
    private val shellAttributionSource: AttributionSource,
) : ContextWrapper(base) {
    override fun getPackageName(): String = SHELL_PACKAGE

    override fun getOpPackageName(): String = SHELL_PACKAGE

    override fun getAttributionTag(): String? = null

    override fun getAttributionSource(): AttributionSource = shellAttributionSource
}

internal class LegacyShellContext(base: Context) : ContextWrapper(base) {
    override fun getPackageName(): String = SHELL_PACKAGE

    override fun getOpPackageName(): String = SHELL_PACKAGE
}

internal fun Throwable.rootMessage(): String {
    var current: Throwable = this
    while (current.cause != null) current = current.cause!!
    return current.message ?: current.javaClass.simpleName
}
