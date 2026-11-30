# SleepTone 核心规格 — 检测管线与数据模型

- 版本：v1.4（版本号体系与自动更新）
- 上游文档：[PRD](../prd.md) · [评测方案](./eval-plan.md)
- 状态：待评审

> 本文是「怎么做」的规格。PRD 回答「为什么做、做什么」。
> 所有阈值标注了来源，或明确标记为**待标定**。

---

## 修订记录

### v1.4 — 版本号体系与自动更新

用户指令：「增加版本号 概念，把 apk 放到 GitHub Release，做自动更新」。

本次修订改了 6 处：

| # | v1.3 的问题 | v1.4 的修正 |
|---|---|---|
| K1 | 「版本」是一个含混概念——App 版本、算法版本、参数配置三件事经常被混为一谈 | 明确**三件套**：**App 版本**（语义化 + 单调构建号）/ **算法版本**（core 自己的 semver）/ **参数指纹**（`config_hash`）。三者独立演进、分别入库（§9.3） |
| K2 | 版本号散落多处，改一次要翻三个文件 | **唯一真源** = `gradle.properties` 的 `appVersionName` / `appVersionCode`；`githubRepo` 同处配置。core 的算法版本是 `core/.../Core.kt` 里的 `ALGORITHM_VERSION` 常量 |
| K3 | 发版靠人工，产物散落各处，用户不知道去哪下 | **GitHub Release** 作为分发渠道：打 `v*` tag → CI 自动构建、验签、改名、生成 `sleeptone-release.json` 清单、创建 Release。附件命名 `sleeptone-v<版本名>-<构建号>.apk` |
| K4 | 从非商店渠道装 APK 有被篡改的风险 | **安装前验签**：比对下载包的签名证书与已装 App 的证书，不一致直接拒绝安装并说明原因。签名密钥故意公开（让本地包与 Release 包能互相覆盖），风险在仓库写权限（PRD A11） |
| K5 | 数据库里不知道某条报告是用哪个 App 版本产生的 | `nights` 表新增 `app_version` 字段（`"0.2.0 (2)"` 格式），随报告一起落库；Room 库版本 1 → 2，配 `MIGRATION_1_2` |
| K6 | 此前写「全程不联网」的隐私承诺与实际不符（新增了更新检查请求） | 隐私承诺**收窄并写实**：录音分析**全程本地**；**唯一网络请求是查 GitHub 上的版本号**，不含任何用户数据，可一键关闭自动检查（§9.3.4） |

> **K1 的实际后果**：用户反馈「昨晚的报告和昨天不一样」时，能立刻分清是
> **App 升级了**、**算法改了**、还是**参数变了**——这在开源项目里是常见的扯皮来源。
> 三者分别记录后，扯皮变成一行 SQL。

### v1.3 — 事实层 / 结论层分离修订（用户实测反馈驱动）

用户实测反馈：「录了 2 分钟，什么都没显示。数据被 APP 忽略了？只要开始就要执行检测，
不管时间长短都应该有数据，至少要有打呼噜声音的判断，比如几点几分几秒有呼噜声。」

**诊断**：v1.2 把「质量门限」当成了整份报告的总开关。门限不过 → `bi = null` →
报告页只显示 `blocked_reason`，把**事实层**（鼾声时间点、次数、时长占比、呼吸中断、
干扰构成、完整度）全藏了。这**违反本文 §0 自己的「事实层 / 解读层分离」原则**。

本次修订改了 6 处：

| # | v1.2 的问题 | v1.3 的修正 |
|---|---|---|
| J1 | 质量门限是「有分 / 没分」两档，门限不过 → 整份报告只剩一句话 | 改成**三档** `full` / `short` / `insufficient`（§5.4）。**事实层永远显示**，门限只约束解读层（BI） |
| J2 | 「采样时长 < 2 h → 不出分」——用户录 2 分钟试一下，什么都拿不到 | 新增 `short` 档：录满 10 min 且有事件就**给分**，注明「只反映这一段」 |
| J3 | **零鼾声时旧公式会算出 BI = 100「优秀」**（f3 因无数据反而满分）——麦克风坏了反而满分 | `snore_count == 0 ∧ breath_count < 3` → `insufficient`，明确说「没有检测到任何声音事件」。**不给分**才是正确行为 |
| J4 | C1 的 `b1_b2_ratio_min = 0.20` 对真机麦克风太严——手机麦克风有高通滤波，50–200 Hz 被削掉，真鼾声的比值常落在 0.05–0.12 | 降到 **0.12**（`b1_b2_ratio_min`），并新增**疑似层** `b1_b2_suspect_min = 0.05`：只差「低频占比」这一条的判为 **suspected（疑似）**，不算确认但也不丢弃 |
| J5 | 短样本用「有效活动跨度」当分母，会把「每小时几次」放大几十倍 | 分母规则：只有 `full` 档用 `sleep_duration_ms`；`short` / `insufficient` 档改用 `recorded_ms` |
| J6 | 用户说「什么都没检测到」时，App 只能回答「数据不足」——等于什么都没说 | 新增**诊断块** `Diagnostics`（噪声底 / 峰值 / 最大起伏 / 找到的事件数 / 事件中位谱型 / **各判据淘汰次数及原因**），报告页可展开，并可**一键导出 JSON** |

> **J4 的物理理由**：手机麦克风的模拟前端与多数 DSP 都带高通滤波（消除直流与结构噪声），
> 截止频率通常在 50–100 Hz。鼾声的能量峰（50–200 Hz）正好在这个带上被削掉，
> 导致真机录到的 `b1_b2_ratio` 系统性低于实验室麦克风。把阈值从 0.20 降到 0.12
> 是让判据适配**真实采集链**，而不是让判据迁就合成信号。
> ⚠️ 这两个阈值**仍需用真实录音标定**（§11），且需要按设备分桶。

### v1.2 — 实现对齐修订（core/ + android-app/ 落地后回写）

实现过程中发现 v1.1 有 6 处与真实代码不一致，全部已改：

| # | v1.1 的问题 | v1.2 的修正 |
|---|---|---|
| I1 | 帧参数写「2 s 窗 / 1 s hop」，实现用 4096 样本 (320 ms) / hop 2048 (160 ms) | §1.1 与 §10 参数表统一为 320 ms / 160 ms。**「2 s 窗」降级为报告层的聚合概念** |
| I2 | §4.2.1 写「相位分布来自呼吸事件」——**退化**：呼吸事件是相位的定义网格，所有值都等于 0 | 改为「相位分布来自**候选鼾声段的起始时刻**」；要问的是「鼾声落在呼吸周期哪个相位」，样本只能是鼾声 |
| I3 | 没有「相位随机怎么办」的判据 | 新增**结果向量长度 R**：R < `phase_min_concentration`（0.25）说明相位随机 → C2 记 `unavailable`，不强行通过或拒绝 |
| I4 | 睡眠时长 = 首末呼吸事件 | 改为**呼吸 ∪ 鼾声**的跨度（整夜持续打呼时呼吸会被盖住，只用呼吸会把时长算成几十分钟） |
| I5 | 事件检测流程按「帧级分类」描述 | 改为**事件优先**架构：先在包络上找峰（一次发声 = 一个峰），再按该事件自己的谱型分类为鼾声/呼吸/干扰。**帧级分类会让呼吸和鼾声互相抢帧**（呼吸能量超过鼾声门限就被判成鼾声，而呼吸检测又只认安静帧） |
| I6 | C2 判定被描述成逐事件因果量 | 改为**整夜统一评估**（在 `finish()` 里一次算完）：相位是整夜统计量，逐事件算会前 20 秒没模板。代价是报告要等整夜结束才出 |

另外 v1.1 的 BI 公式经复核**维持不变**：`f3` 用相对噪声底的 SNR、饱和点 25 dB。
曾担心「安静房间 SNR 爆表导致 f3 恒为 0」，复核不成立——按手机麦克风灵敏度
（约 −26 dBFS @ 94 dB SPL）推算，卧室底噪 30–40 dB SPL → 约 −36 dBFS，
鼾声 60–70 dB SPL → 约 −29 dBFS，**真实 SNR 约 5–20 dB**，f3 落在 0.2–0.8。
合成测试里 SNR 高达 50 dB 是因为底噪用了数字静音，不具代表性。
→ 饱和点仍需实地标定（§11），极安静房间可能饱和。

### v1.1 — 红队审查修订（`strategy-red-team` + `prd-reviewer`）

本次修订修掉了六处会导致项目失败的缺陷，均为**承重错误**，非措辞问题：

