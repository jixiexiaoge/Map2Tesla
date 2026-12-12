# carplay-dev-kit 与特投屏融合研究及实施计划

## 1. 结论与本次范围

**可以融合其中的认证接口思路，但它不是另一套完整 CarPlay 项目，不需要整体替换我们已经内置的 xcertplay 栈。** 实际增量是本地认证资料、一个示例签名器、一个校验脚本，以及 DiPlay 认证分析文档。

我们已有 USB/无线传输、iAP2、CarPlay AirPlay、解码、触控和浏览器投屏桥。推荐沿用这些模块，在现有 `MfiAuthenticator` 后面补齐可选本地认证及配置管理，不再新建第二套协议栈。

这仍不是“免认证”。无线模式可以不接 USB 认证设备，但需要本地或远程提供一个 iPhone 接受的配件认证身份。密钥与证书配对成功，不等于真实 iPhone 认证成功，也不等于获得产品发布授权。

本次按用户要求只研究和制定计划：

- 枚举整个目录，阅读全部不同的文档及两份源代码；重复文档通过哈希确认一致。
- 对照本仓库及 DiPlay 参考源码核实主要接口、消息编号、媒体链路和网络约束。
- 对身份文件仅检查文件名与大小，没有读取私钥正文、运行身份签名校验、复制到 App 或上传。
- 上一轮已开始的 DiPlay 融合工作暂停；其中的未完成修改不能作为已经发布、已经验证的功能。本报告的计划不代表实施完成。

## 2. 目录里实际有什么

共 14 个文件，没有 Gradle 工程、Android Manifest、完整协议栈或可独立运行的 App。

| 类别 | 文件 | 处理结论 |
|---|---|---|
| 协议与架构资料 | 根目录 `CarPlay实现指南.md`、`DiPlay_0.2.0_认证机制还原报告.md` | 已阅读；须与源码交叉核实，不能直接当协议规范 |
| 重复资料 | `mfi-identity` 中上述两份同名文档 | 哈希与根目录副本一致 |
| 身份说明 | `mfi-identity\README.md` | 已阅读，凭据细节不在本报告复述 |
| Kotlin 示例 | `mfi-identity\MfiCredentialLoader.kt` | 仅凭据加载和签名，不含网络、CarPlay 会话或 UI |
| Python 示例 | `mfi-identity\verify.py` | 静态阅读及语法解析；未执行、未用实际身份验签 |
| 证书容器 | `certificate.p7b`、`certificate.der`、`certificate-chain.pem` | 只做清单核对；格式不同不代表不同的授权身份 |
| 私钥及身份容器 | `identity.pk8`、`identity-pkcs8.pem`、`identity-sec1.pem`、`identity.p12` | 不读取或迁入产品 |

文档引用的 `work\diplay-apk-re\DiPlay-main` 和反编译目录并不在这个资料包中。本次对照的是仓库已有的 `参考代码资料\DiPlay-main`，不是独立复现其 APK 反编译结论。

**资料存在明显矛盾：** 顶层指南称资料包不含泄露凭据，但实际存在身份文件，内层 README 又称其提取自 DiPlay APK。这里只能确认“文件存在”和“资料这样描述”，没有独立确认其来源、有效性或使用授权。

## 3. 哪些能复用，哪些不能照搬

### 3.1 可复用的设计

示例实现对应现有 DiPlay `LocalMfiAuthenticationClient`：

- 解析私钥和证书，做公私钥匹配自检。
- 对已经计算过的挑战摘要签名，避免二次哈希。
- 将签名转换成协议所需格式。
- 通过统一接口提供证书和签名能力，保持协议层与认证来源解耦。

应在现有 `com.shilapi.xcertplay.mfi` 中实现，不引入示例的 `com.yourpkg.carplay.mfi` 命名空间和第二份 `MfiAuthenticator`。

### 3.2 示例与文档需要纠正的地方

