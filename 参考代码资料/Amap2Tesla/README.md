# Amap2Tesla

Amap2Tesla 是一个 Android 13+ 应用，用于把**高德地图车机版**运行在手机创建的独立虚拟屏中，并通过手机热点投送到 Tesla 浏览器。车机浏览器不仅可以观看地图，还可以点击、拖动、双指缩放和执行返回操作。

项目由 **机械小鸽** 开发，当前专注于高德地图车机版的车载映射与交互。后续可在现有架构上继续提取导航信息，分发至 comma 设备，为 Carrot 导航提供数据联动。

## 当前状态

以下链路已经在 Android 16 / API 36 的 OPlus 手机、iPad 和 Tesla 实车浏览器上验证：

- Stellar 提供 Shizuku 兼容服务，UserService 以 shell UID 运行。
- 创建独立的 `1180×920` 虚拟 Display，刷新率为 `20Hz`，DPI 为 `280`。
- 高德地图车机版运行在虚拟屏，不占用手机物理屏。
- 浏览器通过 MJPEG 显示虚拟屏画面。
- 浏览器支持单指点击、拖动、双指缩放和返回键。
- 高德任务被系统迁回手机屏幕后，可自动恢复到虚拟屏。
- WebSocket 控制连接保持在线，异常时自动取消未完成手势。
- 手机服务、视频流或控制通道异常时，网页显示原因并在五秒后自动重试。
- Tesla 连接手机热点后，可访问 `http://99.99.99.99:8080/` 并正常显示、反控。

## 功能

### 虚拟屏

- 输出尺寸：`1180×920`
- 浏览器连接后会自动上报实际 viewport，并动态调整虚拟屏像素尺寸。
- 虚拟显示刷新率：`20Hz`
- 密度：`280 DPI`
- 显示内容：`com.autonavi.amapauto`
- 使用独立 Display，不是手机当前屏幕镜像
- 浏览器按比例自动适配实际视口

`1180×920` 是浏览器尚未连接时的默认尺寸。首个控制浏览器会成为本次连接的尺寸主控；其 viewport 改变时，App 会自动重建虚拟屏。尺寸会转换为偶数像素，并限制在 `1920×1080` 内，以兼顾 Surface 兼容性和 MJPEG 编码负载。多个浏览器同时打开时，不会互相抢占尺寸。

### 视频

- 使用 `ImageReader` 接收虚拟屏 RGBA 帧。
- 使用 Android `Bitmap.compress()` 编码 JPEG。
- 使用 MJPEG `multipart/x-mixed-replace` 连续输出最新帧。
- 编码目标为 20 FPS，JPEG 质量为 60。
- 页面显示目标刷新率、实际编码 FPS、帧龄和输出尺寸。

虚拟 Display 的 20Hz 与实际 MJPEG FPS 是两个指标。实际编码速度受手机 CPU、地图画面复杂度和温度影响。

### 反控

- `/control` WebSocket 接收浏览器 Pointer Events。
- 支持最多两根手指。
- 支持：
  - 点击
  - 拖动
  - 双指缩放
  - 返回键
- 浏览器发送归一化坐标。
- 页面根据 `/health` 返回的实时输出尺寸计算有效画面区域，因此改变分辨率后不会产生固定比例的触摸偏移。
- UserService 构造带目标 `displayId` 的 `MotionEvent`，通过隐藏 `InputManager.injectInputEvent()` 注入虚拟屏。

### 自动恢复

- 每三秒检查高德 root task 所在 Display。
- 如果厂商任务管理器将高德迁回 display 0：
  1. 使用 `am display move-stack` 将任务移回虚拟屏。
  2. 再次使用 `am start --display` 刷新目标 layer stack。
- 网页控制连接每两秒发送应用层心跳。
- 服务、视频或控制异常时，网页显示五秒倒计时并自动重连。

## 架构

```text
┌──────────────────────── Android 手机 ────────────────────────┐
│                                                              │
│  MainActivity                                                │
│    ├─ Shizuku / Stellar 授权                                 │
│    ├─ 普通局域网 / Tesla 模式                                │
│    └─ 启动 ProjectionService                                 │
│                                                              │
│  ProjectionService（普通 App 前台服务）                       │
│    ├─ 绑定 PrivilegedDisplayService                          │
│    ├─ 创建 MjpegEncoder                                      │
│    ├─ 启动 LocalProjectionServer                             │
│    └─ 定期检查高德任务所在 Display                            │
│                                                              │
│  PrivilegedDisplayService（Shizuku UserService，UID 2000）   │
│    ├─ 创建独立 Virtual Display                               │
│    ├─ 在指定 displayId 启动高德                              │
│    ├─ 恢复被迁走的高德 root task                             │
│    └─ 向指定 displayId 注入触摸和返回键                       │
│                                                              │
│  Virtual Display                                             │
│    └─ Surface → ImageReader → JPEG → LatestFrameStore         │
│                                                              │
│  LocalProjectionServer                                       │
│    ├─ GET /          内置播放页                               │
│    ├─ GET /stream    MJPEG 视频                              │
│    ├─ GET /health    状态和性能指标                           │
│    └─ WS  /control   触摸、返回键和心跳                       │
└──────────────────────────────────────────────────────────────┘
                 │ 手机热点 / 同一局域网
                 ▼
┌──────────────── Tesla / iPad / 电脑浏览器 ───────────────────┐
│  播放 MJPEG、显示状态、发送 Pointer Events                    │
│  上报实际 viewport，触发手机端动态调整虚拟屏                  │
└──────────────────────────────────────────────────────────────┘
```

