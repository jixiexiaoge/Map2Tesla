package com.jixiexiaoge.drivingassist.tencentcar

/**
 * 腾讯转向码的**两套码表**（2026-11-25 三份真车日志 + 实车 HUD 口径核准）。
 *
 * ## ⚠️ 广播 2002 与 AIDL 49 不是同一张表
 *
 * 同一物理动作两边码值不同，但**一一对应**（1712 帧 ±0.6s 全对齐）：
 *
 * | 动作 | 2002 `rg_on_direction` | AIDL 49 `nextIntersectionType` |
 * |---|---|---|
 * | 左转 | 2 | 2 |
 * | 右转 | 3 | 3 |
 * | 直行 | 89 | 90 |
 * | 靠右 | 5 / 11 | 20 / 22 |
 * | **沿主路直行** | **12** | **81** |
 * | 靠左行驶 | 7 | 10（待核） |
 * | 靠右出口 | 85 | 66 |
 * | 匝道汇入 | 21 | 8 |
 * | 到达（细分） | 87 | 60 |
 *
 * 也**不是** 2001 车道串的 `arrow` 码（那条串里 3=左转、4=右转，一条车道一个字）。
 * 三套码互相套用一定出错，所以这里把 AIDL 码统一加 `AIDL_` 前缀。
 *
 * ## 关于 `12`（2026-11-25 第二次修正，此前两次都写错过）
 *
 * 初版判"靠左"（按段末航向 −5.6°/−9.0）；1944 日志 687 帧 + 用户实车口径推翻：
 * **12（AIDL 81）= 沿主路直行**。航向从 123.2° 平移到 124.9°（逐帧 p95 1.96°），
 * 段末与随后 dir=2 段首 124.7° 连续 —— 这是"沿着主路走"的特征，不是转弯。
 * 真正的靠左是 **7**（AIDL 10），本轮 357 帧，语义由用户确认但**未做 HUD 逐个对照**。
 *
 * 教训：航向统计只能证明"没大角度转弯"，分不清"沿主路直行 / 靠左 / 靠右"，
 * 这类语义必须由用户看 HUD 定，日志只用于核对影响面。
 *
 * ## 本对象只做「展示」与「码值常量」
 *
 * 真正下发到车端的映射在 [TencentNaviAdapter.mapAidlTurnCode] /
 * [TencentNaviAdapter.mapBroadcastTurnCode]，那里有独立开关，便于分批放量/一键回收。
 */
internal object TencentDirection {

    /** 码来自哪套通道。两者取值有交集（2/3/4），其余完全不同。 */
    enum class Source { BROADCAST, AIDL }

    /**
     * 证据等级。
     *
     * 诊断页必须把等级一起显示 —— "靠左"和"靠左（弱证据）"对排障是两件事：
     * 前者可以直接当结论，后者只说明"这一帧大概是什么"，不能据此改逻辑。
     */
    enum class Evidence(val zh: String) {
        CONFIRMED("已核准"),
        PROBABLE("中证据"),
        WEAK("弱证据"),
    }

    // ===== 两路共用（取值相同，语义相同）=====
    /** 左转（HUD 箭头向左弯） */
    const val LEFT = 2
    /** 右转（HUD 箭头向右弯） */
    const val RIGHT = 3
    /**
     * 掉头 —— **只在 AIDL 49 上有证据**（2026-11-21 16:27 江厍路实测 1 帧）。
     *
     * 广播 2002 本轮从未观测到 4，而 2001 车道串里 4 = 右转；
     * 所以这个值**不登记**到广播表，避免"车道码串进方向码"的老坑重演。
     */
    const val UTURN = 4