| 发现 | 依据 | 融合时的处理 |
|---|---|---|
| iAP2 成功、失败编号写反 | 两份资料将 AA04/AA05 按成功/失败排列；当前代码及 DiPlay 均为 AA04 失败、AA05 成功 | 沿用源码与现有测试，不按文档交换 |
| 声称视频统一通过 RTP | 当前 `ScreenStream.kt` 实际使用 TCP `ServerSocket` | 保留真实媒体实现，区分屏幕流与音频 RTP |
| 示例没有显式限制证书为 P-256 | `verifyKeyMatchesCertificate` 只做一次签名/验签 | 复用更完整的 DiPlay provider 校验，不把任意 EC 身份当作支持的身份 |
| 文件大小限制发生得太晚 | Kotlin `readBounded` 先 `readBytes()`，随后才检查 16 KiB | 读取过程中限制上限，不能先全量读入 |
| 手写 DER 解析不完整 | 未完整验证序列长度、输入边界及整数规范 | 复用已有 BouncyCastle 解析与范围检查 |
| 示例接口比现有接口窄 | 现有接口还有 `certificateType`、`baaCertificates()` 与默认输出上限 | 保留现有 MFI/BAA 分支；不能为新增 LOCAL 破坏 REMOTE/硬件 |
| “公私钥匹配”被描述成“完整可用” | Python 脚本没有真实 iPhone 握手，也不验证发布授权 | 自检结果只叫“身份结构及配对自检通过” |
| Python 的兼容路径只解析文件 | OpenSSL fallback 没有完成等价的匹配和签名验证 | 不作为产品验收，使用合成身份单测和真机验收 |
| PEM 可以直接交给 KeyFactory 的描述不严谨 | 示例实际上用 `PKCS8EncodedKeySpec` 读取 DER | 初版只接受明确的文件格式；其他格式需显式转换支持 |
| 推荐将身份放进 APK assets | 私钥会随 APK 分发，复制到私有目录无法消除原始副本 | 发布包不内置资料包身份；改为受控导入或合法远程签名 |

Android APK 发布签名、HAP/AirPlay 自生成配对身份、MFi 配件认证身份是三件不同的事，不能相互替代。申请某项许可、拥有一个芯片或看到证书有效期，也不能据此推断允许导出软件私钥、提供远程签名或对外分发；需要核实对应授权条件。

目录中没有单独的许可证文件。示例标注与 DiPlay 对应，不等于可以任意闭源复制；需要保留和核实上游许可证及衍生关系。DiPlay 根许可证为 GPL-3.0，不迁入其无关的 Android Auto、车机模板或 HUD 资源。

## 4. 对照现有 App：不需要重做什么

| 能力 | 现有位置 | 计划 |
|---|---|---|
| 认证抽象及硬件、远程实现 | `carplay-shared\...\mfi\MfiAuthenticationClient.kt`、`RemoteMfiAuthenticationClient.kt` | 保留；LOCAL 为显式可选后端 |
| iAP2 认证 | `mfi\Iap2MfiAuthenticationClient.kt` | 复用，不重写消息层 |
| CarPlay SAP 认证 | `airplay\MfiSapAuthSetup.kt` | 复用，注入同一认证器 |
| 有线、无线启动状态机 | `orchestration\CarPlayController.kt` | 增加后端选择及清晰失败原因，不绕过认证 |
| 设置与偏好 | `carplay-host\...\CarPlayHostActivity.kt`、`AirPlayPersistence.kt` | 添加身份管理和有效状态展示 |
| CarPlay 解码及触控 | `CarPlayMediaEngine`、`AndroidMediaSink`、宿主 Activity | 保留；按上一轮方案独立增强稳定性 |
| 手机上的 CarPlay 功能页 | `app\...\ProjectionHome.kt` | 将“USB 必须就绪”改为按所选认证方式展示 |
| Tesla/LAN 浏览器画面与反控 | `ProjectionService`、`LocalProjectionServer`、播放器 HTML | 保持现有桥接，不能拿示例加载器替换 |
| 普通 AirPlay 接收 | `com.phairplay` 与 `AirPlayProjectionService` | 与 CarPlay 区分；保留两者互斥及原启动流程 |

目标链路：

```text
iPhone
  -> 蓝牙引导 + 手机热点 Wi-Fi（或保留有线入口）
  -> CarPlayController
  -> 已有 iAP2 / CarPlay AirPlay
       -> MfiAuthenticator
            -> USB/CH341 或 I2C
            -> REMOTE
            -> LOCAL（仅显式配置且授权允许的身份）
  -> AndroidMediaSink -> CarPlayHostActivity
  -> 现有虚拟显示器 -> MJPEG -> Tesla/LAN 浏览器

浏览器触控 -> WebSocket -> 虚拟屏输入 -> 宿主 -> CarPlay HID -> iPhone
```