## 为什么需要 Shizuku / Stellar

标准 Android App 无法直接完成以下操作：

- 以足够权限调用隐藏 Virtual Display API。
- 将第三方应用可靠地启动到指定 Display。
- 将触摸事件注入非默认 Display。
- 在厂商系统迁移任务后将 root task 移回虚拟屏。

本项目通过 Shizuku UserService 获取 shell UID，并使用包装后的系统 Context：

- `packageName = com.android.shell`
- `opPackageName = com.android.shell`
- `AttributionSource.uid = 2000`
- `AttributionSource.packageName = com.android.shell`

这组身份信息是部分 Android 14～16 厂商系统正确创建受信任虚拟屏的必要条件。

## Tesla 固定地址原理

Tesla 浏览器在实车环境中不能直接访问手机热点分配的 `192.168.x.x` 地址。Amap2Tesla 使用固定地址：

```text
http://99.99.99.99:8080/
```

流程如下：

1. 手机开启热点，Tesla 连接热点。
2. App 请求一次 Android VPN 权限。
3. `TeslaVirtualIpService` 创建带 `99.99.99.99/32` 的临时 TUN 接口。
4. App 保留该接口的文件描述符。
5. 150ms 后创建带 `192.0.2.1/32` 的替代 VPN，并立即关闭替代接口。
6. Android 活动 VPN退出，但 `99.99.99.99` 以休眠接口形式保留。
7. 热点客户端访问 `99.99.99.99` 时，请求由手机本地 HTTP 服务处理。

该方案：

- 不添加默认路由。
- 不接管手机网络流量。
- 不把画面或触控数据发送到公网。
- 不依赖域名、外部网页、TLS 证书或云服务器。

## 两种连接模式

### 普通局域网

适用于电脑、iPad 或允许直接访问手机局域网地址的浏览器。

示例：

```text
http://192.168.31.92:8080/
```

App 会自动查找当前可用的本机 IPv4 地址并显示实际访问 URL。

### Tesla 模式

适用于 Tesla 连接手机热点的场景。

固定地址：

```text
http://99.99.99.99:8080/
```

如果 8080 已被其他应用占用，本地服务会尝试后续端口，并在 App 主界面显示实际地址。

## 使用步骤

### 手机准备

1. 安装高德地图车机版：

   ```text
   com.autonavi.amapauto
   ```

2. 安装并启动 Shizuku，或确认 Stellar 的 Shizuku 兼容服务已运行。
3. 安装 Amap2Tesla。
4. 打开 App，点击“授权 / 重新检测”并授予 Shizuku 权限。

### 普通局域网模式

1. 让手机与浏览器设备连接同一个 Wi-Fi，或让浏览器设备连接手机热点。
2. 选择“普通局域网”。
3. 点击“开始投屏”。
4. 在浏览器打开 App 显示的局域网地址。

### Tesla 模式

1. 手机开启热点。
2. Tesla 连接手机热点，并保持 Wi-Fi 连接。
3. App 选择“Tesla 模式”。
4. 点击“开始投屏”。
5. 首次使用时允许 Android 建立临时 VPN。
6. Tesla 浏览器打开：

   ```text
   http://99.99.99.99:8080/
   ```

7. 页面出现后可直接操作高德地图。

## HTTP 和 WebSocket 接口

### `GET /`

返回 APK `assets/player.html` 中的播放页。

### `GET /stream`

返回：

```text
Content-Type: multipart/x-mixed-replace; boundary=frame
```

每个 part 是一张最新 JPEG 帧。

### `GET /health`

示例：

```json
{
  "running": true,
  "status": "投屏已启动，等待车机浏览器",
  "displayId": 44,
  "width": 1180,
  "height": 920,
  "densityDpi": 280,
  "targetFps": 20,
  "fps": 13.2,
  "frameSequence": 1024,
  "frameAgeMs": 18,
  "controlClients": 1
}
```

### `WS /control`

Pointer 消息：