| # | v1.0 的问题 | v1.1 的修正 |
|---|---|---|
| R1 | **C2「呼吸相位对齐」物理上不成立**：鼾声段 0.5–3 s，呼吸周期 2–5 s，装不下「≥2 个呼吸峰」；若把峰理解为鼾声自身颤振（25–40 Hz），条件退化为恒真，语音/木地板/空调同样满足。同时与「延迟 < 200 ms」自相矛盾（自相关需 10–30 s 窗） | C2 重定义为**鼾声起始相位的锁相性**（单事件只需一次相位估计，无需段内多峰）；相位模板由已确认呼吸事件递推构建，判定延迟 ≤ 8 s；NFR 拆为「特征延迟 < 200 ms / 事件判定延迟 ≤ 8 s」；C2 可降级为软特征 |
| R2 | **没有「呼吸事件检测器」**——睡眠时长、f4、呼吸中断全部依赖「检出呼吸声」，但文档无此定义 | 新增 §4.1 呼吸事件检测器：判据、两遍自适应阈值法、检出率指标 |
| R3 | **呼吸中断用绝对 10 s**，违反本文「一切相对当夜」原则；10 s ≈ 2 个呼吸周期，落在漏检正常波动区间 | 改为相对判据 `gap > k × 夜内中位呼吸间隔`（k=2.5）；加「前后各有一次确认呼吸」+ 完整度门限 |
| R4 | **BI 的 f3 是常数 0.412**：把一组值替换为自身 mid-rank 百分位后均值恒为 0.5，与分布无关 → 20% 权重为死项；f2 饱和点 0.50 现实不可达；示例「BI=58」按公式实为 78 | f3 改用**绝对 dB 中位数**经固定曲线映射；f1/f2/f4 饱和点按人群分布重设；§5.3 给出**可手算复现**的分级示例 |
| R5 | **Android/iOS 后台采集的平台细节缺失**：API 28–33 无 FGS 类型、API 34+ 必须前台可见时启动、`AudioSource` 未指定会启用 AGC/NS 摧毁准周期成分、**蓝牙耳机插上会切走麦克风** | §1.4 平台支持矩阵；采集源显式指定 `UNPROCESSED` / `.measurement` + 禁 `voiceProcessing`；新增路由变化监听与降级；电池优化豁免引导 |
| R6 | **数据模型不支撑「可解释 BI」**：无 f1–f4 列、无夜间分级基准、无配置快照 → 脱离音频无法复现；`breath_samples` 100 ms/行 → 8 h = 288,000 行 ≈ 8–11 MB，与「< 1.5 MB/夜」冲突约 8 倍 | §7 数据模型补 `f1..f4`、`strength_p30_db`、`strength_p75_db`、`config_snapshot`、`schema_version`；波形摘要降采样到 **1 Hz**（3,600 行 ≈ 140 KB）并重算存储预算 |

同时新增：数据质量门限（完整度不足不出分）、医疗转介文案重写 + 触发前质量门限、MVP 建议规则裁剪为只用已采集数据、参数锁定与「非标准评分」标记、开源治理小节。

---

## 0. 设计原则

1. **原始音频是易失资源**——特征算完即丢，不为「以后可能有用」保留
2. **批处理优于流式**——每窗算完就休眠，避免 CPU 常驻唤醒
3. **一切阈值相对化**——不写死绝对 dB/秒数阈值，一切相对当夜自身分布
   > **例外只有一个**：跨夜可比的指标（BI 的四个分母）必须用绝对刻度，否则无法跨夜比较。规则是：**夜内判定用相对值，跨夜计分用绝对值。**
4. **算法是纯函数**——核心库无平台依赖、无网络、无 UI、无随机源
5. **因果流式**——处理器只看过去不看未来，保证 App 实时结果与 CLI 离线回放一致

---

## 1. 音频前端

### 1.1 采样链

```
硬件原生采样 (通常 44.1/48 kHz)
  → 下混单声道
  → 重采样 12.8 kHz
  → 4096 样本分析帧 (320 ms) / 50% 重叠 (hop = 2048 样本 = 160 ms)
  → 特征提取
  → 原始 PCM 环形缓冲覆写丢弃
```

**为什么是 12.8 kHz 而不是 16 kHz**

