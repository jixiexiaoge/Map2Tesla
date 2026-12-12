# DiPlay 无 USB CarPlay 实现与 Map2Tesla 融合研究

研究日期：2026-09-28。范围：只读分析 DiPlay 本地源码、公开项目说明，并与当前内置 CarPlay 核心比较；不修改 App 功能，不提取或复制第三方认证凭据。

## 1. 结论

**DiPlay 的“无需 USB”并不是免认证，而是“本地软件认证 + 无线 CarPlay”。**

它基于 xcertplay，与本项目已经迁入的 CarPlay 核心同源。主要新增一个本地认证实现，由软件完成过去由 MFi 芯片或远程认证服务完成的签名。无线链路仍使用蓝牙 RFCOMM/iAP2 引导、Wi-Fi 传输、CarPlay 会话认证、视频解码和触控回传。

必须区分两个独立问题：

| 问题 | DiPlay 的处理 |
|---|---|
| iPhone 是否必须插 USB 线 | 不必，无线模式使用蓝牙与 Wi-Fi |
| Android 是否必须插 USB 认证设备 | 发布 APK 的本地认证模式不需要 |
| 是否完全不需要认证身份 | 不是，仍依赖 iPhone 接受的配件证书及其对应私钥 |
| 是否依赖远程认证服务器 | 本地模式不依赖，失败也不会自动回退到远程服务器 |
| 下载公开源码即可编译出相同可用产品吗 | 不可以直接这样推断；公开源码不含运行时认证身份 |
| 是否为 Apple 官方认证产品 | 项目明确声明不是 |

公开 README 声称发布 APK 使用从公开 Carlinkit 固件取得的实验性配件身份。该来源是**作者说明，不是本次独立验证结果**。这不是为 DiPlay 新签发的专属身份，也不是任意自签证书都能被 iPhone 接受。

本地目录实际位于 `C:\AIcode\navipilot\参考代码资料\DiPlay-main`。公开英文 README 和 `mobile\build.gradle.kts` 对应 0.2.0；中文 README 与 `docs\VALIDATION.md` 仍保留 0.1.0 信息，不能把旧测试记录当作 0.2.0 的完整验证。

## 2. 本地认证怎样接入

核心文件：

- `shared\src\main\java\com\shilapi\xcertplay\mfi\LocalMfiAuthenticationClient.kt:18-79`
- `common\src\main\java\com\shilapi\xcertplay\DiPlayBootstrap.kt:11-42`
- `shared\src\main\java\com\shilapi\xcertplay\orchestration\CarPlayController.kt:421-474`

`LocalMfiAuthenticationClient` 实现已有的 `MfiAuthenticator` 接口，因此协议层不用改成另一套协议：

1. 加载本地配件身份，检查证书、公私钥匹配与曲线参数。
2. 向协议层提供配件证书。
3. 对协议层传入的认证挑战进行本地签名，按协议要求返回结果。
4. 同时供 iAP2 认证和 CarPlay AirPlay `/auth-setup` 使用。

实现使用 P-256 ECDSA，并明确避免对已计算的挑战摘要二次哈希。`MfiSapAuthSetup.kt:29-58` 可见 `/auth-setup` 仍读取证书并调用 `signChallenge`，说明它没有删除认证环节。

`DiPlayBootstrap` 从 APK 资源部署身份到应用的 `noBackupFilesDir`，校验成功后选择 `MfiTarget.LOCAL`。控制器发现本地身份目录就优先走本地认证；目录损坏或不完整则报错，不偷偷切回远程服务。

**限制：本地签名校验只能证明证书与私钥匹配，不能证明 iPhone 信任证书。** 对应单元测试使用运行时生成的合成身份，只覆盖密码学与文件处理逻辑，不能证明真实 CarPlay 授权成功。

## 3. 为什么公开源码不能直接复现发布 APK

依据 `docs\BUILD.md:5-27`、`mobile\build.gradle.kts:6-8,26,82-105`：

- 普通源码/CI 构建默认不携带配件认证身份。
- 发布流程要求显式提供外部认证资源，并拒绝不在允许列表中的凭据文件。
- Android APK 签名证书与 CarPlay 配件身份是两套不同的东西；我们的 APK 发布签名不能替代 CarPlay 认证。
- 本次只检查文件名，未打开任何凭据；本地下载目录中两个预期运行时身份文件均不存在。
- `CarPlayHostActivity.kt:378-381` 在初始化本地身份失败时返回首页，不能把这种失败误认为无线协议尚未配置好。

