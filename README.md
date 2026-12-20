<div align="center">

# 特投屏 7.1 · Map2Tesla

### 让特斯拉大屏秒变「高清双屏安卓车机」 · Turn Your Tesla Screen into an HD Dual-Screen Android Head Unit

**免 Root · 免 Stellar/Shizuku · 双屏画中画 · 按需休眠省电 · 中英双语 · 仅 2.45 MB · 永久免费 · 零广告**  
**No Root · No Shizuku · Dual-Screen PiP · Auto Idle Sleep · Bilingual CN/EN · 2.45 MB · Free Forever · Zero Ads**

[![Version](https://img.shields.io/badge/Version-7.1-0EA5E9?style=for-the-badge)](https://github.com/jixiexiaoge/Map2Tesla/releases)
[![APK Size](https://img.shields.io/badge/APK-2.45%20MB-10B981?style=for-the-badge)](https://github.com/jixiexiaoge/Map2Tesla/releases)
[![Resolution](https://img.shields.io/badge/Tesla%20HD-1168×912%20@%20240dpi-6366F1?style=for-the-badge)](#核心亮点)
[![Android](https://img.shields.io/badge/Android-10%2B%20(arm64)-3DDC84?style=for-the-badge)](#快速上手)
[![License](https://img.shields.io/badge/License-GPL--3.0-F59E0B?style=for-the-badge)](LICENSE)

**[中文介绍](#-中文介绍)** · **[English Guide](#-english-guide)** · **[Download Release APK](https://github.com/jixiexiaoge/Map2Tesla/releases)** · **[Issues & Feedback](https://github.com/jixiexiaoge/Map2Tesla/issues)** · **[Email: zhudongjer@gmail.com](mailto:zhudongjer@gmail.com)**

</div>

---

## 🇨🇳 中文介绍

> **特投屏 7.1（Map2Tesla）** 是一款专为特斯拉车机浏览器打造的 **Android 端本地高清虚拟屏投屏引擎**。
> 车机端**无需安装任何软件、无需拆车改硬件**——打开内置浏览器访问固定地址 `http://6.6.6.6:8080`，即可在大屏上流畅使用高德地图、百度地图、抖音影音等安卓应用，并支持**主屏导航 + 悬浮小窗双开**、**上车蓝牙自动启停**、**无人连接自动休眠省电**以及**中英文自适应与手动切换**。
>
> **承诺永久免费、无会员、无时长限制、无任何广告。**

### v7.1 更新亮点

- **全新自适应 App 图标**：深海蓝青渐变背景 + 车机宽屏边框 + 发光导航箭头 + 右侧悬浮画中画卡片，原生支持 Android 13+ 主题单色图标。
- **中英文自适应 + 手动语言切换**：默认跟随系统语言（英文系统自动显示英文与 `Map2Tesla`，中文及其他语言默认中文与 `特投屏`），并在「准备 / 投屏」页提供「跟随系统 / 中文 / English」一键手动切换，实时生效并持久化保存。
- **赞助与反馈入口升级**：赞助弹窗新增开源项目地址、作者 GitHub 主页与反馈邮箱（`zhudongjer@gmail.com`）直达超链接，欢迎随时邮件交流建议。

### v7.0 核心特性继承

- **极简浅色 UI & 极致轻量（2.45 MB）**：专注安卓虚拟屏投屏体验，移除冗余模块，启动更快、内存占用更低。
- **虚拟屏按需休眠与自动唤醒（`DisplayIdleTracker`）**：车机浏览器关闭或切走超过 **60 秒** 无连接时，自动释放主/副虚拟屏、编码器与 `WakeLock`，仅保留轻量 HTTP 服务待命；浏览器重新打开即**秒级自动唤醒**，大幅降低发热与耗电。
- **自适应画质 + 拥塞降质 + 静止降帧（`QualityController`）**：弱网波动不卡死，静止画面自动降频省电。
- **双虚拟屏画中画 + 后台任务管理**：主屏 `1168×912` + 副屏 `432×768` 独立渲染编码，支持自由左右磁吸拖放、折叠停编与车机端后台任务一键切换/结束。
- **车载蓝牙无感自动启停 & 静默防外放（`QuietSpeakerGuard`）**：上车连蓝牙自动开投、下车断开延时停投，投屏期间自动静音手机扬声器外放（蓝牙音频正常放行）。
- **原生内置无线 ADB & 应用内 GitHub 更新**：彻底摆脱 Stellar / Shizuku 第三方依赖，支持应用内一键检测并下载最新 GitHub Release APK。

### 快速上手（3 步开屏）

1. **无线激活虚拟屏（首次配置）**：打开特投屏 **准备** 页，开启手机「开发者选项 → 无线调试」，在 App 内一键配对并激活。
2. **选择应用与连接方式**：进入 **投屏** 页，在 6 个自定义槽位中添加想投屏的应用，选择 **Tesla 固定地址模式** 或 **局域网模式**（也可绑定车载蓝牙实现上车自动启停）。
3. **车机浏览器打开即用**：点击 **免费开始投屏**，在特斯拉浏览器打开 `http://6.6.6.6:8080`（或局域网地址）即可畅享大屏与触控反控。

---

## 🇬🇧 English Guide

> **Map2Tesla 7.1** is a **local HD Android virtual-display casting engine** built for the Tesla in-car browser.
> **No car-side app installation, no hardware modification, no root, and no Shizuku/Stellar required.** Simply open `http://6.6.6.6:8080` in the Tesla browser to run Android navigation, media, and everyday apps smoothly on the center screen — complete with **dual-screen Picture-in-Picture (PiP)**, **Bluetooth auto-start/stop**, **automatic idle sleep**, and **bilingual CN/EN support**.
>
> **Free forever · No subscriptions · No time limits · Zero ads · 100% local LAN/hotspot traffic.**

### What's New in v7.1

- **Refreshed Adaptive App Icon**: Modern deep-navy & cyan gradient icon featuring a Tesla widescreen frame, glowing navigation chevron, and translucent PiP card, with Android 13+ monochrome themed icon support.
- **Bilingual Support (Auto + Manual Switcher)**: Automatically adapts to English (`Map2Tesla`) on English devices and defaults to Chinese (`特投屏`) otherwise, plus an in-app **Auto / 中文 / English** switcher on both Setup and Cast pages that applies immediately.
- **Direct Project & Feedback Links**: Added clickable links to the GitHub repository, author profile, and feedback email (`zhudongjer@gmail.com`) in the sponsorship dialog.

### Core Highlights

| Feature | Implementation | Why It Matters |
| :--- | :--- | :--- |
| **On-Demand Idle Sleep** | `DisplayIdleTracker` releases displays, encoders & `WakeLock` after 60s idle | Prevents overheating and battery drain when you park or leave the browser; instant auto-wake on reconnect |
| **Dual-Screen PiP** | Independent **Main `1168×912`** + **PiP `432×768`** virtual displays | Run full-screen maps alongside a draggable vertical floating app with magnetic left/right docking |
| **Adaptive Quality Control** | `QualityController` congestion downgrade + static-frame throttling | Keeps touch response smooth over unstable hotspots while saving battery on static screens |
| **In-Browser Task Manager** | Left Dock **Tasks** panel | Switch active apps, launch into PiP, force-stop frozen apps, or clear background tasks right from the car screen |
| **Bluetooth Auto-Start/Stop** | Monitors paired car Bluetooth connect/disconnect events | Hands-free launch when entering the car and delayed auto-stop after leaving |
| **Quiet Phone Speaker Guard** | `QuietSpeakerGuard` mutes phone speaker when no BT/headset audio is active | Prevents audio leaking from the phone speaker while preserving Tesla Bluetooth audio |
| **Built-in Wireless ADB** | In-app Wireless Debugging pairing & `PrivilegedDaemonHost` | Zero dependency on third-party tools like Shizuku or Stellar |
| **Fixed Tesla URL** | `http://6.6.6.6:8080` (Tesla Mode) or auto-detected LAN IPv4 | Bookmark once in the Tesla browser; non-persistent VPN setup never routes normal phone traffic |
| **Ultra-Lightweight** | **2.45 MB** R8-shrunk arm64 Release APK | Fast install, tiny footprint, built-in GitHub Release update checker |

### Quick Start (3 Steps)

> **Requirements**: Android 10+ (`arm64-v8a` default) and any Tesla / modern browser.

1. **Activate Built-in Virtual Display Daemon (One-Time Setup)**  
   Open the **Setup** tab, enable **Developer Options → Wireless Debugging**, and pair once inside Map2Tesla.
2. **Pick Apps & Connection Mode**  
   Switch to the **Cast** tab, assign up to **6 custom app slots**, and choose **Tesla Fixed IP** (`http://6.6.6.6:8080`) or **LAN IP**. Optionally bind your car's Bluetooth device for automatic start/stop.
3. **Open in Tesla Browser**  
   Tap **Start Casting** (ensure phone hotspot is active and connected in Tesla Mode), then open `http://6.6.6.6:8080` in the Tesla browser.

---

## 技术架构一览 · Architecture

```text
┌──────────────────────────────────────────────────────────────────────┐
│                  Android Phone · 特投屏 7.1 / Map2Tesla               │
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

## 开发者构建指南 · Build From Source

Requirements: JDK 11, Android SDK 35, NDK / CMake.

```powershell
# Run unit tests / 运行单元测试
.\gradlew.bat :app:testDebugUnitTest

# Build Debug APK / 构建 Debug 包
.\gradlew.bat :app:assembleDebug

# Build Release APK (R8 shrunk, ~2.45 MB) / 构建 Release 包
.\gradlew.bat :app:assembleRelease
```

> Replace `.\gradlew.bat` with `./gradlew` on macOS/Linux. Default ABI is `arm64-v8a`; pass `-Pnavipilot.abis="arm64-v8a,armeabi-v7a"` for dual-ABI builds.  
> Configure release signing in untracked `local.properties` — never commit secrets or keystores.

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