资料包没有新增浏览器声音能力。当前 CarPlay 音频主要走 Android `AudioTrack`；如要求声音一定从 Tesla 浏览器播放，需要另立 PCM 转发、延迟、音量和麦克风策略任务，不能因引入签名器而宣称已具备。

## 5. 建议的产品交互

CarPlay 主页面保留一个入口，不增加第二个“DiPlay App”：

1. **连接方式：** 无线 / 有线。无线是否可用独立于是否插了 USB 认证器。
2. **认证方式：** USB/CH341、I2C、远程、本地。保持原默认；不因检测到目录就静默改成 LOCAL。
3. **准备状态：** 认证后端、蓝牙权限与开关、热点配置及接口、等待 iPhone、已认证、已出首帧分别显示。
4. **高级设置：** 本地身份导入/清除/自检、远程地址、热点凭据、分辨率和触控校准。

本地身份管理必须在手机端操作，不从无鉴权的局域网浏览器接口上传或下载。浏览器保留明确的设置按钮，避免只能通过多指手势进入。

LOCAL 缺身份时明确显示“未配置可用身份”，不能显示“缺 USB 设备”，也不能自动切换认证来源。对外展示不含私钥、令牌、恢复数据或完整身份标识。

## 6. 分阶段实施计划

| 阶段 | 工作与涉及文件 | 验收门槛 |
|---|---|---|
| P0：收敛当前基线 | 先处理已暂停的 DiPlay 未完成修改，确认依赖、枚举分支、生命周期与测试状态；核实身份授权和源码许可 | 基线可构建；明确哪些功能已实现、哪些仍是草稿；发布资源不含参考目录身份 |
| P1：可插拔本地认证 | 完成 `LocalMfiAuthenticationClient`、身份存储、`CarPlayRuntimeConfig`、Controller 的 LOCAL 分支；保留 USB/I2C/REMOTE | 合成身份覆盖正确签名、不匹配、错误曲线、损坏、超限、错误挑战长度；原后端回归通过 |
| P2：可操作的配置入口 | 宿主 SAF 导入、离线自检、清除及失败提示；身份放 `noBackupFilesDir`，完整校验后原子替换；重启后配置可用 | 取消或失败导入不破坏旧身份；不能混用新私钥与旧证书；选择、保存、重启及清除行为一致 |
| P3：无线与 Tesla 共存 | 延续上一轮热点接口、同接口 Bonjour、有限重试；通过共享配置契约传递 Tesla 约束，不让 host 反向依赖 app | Tesla 强制复用 MANUAL 热点，禁止另建 P2P/有线 VPN 干扰固定地址；LAN 保留可选模式 |
| P4：连接完成和媒体恢复 | 将当前会话认证结果、真正渲染首帧及 generation 绑定；完善视频有界队列、关键帧恢复和音频缓冲 | 旧会话回调不误报成功；认证成功但无画面仍显示诊断；断连后可重连且不显示旧帧 |
| P5：真机及发布 | 用有权使用且 iPhone 接受的认证方式验证完整链路，再运行回归、检查 APK 资源和发布配置 | 真正完成认证、出画面、浏览器反控、连续运行及重连；不能仅凭编译或本地验签通过判定可发布 |

### Tesla 网络特别约束

- 浏览器入口仍使用 `99.99.99.99`；CarPlay 发现和媒体连接使用真实热点接口地址，两者用途不同。
- 当前 `CarPlayVpnService.attachWireless()` 不建立 TUN；有线 `attach()` 会调用 VPN Builder。这是无线优先的依据，但不等于所有手机都已经验证共存。
- 本地认证不会自动解决蓝牙权限、热点 SSID/密码、接口选择、mDNS、多会话和端口冲突。
- 进入 Tesla 模式时必须落实运行时约束，而不只是提示用户“请选择手动热点”。模式切换或复用后台宿主时也必须重新核对。

## 7. 后续验证清单

本次没有运行真实凭据或 Apple 会话。后续实施按以下层级逐步验收：

