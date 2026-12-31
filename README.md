<div align="center">

# Map2Tesla · 特投屏

**把手机里的地图放到特斯拉大屏上，直接在车机浏览器里点按、拖动、切换应用。**

Use Android apps in your Tesla browser. No car-side install, no hardware changes.

[![Map2Tesla 实车投屏：左侧保留特斯拉车辆信息，右侧浏览器显示 Android 地图](images/map2tesla-cover.jpg)](images/map2tesla-cover.jpg)

[![Download APK v9.1 arm64](https://img.shields.io/badge/Download_APK-v9.1_arm64-087F70?style=for-the-badge&logo=android&logoColor=white)](https://github.com/jixiexiaoge/Map2Tesla/releases/download/v9.1/Map2Tesla-v9.1-arm64.apk)
[![GitHub Stars](https://img.shields.io/github/stars/jixiexiaoge/Map2Tesla?style=for-the-badge&color=F3B547)](https://github.com/jixiexiaoge/Map2Tesla/stargazers)
[![Fork on GitHub](https://img.shields.io/badge/Fork_on-GitHub-263445?style=for-the-badge&logo=github)](https://github.com/jixiexiaoge/Map2Tesla/fork)

**[下载最新版 · Releases](https://github.com/jixiexiaoge/Map2Tesla/releases/latest) · [快速上手](#start) · [English](#english) · [参与开发 · Contribute](#contribute) · [GPL-3.0](LICENSE)**

</div>

---

## 一块大屏，两种用法

| 在浏览器里切换应用（旧版示意） · Previous app dock | 在车机上看地图 · In-car map |
| :--- | :--- |
| [![浏览器左侧应用栏与长途路线规划](images/browser-dock.jpg)](images/browser-dock.jpg) | [![特斯拉屏幕实拍，浏览器内显示立体道路和楼宇](images/tesla-map.jpg)](images/tesla-map.jpg) |
| 在手机上选择常用应用，在车机桌面点击图标切换。 | 地图由手机运行，车机只需打开网页。 |

<sub>实车照片和浏览器截图来自项目早期版本，界面以当前 APK 为准。点击图片可放大。</sub>

手机为投屏应用单独创建虚拟屏，不需要把整个手机桌面镜像到车上。**免费、无广告、无时长限制**，投屏画面走本地热点或局域网，不需要账号或自建服务器。

- **车机桌面**：手机「投屏」页点＋添加应用，填满后自动增加一行。左下角悬浮条依次为帧率、悬浮、后台、主屏。点帧率可进入全屏，返回桌面不会关闭导航。
- **地图不让位**：把第二个应用放进可拖动的画中画，主副屏可以交换。每个应用都可以单独调字号。
- **上车少点几次**：绑定车载蓝牙后可自动启动投屏，断开后延时停止。Intel 车机沿用 MJPEG，浏览器断流后可重连。
- **有 OpenPilot 才需要打开「领航」**：连接兼容设备后，可接收高德或腾讯车机版导航数据、查看车端反馈和回放行程。普通投屏不需要 OpenPilot。

<a id="start"></a>

### 三步上手

1. **手机安装**：[下载 v9.1 APK（arm64，约 4.7 MiB）](https://github.com/jixiexiaoge/Map2Tesla/releases/download/v9.1/Map2Tesla-v9.1-arm64.apk)。推荐 Android 12+，在「准备」页按提示开启无线调试并配对，无需 Root 或 Shizuku。Android 10/11 投屏需要已运行的特权服务或已授权的 Root 环境。
2. **选一个应用**：在「投屏」页添加地图，选择 Tesla 模式，首次按提示授权并启动投屏。
3. **车机打开网页**：连接手机热点，在车机浏览器输入 `http://6.6.6.6:8080` 并收藏。也可以选局域网模式，使用手机上显示的实际地址。

> 请停车后操作，仅在可信网络中使用。通知横幅默认关闭，开启后同一网络中能访问投屏页面的设备也可能看到通知。领航功能不能替代驾驶员判断。

<details>
<summary>版本记录 · v9.1 与历史功能变更</summary>

### v9.1 更新亮点

- 领航页用紧凑状态区代替大仪表，展示连接、转向辅助、纵向辅助和车端导航状态。点击 OpenPilot 行管理设备。
- 并排对比手机调速目标与车端建议，按需展示车端告警、区间测速和变道阶段。建议速度不代表车辆实际执行速度；缺失或过期的车端数据以「—」表示。

### v9.0 更新亮点

- 全新车机桌面采用深石墨与雾蓝曲面壁纸。应用每行三个，时间与日期并排显示，底部保留「机械小鸽 开发」署名。
- 左下角竖向悬浮条集成帧率、悬浮、后台和主屏。返回桌面时暂停隐藏的视频流，不关闭投屏应用。
- 手机端应用位填满后自动增加一行，保留已有的应用顺序和独立 DPI 设置。

- 底栏新增「彻底退出」。确认后停止投屏、领航和特权服务，并尝试强制关闭本次投屏使用的应用（含画中画）。请先停车并保存内容。普通停止投屏不会批量关闭应用。
- 修复投屏应用重新应用兼容设置时被系统终止、导致高德车机版反复重启的问题。

### v8.6 更新亮点

- 准备、投屏、领航和行程中心统一视觉样式，优化窄屏回放工具栏和大字体排版。
- 改进首次选应用和蓝牙自动投屏，显示实际投屏状态，行程视频下载支持取消。

### v8.5 更新亮点

- **Tesla 固定地址**：手动投屏和蓝牙自启都要等临时 VPN 退出、本应用持有的接口仍然有效且 `6.6.6.6` 复查通过。超时会提示重试，不再显示协程内部错误。
- **旧系统兼容**：Android 10/11 不再显示不可用的无线配对入口，保留已有服务检测和已授权的 Root 激活路径。内置无线配对需要 Android 12+。
- **开源构建**：Android 应用、MJPEG 播放器、OpenPilot 领航、行程模块、可选 Flask 服务和测试均在本仓库。投屏无需部署服务端。Intel 车机继续使用 MJPEG。

### v8.4 更新亮点

- **投屏与画中画**：保留 Intel 车机适用的 MJPEG。视频断流时独立重试，支持手动重连；主副屏交换失败时尝试恢复原布局，修正 DPI 状态与蓝牙断连时序。
- **通知隐私**：升级后默认关闭横幅。需在系统设置中授权，正文另行开启。仅投屏时转发，同一网络中能访问投屏服务的设备也可能看到通知。可在系统设置中撤销旧版通知访问权限。
- **领航与行程**：分开显示地图数据和车机连接状态，智能调速不再覆盖原始限速。行程按设备保存，临时文件清理与离线档案删除分开，删除前需确认。
- **界面与更新**：准备页精简就绪信息，投屏槽位支持显式编辑与确认 DPI。更新包下载后核对官方大小、SHA-256、包名、版本和签名。

### v8.3 历史更新（通知授权、缓存清理已在 v8.4 调整）

- **虚拟屏启动兼容性全面增强 & 报错透传**：启动前自动应用 `am compat` 横屏缩放策略并迁移主屏已有任务，支持全屏窗口模式自动降级及开屏防逃逸补迁移；启动失败时直接透传真实 `am start` 错误详情，提升 MIUI / ColorOS / OriginOS 兼容性。
- **手机通知车机顶部横幅**：新增 `CarNotificationListenerService`（投屏启动时特权服务自动授权，过滤常驻与系统通知），手机来微信/短信时在特斯拉浏览器顶部弹出 6 秒磨砂横幅，点击已配置应用可直接切换。
- **单槽位自定义 DPI**：6 个自定义应用槽位支持独立选择 `小字180 / 标准240 / 大字300`，切屏自动生效。
- **蓝牙自动启停联动领航服务**：蓝牙自动启停卡片新增「同步自动启停领航服务」开关，上车连蓝牙无感同时拉起投屏与领航，下车自动停止。
- **国内更新下载镜像兜底**：应用内更新下载失败时自动轮询国内加速镜像，并提供「浏览器打开下载页」兜底按钮。
- **行车记录一键清缓存 & 后台线程修复**：行程中心顶栏新增本地缓存大小显示与一键清理；修复停止领航时 `EngineLogProbe` 未停止的问题。

### v8.2 更新亮点

- **准备页 / 投屏页紧凑化改版**：合并顶部标题栏，收紧卡片边距与圆角，准备页环境检测项精简为单行布局，同屏信息密度更高。
- **CarPlay 替代提示**：已在投屏页底部注明内置 CarPlay 已移除，如需投屏 CarPlay，建议安装 **CarMore**、**CarUp**、**Display** 等支持 CarPlay 的工具并通过投屏槽位启动即可。
- **细节修复**：修复准备页将可选项误计入缺失数量的问题，并修正浅色引导弹窗文字对比度。

### v8.1 / v8.0 更新亮点

- **全新「领航」页面（Pilot）**：
  - **高德车机版 / 腾讯车机版双源自动识别**：后台运行时自动抓取导航路况、限速、转向与目的地数据，页面实时展示当前模式（未启动导航 / 高德模式 / 腾讯模式）与数据状态，支持点击切换「自动 / 锁定高德 / 锁定腾讯」。
  - **局域网 OpenPilot 自动发现与三端口互联**：自动扫描局域网车机 IP（也支持手动指定），打通 `7000`（实时仪表盘遥测 / ATC 参数 / 目的地推送）、`7714`（导航流）与 `7706`（心跳 / 变道控车 / GPS 兜底）。
  - **顶部全宽实时驾驶仪表卡**：无外框深色沉浸仪表，实时展示车速、限速、车道几何、跟车与连接状态，点击设备徽章即可快速管理端口与 IP。
  - **全满 3×3 九宫格快捷控车**：
    - 第一排：**自动超车**（接入 `CompactTelemetry` 实时决策评估）、**智能调速**（动态限速下发 + 高速匝道提前减速）、**ATC 档位切换**（0~3 档）；
    - 第二排：**向左变道**、**向右变道**、**语音播报开关**（内置 7 套变道/超车/确认原生 MP3 音效 + 转向灯盲区有车中文 TTS 提醒）；
    - 第三排：**一键回家**、**一键去公司**（长按编辑，支持「使用当前定位」一键填入 WGS-84 坐标）、**行车记录**（全屏沉浸式行程列表、Media3 视频回放与 HUD 轨迹同步，支持系统返回键退出）。
- **前台保活与极简统一体验**：新增 `PilotForegroundService` 后台保活（适配 Android 14+），领航页与准备/投屏页统一极简浅色风格，底部三 Tab 导航栏高度优化为紧凑 `54dp`，支持全应用中英文双语切换。

### v7.x 核心特性继承

- **极简浅色 UI & 轻量精简**：专注车载虚拟屏投屏与 OpenPilot 领航体验。
- **虚拟屏按需休眠与自动唤醒（`DisplayIdleTracker`）**：车机浏览器关闭或切走超过 **60 秒** 无连接时，自动释放主/副虚拟屏、编码器与 `WakeLock`，仅保留轻量 HTTP 服务待命；浏览器重新打开即**秒级自动唤醒**，大幅降低发热与耗电。
- **自适应画质 + 拥塞降质 + 静止降帧（`QualityController`）**：弱网波动不卡死，静止画面自动降频省电。
- **双虚拟屏画中画 + 后台任务管理**：主屏 `1168×912` + 副屏 `432×768` 独立渲染编码，支持自由左右磁吸拖放、折叠停编与车机端后台任务一键切换/结束。
- **车载蓝牙无感自动启停 & 静默防外放（`QuietSpeakerGuard`）**：上车连蓝牙自动开投、下车断开延时停投，投屏期间自动静音手机扬声器外放（蓝牙音频正常放行）。
- **原生内置无线 ADB & 应用内 GitHub 更新**：彻底摆脱 Stellar / Shizuku 第三方依赖，支持应用内一键检测并下载最新 GitHub Release APK。

</details>

---

<a id="english"></a>

## English Guide

Map2Tesla runs selected apps on a separate Android display instead of mirroring your whole phone. Keep a map open, drag a second app into picture-in-picture, and control both from the Tesla touchscreen. The MJPEG stream stays on your local network and works with Intel-based Tesla browsers. **No subscription, account or server required.**

### Quick start

1. Park first. [Install the arm64 APK](https://github.com/jixiexiaoge/Map2Tesla/releases/download/v9.1/Map2Tesla-v9.1-arm64.apk). On Android 12+, open **Setup** and pair via **Wireless debugging** without root. Android 10/11 require an existing privileged daemon or authorized root access.
2. Under **Cast**, pick an app, select **Tesla** mode, grant the requested permission and start casting.
3. Connect the car to your phone hotspot and bookmark `http://6.6.6.6:8080`. On a trusted LAN, use the address shown in the app instead.

Bluetooth auto-start and the OpenPilot companion are optional. Notification banners are off by default; other devices on the same network may see them if enabled. Set up while parked and stay attentive when driving.

<details>
<summary>Release notes and feature details</summary>

### What's New in v9.1

Pilot now shows assistance and navigation status, phone targets alongside vehicle suggestions, and contextual alerts. Suggestions do not confirm actuation. Missing or stale readings show a dash.

### What's New in v9.0

- A graphite and mist-blue browser desktop shows three apps per row, a compact clock and a vertical four-button dock.
- The phone adds app slots as needed. Returning to the desktop pauses hidden video streams without closing apps.

- **Exit** stops casting, Pilot and the privileged daemon, and attempts to force-stop apps used for casting, including PiP. Park and save your work before confirming.
- Reapplying display compatibility settings no longer kills running apps such as AMap Auto.

### What's New in v8.6

- Refreshed Setup, Cast, Pilot and Trip Center, with more room for large text and playback controls on narrow screens.
- Improved first-run app selection, Bluetooth auto-start and live casting status. Trip video downloads can now be cancelled.

### What's New in v8.5

- Manual and Bluetooth starts wait for the temporary VPN to retire, then verify both the app-owned descriptor and `6.6.6.6`. A timeout now prompts a retry.
- Android 10/11 no longer offer unsupported wireless pairing. Existing daemon detection and authorized root activation remain available.
- The source tree includes the Android app, MJPEG player, OpenPilot integration, trip tools, optional Flask service and tests. Casting works without the service.

### What's New in v8.4

- MJPEG reconnection now works independently of health polling. PiP rollback, Bluetooth disconnect handling and per-slot DPI settings have been improved.
- Notification forwarding is off by default, with separate opt-in for content. Other devices on the same network may see forwarded messages. Revoke previous access in Android settings if not needed.
- Navigation source status and speed policy are separate from raw map data. Clearing temporary files preserves offline trips. APK updates are checked against GitHub metadata and the installed app signature.

### What's New in v8.2

- **Compact Setup & Cast Pages**: Merged top header bar, tighter card padding/spacing, and single-row environment check items on the Setup page.
- **CarPlay Alternative Tip**: Added a clear note at the bottom of the Cast page explaining that built-in CarPlay has been removed and recommending CarPlay companion tools such as **CarMore**, **CarUp**, or **Display** launched through the app slots.
- **UI & Counter Fixes**: Fixed the Setup missing-item counter so optional checks are excluded, and corrected light-dialog text contrast.

### What's New in v8.1 / v8.0

- **Dedicated Pilot Tab (`领航`)**:
  - **Auto Dual-Map Ingestion**: Automatically detects and captures navigation data from **Amap Auto** and **Tencent Auto** in the background, displaying active mode and live data-received badges with one-tap mode switching (Auto / Amap / Tencent).
  - **OpenPilot LAN Discovery & 3-Port Sync**: Auto-discovers LAN OpenPilot hosts (with manual IP override) and bridges port `7000` (telemetry dashboard, ATC params, destination push), `7714` (navigation stream), and `7706` (heartbeat, lane-change commands, GPS fallback).
  - **Full-Width Live Driving Dashboard**: Edge-to-edge dark dashboard card at the top showing speed, limits, lane geometry, and connection status.
  - **Full 3×3 Quick Control Grid**: **Auto Overtake** (live `CompactTelemetry` decision loop), **Smart Speed** (dynamic speed limit sync + highway ramp pre-deceleration), **ATC Mode (0–3)**, **Lane Change Left / Right**, **Voice Prompts** (7 built-in MP3 audio cues + blind-spot TTS warnings), **Go Home / Go Work** (with one-tap current GPS fill), and full-screen **Trip Center** dashcam replay powered by Media3.
- **Compact Navigation & Bilingual Polish**: Compact `54dp` 3-tab bottom bar, foreground service keep-alive (`PilotForegroundService`), and full CN/EN support.

### Core Highlights

| Feature | Implementation | Why It Matters |
| :--- | :--- | :--- |
| **On-Demand Idle Sleep** | `DisplayIdleTracker` releases displays, encoders & `WakeLock` after 60s idle | Prevents overheating and battery drain when you park or leave the browser; instant auto-wake on reconnect |
| **Dual-Screen PiP** | Independent **Main `1168×912`** + **PiP `432×768`** virtual displays | Run full-screen maps alongside a draggable vertical floating app with magnetic left/right docking |
| **Adaptive Quality Control** | `QualityController` congestion downgrade + static-frame throttling | Keeps touch response smooth over unstable hotspots while saving battery on static screens |
| **Browser desktop** | Floating bottom-left controls: FPS, PiP, Tasks and Home | Choose apps on the phone. Tap FPS for fullscreen or Home to return to the desktop without closing navigation. |
| **Bluetooth Auto-Start/Stop** | Monitors paired car Bluetooth connect/disconnect events | Hands-free launch when entering the car and delayed auto-stop after leaving |
| **Quiet Phone Speaker Guard** | `QuietSpeakerGuard` mutes phone speaker when no BT/headset audio is active | Prevents audio leaking from the phone speaker while preserving Tesla Bluetooth audio |
| **Built-in Wireless ADB** | In-app Wireless Debugging pairing & `PrivilegedDaemonHost` | Zero dependency on third-party tools like Shizuku or Stellar |
| **Fixed Tesla URL** | `http://6.6.6.6:8080` (Tesla Mode) or auto-detected LAN IPv4 | Bookmark once in the Tesla browser; non-persistent VPN setup never routes normal phone traffic |
| **Compact & Fast** | R8-shrunk arm64 Release APK (with Media3 & Pilot engine) | Built-in GitHub Release update checker |

</details>

---

<a id="contribute"></a>

## 一起改进 · Contribute

**用过这款车机？** 欢迎 [分享兼容性反馈](https://github.com/jixiexiaoge/Map2Tesla/issues/new)：手机型号、Android 版本、车机处理器（Intel / AMD）、连接模式，以及哪些操作成功或失败。截图请遮住车牌、位置和通知。觉得有用，欢迎点一下 **Star**。

**想试试自己的设计？** [Fork 项目](https://github.com/jixiexiaoge/Map2Tesla/fork)，从 [浏览器播放器](app/src/main/assets/amap2tesla_player.html) 和 [交互测试](app/src/test/js/player.test.cjs) 入手。只改播放器时，用 Node.js 就能先跑测试，无需连接车机。

**First contribution?** [Report a device combination](https://github.com/jixiexiaoge/Map2Tesla/issues/new) or [fork the repo](https://github.com/jixiexiaoge/Map2Tesla/fork) and try the player tests below. For UI changes, include a before/after screenshot with personal information removed.

<details>
<summary>技术架构一览 · Architecture</summary>

```text
┌──────────────────────────────────────────────────────────────────────┐
│                  Android Phone · 特投屏 9.1 / Map2Tesla               │
│                                                                      │
│  [ProjectionHome (Minimal Compose UI · Touchpad · BT Auto · Locale)] │
│        │                                                             │
│        ├──► [AdbWirelessActivator] ──► [PrivilegedDaemonHost (shell)]│
│        │                                 ├─ Main (1168×912) & PiP    │
│        │                                 ├─ Launch / Switch / Stop   │
│        │                                 └─ Dual-Display Input Inject│
│        │                                                             │
│        ├──► [ProjectionService]                                      │
│        │      ├─ [DisplayIdleTracker]     60s Idle Sleep / Auto-Wake │
│        │      ├─ [QuietSpeakerGuard]      Phone Speaker Mute Guard   │
│        │      └─ [MjpegEncoder + QualityController] ─► [FrameStore×2]│
│        │                                                             │
│        └──► [TeslaVirtualIpService (6.6.6.6)] + [LocalProjectionServer]
│                                                  ├─ HTTP /stream & /stream2
│                                                  ├─ HTTP /health     │
│                                                  └─ WS   Control/Tasks
└──────────────────────────────────┬───────────────────────────────────┘
                                   │  100% Local Hotspot / LAN (No Cloud)
                                   ▼
┌──────────────────────────────────────────────────────────────────────┐
│            Tesla In-Car Browser / Any Modern Browser (Zero Install)  │
│  Full-screen 1168×912 + Draggable PiP + Task Manager + Unified Dock  │
└──────────────────────────────────────────────────────────────────────┘
```

---

</details>

## 开发者构建指南 · Build From Source

安装 JDK 21（Gradle Daemon）、Android SDK Platform 36、NDK 和 CMake 3.22.1。设置 `ANDROID_HOME` 或在本机 `local.properties` 配置 `sdk.dir`。Debug 构建不需要发布签名。

Use JDK 21 for the Gradle daemon, Android SDK Platform 36, NDK and CMake 3.22.1. Set `ANDROID_HOME` or `sdk.dir` in your local `local.properties`. Debug builds need no release credentials.

| 目录 / Path | 内容 / Contents |
|---|---|
| [app/src/main](app/src/main) | Android UI、投屏、领航与行程 / Android UI, casting, pilot and trips |
| [amap2tesla_player.html](app/src/main/assets/amap2tesla_player.html) | 车机浏览器播放器 / In-car MJPEG player |
| [app/src/test](app/src/test) | Android 与播放器测试 / JVM and Node.js tests |
| [web/commerce](web/commerce/README.md) | 可选的官网与赞助服务 / Optional website and sponsorship service |

```powershell
git clone https://github.com/jixiexiaoge/Map2Tesla.git
cd Map2Tesla

# Run unit tests / 运行单元测试
.\gradlew.bat :app:testDebugUnitTest detekt :app:lintDebug
node --test app\src\test\js\player.test.cjs

# Optional Flask tests / 可选服务端测试
py -3 -m pip install -r web\commerce\requirements.txt
py -3 -m unittest discover -s web\commerce\tests -p "test_*.py"

# Build Debug APK / 构建 Debug 包
.\gradlew.bat :app:assembleDebug

# Build Release APK (R8 shrunk) / 构建 Release 包
.\gradlew.bat :app:assembleRelease
```

> Replace `.\gradlew.bat` with `./gradlew` on macOS/Linux. Default ABI is `arm64-v8a`; pass `-Pnavipilot.abis="arm64-v8a,armeabi-v7a"` for dual-ABI builds.  
> Release 签名使用自己的密钥，在本机 `local.properties` 设置 `RELEASE_STORE_FILE`、`RELEASE_STORE_PASSWORD`、`RELEASE_KEY_ALIAS` 和 `RELEASE_KEY_PASSWORD`。不要提交签名文件、服务端密钥或用户数据库。
>
> Use your own signing key for release builds. Keep signing material, service credentials and user databases out of Git.

---

## 反馈、致谢与开源许可 · Feedback, Credits & License

- **Feedback & Ideas / 反馈与建议**：欢迎提交 [GitHub Issues](https://github.com/jixiexiaoge/Map2Tesla/issues) 或发送邮件至 **[zhudongjer@gmail.com](mailto:zhudongjer@gmail.com)** · 作者主页：[github.com/jixiexiaoge](https://github.com/jixiexiaoge)。
- **Credits / 致谢**：感谢开源项目 [DD-Remote](https://github.com/ybblab/DD-Remote) 在极简交互、空闲虚拟屏休眠与自适应码控思路上的启发。
- **License / 开源协议**：Licensed under **GNU GPL v3.0** ([LICENSE](LICENSE)); prior MIT notice retained in [LICENSE-MIT](LICENSE-MIT); third-party notices in `app/src/main/assets/third_party_licenses/`.

---

<div align="center">

**如果「特投屏 / Map2Tesla」帮到了你，欢迎点个 Star ⭐ 支持持续更新！**  
**If Map2Tesla helps your drive, please consider giving it a Star ⭐!**

</div>