- 鼾声判别信息主要在 200–1800 Hz（含谐波），12.8 kHz 采样率奈奎斯特频率 6.4 kHz，绰绰有余（[SleepTrace 工程复盘](https://dev.to/sleeptrace/how-to-process-8-hours-of-audio-on-an-iphone-without-draining-the-battery-ab9)）
- 每采样点成本约降 1/3，FFT 点数从 512 降到 256
- 可与常见 12.8 kHz 语音模型输入对齐，便于复用预训练特征

> ⚠️ 待标定：A1 —— 12.8 kHz vs 16 kHz 的 F1 差异若 > 1 个百分点则改用 16 kHz。

### 1.2 频带与基线量

| 频带 | 范围 | 物理含义 | 参考 |
|---|---|---|---|
| B0 | 20–50 Hz | 结构/碰撞噪声（翻身、被褥、空调） | [DeltaSleep 用 20–300 Hz](https://github.com/ntufar/DeltaSleep) |
| B1 | 50–200 Hz | 鼾声基频与软腭共振 | MPSSC VOTE 依据 |
| B2 | 200–1800 Hz | 谐波带 + 口腔型鼾声气流 | [SleepTrace：200–1800 Hz](https://dev.to/sleeptrace/how-to-process-8-hours-of-audio-on-an-iphone-without-draining-the-battery-ab9) |
| B3 | 1800–4000 Hz | 高频摩擦、喘鸣 | 待验证 |
| B4 | 4000–6400 Hz | 噪声参考 | 用于谱平坦度 |

**关键特征：`b1_b2_ratio` = B1 能量 / (B1+B2) 能量**（区分鼻/口腔型；人声会使该比值显著下降）

**两个基线量必须分开**（v1.0 曾混用，是 P2 级隐患）：

| 量 | 定义 | 用途 |
|---|---|---|
| `B_noise` | 帧能量的**低分位**（如 P10），30 s 滑动 | 算 SNR 的分母；C4 判据 |
| `B_breath` | 呼吸类帧能量的中位数，30 s 滑动 | 呼吸检出阈值的自适应基准 |

> 重鼾夜中，用 B1 带能量的中位数同时充当「噪声底」会被鼾声本身污染 → SNR 被系统性高估 → 强度分级失真。故必须用低分位代表噪声底。

### 1.3 特征体系

#### L1 廉价层（每窗必算）

| 特征 | 计算 | 用途 |
|---|---|---|
| `rms_db` | 100 ms 子帧 RMS → dBFS | 能量 |
| `zcr` | 过零率 | 人声/摩擦音区分 |
| `sfm` | 谱平坦度 | 音乐/电视区分 |
| `band_b0..b4` | 各频带能量 (dB) | 鼾声谱型 |
| `b1_b2_ratio` | B1/(B1+B2) | 鼻/口腔型区分 |
| `centroid` | 谱质心 | 人声抬升检测 |
| `flux` | 谱通量 | 起音检测 |

#### L2 呼吸层（滑动统计，每窗更新）

| 量 | 算法 | 说明 |
|---|---|---|
| `resp_period` | 由**已确认呼吸事件间隔**的滑动中位数估计（备用：自相关，窗 ≥ 3×T_resp） | 呼吸周期 T_resp |
| `resp_phase_hist` | 32 bin 相位直方图，**样本来自候选鼾声段的起始时刻**（不是呼吸事件——那样会退化），众数 bin ±2 的圆形均值为 `ψ_target` | 锁相目标相位，**自适应学习**，不预设 |
| `base_noise_db(t)` | 帧能量 P10，30 s 滑动 | `B_noise` |
| `breath_threshold(t)` | 见 §4.1 两遍法 | 呼吸检出自适应门限 |
| `breath_conf` | 相位直方图集中度（峰高/总样本） | 呼吸是否「可检测」 |

#### L3 精细层（仅候选窗）

| 特征 | 用途 |
|---|---|
| MFCC 20–40 维 | 供 ML 分类器 / 模板匹配 |
| 谱峰频率及其稳定性 | 区分鼾声共振峰 vs 人声共振峰 |
| HNR 谐噪比 | 周期性声音的纯净度 |
| 包络自相关峰数（20–60 Hz 带） | 段内颤振峰数（**注意：这不是呼吸峰**） |

#### L4 序列判别层（每 5 窗）

- 5 窗（5 s）序列上的时间平滑投票
- 段落级聚合
- ML 分类器推理（可选，见 §6）

### 1.4 平台实现约束

#### iOS

| 项 | 要求 | 依据 |
|---|---|---|
| 音频会话 | category `.playAndRecord`，mode **`.measurement`** | `.measurement` 关闭大部分音频处理链 |
| **禁用语音处理** | 输入节点 `setVoiceProcessingEnabled(false)` | 否则 AEC/NS 会摧毁呼吸的准周期成分（同 Android AGC/NS 问题） |
| 后台 | Background Modes → **audio**；必须**在锁屏前启动** | 否则无法进后台 |
| 挂起防护 | `beginBackgroundTask(withName:expirationHandler:)`，过期时 flush 并优雅收尾 | 否则锁屏 ~30 s 后进程被挂起 |
| 采样率 | `setPreferredSampleRate(12800)`，实际值不符则重采样并标记 | — |
| **路由变化** | 监听 `AVAudioSession.routeChangeNotification`；若 `currentRoute.inputs` 的 portType 变为 `.bluetoothHFP` / `.bluetoothLE` / `.bluetoothA2DP` → 标记该段 `input_source="bluetooth"`，降低信任度，报告中提示 | **AirPods 插着睡觉会让麦克风切到耳机，录到的是耳机麦克风** |
| **已知故障** | `AVAudioEngine` 的 tap 数小时后开始返回**全零缓冲**（有 iPhone 18 Pro / iOS 27.2.1 实例报告约 2 小时后出现） | [Apple 开发者论坛](https://developer.apple.com/forums/tags/avaudioengine) |
| 对策 | 连续 ≥ 2 s 全零帧 → 判定**采集失效**（不是「静音」），标记缺失区间，重建 tap | 不实现则后半夜数据静默丢失 |

#### Android

| 项 | 要求 | 依据 |
|---|---|---|
| **采集源** | `MediaRecorder.AudioSource.UNPROCESSED`（API 24+）优先；不支持时降级 `VOICE_RECOGNITION`；**禁用 `MIC`** | `MIC` 可能启用 AGC + 噪声抑制，而 NS 的算法目标正是抑制低电平准周期成分 → 直接摧毁 §4.1 要找的呼吸信号 |
| 前台服务 | `ForegroundService`，`foregroundServiceType="microphone"` | Android 14+ 强制要求类型声明 |
| 权限 | `RECORD_AUDIO` + `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_MICROPHONE` | [Android 14 FGS 类型变更](https://developer.android.com/about/versions/14/changes/fgs-types-required) |
| 启动 | `startForeground(id, notif, FOREGROUND_SERVICE_TYPE_MICROPHONE)`，必须在**已持有 RECORD_AUDIO** 时调用，否则 `SecurityException` | 同上 |
| 常驻通知 | 必须显示，是用户可见性的唯一凭据 | — |
| **路由变化** | 监听 `AudioManager.ACTION_AUDIO_BECOMING_NOISY` 与 `AudioDeviceCallback`；若输入设备出现 `TYPE_BLUETOOTH_SCO` → 标记 `input_source="bluetooth"` | 同 iOS |
| **电池优化** | 引导用户加入「忽略电池优化」白名单（`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`），并检测 `PowerManager.isIgnoringBatteryOptimizations` | MIUI/EMUI/HarmonyOS 后台管控激进，无引导则存活率无保障 |

**平台支持矩阵**

| Android 版本 | FGS 类型要求 | 启动要求 | 时长上限 |
|---|---|---|---|
| 9–13（API 28–33） | 无需声明类型 | 可后台启动 | 无系统级上限 |
| 14（API 34） | **必须** `microphone` + `FOREGROUND_SERVICE_MICROPHONE` | **必须 App 在前台可见时启动** `startForeground` | 无 |
| 15（API 35） | 同上 | 同上 | `dataSync` / `mediaProcessing` 类型每日 6 h 上限；本项目用 `microphone` 类型**不受此限**，但**不得**为后台批处理另起 `mediaProcessing` 服务 |

> ⚠️ 待核对：Android 15 的 6 h 上限具体适用类型与豁免路径，按官方文档逐条确认。

**放置引导必须包含**：「录音时请勿佩戴蓝牙耳机 / 音箱」「手机放床头 30–50 cm，不要被被褥覆盖」。

---

## 2. 批处理节律（省电的核心）

参考 [SleepTrace 的工程复盘](https://dev.to/sleeptrace/how-to-process-8-hours-of-audio-on-an-iphone-without-draining-the-battery-ab9)：

```
每 2 s 到达一个窗口 (hop 1 s)
  ├─ L1 廉价特征        ~10–20 ms   ← 每窗必算
  ├─ L2 呼吸基线更新    ~10 ms      ← 每窗必算（滑动统计）
  ├─ L3 精细特征        ~50–80 ms   ← 仅候选窗算
  └─ L4 序列判别        ~20 ms      ← 每 5 窗一次 (5 s 一次)
  → 窗口之间进程休眠
```

**CPU 画像**：每 2 s 醒 ~250 ms，其余休眠。

**参考性能基线**（同架构实测）：< 50 MB 内存、整夜耗电 10–14%（现代 iPhone）。

---

## 3. 呼吸事件检测器 ★ v1.1 新增

> 这是 v1.0 缺失的 P0 结构件。睡眠时长、BI 的 f4、呼吸中断检测**全部**依赖「这一段含呼吸声」，没有它整条管线无定义。

### 3.1 呼吸的声学特征

| 特征 | 约束 | 理由 |
|---|---|---|
| 频谱 | 主能量 < 1 kHz，能量集中于 B1 | 呼吸是低频准周期声 |
| 周期性 | 周期 2–5 s（成人睡眠呼吸），节律稳定 | — |
| 包络 | 单次呼吸呈「渐入渐出」包络，谷值 ≤ 峰的 60% | 排除持续噪声 |
| 频谱平坦度 | `sfm` 低（噪声高、语音高） | 排除电视/音乐 |
| 最小间隔 | 相邻呼吸事件间隔 ≥ 1.0 s | 排除颤振误检 |

### 3.2 检出门限：两遍自适应法

自指陷阱：若用「呼吸帧能量的中位数」当门限，门限依赖自己要检出的东西。故用两遍幂等法：

```
第 1 遍（宽松）：
  绝对下限门限 T_abs = B_noise + 8 dB        （保守，不会漏）
  → 检出候选呼吸事件 R₁

第 2 遍（收紧）：
  B_breath = median(能量(R₁))                 （由宽松结果估得）
  门限 T(t) = max(T_abs, B_breath + 5 dB)     （5 dB 突出度）
  → 重检得呼吸事件 R₂

输出 R₂；重复第 2 遍结果稳定（幂等）即收敛
```

> 收紧门限后重检是安全的：真实呼吸在 B_breath 之上，噪声不在。

### 3.3 呼吸检出质量指标

| 指标 | 定义 | 用途 |
|---|---|---|
| `breath_detection_rate` | 检出呼吸周期数 ÷ 按 T_resp 推算的期望周期数 | 质量门限（见 §5.4） |
| `resp_period_cv` | 呼吸间隔的变异系数 | T_resp 是否可信 |
| `phase_concentration` | 相位分布的**结果向量长度 R** ∈ [0,1] | 锁相判据是否携带信息；R 低于阈值则 C2 记 unavailable |
| `breath_conf` | 综合 0–1 | 事件级置信度 |

**判定「呼吸不可靠」**：以下任一成立 → 该区间标 `breath_unreliable = true`，**不产出呼吸中断**：

```
breath_detection_rate < 0.6
OR resp_period_cv > 0.45
OR 过去 30 s 内确认呼吸事件 < 3
```

---

## 4. 事件判定

### 4.1 候选窗生成

- 窗能量 > `B_noise(t) + Δ`（默认 Δ = 8 dB，可配）→ 候选
- 候选窗连续 ≥ 2 个 → 起段
- **有效段定义**：起段点 → 能量回落**前 100 ms**。所有判据只用有效段，**不含 300 ms 收段拖尾**
  > 拖尾若计入判据，会系统性拉低 C1（谱型占比）、抬高 C3（时长）→ 判据偏移
- 段止：连续 2 窗低于阈值，或单段超时 15 s
- 相邻段间隔 < 200 ms → 合并

### 4.2 鼾声判定（四条件）

| 条件 | 判据 | 默认 | 状态 |
|---|---|---|---|
| **C1 谱型** | `b1_b2_ratio` ≥ 阈值 ∧ B2 能量占 **B0–B3 总能量**比 ≤ 0.75 | 0.12（v1.3）/ 疑似 0.05 | ⚠️ 阈值待定标定 |
| **C2 锁相** | 鼾声**起始时刻**的呼吸相位与整夜锁相目标 `ψ_target` 的循环距离 ≤ 45°；整夜候选段 < 3 个或相位集中度 R < 阈值时该条件状态为 `unavailable`，按 §4.2.1 降级处理 | 45° | ✅ 可实现 |
| **C3 时长** | 有效段长 ≥ 0.5 s | 0.5 s | ✅ |
| **C4 信噪比** | 段峰值 − `B_noise` ≥ 8 dB | 8 dB | ⚠️ 经验值 |

**两档判定（v1.3 新增）**

| 层级 | 条件 | `snore_events.tier` |
|---|---|---|
| 确认 | C1/C2/C3/C4 全部通过 | `confirmed` |
| 疑似 | 除「低频占比」外的条件全部通过，且 `b1_b2_ratio ∈ [b1_b2_suspect_min, b1_b2_ratio_min)` | `suspected` |
| 排除 | 其余 | 不入鼾声表，转入干扰事件并记录**淘汰原因** |

> 疑似层存在的理由（v1.3 J4）：手机麦克风的高通滤波削掉鼾声的能量峰
> （50–200 Hz），真机录到的 `b1_b2_ratio` 系统性低于实验室。
> 与其把真鼾声一概判死（用户看到「0 次打呼」），不如**降一档如实标注**。
> 疑似事件**不计入 BI 的次数分项**，但会出现在事实层的「打呼次数（含疑似）」与时间点列表里。

**淘汰原因必须记下来**（进入 `Diagnostics.reject_counts`）：
`低频占比不足` / `高频占比过高` / `谱形太像噪声` / `信噪比不足` / `时长不像鼾声`。
用户问「为什么没检测到」时，这是唯一能回答问题的信息。

**C1 分母定义域**（v1.0 未指定，导致 C1 不可实现）：分母为 **B0–B3（20–4000 Hz）总能量**，且能量计算前施加 50 Hz 高通（去直流与结构噪声）。

> ⚠️ C1 的固定阈值不可预设：不同麦克风、不同房间底噪差异极大。**必须在标注集上用 ROC 定**，并按设备/场景分桶。

#### 4.2.1 C2 锁相判据（v1.1 重写 / v1.2 修正实现）

**v1.0 的错误**：把「呼吸峰」理解为周期 2–5 s 的呼吸节律峰，要求「段内 ≥2 个」。但鼾声段长 0.5–3 s（§4.1），**装不下 2 个呼吸峰** → C2 会系统性拒绝绝大多数真鼾声。若改把「峰」理解为鼾声自身 25–40 Hz 的软腭颤振，则「≥2 个」退化为恒真，且语音、木地板吱呀、空调压缩机同样满足 → 干扰抑制失效。且自相关窗需 3–5 个呼吸周期（10–25 s），与「延迟 < 200 ms」直接冲突。

**v1.1 的定义**：**鼾声起始相位的锁相性**

```
1. 相位网格与模板来源：
   t_ref = 第一个确认呼吸事件的时刻
   T_resp = 呼吸事件间隔的两遍鲁棒中位数
           （先取中位数 T0，再只保留 [0.5·T0, 1.5·T0] 内的间隔重算中位数）

   对每个**候选鼾声段**（已过 C1/C3/C4）：
     ψ = ((t_start − t_ref) mod T_resp) / T_resp     → 折算成 0–360°
     落入 32-bin 直方图

2. 目标相位 ψ_target：
   直方图众数 bin ±2 bin 内的角度的**圆形均值**
   直方图至少累积 3 个候选段才建立模板

3. 判定：
   对每个候选鼾声段，取有效段起始时刻 t_start
   error_deg = 循环距离(ψ, ψ_target)
   通过 ⟺ error_deg ≤ 45°
```

> ⚠️ **v1.2 修正（实现时发现）**：v1.1 写的是「相位分布来自**呼吸事件**」——这是**退化**的。
> 呼吸事件本身就是相位的定义网格，所有呼吸事件算出来的相位都等于 0，直方图必然
> 单峰且无意义。**相位分布必须来自候选鼾声段的起始时刻**：
> 要问的是「鼾声通常落在呼吸周期的哪个相位」，样本只能是鼾声本身。

**集中度判据 R（v1.2 新增）**：R = 相位分布的**结果向量长度** ∈ [0,1]
（1 = 全部同相，0 = 完全随机）。R < `phase_min_concentration`（默认 0.25）说明
相位分布随机 → **C2 不携带任何信息**，此时记 `phase_gate = "unavailable"`，
而不是强行通过或强行拒绝。少了这一条，随机分布会被误判成「集中」。

**为什么这样成立**：打呼与呼吸周期**锁相**（通常发生在呼气末/吸气初），而语音、翻身、电器噪声与呼吸周期**无固定相位关系**。单个事件只需一次相位估计，**不需要段内多峰**，因此不再有「装不下 2 个峰」的问题。

**延迟**：
- C2 是**整夜统计量**，不是逐事件因果量 → 在 `finish()` 里一次性评估
- 代价：报告要等整夜结束才出（MVP 可接受）；收益：每个候选段都能拿到真实的
  C2 评估，不会出现「前 20 秒没模板 → 这段没有 C2 值」的空洞
- 事件判定总延迟 ≤ 窗长 320 ms + 包络平滑 ~1 s ≪ 8 s

**降级策略**（`phase_gate` 配置项，三态）：

| 状态 | 行为 |
|---|---|
| `required` | C2 必须通过；不通过则该段判为非鼾声 |
| `optional`（**默认**） | C2 不通过时该段仍可判为鼾声，但标记 `phase_mismatch = true`，强度降一档 |
| `disabled` | 完全不使用 C2（用于消融实验） |

**相位模板不可用时**（候选段 < 3 个，或 R < 阈值）：C2 状态为 `unavailable`，
该段按 C1/C3/C4 判定并标记 `phase_gate = "unavailable"`，报告质量区注明
「相位集中度不足，本夜未启用相位锁相判据」。

> ⚠️ **v1.0 遗留的物理冲突已解除**：NFR 中的「延迟 < 200 ms」现指**特征提取延迟**；事件判定延迟单列为 ≤ 8 s。

### 4.3 干扰抑制

| 干扰源 | 特征判据 | 处理 |
|---|---|---|
| 人声说话 | `centroid` 高 ∧ `b1_b2_ratio` 低 ∧ ZCR 高 ∧ 锁相不符 | 丢弃，计入「语音干扰」 |
| 音乐 / 电视 | `sfm` 高 ∧ 频谱持续宽频 | **整段标记「环境音源」**，该区间不产生鼾声事件；报告中提示 |
| 咳嗽 / 喷嚏 | 突发高能 ∧ 宽带 ∧ 非周期 ∧ 时长 < 1 s | 丢弃，单独计数 |
| 翻身 / 摩擦 | 有效段 < 0.3 s ∧ 宽带 | 时长门槛已滤除 |
| 风扇 / 恒定底噪 | 能量方差极低（< 1 dB） | 不触发事件；抬高 `B_noise` |
| **手机震动 / 落物** | 典型低频瞬态（< 60 Hz）、能量高、宽带 | 丢弃，计入「碰撞干扰」 |
| **闹钟 / 提示音** | 高 `centroid` + 谱平坦度中 + 突发 | 丢弃，计入「提示音干扰」 |
| **宠物** | 中频宽带、随机、非周期 | 丢弃，计入「宠物干扰」 |
| **窗外车流** | 持续低频宽带（< 200 Hz）、长时 | 标记「环境音源」 |
| **伴侣鼾声** | 独立声源，谱型可能与本人不同 | 见 §4.3.1 |

#### 4.3.1 近场第二声源归因（伴侣同睡）

同床伴侣打呼是**默认场景**，不是边缘情况。

- 若同一段内出现两个独立声源（各自成段、间隔 < 2 s、谱型 `b1_b2_ratio` 差异 > 阈值）→ 归属给 **SNR 更高者**
- 次声源标记 `possible_second_snoarer = true`，在报告中提示「检测到第二声源，可能为同睡者」
- ⚠️ 影响：强度分级基于**当夜**分位，双源会污染分位基准 → 双源夜次的强度级别标 `level_confidence = "low"`

### 4.4 强度分级

| 条件 | 分级方式 | 置信度 |
|---|---|---|
| 当夜有效鼾声事件 ≥ 10 | 按当夜强度分布 P30 / P75 分级（相对分位） | `normal` |
| 事件数 3–9 | 按绝对 SNR 分档，档位粗 | `low` |
| 事件数 < 3 | 不分级，只报「检出鼾声」+ 事件列表 | `very_low` |

- 分级结果记录 `level_confidence`
- **强度级别基于当夜分位 → 夜内可比、跨夜不可比**。跨夜比较只用原始 dB（§5.3 说明）

---

## 5. 指标与呼吸指数

### 5.1 夜间统计量

| 指标 | 定义 |
|---|---|
| 睡眠时长 | **呼吸事件 ∪ 鼾声段** 的活动区间跨度（首尾各自取最早起点与最晚终点）。⚠️ 不能只用呼吸事件——整夜持续打呼时呼吸会被盖住，只用呼吸会把时长算成几十分钟 |
| 鼾声次数 / 总时长 / 占比 | 有效鼾声事件数 / 时长和 / ÷ 睡眠时长 |
| 平均 / 峰值强度 | 事件 SNR（dB，相对 `B_noise`）的**中位数** / 最大值 |
| 呼吸中断次数 / 总时长 | 中断事件数 / 时长和 |
| 每小时指标 | 鼾声次数/h、中断次数/h |
| 呼吸检出率 | `breath_detection_rate`（§3.3） |
| 数据完整度 | 有效采样时长 ÷ 应采时长 |
| 夜间 SNR | 有效段 SNR 均值 |

> 强度用**中位数**而非均值：少数极响事件会把均值拉飞，中位数更稳。

### 5.2 「夜」的边界

- 夜次归属：**以起始本地日为准**。跨午夜的夜归到起始日。
- 跨午夜 / 跨时区：以 UTC 记录时间戳，展示时用起始时区。
- `sleep_duration` 不跨日切分，统一归属到同一夜次。

### 5.3 呼吸指数 BI ★ v1.1 重做

#### v1.0 的三个算术错误（红队复核确认）

1. **f3 是常数**：`clamp(1 − (平均强度分位) / 0.85, 0, 1)`。若「平均强度分位」= 各事件在当夜分布中的 mid-rank 百分位取均值，则**任何一组值替换为自身 mid-rank 后均值恒为 0.5**（与分布形状无关）→ f3 ≡ 0.412，**每一夜都是同一个数**，BI 里 20% 的权重是常数。
2. **f2 现实不可达**：f2 饱和需鼾声时长占比达 **50%**；而 f1 饱和（=0）只需 20 次/h，按单段 1.5 s 计只对应占比 **0.83%**。两条曲线量纲差 60 倍：f1 是近乎二值的开关，f2 是永不动的死项。
3. **示例无法复现**：「47 次鼾声、3 次呼吸中断、BI 58」按 v1.0 公式（睡眠 8 h）算出 **78**；要得到 58 需要睡眠时长 ≈ 2.6 h，与整夜叙事矛盾——而这恰好发生在承诺「用户可反推计算过程」的那一节。

#### v1.1 的定义

**原则变更**：分位只用于**夜内分级**；**跨夜计分一律用绝对刻度**（相对 `B_noise` 的 dB、每小时次数、时长占比）。

```
f1 频次健康度 = clamp(1 − (鼾声次数/h)        / 30,   0, 1)
f2 占比健康度 = clamp(1 − (鼾声时长占比)      / 0.25, 0, 1)
f3 强度健康度 = clamp(1 − (鼾声峰值SNR中位数dB)/ 25,   0, 1)
f4 中断健康度 = clamp(1 − (呼吸中断次数/h)    / 5,    0, 1)

BI = round(100 × (0.30·f1 + 0.30·f2 + 0.20·f3 + 0.20·f4))
```

| 分项 | 饱和点 | 依据 | 状态 |
|---|---|---|---|
| f1 | 30 次/h | 取「中度打鼾人群的第 90 百分位」的工程近似 | ⚠️ 待定标 |
| f2 | 0.25 | 重度打鼾者可达 20–40% | ⚠️ 待定标 |
| f3 | 25 dB | 相对 `B_noise` 的绝对刻度，可跨夜/跨设备比较 | ⚠️ 待定标 |
| f4 | 5 次/h | 消费级提示上限；**不是临床阈值** | ⚠️ 待定标 |

> **四个饱和点全部是工程值，无临床依据。** 定标计划：取「非打鼾人群」的第 90 百分位作为饱和点（而非拍整数），用自建集 + 社区数据重新标定，标定报告随版本发布。
>
> **BI 与临床 AHI 不可比**：AHI = 呼吸暂停/低通气事件数/h，生物定义不同；本指标命名与口径刻意区分。UI 上始终标注「分数越高越平稳」+「实验性指标」。

#### 5.3.1 分级与可手算复现的示例

| 等级 | 区间 |
|---|---|
| 优秀 | 85–100 |
| 良好 | 70–84 |
| 一般 | 50–69 |
| 需关注 | < 50 |

**示例（可逐步手算验证）**：睡眠 8 h、鼾声 47 次、平均单段 1.6 s、鼾声峰值 SNR 中位数 16 dB、呼吸中断 3 次

```
鼾声时长   = 47 × 1.6 s = 75.2 s = 1.253 min
时长占比   = 1.253 / 480 = 0.0026
鼾声次数/h = 47 / 8 = 5.875
中断次数/h = 3 / 8 = 0.375

f1 = 1 − 5.875/30    = 0.804
f2 = 1 − 0.0026/0.25 = 0.990
f3 = 1 − 16/25       = 0.360
f4 = 1 − 0.375/5     = 0.925

BI = round(100 × (0.30×0.804 + 0.30×0.990 + 0.20×0.360 + 0.20×0.925))
   = round(100 × 0.795) = 80   →  等级「良好」
```

**区分度自检**（三个典型画像，用同一公式）：

| 画像 | 次/h | 占比 | SNR 中位 | 中断/h | f1 | f2 | f3 | f4 | BI | 等级 |
|---|---|---|---|---|---|---|---|---|---|---|
| 轻 | 1.5 | 0.005 | 12 dB | 0.2 | 0.95 | 0.98 | 0.52 | 0.96 | **88** | 优秀 |
| 中 | 6 | 0.030 | 17 dB | 0.8 | 0.80 | 0.88 | 0.32 | 0.84 | **74** | 良好 |
| 重 | 12 | 0.120 | 22 dB | 2.0 | 0.60 | 0.52 | 0.12 | 0.60 | **48** | 需关注 |

四个分项在三个画像间均有跨夜方差（无死项），且等级分布合理。

> ⚠️ **E2 验证（1 天）**：把 §5.3 公式逐字实现成 30 行脚本，跑 20 夜，打印四分项的均值/标准差/直方图。**若某分项跨夜 σ < 0.05 → 判为死项，必须重设饱和点。**

### 5.4 置信度与数据质量门限 ★ v1.1 新增 / v1.3 改为三档

**原则：有分必有据，但「不给分」不等于「什么都不说」。**

> **v1.3 的分层（本文 §0 原则的落地）**：
> - **事实层**（录音时长、鼾声事件与时间点、呼吸事件、呼吸中断、干扰构成、完整度、
>   诊断块）——**永远显示**，不受任何门限约束。这些是录音里真实发生过的事。
> - **解读层**（BI 分数与等级、跨夜比较、基线 delta）——**受质量门限约束**。
>
> v1.2 的错误是把门限当成了整份报告的总开关，导致「用户录了 2 分钟，什么都没显示」。
> 门限只该管住**分数**，管不住**事实**。

**三档数据质量（`quality.tier`）**

| 档位 | 条件 | BI | 说明 |
|---|---|---|---|
| `full` 整夜 | `sleep_duration_ms ≥ 2 h` 且无质量异常 | 给分 | 分数可与其它夜晚比较 |
| `short` 短时 | `recorded_ms ≥ 10 min` ∧ 有事件 | 给分 | 注明「只反映这一段，不能当作整夜的结论」；置信度最高 `low` |
| `insufficient` 不足 | 见下表 | **不给分** | 只显示事实层 + 诊断块 + 改进建议 |

**`insufficient` 的触发条件**（命中任一即降档）

| 条件 | `blocked_reason`（用户可见） | `blocked_code`（机器可读） |
|---|---|---|
| 完整度 < 50% | 数据完整度不足（X%），请调整手机摆放位置后重测 | `low_completeness` |
| 存在 > 5 min 的连续缺失 | 存在超过 N 分钟的连续缺失 | `long_gap` |
| **`snore_count == 0 ∧ breath_count < 3`** | 这段录音里没有检测到任何声音事件（整夜记录时：整段都没有检测到打呼或呼吸声） | `no_events` |
| `full` 档下 `breath_detection_rate < 0.5` | 呼吸声检出率过低，环境噪声可能盖过了呼吸声 | `low_breath_rate` |
| `full` 档下干扰事件时长占比 > 60% | 环境干扰占比过高（X%） | `high_interference` |
| 其余（录得太短） | 只录了 N 分钟，还不够给出一个稳定的分数 | `too_short` |

> `blocked_code` 决定**建议怎么给**：`too_short` → 「已经检出 N 段打呼声，录满 10 分钟就有分数」；
> `no_events` → 「把手机放到床头、离嘴 30–50 厘米试试」；
> `high_interference` → 「关掉电视」；其余 → 「调整摆放」。
> **不该在「录得太短」的时候叫人调整手机摆放**——那是在解决一个不存在的问题。

> ⚠️ **`snore_count == 0` 必须降档**，不能让它走 BI 公式：f3 = 1 − SNR/25 在
> 「没有任何事件」时 SNR 取 0 → f3 = 1 → **BI 满分 100「优秀」**。
> 也就是说**麦克风坏了反而拿最高分**。这是 v1.2 的算术漏洞，v1.3 用显式降档堵掉。

**分母规则**

| 档位 | 「每小时几次」「时长占比」的分母 |
|---|---|
| `full` | `sleep_duration_ms`（有效活动跨度） |
| `short` / `insufficient` | `recorded_ms`（录音时长） |

> 短样本里「有效活动跨度」常常只有几十秒，用它当分母会把「每小时打几次」放大几十倍
> （8 次 / 1.5 分钟 → 300 次/小时）。改用录音时长后至少是可解释的。

| `bi_confidence` | 条件 |
|---|---|
| `high` | `full` 档 ∧ 事件数 ≥ 30 ∧ 完整度 ≥ 90% ∧ `breath_detection_rate ≥ 0.75` |
| `medium` | `full` 档 ∧ 事件数 ≥ 15 ∧ 完整度 ≥ 80% |
| `low` | `full` 档 ∧ 事件数 ≥ 3；或 `short` 档 ∧ 事件数 ≥ 3 |
| `very_low` | 其他（含所有 `insufficient` 档） |

| `low_sample` | 事件数 < 10 时置 true |

被门限拦下时，报告页展示**事实层 + 诊断块 + 改进建议**，**不展示分数**。

### 5.5 基线与比较

- 基线 = 近 7 夜（**同一 `algorithm_version`**）BI 中位数
- **基线按 `algorithm_version` 分桶**：算法升级后不与旧版本混算
- 不足 3 夜 → **不显示 delta 箭头**，只显示绝对值（首夜无基线）
- `algorithm_version` 变更 → 历史夜次标 `stale = true`，提供「按当前版本重算」

### 5.6 版本、复现与参数锁定

| 字段 | 说明 |
|---|---|
| `algorithm_version` | 语义化版本（§9）；改检测逻辑升 minor，改 BI 公式升 major |
| `config_hash` | 全部算法参数的 SHA-256；同夜次 + 同版本 + 同 hash → 结果可复现 |
| `config_snapshot` | **参数快照（JSON）**，与 hash 一起入库。⚠️ 只有 hash 无法复现——hash 不可逆 |
| `strength_p30_db` / `strength_p75_db` | 当夜强度分级基准。⚠️ 不入库则分级结果脱离音频无法复现 |
| `frozen_bi` | 记录当时算出的 BI（冻结），与重算值分开存储 |

**参数锁定与「非标准评分」**（防止指标被刷）：

| 机制 | 规则 |
|---|---|
| 默认配置 | 用于计分的必须是出厂默认配置（或其显式白名单变体） |
| 实验配置 | 非默认配置下的结果，报告页标注 **「非标准评分」**，不进入基线统计 |
| 基线连续性 | 任一计分参数变更 → 历史报告标「基线不连续」提示 |
| `core` 版本承诺 | `sleeptone-core` 遵循 semver；配置 schema 独立版本；破坏性变更走 release note |

**双写策略**：事件列表是**事实**，BI 是**解读**。事实永久保存；解读可按新算法重算；报告页默认显示重算值，同时保留原始冻结值以便追溯。

---

## 6. 呼吸中断检测 ★ v1.1 重做

### 6.1 为什么不能用绝对 10 s

- 违反本文「一切相对当夜」原则（§0）
- 成人睡眠呼吸周期 3–5 s，**10 s ≈ 2 个呼吸周期**，完全落在「漏检 1–2 次呼吸」的正常波动区间
- 若呼吸检出门限是绝对 dBFS，中断次数实际上在测量**房间噪声与手机摆放距离**，而不是测量呼吸：手机离床头 0.5 m vs 2 m、被子半遮挡、伴侣翻身 → 呼吸 SNR 变化 10–15 dB → 中断数可翻倍

### 6.2 v1.1 的相对判据

```
中断判据（全部满足）：
  1. 该区间位于「呼吸可靠」区段内（§3.3 门限未触发）
  2. gap 时长 > k × median_inter_breath_interval      （k = 2.5）
  3. gap 前后各有 ≥ 1 个确认呼吸事件（确认确实停过，而非开始前/结束后的静音）
  4. gap 区间无环境音源覆盖（music/interference 标记）
  5. gap 时长 > 绝对下限 8 s（防止 T_resp 估计偏小时产生大量假中断）
```

| 参数 | 默认 | 说明 |
|---|---|---|
| `pause_k` | 2.5 | 相对夜内中位呼吸间隔的倍数 |
| `pause_min_s` | 8 s | 绝对下限（与相对判据取交集） |
| `long_pause_s` | 20 s | 长中断标记（仍为绝对，但只用于**分级展示**，不用于检出） |

### 6.3 已知局限（必须写进文档与 UI）

| 局限 | 后果 | 缓解 |
|---|---|---|
| 伴侣在旁边大声呼吸 | 呼吸从未「消失」→ **漏报** | 相对判据会正确地不产出中断（因为 gap 不够长）；漏报优于误报 |
| 手机距嘴 > 50 cm 或被遮挡 | 呼吸声低于底噪 → **误报** | §3.3 的 `breath_unreliable` 门限兜底 |
| 咳嗽/翻身造成 1–2 个呼吸漏检 | 假 gap | 相对判据（k=2.5）天然容忍 |

> ⚠️ **E4 验证（1 天）**：同一晚 3 种条件录音（0.5 m / 2 m / 被子半遮），跑 gap 检测原型。**若三种条件的中断次数差异 > 2 倍 → 判据仍不可用，必须继续收紧。**

### 6.4 报告呈现与转介文案 ★ v1.1 重写

- **转介必须先过质量门限**：`bi_confidence` 至少为 `medium` ∧ 完整度 ≥ 90% ∧ `breath_detection_rate ≥ 0.75`
- 文案（v1.0 的「建议线下呼吸科/耳鼻喉科评估」暗示诊断，v1.1 改写）：

> 「昨夜记录到 **3 段**超过 20 秒的声音中断（时长约 45 秒）。此结果可能受手机摆放位置与环境噪声影响。若近期持续存在，建议自行咨询专业人士。」

- **禁用词**：`呼吸暂停`、`AHI`、`呼吸暂停综合征`、`确诊`、`诊断为`、`病情`
- **禁用建议**：不得出现「建议就医」「建议就诊」这类直接医疗转介措辞，改为「建议自行咨询专业人士」并附免责

---

## 7. 建议规则

**MVP 建议规则只能使用 MVP 已采集的数据。**（v1.0 规则表引用了 `daily_logs.sleep_position` 的「仰卧时段占比」与 BMI，但体位识别排在 V2.0、打卡排在 MVP 之外 → 规则永远不触发。）

| 触发条件 | 所需数据 | MVP 可用？ | 输出建议 |
|---|---|---|---|
| 鼾声集中在连续 2 h 以上的时段 | 鼾声事件时间轴 | ✅ | 「今晚尝试在 23:30 前入睡，减少后半夜的集中打呼时段」 |
| 夜间存在 ≥ 20 s 的声音中断 | 中断事件 | ✅ | 「录音中有多段较长的安静间隔。若近期持续存在，建议自行咨询专业人士。」 |
| 完整度 < 80% | 质量数据 | ✅ | 「调整手机摆放位置或换一个更安静的环境后重测」 |
| 干扰（电视/说话）占比 > 40% | 干扰事件 | ✅ | 「关掉电视或让同睡者保持安静，可以显著提升数据质量」 |
| 检出第二声源 | 近场归因 | ✅ | 「检测到第二个声源，可能是同睡者的鼾声」 |
| 仰卧时段占比 > 60% | 体位识别 | ❌ **V2.0 后** | （暂缓） |
| BMI ≥ 28 | 身高体重 | ❌ **M3 后** | （暂缓） |

**建议数量**：≤ 3 条。**零打卡 / 数据稀少的用户**至少给出一条「改善数据质量」类建议，不得因为无打卡数据而只给医疗转介类建议。

**「集中」的定义**：某连续 1 h 窗口内鼾声时长占比 ≥ 全夜鼾声时长占比的 35%，且该窗口鼾声时长 ≥ 60 s，则称该时段「集中」。

---

## 8. 数据模型 ★ v1.1 修订

```sql
-- 夜间汇总
nights(
  id TEXT PK,
  start_ts INTEGER,          -- 墙钟（展示用）
  start_monotonic_ms INTEGER,-- 单调钟（时长计算用）
  end_ts INTEGER, end_monotonic_ms INTEGER,
  sleep_duration_s INTEGER,
  snore_count INTEGER, snore_duration_s INTEGER, snore_ratio REAL,
  snore_snr_median_db REAL, snore_snr_peak_db REAL,
  pause_count INTEGER, pause_duration_s INTEGER,
  breath_detection_rate REAL, breath_unreliable_s INTEGER,
  completeness REAL, snr_avg REAL,
  f1 REAL, f2 REAL, f3 REAL, f4 REAL,     -- ★ v1.1 新增：BI 分项
  bi REAL, bi_level INTEGER,
  bi_confidence TEXT, low_sample INTEGER,
  bi_frozen REAL,
  strength_p30_db REAL, strength_p75_db REAL,  -- ★ v1.1 新增：夜间分级基准
  confirmed_snore_count INTEGER,        -- ★ v1.3 新增：确认 / 疑似分列
  suspected_snore_count INTEGER,
  quality_tier TEXT,                    -- ★ v1.3 新增：full|short|insufficient
  quality_note TEXT,                    -- ★ v1.3 新增：给用户看的档位说明
  app_version TEXT,                     -- ★ v1.4 新增："0.2.0 (2)"，产出这条报告的 App 版本
  algorithm_version TEXT,
  config_hash TEXT, config_snapshot TEXT,      -- ★ v1.1：快照，不只 hash
  stale INTEGER DEFAULT 0,
  created_at INTEGER
)

-- 鼾声事件（事实层）
snore_events(
  id TEXT PK, night_id TEXT REFERENCES nights(id),
  start_ts INTEGER, duration_ms INTEGER,
  snr_db REAL, level INTEGER, level_confidence TEXT,
  phase_mismatch INTEGER,          -- C2 降级标记
  phase_gate TEXT,                 -- ok|unavailable|disabled
  breath_aligned INTEGER,          -- 相位误差（度）
  second_snoarer INTEGER,          -- 近场第二声源
  tier TEXT,                       -- ★ v1.3 新增：confirmed|suspected
  note TEXT,                       -- ★ v1.3 新增：淘汰 / 降级原因
  features_json TEXT
)

-- 呼吸事件（v1.1 新增：睡眠时长与中断判定的事实依据）
breath_events(
  id TEXT PK, night_id TEXT REFERENCES nights(id),
  start_ts INTEGER, duration_ms INTEGER,
  snr_db REAL, interval_ms INTEGER
)

-- 呼吸中断
breath_pauses(
  id TEXT PK, night_id TEXT REFERENCES nights(id),
  start_ts INTEGER, duration_ms INTEGER, is_long INTEGER,
  k_multiple REAL,                 -- 实际 gap / 中位呼吸间隔
  breath_reliable INTEGER
)

-- 干扰事件
interference(
  id TEXT PK, night_id TEXT REFERENCES nights(id),
  start_ts INTEGER, duration_ms INTEGER,
  kind TEXT   -- voice|music|cough|movement|collision|alarm|pet|traffic|other
)

-- 数据质量
quality_gaps(
  id TEXT PK, night_id TEXT REFERENCES nights(id),
  start_ts INTEGER, end_ts INTEGER,
  reason TEXT   -- permission|system_interrupt|zero_buffer|vendor_kill|route_change|resample_error
)

-- 检测诊断（★ v1.3 新增：回答「为什么没检测到」）
-- 一夜一行，JSON 存放在 diagnostics_json
diagnostics(
  night_id TEXT PK REFERENCES nights(id),
  frames_total INTEGER, frames_missing INTEGER,
  noise_floor_p10_db REAL, noise_floor_median_db REAL, noise_floor_max_db REAL,
  peak_level_db REAL, max_prominence_db REAL,
  frames_above_threshold INTEGER, events_found INTEGER,
  confirmed_snores INTEGER, suspected_snores INTEGER,
  breaths INTEGER, interference_events INTEGER, interference_ms INTEGER,
  median_b1b2 REAL, median_centroid_hz REAL, median_sfm REAL,
  median_event_snr_db REAL, resp_period_ms REAL,
  median_scope TEXT,                -- snore_candidates|all_events
  diagnostics_json TEXT             -- 含 reject_counts（各判据淘汰次数与原因）
)

-- 波形摘要（v1.1：100 ms → 1 Hz）
breath_samples(
  night_id TEXT, ts INTEGER, db REAL,
  kind TEXT    -- breath|snore|pause|noise|missing
)

-- 每日打卡（M2+）
daily_logs(date TEXT PK, sleep_position TEXT, alcohol INTEGER, dinner_time INTEGER,
           late_night INTEGER, nasal_congestion INTEGER)

-- 设置
settings(key TEXT PK, value TEXT)

-- 元数据（v1.1 新增）
meta(key TEXT PK, value TEXT)   -- schema_version | app_version | installed_at
```

### 8.1 存储预算（v1.1 重算）

| 项 | 行数/夜 | 估算 |
|---|---|---|
| `nights` | 1 | ~0.6 KB |
| `snore_events` | ~50 | ~7 KB |
| `breath_events` | **~7,200**（呼吸周期 ≈ 4 s × 28,800 s） | ~580 KB |
| `breath_pauses` | ~5 | < 1 KB |
| `interference` | ~10 | ~1 KB |
| `breath_samples` | **3,600**（1 Hz，非 100 ms） | ~140 KB |
| `quality_gaps` | ~3 | < 1 KB |
| **合计** | | **≈ 730 KB / 夜** |

> v1.0 的 `breath_samples` 100 ms/行 → 288,000 行 ≈ 8–11 MB/夜，与「< 1.5 MB/夜」冲突约 8 倍。**v1.1 降采样到 1 Hz**，事件级精度由 `snore_events` / `breath_events` / `breath_pauses` 的毫秒级时间戳承担，时间轴渲染 = 1 Hz 摘要 + 事件精确叠加。

#### 为什么必须存下每一个呼吸事件

原始音频零留存 ⇒ **算法升级后无法重算呼吸事件**（没有音频可重跑）。若不存，`breath_pauses`（呼吸中断）就永远只能停留在旧算法版本的结果，「按当前算法重算」这条承诺在呼吸维度上失效。所以呼吸事件是**必须持久化的事实层**，不是可丢弃的中间量。

#### 保留与压缩策略（避免年化膨胀）

| 数据 | 保留期 | 说明 |
|---|---|---|
| `breath_samples`（1 Hz 波形） | 30 天 | 仅用于波形渲染，旧夜次不需要 |
| `breath_events` | 90 天 | 支持 3 个月内重算；更早的夜次只保留摘要 |
| `snore_events` / `breath_pauses` / `interference` / `nights` | **永久** | 数量少（~65 行/夜），是真正有长期价值的证据 |
| 超过 90 天的 `breath_events` | 压缩为小时级摘要 | 保留每小时呼吸事件数、平均周期、中断数 |

年化存储估算：90 天 × 730 KB + 275 天 × ~10 KB ≈ **69 MB**，符合消费级 App 的可接受范围。

### 8.1.1 本地存储与加密

| 项 | 决定 | 理由 |
|---|---|---|
| 数据库加密 | **不加密**（依赖操作系统的文件级加密） | SQLCipher 会带来 ~15–20% 性能损耗，而睡眠数据不含身份证/金融信息，威胁模型主要是「他人拿到解锁后的手机」 |
| 音频片段留存（可选开启） | **单独加密**，密钥存 Keychain / Keystore | 音频的生物识别属性远高于统计数据 |
| 导出文件 | 默认明文，用户可勾选加密 | 明文是默认才符合「可复现、可被第三方检查」的承诺 |
| 屏幕保护 | 报告页可在应用切换到后台时加模糊遮罩 | 可选，由用户开启 |

> ⚠️ 待办：与 §7.4 的数据许可条款保持一致——若未来实现端到端加密同步，密钥管理方案需单独设计。

### 8.2 时间戳与「夜」的边界

- **双时间戳**：`monotonic` 用于时长计算（不受 NTP 校正 / 改时区 / 夏令时影响），墙钟用于展示
- 墙钟跳变 > 60 s → 记录断点并标记
- 跨设备同步（若将来实现）在同步协议中定义时间对齐约定

### 8.3 Schema 版本与迁移

- `meta.schema_version` 记录数据库版本
- 迁移策略：**只升不降**；每次 App 启动执行幂等迁移
- 降级安装不支持（回退版本需恢复备份）
- 导出 JSON 的 `schema_version` 与数据库 schema 版本独立
- **v1.4 实际迁移**：`nights` 表 v1 → v2，`ALTER TABLE nights ADD COLUMN app_version TEXT NOT NULL DEFAULT ''`（★ v1.4：记录产出该报告的 App 版本）

### 8.4 导出格式

**单夜报告导出**（v1.3 实现，与 `core` 的 `NightReport.toJson()` 一致；`schema_version` = `"1.1"`）

```json
{
  "schema_version": "1.1",
  "app_version": "0.2.0 (2)",
  "algorithm_version": "0.2.0",
  "config_hash": "4a967964c38e977",
  "duration_ms": 25014,
  "sleep_duration_ms": 0,
  "metrics": {
    "snore_count": 0,
    "confirmed_snore_count": 0,
    "suspected_snore_count": 0,
    "snore_duration_ms": 0,
    "snore_ratio": 0.0,
    "snores_per_hour": 0.0,
    "snore_snr_median_db": 0.0,
    "snore_snr_peak_db": 0.0,
    "pause_count": 0,
    "pause_duration_ms": 0,
    "pauses_per_hour": 0.0,
    "breath_detection_rate": 0.0,
    "interference_ratio": 0.0,
    "completeness": 0.9978,
    "snr_avg": 0.0,
    "f1": 0.0, "f2": 0.0, "f3": 0.0, "f4": 0.0,
    "bi": null,
    "bi_level": null,
    "bi_confidence": "very_low",
    "low_sample": false,
    "strength_p30_db": null,
    "strength_p75_db": null
  },
  "quality": {
    "tier": "insufficient",
    "note": "可能是环境太吵把声音盖住了，或者手机离得太远。",
    "blocked_reason": "这段录音里没有检测到任何声音事件",
    "blocked_code": "no_events"
  },
  "events": {
    "snores": [ {"t": 3840, "dur_ms": 1200, "snr_db": 14.2, "level": 2, "tier": "confirmed", "phase_mismatch": false, "second_snoarer": false} ],
    "breaths": [ {"t": 0, "dur_ms": 3200, "snr_db": 9.1} ],
    "pauses": [ {"t": 20400, "dur_ms": 11200, "is_long": false, "k_multiple": 2.8} ],
    "interference": [ {"t": 300, "dur_ms": 5200, "kind": "music" }]
  },
  "diagnostics": {
    "frames_total": 155,
    "frames_missing": 0,
    "noise_floor_p10_db": -78.0,
    "noise_floor_median_db": -77.4,
    "noise_floor_max_db": -76.9,
    "peak_level_db": 0.0,
    "max_prominence_db": 0.0,
    "frames_above_threshold": 0,
    "events_found": 0,
    "confirmed_snores": 0,
    "suspected_snores": 0,
    "breaths": 0,
    "interference_events": 0,
    "interference_ms": 0,
    "median_b1b2": 0.0,
    "median_centroid_hz": 0.0,
    "median_sfm": 0.0,
    "median_event_snr_db": 0.0,
    "resp_period_ms": 0.0,
    "median_scope": "all_events",
    "reject_counts": { "低频占比不足": 24 }
  }
}
```

> ⚠️ **v1.3 说明**：本节原有一段「批量导出多夜」的示例格式（`nights[]` 数组）。
> **单夜导出**（实现版）优先——它是用户在报告页点「导出这份报告」拿到的东西。
> 批量导出留待后续实现，届时复用单夜结构。

> ★ **v1.4 说明**：顶层新增 `app_version`（形如 `"0.2.0 (2)"`）。
> core 是纯 Kotlin 库、不知道 App 版本，所以这个字段由 **App 层**在落库时补
> （`MonitorService.reportJsonWithAppVersion()`）。CLI 导出的 JSON **不含**此字段——
> CLI 没有 App 概念，这是有意的不一致，不是 bug。

**导出内容默认不含音频。** 是否包含音频片段由用户显式勾选，且需单独加密。

---

## 9. 一致性保证（核心不变式）

| 不变式 | 保证方式 |
|---|---|
| App 实时结果 == CLI 离线结果 | 核心库为**因果流式**处理器，CLI 按序喂帧，禁止任何前瞻 |
| 同一夜次可复现 | `algorithm_version` + `config_hash` + `config_snapshot` + `strength_p30/p75_db` 一起入库 |
| 算法升级不破坏历史 | 事实层（事件）不变，解读层（BI）可重算，冻结值并存 |
| 阈值不硬编码 | 全部来自 config，config 进 hash |
| 跨平台一致 | 见下方容差定义 |

### 9.1 跨平台一致性容差 ★ v1.1 修订

「两次离线分析结果完全一致」**过强**：跨平台浮点（FFT 实现、float32/64、FMA、SIMD 分发）不保证 bit-exact；且 BI 用 `round()`，一个 84.5 的边界值即可翻转等级。

| 层级 | 保证 |
|---|---|
| 同平台 + 同二进制 + 同输入 | **逐位一致**（bit-exact） |
| 跨平台（不同 CPU / 不同编译器） | 数值差 ≤ **1e-9**；BI 数值差 ≤ **1e-6** |
| BI **等级** | 在 ±0.5 分带内视为同一等级；等级翻转必须归因于数值差 > 0.5 |

**CI 门禁**：同一音频经「流式在线路径」与「离线批处理路径」产出的**事件序列必须完全相同**（起止时间、时长、类别、强度）。这是 §9 最关键的不变式，必须有可执行断言。

### 9.2 因果流式的具体含义

核心库的 `process(frame)` 只依赖 `frame` 与内部状态。禁止「读后续帧再决定当前帧标签」的模式。所有需要上下文对称性的判断（如段落结束）必须在段结束后统一回填，并接受**延迟判定**（§4.2.1：≤ 8 s）。

### 9.3 版本号体系与自动更新 ★ v1.4 新增

#### 9.3.1 三件套版本号

「版本」在本项目里是**三件不同的事**，必须分开记录、分开演进：

| 名字 | 是什么 | 谁定 | 存哪 | 什么时候变 |
|---|---|---|---|---|
| **App 版本** | 用户看到的这个安装包 | `gradle.properties` 的 `appVersionName`（`0.2.0`）+ `appVersionCode`（`2`） | `BuildConfig.VERSION_NAME` / `VERSION_CODE`；落库到 `nights.app_version` | 发布新包时 |
| **算法版本** | core 这套检测逻辑的版本 | `core/.../Core.kt` 的 `const val ALGORITHM_VERSION = "0.2.0"` | `NightReport.algorithmVersion`；落库到 `nights.algorithm_version` | **改了检测逻辑或默认参数**时（语义化：改判据 = minor，改公式 = major） |
| **参数指纹** | 具体参数取值 | 由 `AlgorithmConfig.canonical()` 计算（FNV-1a 64） | `NightReport.configHash`；落库到 `nights.config_hash` | 任何默认参数变化（自动变化，**必须**跟着算法版本一起动） |

> **为什么要分开**：`config_hash` 变了但 `algorithm_version` 没变 → 说明参数被调了，报告不可比；
> `algorithm_version` 变了 → 事实层可能变，历史数据的 BI 不能直接续算（§9 不变式表「算法升级不破坏历史」）。

**构建号（versionCode）**是单调递增的整数，**只增不减**，跨版本唯一。自动更新的新旧比较**只看构建号**，不看版本名字符串（名字可能写错、可能回退）。

#### 9.3.2 唯一真源

| 文件 | 键 | 作用 |
|---|---|---|
| `gradle.properties` | `appVersionName` | App 语义化版本名 |
| `gradle.properties` | `appVersionCode` | App 构建号（单调递增） |
| `gradle.properties` | `githubRepo` | `owner/repo`，App 内检查更新的目标仓库 |
| `core/.../Core.kt` | `ALGORITHM_VERSION` | 算法版本 |

App 与算法版本**故意不联动**：改了 UI 不该改算法版本；改了阈值公式则必须改算法版本。

#### 9.3.3 发版流程（GitHub Release）

```
1. 改 gradle.properties：appVersionName=0.3.0、appVersionCode=3
2. 提交并推送：git commit -am "..." && git push
3. 打标签：git tag v0.3.0 && git push origin v0.3.0
4. CI 自动：跑测试 → assembleRelease → apksigner 验签
            → 改名 sleeptone-v0.3.0-3.apk
            → 生成 sleeptone-release.json（含 version_name / version_code / apk_asset / sha256）
            → gh release create v0.3.0
```

**CI 硬门禁**：tag 里的版本名必须与 `gradle.properties` 的 `appVersionName` 一致，否则工作流直接失败。这挡住「改了版本号忘了同步 tag」这类最常见的发版事故。

**附件命名规则**：`sleeptone-v<版本名>-<构建号>.apk`。App 端靠正则 `^sleeptone-v?(\d+(?:\.\d+)*)-(\d+)\.apk$` 解析出版本名与构建号；若有多个 APK 附件，取**构建号最大的那个**。

**为什么额外发 `sleeptone-release.json`**：GitHub API 的 `latest release` 不保证每个第三方 App 都能拿到完整附件列表，且附件名是约定而非结构化字段。一份自描述的清单（JSON）让 App 端**优先读权威版本号**，读不到再退回解析附件名。

#### 9.3.4 App 内更新流程

```
启动 → 延迟 4 s → （自动检查开关开着？）→ GET https://api.github.com/repos/<repo>/releases/latest
                                                                 ↓
                                            读 sleeptone-release.json 取权威版本号
                                            读不到 → 退回解析附件名
                                                                 ↓
                     构建号 > 当前构建号？ ── 否 → 「已是最新版本」
                                    │ 是
                                    ↓
                        显示「发现新版本 0.3.0 (3)」+ 下载按钮
                                    ↓
                        下载到 cache/updates/*.apk（先写 .part 再改名）
                                    ↓
                    验签：比对下载包的签名证书与已装 App 的证书
                                    ↓
              不一致 → 拒绝安装并说明「签名不一致，可能是被篡改的包」
                        一致 → 检查「允许安装未知来源」权限 → 调系统安装器
```

**不变式**：

| 不变式 | 保证方式 |
|---|---|
| 联网失败不阻塞使用 | 更新检查是纯附加功能，失败时静默（手动触发才提示） |
| 更新不丢数据 | 升级是覆盖安装，Room 库不动；库版本变化走 `MIGRATION_*` |
| 不能装来路不明的包 | 安装前强制验签，证书不一致直接拒绝 |
| 用户能关掉联网 | 「启动时自动检查更新」开关，默认开，可关；关闭后只有手动点击才联网 |

#### 9.3.5 隐私表述修订（v1.3 → v1.4）

v1.3 写的是「全程不联网」。加入更新检查后这句不再准确。**准确表述**：

> 录音分析**全程在手机本地完成**，录音本身不上传、原始音频算完即丢。
> App 唯一的网络请求是向 GitHub 查询有没有新版本，**这个请求不包含任何用户数据**（只带仓库地址）。
> 关掉「启动时自动检查更新」后，App 在不点击「检查更新」时不发起任何网络请求。

---

## 10. 可配置参数（全部外置）

| 参数 | 默认 | 说明 |
|---|---|---|
| `sample_rate` | 12800 | 处理采样率 |
| `window_ms` | 320 | 分析帧长（4096 样本 @ 12.8 kHz） |
| `hop_ratio` | 0.5 | 重叠比 |
| `candidate_delta_db` | 8.0 | 候选窗阈值（相对 `B_noise`） |
| `min_snore_ms` | 500 | 最短鼾声事件 |
| `max_snore_ms` | 15000 | 最长单段 |
| `min_snr_db` | 8.0 | 鼾声 SNR 门槛（相对 `B_noise`） |
| `b1_b2_ratio_min` | **0.12** | C1 谱型判据（下限）。⚠️ v1.3 从 0.20 下调——手机麦克风高通滤波削掉 50–200 Hz，真鼾声比值常落 0.05–0.12 |
| `b1_b2_suspect_min` | **0.05** | 疑似层下限：只差「低频占比」这一条的判为 `suspected`（疑似打呼） |
| `b2_total_ratio_max` | 0.75 | C1 分母约束 |
| `phase_gate` | `optional` | C2 三态：required / optional / disabled |
| `phase_tolerance_deg` | 45 | C2 相位容差 |
| `resp_align_window_events` | 5 | T_resp 滑动中位数窗口 |
| `resp_min_events_for_phase` | 3 | 建立相位模板所需**候选鼾声段**数（不是呼吸事件数） |
| `phase_min_concentration` | 0.25 | 相位结果向量长度 R 的下限；低于则 C2 记 `unavailable` |
| `breath_threshold_margin_db` | 5 | 呼吸检出突出度 |
| `breath_min_interval_ms` | 1000 | 最小呼吸间隔 |
| `pause_k` | 2.5 | 呼吸中断相对判据倍数 |
| `pause_min_s` | 8 | 呼吸中断绝对下限 |
| `long_pause_s` | 20 | 长中断标记（仅展示分级） |
| `min_pause_snr_db` | 6.0 | 呼吸可检测性门槛 |
| `base_window_s` | 30 | 基线滑动窗长 |
| `noise_percentile` | 10 | `B_noise` 分位 |
| `bi_weights` | {0.3, 0.3, 0.2, 0.2} | BI 权重 |
| `bi_saturation` | {30, 0.25, 25, 5} | BI 四个饱和点 |
| `level_percentiles` | [30, 75] | 强度分级分位 |
| `min_events_for_percentile` | 10 | 启用分位分级的最小事件数 |
| `quality_gate_completeness` | 0.5 | 出分完整度下限 |
| `quality_gate_max_gap_s` | 300 | 出分连续缺失上限 |
| `quality_min_sleep_ms` | 7200000 | `full` 档门槛：有效记录时长 ≥ 2 h |
| `quality_short_sleep_ms` | 600000 | `short` 档门槛：录音时长 ≥ 10 min（给分但注明只反映本段） |
| `quality_short_min_events` | 1 | `short` 档要求的最小事件数 |
| `quality_min_breath_rate` | 0.5 | `full` 档下的呼吸检出率下限 |
| `quality_max_interference_ratio` | 0.6 | `full` 档下的干扰占比上限 |

配置以 JSON 表达，App 内高级设置页可编辑，导入/导出，纳入 `config_hash`。

---

## 11. 待标定清单

| 项 | 现状 | 标定方式 | 优先级 |
|---|---|---|---|
| `b1_b2_ratio_min` = 0.12 / `b1_b2_suspect_min` = 0.05 | **v1.3 从 0.20 下调的工程值**，理由是手机麦克风高通滤波（见 §4.2） | 标注集 ROC，**按设备/麦克风分桶**；每桶各定一组阈值 | **最高** |
| `b2_total_ratio_max` | 无值 | 标注集 ROC，按设备分桶 | 高 |
| `min_snr_db` = 8 | 经验值 | 标注集 ROC | 高 |
| `quality_short_sleep_ms` = 10 min | 经验值 | 用真实短时录音看「短时分数」与整夜分数的相关性 | 中 |
| `candidate_delta_db` = 8 | 经验值 | 标注集扫描 | 中 |
| **BI 四个饱和点** | 经验值 | **取非打鼾人群 P90 定标**（E2 验证无死项） | 高 |
| **C2 相位容差 45°** | 经验值 | 标注集扫描（E1 验证可行性） | **最高** |
| B3/B4 频带价值 | 未验证 | 频带消融实验 | 低 |
| 12.8 kHz 是否足够 | 引用二手结论 | 本项目自测对比 16 kHz | 中 |
| `pause_k` = 2.5 | 经验值 | E4 三条件对照 | 高 |

---

## 12. Gate 0 验证清单（写第一行 App 代码前必须完成）

来自红队结论：**MVP 的验收标准不能依赖排在 V1.2 的资产**。以下实验全部可在 1–3 天内完成，各自给出明确的 Go/No-Go。

| # | 实验 | 怎么做 | Kill criterion |
|---|---|---|---|
| **E1** | C2 锁相可行性 | numpy：3 段 10 min 标注录音 → 呼吸事件峰 → 相位模板 → 统计真鼾声段的相位误差分布 | 若真鼾声中相位误差 > 90° 的占比 > 30% → C2 不可用，降级为软特征（`phase_gate = optional`），并把这次失败记录进仓库 |
| **E2** | BI 死项检测 | 30 行脚本逐字实现 §5.3，跑 20 夜 + 喂入 §5.3.1 示例 | f1–f4 任一跨夜 σ < 0.05 → 判为死项，重设饱和点；示例必须能算出 BI=80 |
| **E3** | 标注一致性 | 50 事件双人独立标（Audacity + CSV），算 κ 与边界 IoU | κ < 0.6 → 三分类指标改为 Cohen-F1；IoU < 0.5 占比 > 30% → 收紧匹配容差 |
| **E4** | 中断误报 | 同一晚 3 条件（0.5 m / 2 m / 半遮）跑 gap 原型 | 中断数差异 > 2 倍 → 继续收紧判据 |
| **E5** | 蓝牙路由 | iOS 10 行：打印 `currentRoute.inputs` + 实际采样率（插/拔 AirPods） | 路由切到 BT 麦克风 → 必须实现 route-change 处理（已列入 §1.4） |
| **E6** | Android FGS 存活 | 3 机各 1 夜，记录 FGS 重启次数与实际采集时长 | 实际时长中位数 < 6 h → 「存活率 ≥ 95%」降级为「尽力而为 + 覆盖率披露 + 电池优化引导」 |
| **E7** | 采集源 AGC/NS | 对比 `UNPROCESSED` 与 `MIC` 的 B1 带呼吸检出率 | `MIC` 下检出率显著下降 → 强制 `UNPROCESSED`，不可降级到 `MIC` |