    // ===== 广播 2002 `rg_on_direction` 独有 =====
    /** 靠右（318 帧：段末 2581m→0 后右转上 G50） */
    const val KEEP_RIGHT = 5
    /** 靠右的另一种广播码（212 帧）。**注意：是向右，不是向左** */
    const val KEEP_RIGHT_ALT = 11
    /**
     * **沿主路直行**（1944 日志 687 帧，与 AIDL 81 一一对应）。
     *
     * 此前两次分别判成"靠左"和"靠右"，都错。判据见文件头：航向只是平移，
     * 没有转弯动作；用户实车 HUD 确认是"沿主路直行"。
     */
    const val ALONG_MAIN = 12
    /**
     * 靠左行驶（1944 日志 357 帧）。
     *
     * 语义由用户确认；但**没有逐个路口的 HUD 对照**，所以证据等级只到 [Evidence.PROBABLE]，
     * 下发表默认也不接（`WIRE_KEEP_LEFT = false`）。
     */
    const val KEEP_LEFT = 7
    /** 匝道汇入（5 帧，语义未定：汇入方向取决于匝道形状，不猜左右） */
    const val RAMP_MERGE = 21
    /** 靠右出口（21 帧，`hintType=4`，恰在高速入口） */
    const val EXIT_RIGHT = 85
    /** 直行（452 帧：Δ≈0°、`nextSpecIntersectionType=90`） */
    const val STRAIGHT = 89

    /**
     * 到达细分：广播 2002 的 87。
     *
     * 1125B 里 459 帧，与 AIDL 的 60 在 ±0.6s 内 1260/1260 全对齐。
     * 它**不是转向**：`mapBroadcastTurnCode()` 对它继续返回 null（到达不产生动作），
     * 这里只登记中文标签，让诊断页不再把它写成"终点段/内部道路（语义待核实）"。
     */
    const val ARRIVAL = 87

    // ===== AIDL 49 `nextIntersectionType` 独有 =====
    const val AIDL_KEEP_RIGHT = 20
    const val AIDL_KEEP_RIGHT_ALT = 22
    /** 沿主路直行（与广播 12 同义） */
    const val AIDL_ALONG_MAIN = 81
    /** 靠左行驶（与广播 7 同义；357 帧里只有广播侧做了逐个核对，这里同步登记） */
    const val AIDL_KEEP_LEFT = 10
    const val AIDL_RAMP_MERGE = 8
    const val AIDL_EXIT_RIGHT = 66
    const val AIDL_STRAIGHT = 90
    /** 到达细分的 AIDL 侧（与广播 87 同义，60/61/62 是一族，这里只登记主码 60） */
    const val AIDL_ARRIVAL = 60

    // ===== 2026-11-26 新登记（**只登记标签与证据等级，不接控车**）=====
    /*
     * 以下三个码来自 1126 两趟日志的成对观测，但**语义未经反编译确认**。
     * 纪律：`mapBroadcastTurnCode()` / `mapAidlTurnCode()` 对它们必须返回 null ——
     * 绝不能因为"看起来像转向"就给出控车码。
     */

    /** 到达细分的 AIDL 备选码（1126 日志 10 帧，与广播 87 同场景；60/61/62 一族） */
    const val AIDL_ARRIVAL_ALT = 61

    /** 进隧道/入口类（1126 日志广播 95 ↔ AIDL 64，12 帧；语义未确认） */
    const val TUNNEL_ENTRY = 95
    const val AIDL_TUNNEL_ENTRY = 64

    /*
     * 路线提示：1126 日志观测到"广播 10 ↔ AIDL 12"配对 54 帧（"江城大道→五方路"1230m）。
     *
     * **只登记 AIDL 12，不登记广播 10**：广播码 10 与 AIDL 的 KEEP_LEFT(10) 同值，
     * 在广播表登记会让"跨表不命中"这条纪律出现例外，而它的语义本身只是 WEAK。
     * 诊断页对广播 10 继续显示"待标定"，宁缺勿猜。
     */
    const val AIDL_ROUTE_HINT_12 = 12

