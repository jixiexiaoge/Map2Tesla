package com.navipilot.amap2tesla

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.navipilot.amap2tesla.projection.ProjectionService
import com.navipilot.amap2tesla.network.TeslaVirtualIpService
import rikka.shizuku.Shizuku

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var shizukuStatus: TextView
    private lateinit var amapStatus: TextView
    private lateinit var projectionStatus: TextView
    private lateinit var address: TextView
    private lateinit var vpnStatus: TextView
    private lateinit var modeHelp: TextView
    private var selectedMode = ConnectionMode.LAN

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refreshUi() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener { refreshUi() }
    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { _, _ -> refreshUi() }

    private val refreshTask = object : Runnable {
        override fun run() {
            refreshUi()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildContentView())
        selectedMode = ConnectionMode.load(this)
        updateModeHelp()

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)

        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
        handleDebugIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDebugIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        handler.post(refreshTask)
    }

    override fun onPause() {
        handler.removeCallbacks(refreshTask)
        super.onPause()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        super.onDestroy()
    }

    private fun buildContentView(): ScrollView {
        val padding = dp(20)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        root.addView(TextView(this).apply {
            text = "Amap2Tesla"
            textSize = 28f
            setTextColor(Color.rgb(20, 70, 130))
        }, matchWrap())

        root.addView(TextView(this).apply {
            text = "高德车机版独立虚拟屏投送到 Tesla 浏览器"
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(24))
        }, matchWrap())

        shizukuStatus = addStatus(root, "Shizuku / Stellar")
        amapStatus = addStatus(root, "高德地图车机版")
        projectionStatus = addStatus(root, "投屏状态")
        address = addStatus(root, "车机访问地址")
        vpnStatus = addStatus(root, "Tesla 固定地址")

        root.addView(TextView(this).apply {
            text = "连接模式"
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(18), 0, dp(2))
        }, matchWrap())

        val lanMode = RadioButton(this).apply {
            id = View.generateViewId()
            text = "普通局域网（电脑 / iPad）"
        }
        val teslaMode = RadioButton(this).apply {
            id = View.generateViewId()
            text = "Tesla 模式（手机热点 + 固定地址引导）"
        }
        root.addView(RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            addView(lanMode)
            addView(teslaMode)
            check(if (ConnectionMode.load(this@MainActivity) == ConnectionMode.TESLA) {
                teslaMode.id
            } else {
                lanMode.id
            })
            setOnCheckedChangeListener { _, checkedId ->
                selectedMode = if (checkedId == teslaMode.id) {
                    ConnectionMode.TESLA
                } else {
                    ConnectionMode.LAN
                }
                ConnectionMode.save(this@MainActivity, selectedMode)
                updateModeHelp()
            }
        }, matchWrap())

        modeHelp = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.rgb(90, 70, 20))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.rgb(255, 247, 220))
        }
        root.addView(modeHelp, matchWrap(top = 8))

        root.addView(Button(this).apply {
            text = "授权 / 重新检测"
            setOnClickListener { requestShizukuPermission() }
        }, matchWrap(top = 20))

        root.addView(Button(this).apply {
            text = "开始投屏"
            setOnClickListener {
                if (!isShizukuAuthorized()) {
                    requestShizukuPermission()
                    return@setOnClickListener
                }
                if (!isAmapInstalled()) {
                    Toast.makeText(this@MainActivity, "请先安装高德地图车机版", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                startForSelectedMode()
            }
        }, matchWrap(top = 10))

        root.addView(Button(this).apply {
            text = "停止投屏"
            setOnClickListener {
                ProjectionService.stop(this@MainActivity)
                TeslaVirtualIpService.stop(this@MainActivity)
            }
        }, matchWrap(top = 10))

        root.addView(Button(this).apply {
            text = "打开通知设置"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                })
            }
        }, matchWrap(top = 10))

        return ScrollView(this).apply { addView(root) }
    }

    private fun addStatus(parent: LinearLayout, title: String): TextView {
        val label = TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(Color.DKGRAY)
            setPadding(0, dp(10), 0, dp(2))
        }
        parent.addView(label, matchWrap())
        return TextView(this).also {
            it.textSize = 17f
            it.setTextColor(Color.BLACK)
            it.setTextIsSelectable(true)
            parent.addView(it, matchWrap())
        }
    }

    private fun refreshUi() {
        shizukuStatus.text = when {
            !Shizuku.pingBinder() -> "未运行"
            !isShizukuAuthorized() -> "未授权"
            else -> "已授权，等待/已连接特权服务"
        }
        amapStatus.text = if (isAmapInstalled()) "已安装" else "未安装（com.autonavi.amapauto）"
        projectionStatus.text = ProjectionState.status
        address.text = ProjectionState.accessUrl ?: "服务启动后显示"
        vpnStatus.text = if (TeslaVirtualIpService.isReady()) {
            "${TeslaVirtualIpService.CLIENT_ADDRESS} 已就绪"
        } else {
            "未启用"
        }
    }

    private fun startForSelectedMode() {
        if (selectedMode == ConnectionMode.LAN) {
            ProjectionService.start(this, selectedMode)
            return
        }

        val permissionIntent = VpnService.prepare(this)
        if (permissionIntent != null) {
            startActivityForResult(permissionIntent, REQUEST_TESLA_VPN)
        } else {
            startTeslaProjection()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_TESLA_VPN) return
        if (resultCode == RESULT_OK) {
            startTeslaProjection()
        } else {
            Toast.makeText(this, "Tesla 模式需要允许临时 VPN", Toast.LENGTH_LONG).show()
        }
    }

    private fun startTeslaProjection() {
        TeslaVirtualIpService.start(this)
        handler.postDelayed(
            {
                if (TeslaVirtualIpService.isReady()) {
                    ProjectionService.start(this, ConnectionMode.TESLA)
                } else {
                    Toast.makeText(
                        this,
                        "固定访问地址创建失败，请关闭其他 VPN 后重试",
                        Toast.LENGTH_LONG
                    ).show()
                }
            },
            500
        )
    }

    private fun updateModeHelp() {
        if (!::modeHelp.isInitialized) return
        modeHelp.text = if (selectedMode == ConnectionMode.TESLA) {
            """
            Tesla 模式步骤：
            1. 手机开启热点，Tesla 连接该热点。
            2. 启动时允许 Amap2Tesla 短暂建立 VPN，以注册固定地址；活动 VPN 随后会自动退出，不接管网络流量。
            3. Tesla 浏览器打开 http://99.99.99.99:8080/。
            """.trimIndent()
        } else {
            "普通模式适合电脑、iPad 和允许访问热点局域网 IP 的浏览器。"
        }
    }

    private fun requestShizukuPermission() {
        if (!Shizuku.pingBinder()) {
            Toast.makeText(this, "请先启动 Shizuku 或兼容的 Stellar 服务", Toast.LENGTH_LONG).show()
            return
        }

        if (isShizukuAuthorized()) {
            Toast.makeText(this, "特权服务已授权", Toast.LENGTH_SHORT).show()
            return
        }
        Shizuku.requestPermission(REQUEST_SHIZUKU)
    }

    private fun handleDebugIntent(intent: Intent?) {
        if (BuildConfig.DEBUG && intent?.getBooleanExtra(DEBUG_START_PROJECTION, false) == true) {
            intent.removeExtra(DEBUG_START_PROJECTION)
            handler.post { ProjectionService.start(this) }
        }
    }

    private fun isShizukuAuthorized(): Boolean {
        return try {
            Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    private fun isAmapInstalled(): Boolean {
        return try {
            packageManager.getPackageInfo("com.autonavi.amapauto", 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun matchWrap(top: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(top) }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_SHIZUKU = 1001
        private const val REQUEST_NOTIFICATIONS = 1002
        private const val REQUEST_TESLA_VPN = 1003
        private const val DEBUG_START_PROJECTION = "debug_start_projection"
    }
}