所以，“接口代码可移植”和“移植后无需硬件即可连接 iPhone”必须分开评估。后者的前提是具备有权使用且被设备接受的身份材料；本研究不提供提取或复用第三方私钥的方案。

## 4. 无线连接完整链路

依据 `CarPlayController.kt:780-956`：

```text
准备本地认证器
    ↓
创建 Wi-Fi Direct 热点，或复用系统已有热点
    ↓
取得正确网络接口、地址、频段和信道
    ↓
在该地址启动 CarPlay AirPlay 服务和 Bonjour
    ↓
选取已配对 iPhone → 蓝牙 RFCOMM → iAP2
    ↓
认证、配件识别、传递无线连接参数
    ↓
iPhone 建立 Wi-Fi 上的 CarPlay 会话
    ↓
接收视频/音频，发送触控、麦克风等输入
```

蓝牙负责引导和控制，不承载主视频流。无线模式需要蓝牙配对、可用 Wi-Fi 和 Android 权限；“免 USB”不代表免配置或所有设备都可用。

### Wi-Fi Direct 改进

`P2pStartupRecovery.kt`、`WifiP2pGroupManager.kt`、`P2pConfigurationMemory.kt` 提供：

- 尽可能对齐已建立 Wi-Fi 连接的信道。
- 明确的 5 GHz 与 2.4 GHz 固定频率回退，不只依赖自动选频。
- BUSY 与明确拒绝分开处理；超时不直接假设创建失败后再建一个组。
- 记录成功配置，但要等认证及首帧成立才确认成功。
- 对不属于本应用的 P2P 组进行所有权保护，避免直接删除其他应用的网络。

### 已有热点改进

`ManualHotspotManager.kt` 与 `WirelessHostAddress.kt`：

- 复用现有系统热点，不负责关闭该热点。
- 查找热点网络接口，排除 TUN 等不适合的接口。
- 优先使用带接口作用域的 IPv6 link-local 地址，必要时使用 IPv4。
- 广播、连接探测与服务监听使用一致的接口/地址族。

这些修复正好涉及“热点已开启，但 iPhone 无法连接服务”的常见问题。但比亚迪车机验证不能直接推导出所有 Android 手机热点都兼容。

## 5. 视频、声音、触控与浏览器的区别

DiPlay 本身是安装到 Android 车机的原生接收器，**不是 Tesla 浏览器接收器**。

| 链路 | DiPlay | 我们需要保留或补充的部分 |
|---|---|---|
| 视频 | 解码后送入 Surface/TextureView | 宿主运行于虚拟屏，再由现有 MJPEG 服务提供给浏览器 |
| 触控 | 宿主 MotionEvent → TouchMapper → controller.sendTouch | 浏览器归一化坐标 → 特权注入虚拟屏 → 宿主回传 |
| 声音 | AndroidMediaSink / AudioTrack 播放 | 需明确走手机蓝牙还是增加 CarPlay PCM 浏览器中继 |
| 麦克风 | 原生麦克风上行，供 Siri/通话 | 不能据此声称车机浏览器麦克风可直接使用 |
| 设置 | 原生设置及应用后重连 | 保留 App 页面、浏览器控制入口与虚拟屏适配 |

关键源码：

- `common\...\CarPlayHostActivity.kt:332-370,3220-3270`：Surface 生命周期、触控映射。
- `shared\...\media\AndroidMediaSink.kt`：视频解码、AudioTrack、麦克风上行。
- `shared\...\media\VideoDecodeQueue.kt`：帧数/字节上限、参考帧丢失后重新同步。
- `shared\...\media\MediaAudioBuffer.kt`：音乐缓冲档位；导航/通话保留较低延迟。

已有播放器的 AirPlay PCM 功能不等于 CarPlay 音频已接通；两个接收器是不同链路。DiPlay 的本地播放优化也不能自动消除我们增加的“虚拟屏 → MJPEG → 浏览器”延迟。

## 6. 与现有项目的实际差异