    /**
     * 码 → 中文；未登记返回 null，调用方显示原码而不是瞎猜。
     *
     * @param source 默认广播（诊断页展示的 `rg_on_direction` 就是广播码）。
     *   传错 source 会把 20 当广播码查、结果 null —— 这是刻意的：宁可显示"待标定"，
     *   也不要跨表命中给出一个看似合理的错误答案。
     */
    fun label(code: Int?, source: Source = Source.BROADCAST): String? = when (code) {
        LEFT -> "左转"
        RIGHT -> "右转"
        else -> when (source) {
            Source.BROADCAST -> when (code) {
                KEEP_RIGHT, KEEP_RIGHT_ALT -> "靠右"
                ALONG_MAIN -> "沿主路直行"
                KEEP_LEFT -> "靠左行驶"
                RAMP_MERGE -> "匝道汇入"
                EXIT_RIGHT -> "靠右出口"
                STRAIGHT -> "直行"
                ARRIVAL -> "到达（细分）"
                TUNNEL_ENTRY -> "入口提示（待核）"
                else -> null
            }
            Source.AIDL -> when (code) {
                UTURN -> "掉头"
                AIDL_KEEP_RIGHT, AIDL_KEEP_RIGHT_ALT -> "靠右"
                AIDL_ALONG_MAIN -> "沿主路直行"
                AIDL_KEEP_LEFT -> "靠左行驶"
                AIDL_RAMP_MERGE -> "匝道汇入"
                AIDL_EXIT_RIGHT -> "靠右出口"
                AIDL_STRAIGHT -> "直行"
                AIDL_ARRIVAL, AIDL_ARRIVAL_ALT -> "到达（细分）"
                AIDL_ROUTE_HINT_12 -> "路线提示（待核）"
                AIDL_TUNNEL_ENTRY -> "入口提示（待核）"
                else -> null
            }
        }
    }

    /** 码 → 证据等级；未登记返回 null（诊断页据此不说等级，而不是硬写"已核准"）。 */
    fun evidence(code: Int?, source: Source = Source.BROADCAST): Evidence? = when (code) {
        LEFT, RIGHT -> Evidence.CONFIRMED
        else -> when (source) {
            Source.BROADCAST -> when (code) {
                STRAIGHT, ARRIVAL -> Evidence.CONFIRMED
                // 5/11 都是"向右"，已用实车 HUD 箭头对照确认
                KEEP_RIGHT, KEEP_RIGHT_ALT -> Evidence.CONFIRMED
                // 12=沿主路直行：1944 687 帧航向平移 + 用户 HUD 确认
                ALONG_MAIN -> Evidence.CONFIRMED
                // 7=靠左行驶：用户口径确认，但没有逐个路口的 HUD 对照
                KEEP_LEFT -> Evidence.PROBABLE
                // 出口/汇入只有段末行为作证，没有逐个路口的 HUD 对照
                EXIT_RIGHT, RAMP_MERGE -> Evidence.WEAK
                // 2026-11-26 新码：只登记证据等级，不接控车
                TUNNEL_ENTRY -> Evidence.WEAK
                else -> null
            }
            Source.AIDL -> when (code) {
                UTURN, AIDL_ARRIVAL -> Evidence.CONFIRMED
                AIDL_STRAIGHT -> Evidence.CONFIRMED
                AIDL_KEEP_RIGHT, AIDL_KEEP_RIGHT_ALT -> Evidence.CONFIRMED
                AIDL_ALONG_MAIN -> Evidence.CONFIRMED
                AIDL_KEEP_LEFT -> Evidence.PROBABLE
                AIDL_EXIT_RIGHT, AIDL_RAMP_MERGE -> Evidence.WEAK
                // 61 与已 CONFIRMED 的 60 同族且 10 帧对齐 → PROBABLE；64/12 只算 WEAK
                AIDL_ARRIVAL_ALT -> Evidence.PROBABLE
                AIDL_ROUTE_HINT_12, AIDL_TUNNEL_ENTRY -> Evidence.WEAK
                else -> null
            }
        }
    }
}