```json
{
  "type": "pointer",
  "action": 0,
  "pointerId": 0,
  "x": 0.5,
  "y": 0.5
}
```

`action` 使用 Android MotionEvent 数值：

| 数值 | 动作 |
|---:|---|
| 0 | DOWN |
| 1 | UP |
| 2 | MOVE |
| 3 | CANCEL |

返回键：

```json
{
  "type": "key",
  "keyCode": 4
}
```

心跳：

```json
{"type":"ping"}
```

服务端响应：

```json
{"type":"pong"}
```

## 构建

本机开发环境：

```text
JDK: C:\Oviora\tools\jdk
Android SDK: C:\Oviora\tools\android-sdk
```

PowerShell：

```powershell
$env:JAVA_HOME='C:\Oviora\tools\jdk'
$env:ANDROID_SDK_ROOT='C:\Oviora\tools\android-sdk'
.\gradlew.bat --no-daemon :app:assembleDebug
```

APK：

```text
app\build\outputs\apk\debug\app-debug.apk
```

安装：

```powershell
C:\Oviora\tools\android-sdk\platform-tools\adb.exe install -r `
  .\app\build\outputs\apk\debug\app-debug.apk
```

## 主要文件

```text
app/src/main/
├── AndroidManifest.xml
├── aidl/com/navipilot/amap2tesla/privileged/
│   └── IPrivilegedDisplayService.aidl
├── assets/
│   └── player.html
└── java/com/navipilot/amap2tesla/
    ├── ConnectionMode.kt
    ├── MainActivity.kt
    ├── ProjectionState.kt
    ├── network/
    │   └── TeslaVirtualIpService.kt
    ├── privileged/
    │   └── PrivilegedDisplayService.kt
    ├── projection/
    │   └── ProjectionService.kt
    ├── server/
    │   └── LocalProjectionServer.kt
    └── video/
        ├── LatestFrameStore.kt
        └── MjpegEncoder.kt
```

## 故障排查

### 点击“开始投屏”没有反应

- 确认 Shizuku 或 Stellar 正在运行。
- 确认 Amap2Tesla 已获得 Shizuku 权限。
- 确认已安装 `com.autonavi.amapauto`。
- 查看：

  ```powershell
  adb logcat -s Amap2TeslaService Amap2TeslaPrivileged Amap2TeslaServer
  ```

### 浏览器黑屏

- 查看 `/health` 中 `frameSequence` 是否持续增加。
- 查看 `frameAgeMs` 是否持续小于数秒。
- 等待任务看门狗将高德移回虚拟屏。
- 确认高德没有弹出需要在手机物理屏确认的系统对话框。

### Tesla 打不开局域网 IP

Tesla 不使用普通局域网地址，选择 Tesla 模式并访问：

```text
http://99.99.99.99:8080/
```

确认 App 中“Tesla 固定地址”显示“已就绪”。

### iPad 能打开，Tesla 打不开

- 确认 Tesla 当前连接的是手机热点，而不是车辆自己的网络。
- 确认 Tesla 没有自动断开“无互联网”的 Wi-Fi。
- 重新停止并启动 Tesla 模式，使休眠固定地址重新注册。
- 使用 App 显示的实际端口，不要假定端口一定是 8080。

### 控制连接反复断开

- 当前服务端已关闭 NanoHTTPD 的空闲读取超时。
- 页面每两秒发送一次心跳。
- 页面在连接、窗口变化及周期检查时上报实际 viewport。
- 如果仍断开，检查手机是否限制 Amap2Tesla 后台运行或冻结前台服务。

### FPS 低于目标刷新率

20Hz 是虚拟 Display 的目标刷新率。MJPEG 实际 FPS 还受以下因素影响：

- 手机 CPU 的 JPEG 压缩速度。
- 高德当前是否持续重绘。
- 手机温度与系统降频。
- 浏览器是否持续读取流。
- Wi-Fi 热点质量。

若后续需要更高的 1080p 实际帧率，应改为硬件 H.264/H.265 编码和浏览器端解码，而不是继续提高 MJPEG 参数。

## 已知限制

- 最低 Android 版本为 Android 13。
- 隐藏 API 和 Virtual Display 行为可能因厂商 ROM 而不同。
- 当前只支持高德地图车机版。
- 当前最多支持双指。
- 当前视频协议是 MJPEG，带宽和编码效率低于 H.264/H.265。
- Tesla 固定地址依赖 Android 对休眠 VPN 接口和热点路由的实现。
- App 停止后，浏览器只能等待手机服务重新启动。

## 隐私与网络

- 不需要账号。
- 不部署公网播放页。
- 不将地图画面或触控事件发送到云端。
- 视频和控制数据只在手机与浏览器设备之间传输。
- Tesla 模式的临时 VPN不转发网络流量。