对 DiPlay `shared\src\main` 中 Kotlin 文件与我们 `carplay-shared\src\main` 做内容哈希比较，结果是 **39 个新增、24 个不同**。这里只统计单向比较的 Kotlin 主源码，不含资源、JNI、测试、宿主 UI，也不把它等同为必须迁入的文件数量。

我们目前的 `MfiTarget` 支持 USB_CH341、I2C、REMOTE，没有 LOCAL；无线 RFCOMM/iAP2、手动热点和 CarPlay AirPlay 接收框架已经存在。

值得优先评估：

| 优先级 | 内容 | 价值与边界 |
|---|---|---|
| 高 | 热点接口选择、scoped IPv6、Bonjour 同接口绑定 | 与 Tesla 复用手机热点场景直接相关 |
| 高 | 会话代次隔离、认证 + 首帧成功判定 | 避免把热点就绪或旧会话回调当成投屏成功 |
| 高 | 解码队列、参考帧恢复、接收诊断 | 改善卡顿可定位性与恢复行为 |
| 中 | 音频缓冲与缺包后恢复 | 须单独处理浏览器声音链路与延迟 |
| 有前提 | 本地认证 provider | 可研究接口，但真实可用取决于合法身份配置 |
| 不优先 | DiAuto 风格首页、BYD HUD | 与 Tesla 浏览器产品目标不同，许可证也更复杂 |
| 不迁入 | Android Auto / AndroidX Car App 模块 | 用户此前明确要求移除，不能随合并重新带入 |

DiPlay 树中仍有 `MyCarAppService`、`MyCarAppSession`、`MyCarAppScreen`，并且 mobile 依赖 projected Car App。不能直接整体覆盖我们已经删去 Auto 入口的模块。

## 7. Tesla 模式适配建议

推荐保持如下网络拓扑：

```text
iPhone ──蓝牙引导 + 手机热点 Wi-Fi── Android 手机
                                          │
                                 CarPlay 宿主 / 虚拟屏
                                          │
Tesla 浏览器 ──同一手机热点── 99.99.99.99:8080
```

重点：

1. **Tesla 模式优先 MANUAL，复用现有手机热点。** 不默认另建 P2P 组，避免影响车机所连接的热点。
2. `99.99.99.99` 仍只作为我们的浏览器固定入口；iPhone 的 CarPlay 服务应绑定实际热点接口，不能拿虚拟 TUN 地址替代热点地址。
3. `CarPlayVpnService.attachWireless` 的注释和实现明确不建立 VPN/TUN；无线模式理论上可与现有固定地址方案共存，但仍需手机/iPhone/Tesla 联测。
4. 有线 `attach` 会建立 NCM VPN，不能据无线结论宣称解决了有线 VPN 与 Tesla 固定地址方案的冲突。
5. 保留 CarPlay 与普通 AirPlay 互斥启动。两套服务都可能使用 7000 端口，仅改变浏览器 8080 端口不能解决冲突。
6. DiPlay 设置支持三指手势；我们当前浏览器注入链路最多两指，不能把三指下拉作为唯一设置入口。

## 8. 许可证、发布与持续可用性

- 接收核心：xcertplay / GPLv3。
- DiAuto 派生 UI 和网站：AGPLv3；不能只保留根目录 GPL 就忽略其义务。
- 部分 BYD HUD 图标：另有 PolyForm Noncommercial 条款及来源说明，不适合未经评估直接进入有会员商业功能的发行包。
- CarPlay 图标属于 Apple 素材，不因代码开源而自动取得相同许可。
- 配件身份不属于项目重新授权的源代码。公开可下载不等于获得通用再分发或商业使用许可。
- 作者明确提示 APK 内身份可被提取、未来 iOS 接受性未保证；不能把实验方案宣传为官方认证或长期稳定保证。

这些是发布前要解决的约束，不是对项目违法与否作出的法律结论。

## 9. 建议实施顺序与验收标准

本次不实施，仅给出建议：