| 层级 | 用例 |
|---|---|
| 认证单测 | 合成 P-256 身份；签名和篡改验证；非 P-256、证书数量、空文件、超限和损坏输入；原子替换失败不损坏旧身份 |
| 配置与生命周期 | 默认 USB 不变；LOCAL 无材料显式失败；清除后不再使用缓存身份；进程重启、导入取消、设置重连和停止期间无迟到启动 |
| 协议 | iAP2 AA04/AA05 判定；SAP MFI/BAA 既有分支；REMOTE 超时/鉴权错误；不得静默绕过或回退 |
| 会话 | 当前 generation + 当前会话 + 认证 + 渲染首帧才确认成功；首帧先后顺序和旧回调都覆盖 |
| 手机 | Android 10 和较新系统各至少一台；权限拒绝、蓝牙关闭、热点未开、密码错误、接口变化 |
| 浏览器 | 手机先接收后打开浏览器、浏览器先等待后连接、横竖屏、点击/拖动/抬手、断连后旧画面清除 |
| 耐久 | 建议每条主要链路至少连续运行 30 分钟、反复断连重连 10 次，观察帧年龄、内存、线程和网络资源释放 |
| 发布门槛 | USB/REMOTE/LAN/AirPlay 回归；APK 不包含参考包私钥或身份容器；不输出敏感日志；符合上游许可及身份授权要求 |

现有可复用命令：

```powershell
.\gradlew.bat :carplay-shared:testDebugUnitTest :carplay-host:testDebugUnitTest :app:testDebugUnitTest --console=plain
node --test app\src\test\js\player.test.cjs
.\gradlew.bat :app:lintRelease :app:assembleRelease --console=plain
```

只有改动浏览器资产或协议才需要同步更新两处 `PLAYER_REVISION`；只有不兼容地改动特权 AIDL 才需要更新 UserService 进程标识。本地认证接入本身不需要这两项变化。

## 8. 推荐决策

**沿用现有 CarPlay 功能页和协议栈，补完“可选认证后端 + 身份管理 + 热点共存 + 首帧确认”，不整体拷贝资料包。**

资料包最有价值的是认证实现线索和排障知识；它既不提供新的无线协议栈，也不能证明资料中的身份可以用于我们的发布产品。正式发布优先使用授权明确的硬件或服务；LOCAL 只有在授权允许、身份可用且真机通过后才进入可发布范围。不承诺复制两个文件就能稳定实现无 USB CarPlay。

## 9. 本地依据

- `参考代码资料\carplay-dev-kit\CarPlay实现指南.md`
- `参考代码资料\carplay-dev-kit\DiPlay_0.2.0_认证机制还原报告.md`
- `参考代码资料\carplay-dev-kit\mfi-identity\README.md`
- `参考代码资料\carplay-dev-kit\mfi-identity\MfiCredentialLoader.kt`
- `参考代码资料\carplay-dev-kit\mfi-identity\verify.py`
- `carplay-shared\src\main\java\com\shilapi\xcertplay\mfi\MfiAuthenticationClient.kt`
- `carplay-shared\src\main\java\com\shilapi\xcertplay\mfi\Iap2MfiAuthenticationClient.kt`
- `carplay-shared\src\main\java\com\shilapi\xcertplay\airplay\MfiSapAuthSetup.kt`
- `carplay-shared\src\main\java\com\shilapi\xcertplay\airplay\CarPlayMediaEngine.kt`
- `carplay-shared\src\main\java\com\shilapi\xcertplay\airplay\ScreenStream.kt`
- `carplay-shared\src\main\java\com\shilapi\xcertplay\network\CarPlayVpnService.kt`
- `carplay-host\src\main\java\com\shilapi\xcertplay\CarPlayHostActivity.kt`
- `app\src\main\java\com\jixiexiaoge\drivingassist\ProjectionHome.kt`
- `参考代码资料\DiPlay-main\shared\src\main\java\com\shilapi\xcertplay\mfi\LocalMfiAuthenticationClient.kt`
- `参考代码资料\DiPlay-main\shared\src\main\java\com\shilapi\xcertplay\mfi\Iap2MfiAuthenticationClient.kt`
- `docs\research\DiPlay-CarPlay研究-2026-09-28.md`
