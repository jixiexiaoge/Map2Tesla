<div align="center">

# 特投屏 6.0 · Map2Tesla

### 让特斯拉大屏秒变「高清安卓车机 + 无线 CarPlay」

**免 Root · 免 Stellar/Shizuku · 仅 2.88 MB · 永久免费 · 零广告 · 纯本地直连**

[![Version](https://img.shields.io/badge/Version-6.0-0EA5E9?style=for-the-badge)](https://github.com/jixiexiaoge/map2Tesla/releases)
[![APK Size](https://img.shields.io/badge/APK-2.88%20MB-10B981?style=for-the-badge)](https://github.com/jixiexiaoge/map2Tesla/releases)
[![Resolution](https://img.shields.io/badge/Tesla%20HD-1168×912%20@%20240dpi-6366F1?style=for-the-badge)](#核心亮点)
[![Android](https://img.shields.io/badge/Android-10%2B%20(arm64)-3DDC84?style=for-the-badge)](#快速上手)
[![License](https://img.shields.io/badge/License-GPL--3.0-F59E0B?style=for-the-badge)](LICENSE)

**[立即下载 Release APK](https://github.com/jixiexiaoge/map2Tesla/releases)** · **[反馈与建议](https://github.com/jixiexiaoge/map2Tesla/issues)**

</div>

---

> **特投屏 6.0** 是一款专为特斯拉车机浏览器打造的 **Android 端本地高清投屏引擎**。
> 车机端**无需安装任何软件、无需拆车改硬件**——打开内置浏览器访问固定地址 `http://6.6.6.6:8080`，即可在大屏上流畅使用高德地图、百度地图、音乐影音等安卓应用，以及无线 CarPlay。
>
> **承诺永久免费、无会员、无时长限制、无任何广告。**

---

## 核心亮点

| 特性 | 特投屏 6.0 实现 | 为什么更强 |
| :--- | :--- | :--- |
| **原生内置无线 ADB** | 应用内直接完成无线调试配对与虚拟屏守护进程激活 | **彻底告别 Stellar / Shizuku**，不再依赖第三方辅助工具，一站式搞定 |
| **特斯拉专属高清画质** | **`1168 × 912 @ 240dpi`** · `15 FPS` · `JPEG Q86` | 像素量较传统 773×601 方案提升 **2.3 倍**，16px 对齐 + 纳秒级帧节流，文字与地图道路清晰锐利 |
| **双引擎全场景覆盖** | **安卓虚拟屏投屏** + **无线 CarPlay** | 手机独立后台虚拟屏运行，不占主屏、支持熄屏投屏；CarPlay 1:1 像素对齐输出 |
| **底部沉浸式 Dock** | 车机端底部可折叠悬浮 Dock，支持 6 个自定义应用秒切 | 零广告、全屏视野最大化，支持点击 / 滑动 / 返回全向触控反控 |
| **固定地址一键直连** | Tesla 模式固定 **`http://6.6.6.6:8080`**；局域网实时显示本机 IP | 车机浏览器收藏书签后永久有效；非长驻全局 VPN，不影响手机正常上网 |
| **极致轻量 · 2.88 MB** | 深度 R8 代码/资源裁剪 + Dex 压缩 | 安装包从 28.9 MB 瘦身至 **2.88 MB（缩减 90%）**，秒装秒启、低内存占用 |
| **纯本地零云端** | 100% 手机本地 HTTP / WebSocket 局域网直连 | 画面与触控数据**绝不经过第三方服务器**，低延迟、高隐私、无流量消耗 |

---

## 为什么选择特投屏 6.0？

### 1. 告别折腾：彻底移除 Stellar / Shizuku 依赖
传统安卓虚拟屏方案需要额外下载、配置并保活第三方特权框架，上手门槛高。特投屏 6.0 将无线 ADB 激活与 `PrivilegedDaemonHost` 守护进程深度内置到 App 中，只需在系统「无线调试」中配对一次，即可自动创建并管理独立虚拟显示屏。

### 2. 为特斯拉大屏定制的清晰度与比例
- **黄金车机比例**：采用 `1168 × 912 @ 240dpi`（等效 `~778 × 608dp`），精准贴合特斯拉浏览器可视窗口，地图比例尺、按钮大小与字体观感自然舒适。
- **端到端画质优化**：虚拟屏分辨率 16 像素对齐避免驱动额外缩放裁剪，编码器内置纳秒级 `FramePacer` 稳定输出 `15 FPS`、`JPEG Q86` 高质量帧，文字边缘与车道线告别糊屏。

### 3. 像原生车机一样好用的 Web 控制台
- **底部悬浮 Dock 栏**：折叠后不挡导航视野，展开即可一键切换最多 **6 个自定义安卓应用**（高德地图、百度地图、QQ 音乐、网易云音乐等）、切换全屏或查看实时帧率。
- **完全无广告**：6.0 版本移除了所有横幅推广与付费会员弹窗，打开就是纯粹的大屏体验。

### 4. 两种连接模式，车机 / 电脑 / 平板通吃
| 连接模式 | 适用场景 | 浏览器访问地址 |
| :--- | :--- | :--- |
| **Tesla 固定地址模式** | 特斯拉车机连接手机热点 | **`http://6.6.6.6:8080`**（固定不变，建议加入车机书签） |
| **局域网模式** | 同一 Wi-Fi 下的车机、电脑、平板 | App 自动识别 Wi-Fi / 热点网卡，启动即显示真实地址（如 `http://10.0.0.222:8080`） |

---

## 快速上手（3 步开屏）

> **系统要求**：Android 10 及以上手机（默认 `arm64-v8a`），车机或其他带现代浏览器的设备。

### 场景 A：安卓地图 / 应用高清投屏

1. **无线激活虚拟屏（首次配置）**  
   打开特投屏 **准备** 页，按引导开启手机「开发者选项 → 无线调试」，在 App 内完成无线配对与激活，状态显示就绪即可。
2. **选择应用与连接方式**  
   进入 **投屏** 页，在 6 个自定义槽位中添加你想投屏的应用（如高德地图、百度地图等，需先在手机上打开初始化一次），选择 **Tesla 模式** 或 **局域网模式**。
3. **车机浏览器打开即用**  
   点击 **开始投屏**（Tesla 模式请确保手机热点已开启且车机已连接），在特斯拉浏览器打开 `http://6.6.6.6:8080`（或 App 显示的局域网地址），即刻享受高清大屏与触控反控。

### 场景 B：无线 CarPlay 投屏

1. 在 **CarPlay** 页完成定位、蓝牙、附近设备、麦克风等必要权限授权，并导入你有权使用的本地 MFi 认证材料（`identity.pk8` 与 `certificate.p7b`）。
2. 在安卓系统蓝牙中与 iPhone 完成配对，按页面引导配置热点 / 无线网络参数。
3. 点击启动无线 CarPlay 投屏，在车机浏览器打开 App 显示的地址即可操作。

> **说明**：CarPlay 功能本身永久免费，但安装包**不包含**任何第三方 MFi 证书或私钥，用户需自行准备合法授权的认证文件。

---

## 技术架构一览

```text
┌──────────────────────────────────────────────────────────────────────┐
│                        Android 手机端（特投屏 6.0）                     │
│                                                                      │
│  [ProjectionHome (Compose)]                                          │
│        │                                                             │
│        ├──► [AdbWirelessActivator] ──► [PrivilegedDaemonHost (shell)]│
│        │                                 ├─ 创建 1168×912 虚拟显示屏   │
│        │                                 ├─ 后台启动/切换目标 App      │
│        │                                 └─ 注入车机触控 / 按键事件     │
│        │                                                             │
│        ├──► [ProjectionService] ──► [MjpegEncoder (FramePacer, Q86)] │
│        │                                 └─► [LatestFrameStore]      │
│        │                                                             │
│        ├──► [CarPlayHostActivity (xcertplay)] ──► 1:1 渲染到虚拟屏     │
│        │                                                             │
│        └──► [TeslaVirtualIpService (6.6.6.6)] + [LocalProjectionServer]
│                                                  ├─ HTTP  /stream    │
│                                                  ├─ HTTP  /health    │
│                                                  └─ WS    控制反控通道 │
└──────────────────────────────────┬───────────────────────────────────┘
                                   │  纯本地热点 / Wi-Fi 直连（零云端）
                                   ▼
┌──────────────────────────────────────────────────────────────────────┐
│               Tesla 车机浏览器 / 任意现代浏览器（免安装）                │
│     全屏 1168×912 高清画布 + 底部可折叠 Dock + 归一化触控回传           │
└──────────────────────────────────────────────────────────────────────┘
```

---

## 常见问题

<details>
<summary><b>1. 手机可以熄屏或锁屏使用吗？</b></summary>

可以。投屏服务运行在前台服务并持有 CPU 部分唤醒锁，目标应用运行在独立虚拟屏中，锁屏不会主动停止推流。为避免系统误杀，建议在手机电池设置中将特投屏设为「允许后台运行 / 无限制」。
</details>

<details>
<summary><b>2. 为什么需要 VPN 授权？会影响手机正常上网吗？</b></summary>

仅在 **Tesla 固定地址模式** 下需要一次 VPN 授权，用于向系统注册 `6.6.6.6/32` 固定虚拟地址。注册完成后会主动释放活跃 VPN 路由，**不会接管或代理手机的日常上网流量**。
</details>

<details>
<summary><b>3. 真的完全免费、没有广告吗？</b></summary>

是的。特投屏 6.0 已彻底移除所有会员限制、每日时长限制、支付流程与网页广告。如觉得好用，可在 App 内通过自愿赞助码支持开发者持续维护，赞助纯属自愿且不影响任何功能。
</details>

<details>
<summary><b>4. 升级新版本需要卸载旧版吗？</b></summary>

同包名（`com.jixiexiaoge.map2tesla`）、同签名的 Release 安装包可直接覆盖安装，保留你的自定义应用槽位与配置。
</details>

---

## 安全与驾驶提示

- **行车安全第一**：首次配对、网络设置及非驾驶必需操作请在安全停车状态下完成，驾驶过程中请遵守当地交通法规，切勿分心操作。
- **网络安全**：本地投屏端口（默认 `8080`）仅用于可信热点或家庭局域网直连，请勿将其暴露到公网；不用时点击停止投屏即可关闭服务。

---

## 开发者构建指南

环境要求：JDK 11、Android SDK 35、NDK / CMake。

```powershell
# 运行单元测试
.\gradlew.bat :app:testDebugUnitTest :carplay-shared:testDebugUnitTest :carplay-host:testDebugUnitTest

# 构建 Debug APK
.\gradlew.bat :app:assembleDebug

# 构建 Release APK（已启用 R8 裁剪与 Dex 压缩，约 2.88 MB）
.\gradlew.bat :app:assembleRelease
```

> macOS / Linux 请将 `.\gradlew.bat` 替换为 `./gradlew`。默认输出 `arm64-v8a`，如需双架构可追加 `-Pnavipilot.abis="arm64-v8a,armeabi-v7a"`。  
> 正式签名凭据请配置在本地未跟踪的 `local.properties` 中，切勿将密钥、签名文件或 MFi 私钥提交至代码仓库。

---

## 致谢与开源许可

- 特别感谢 **程序媛小姐姐** 及其开源项目 [xcertplay](https://github.com/shilapi/xcertplay)，为本项目提供无线 CarPlay 核心能力支持。
- 本项目按 **GNU GPL v3.0** 协议开源（详见 [LICENSE](LICENSE)）；原有 MIT 许可声明保留于 [LICENSE-MIT](LICENSE-MIT)，第三方组件许可证保留在 `app/src/main/assets/third_party_licenses/`。

---

<div align="center">

**如果「特投屏 6.0」帮到了你，欢迎点个 Star ⭐ 支持持续更新！**

</div>