1. 保留当前 xcertplay 核心和 USB/远程认证路径，分批引入热点、状态、诊断改进，避免整体替换。
2. 如有合适且有权使用的身份来源，再加入可选 LOCAL provider；缺失、错误身份明确报错，不做“看似成功”的回退。
3. 首先验证 LAN 下完整链路：认证成功、首帧、触控、音频、断线重连。
4. 再验证 Tesla 固定地址与手机热点并存：iPhone 可连接、车机可访问、手机其他网络不被长期 VPN 接管。
5. 最后补齐设置页与浏览器状态，不把“蓝牙已配对”“热点建立”“证书可加载”当成 CarPlay 已连接。

最低验收：真机首帧可见且持续更新；触控有实际响应；音频路径明确；来电/Siri 后可恢复；断开后重连不遗留监听器或旧状态；退出关闭本应用资源但不误关系统热点；没有重新引入 Android Auto。

## 10. 本次证据与未验证项

- 已读取本地认证、启动初始化、无线控制器、热点选择、VPN 分支、媒体和触控代码。
- 已比较我们当前 Kotlin 核心与 DiPlay 的差异。
- 已通过 GitHub raw README 交叉确认公开项目当前说明。
- 未构建、安装或连接 DiPlay；没有把作者报告的 DiLink5.1 / iPhone XS 验证当作本机验证。
- 未读取、提取或复制第三方私钥；未更改本项目 App 源码、版本号或 APK。
- 未确认特定 iOS 版本对配件身份的接受性、Tesla 联网兼容性、CarPlay 浏览器音频与通话完整性。

公开来源：

- https://github.com/shihabal3amri/DiPlay
- https://github.com/shihabal3amri/DiPlay/blob/main/docs/BUILD.md
- https://github.com/shihabal3amri/DiPlay/blob/main/docs/COMPATIBILITY.md
- https://github.com/shihabal3amri/DiPlay/blob/main/docs/THIRD_PARTY_NOTICES.md
- https://github.com/shihabal3amri/DiPlay/blob/main/CHANGELOG.md

## 11. 提交历史复核：能否解决免 USB

2026-09-28 再次查询 GitHub `main` 提交列表和关键提交。当前可达历史返回五条提交：

| 提交 | 日期（UTC） | 对本研究的意义 |
|---|---|---|
| `3b67c80` | 2026-09-25 | 清理后的公开源码根提交；Git commit API 确认没有父提交 |
| `3a0da43` | 2026-09-25 | 恢复本地发布打包与下载，允许显式注入外部认证资源 |
| `94c7563` | 2026-09-26 | BYD 导航及连接改进 |
| `949d67c` | 2026-09-27 | 发布 0.2.0，完善 HUD 与连接 |
| `eae4e7b` | 2026-09-27 | 合并 PR #3，当前 main 顶端 |

关键证据是 `3a0da43` 的 `mobile/build.gradle.kts` 和 `docs/BUILD.md` 差异：
从“拒绝所有凭据资源”变成“允许显式指定外部目录中的预期认证资源”，并没有提供身份申请服务或取消认证。
这说明此前不能直接构建相同运行效果的原因不在算法缺失，而在运行时身份配置。

`3b67c80` 无父提交意味着不能靠该 commits 页面继续翻回重置前的普通祖先历史。
这里只说明当前可达历史；不推断其他地方是否保留旧文件，也不查找或恢复第三方私钥。

**可行性修正：技术接入不是无解，但不能承诺仅凭当前公开源码就做出独立、可发行的免 USB 成品。**

- 可立即做：移植热点/媒体改进，以及与现有认证抽象兼容的可选本地 provider，使用合成身份做逻辑测试。
- 完整免 USB 的前提：获得有权使用、且被目标 iPhone 接受的配件身份或适当授权的认证方案。
- 如果目标只是“手机不插认证设备”，也可评估已有 REMOTE 路径；它把认证移到服务端，不等于完全本地或免认证。
- 正式发布前仍需确认身份使用与分发权限、开源许可证义务和目标设备实测。作者恢复下载不等于授权第三方复制其配件身份。

提交链接：

- https://github.com/shihabal3amri/DiPlay/commit/3b67c80b0acf663dec01dba5c9e1a8cc8d516c47
- https://github.com/shihabal3amri/DiPlay/commit/3a0da43a8978ec6a5ddd27b147fe0f48e79411e0
- https://github.com/shihabal3amri/DiPlay/commit/949d67c0e12550aafa0ee93b709a4e5cf04829b8
