package com.navipilot.amap2tesla.privileged

/**
 * 自有常驻 shell 特权守护进程与 App 进程之间的接口契约。
 *
 * 每次修改 `IPrivilegedDisplayService.aidl` 的方法签名或语义时递增 [INTERFACE_VERSION]，
 * App 侧通过 `PING` / `probeCapabilities()` 中的 `iface=N` 识别旧版守护进程并自动重启。
 */
object PrivilegedContract {
    const val INTERFACE_VERSION = 5

    const val METHOD_REGISTER_DAEMON = "registerDaemon"
    const val EXTRA_DISPLAY_BINDER = "displayBinder"
    const val EXTRA_LOGCAT_BINDER = "logcatBinder"
    const val EXTRA_INTERFACE_VERSION = "ifaceVersion"
    const val EXTRA_DAEMON_UID = "daemonUid"
    const val EXTRA_DAEMON_PID = "daemonPid"
    const val EXTRA_ACCEPTED = "accepted"

    fun daemonTcpPort(packageName: String): Int =
        if (packageName.endsWith(".debug")) 18092 else 18091
}

internal fun parseInterfaceVersion(probe: String): Int {
    val match = Regex("""iface=(\d+)""").find(probe) ?: return 0
    return match.groupValues[1].toIntOrNull() ?: 0
}
