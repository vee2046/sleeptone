package org.sleeptone.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 算法版本号（核心库 `:core` 自己的语义化版本）。
 *
 * ## 三个版本号是三件不同的事，别混
 *
 * | 版本号 | 含义 | 什么时候变 |
 * |---|---|---|
 * | 算法版本 [ALGORITHM_VERSION] | 检测逻辑的版本 | 判定规则、阈值、特征算法变了 |
 * | 配置 hash [AlgorithmConfig.configHash] | 本次实际用的参数指纹 | 任何一个参数值变了 |
 * | App 版本 | 整个应用的发布版本 | 任何用户可见的变化（包括界面文案） |
 *
 * 换句话说：**算法行为变了就升算法版本；参数变了 hash 就变，版本可以不动。**
 * 报告里同时记这三样，复现一份历史结果时缺一不可。
 *
 * 0.2.0 —— 检测架构改成「事件优先」（先在包络上找峰，再按事件自己的谱型分类），
 *          并引入疑似鼾声分层与三档质量门限。
 */
const val ALGORITHM_VERSION = "0.2.0"

/**
 * C2 相位门控三态。
 *
 * REQUIRED  — C2 必须通过，不通过判为非鼾声
 * OPTIONAL  — C2 不通过仍可判为鼾声，但标记 phase_mismatch 并降一档强度（默认）
 * DISABLED  — 完全不用 C2（消融实验用）
 */
enum class PhaseGate { REQUIRED, OPTIONAL, DISABLED }

/** BI 四分项权重 */
data class BiWeights(val f1: Double, val f2: Double, val f3: Double, val f4: Double)

/**
 * BI 四个饱和点。**全部是工程值，无临床依据**，需在标注集上按「非打鼾人群 P90」重新标定。
 */
data class BiSaturation(
    val snoresPerHour: Double = 30.0,
    val snoreRatio: Double = 0.25,
    val snrDb: Double = 25.0,
    val pausesPerHour: Double = 5.0
)

/**
 * 全部算法参数。改任何一个都会改变 configHash，进而改变评分口径。
 *
 * 除 [sampleRate] 外，所有阈值都是**相对当夜**的（相对 B_noise 或相对夜内中位呼吸间隔），
 * 唯一例外是 BI 的四个饱和点——它们必须是绝对刻度，否则无法跨夜比较。
 */
data class AlgorithmConfig(
    // ---- 音频 ----
    val sampleRate: Int = 12800,
    val frameSize: Int = 4096,
    val frameHop: Int = 2048,

    // ---- 基线 ----
    val baseWindowS: Double = 30.0,
    val noisePercentile: Double = 10.0,
    /**
     * 噪声底的绝对下限（dBFS）。防止「数字静音」录音里 P10 塌到 -120 dB，
     * 导致所有门限失去意义（任何微小起伏都算呼吸）。
     */
    val noiseFloorAbsDb: Double = -90.0,

    // ---- 呼吸 ----
    val breathMarginDb: Double = 5.0,
    val snoreMarginDb: Double = 10.0,
    val minBreathMs: Int = 800,
    val maxBreathMs: Int = 5000,
    val breathMinIntervalMs: Int = 1000,
    /**
     * 呼吸峰的**显著度**：峰相对 ±[breathSearchWindowMs] 内最低点的抬升量（dB）。
     * 这是「噪声抖动」与「真呼吸」的分水岭——单靠「高于噪声底」在安静环境里会疯狂误检。
     */
    val breathProminenceDb: Double = 6.0,
    val breathSearchWindowMs: Int = 1000,

    // ---- 鼾声 ----
    val snoreGapToleranceMs: Int = 300,
    val minSnoreMs: Int = 500,
    val maxSnoreMs: Int = 15000,
    val minSnrDb: Double = 8.0,
    /**
     * 鼾声判据 C1：低频占比下限（B1/(B1+B2)）。
     *
     * 原值 0.20 是按「实验室大麦克风、嘴前 30 cm」定的。**真机放床头时
     * 麦克风有高通滤波，50–200 Hz 会被削掉一大半**，同样的鼾声算出来
     * 只有 0.10–0.15 —— 用 0.20 会把真鼾声整段判成「非鼾声」，
     * 用户看到的就只剩「什么都没有」。
     */
    val b1b2RatioMin: Double = 0.12,
    /**
     * 疑似鼾声的低频占比下界。
     *
     * 只差 C1 这一条（时长、SNR、谱形都过）的低频发声事件，不直接丢掉，
     * 而是标成「疑似打呼」。丢掉 = 对用户说「什么都没听见」，
     * 那比给一个带标记的事件更糟。
     */
    val b1b2SuspectMin: Double = 0.05,
    val b2TotalRatioMax: Double = 0.75,
    val sfmMax: Double = 0.50,

    // ---- 相位锁相 ----
    val phaseGate: PhaseGate = PhaseGate.OPTIONAL,
    val phaseToleranceDeg: Double = 45.0,
    val phaseMinBreaths: Int = 3,
    val respPeriodWindow: Int = 5,
    val phaseHistogramBins: Int = 32,
    /**
     * 相位分布的**集中度下限**（结果向量长度 R ∈ [0,1]）。
     *
     * R 太低说明鼾声起始相位是随机分布的，C2 这时**不携带任何信息**，
     * 强行套用只会制造假阴性。此时 C2 记为 unavailable（而不是「全部通过」）。
     */
    val phaseMinConcentration: Double = 0.25,

    // ---- 呼吸中断 ----
    val pauseK: Double = 2.5,
    val pauseMinMs: Int = 8000,
    val longPauseMs: Int = 20000,

    // ---- BI ----
    val biWeights: BiWeights = BiWeights(0.30, 0.30, 0.20, 0.20),
    val biSaturation: BiSaturation = BiSaturation(),
    val levelLowEvents: Int = 10,
    val levelSnrLightDb: Double = 12.0,
    val levelSnrHeavyDb: Double = 20.0,

    // ---- 质量门限 ----
    val qualityMinCompleteness: Double = 0.50,
    val qualityMaxGapMs: Long = 5 * 60 * 1000,
    /** 整夜评分下界：录够这个时长才给「可与其它夜晚比较」的分数 */
    val qualityMinSleepMs: Long = 2 * 3600 * 1000L,
    /**
     * 短时记录下界：录够这个时长且有足够事件，就给「只反映本段」的分数。
     *
     * 旧实现只有「2 小时以上给分 / 以下不给分」两档，用户试录 2 分钟
     * 就只看到一句「时长不足」——**等于什么都没说**。短记录也该有结论。
     */
    val qualityShortSleepMs: Long = 10 * 60 * 1000L,
    /** 短时记录至少要有这么多事件（或足够多的呼吸事件）才给分 */
    val qualityShortMinEvents: Int = 1,
    val qualityMinBreathRate: Double = 0.50,
    val qualityMaxInterferenceRatio: Double = 0.60
) {
    /** 帧长（毫秒） */
    val frameMs: Int get() = frameSize * 1000 / sampleRate

    /** 帧步长（毫秒） */
    val hopMs: Int get() = frameHop * 1000 / sampleRate

    /**
     * 规范化字符串 → FNV-1a 64 位哈希。用于 configHash。
     * 故意手写而不是用 data class 的 hashCode：data class 的 hashCode 不保证跨版本稳定。
     */
    fun canonical(): String = buildString {
        append("sampleRate=").append(sampleRate).append(';')
        append("frameSize=").append(frameSize).append(';')
        append("frameHop=").append(frameHop).append(';')
        append("baseWindowS=").append(baseWindowS).append(';')
        append("noisePercentile=").append(noisePercentile).append(';')
        append("noiseFloorAbsDb=").append(noiseFloorAbsDb).append(';')
        append("breathMarginDb=").append(breathMarginDb).append(';')
        append("snoreMarginDb=").append(snoreMarginDb).append(';')
        append("minBreathMs=").append(minBreathMs).append(';')
        append("maxBreathMs=").append(maxBreathMs).append(';')
        append("breathMinIntervalMs=").append(breathMinIntervalMs).append(';')
        append("breathProminenceDb=").append(breathProminenceDb).append(';')
        append("breathSearchWindowMs=").append(breathSearchWindowMs).append(';')
        append("snoreGapToleranceMs=").append(snoreGapToleranceMs).append(';')
        append("minSnoreMs=").append(minSnoreMs).append(';')
        append("maxSnoreMs=").append(maxSnoreMs).append(';')
        append("minSnrDb=").append(minSnrDb).append(';')
        append("b1b2RatioMin=").append(b1b2RatioMin).append(';')
        append("b1b2SuspectMin=").append(b1b2SuspectMin).append(';')
        append("b2TotalRatioMax=").append(b2TotalRatioMax).append(';')
        append("sfmMax=").append(sfmMax).append(';')
        append("phaseGate=").append(phaseGate).append(';')
        append("phaseToleranceDeg=").append(phaseToleranceDeg).append(';')
        append("phaseMinBreaths=").append(phaseMinBreaths).append(';')
        append("respPeriodWindow=").append(respPeriodWindow).append(';')
        append("phaseHistogramBins=").append(phaseHistogramBins).append(';')
        append("phaseMinConcentration=").append(phaseMinConcentration).append(';')
        append("pauseK=").append(pauseK).append(';')
        append("pauseMinMs=").append(pauseMinMs).append(';')
        append("longPauseMs=").append(longPauseMs).append(';')
        append("biWeights=").append(biWeights.f1).append(',').append(biWeights.f2)
            .append(',').append(biWeights.f3).append(',').append(biWeights.f4).append(';')
        append("biSat=").append(biSaturation.snoresPerHour).append(',')
            .append(biSaturation.snoreRatio).append(',').append(biSaturation.snrDb).append(',')
            .append(biSaturation.pausesPerHour).append(';')
        append("levelLowEvents=").append(levelLowEvents).append(';')
        append("levelSnrLightDb=").append(levelSnrLightDb).append(';')
        append("levelSnrHeavyDb=").append(levelSnrHeavyDb).append(';')
        append("qMinCompleteness=").append(qualityMinCompleteness).append(';')
        append("qMaxGapMs=").append(qualityMaxGapMs).append(';')
        append("qMinSleepMs=").append(qualityMinSleepMs).append(';')
        append("qShortSleepMs=").append(qualityShortSleepMs).append(';')
        append("qShortMinEvents=").append(qualityShortMinEvents).append(';')
        append("qMinBreathRate=").append(qualityMinBreathRate).append(';')
        append("qMaxInterferenceRatio=").append(qualityMaxInterferenceRatio)
    }

    fun configHash(): String = fnv1a64(canonical())
}

/**
 * FNV-1a 64 位哈希，输出 16 位十六进制。
 *
 * 刻意手写而不依赖 `hashCode()`：JVM 的字符串哈希不保证跨版本稳定，
 * 而 configHash 是「同一份配置 → 同一份结果」的可复现性凭据。
 */
fun fnv1a64(s: String): String {
    var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325 的补码
    for (b in s.toByteArray(Charsets.UTF_8)) {
        h = h xor (b.toLong() and 0xFF)
        h *= 0x100000001b3L
    }
    val hex = "0123456789abcdef"
    val sb = StringBuilder(16)
    for (shift in 56 downTo 0 step 4) {
        sb.append(hex[((h shr shift) and 0xF).toInt()])
    }
    return sb.toString()
}

// ---------------------------------------------------------------------------
// 数据模型
// ---------------------------------------------------------------------------

/** 鼾声事件（事实层） */
data class SnoreEvent(
    val startMs: Long,
    val durationMs: Long,
    val snrDb: Double,
    /** 1=轻 2=中 3=重 */
    val level: Int,
    /** normal / low / very_low */
    val levelConfidence: String,
    val phaseMismatch: Boolean,
    /** ok / unavailable / disabled */
    val phaseGate: String,
    val phaseErrorDeg: Double?,
    val secondSnoarer: Boolean,
    val b1b2Ratio: Double,
    val centroidHz: Double,
    /**
     * 确认分级：confirmed（全部硬判据通过）/ suspected（只差低频占比，疑似打呼）。
     *
     * 分两级是因为**丢掉一个边缘事件 = 对用户说「什么都没听见」**，
     * 那比给一个打了标记的事件糟糕得多。
     */
    val tier: String = "confirmed",
    /** 给用户看的一句话说明（为什么是疑似） */
    val note: String? = null
)

/** 呼吸事件（睡眠时长与中断判定的事实依据） */
data class BreathEvent(
    val startMs: Long,
    val durationMs: Long,
    val snrDb: Double
)

/** 呼吸中断 */
data class PauseEvent(
    val startMs: Long,
    val durationMs: Long,
    val isLong: Boolean,
    /** 实际 gap ÷ 夜内中位呼吸间隔 */
    val kMultiple: Double
)

/** 干扰事件 */
data class InterferenceEvent(
    val startMs: Long,
    val durationMs: Long,
    /** voice / music / cough / collision / pet / traffic / other */
    val kind: String
)

/** 数据缺失区间 */
data class QualityGap(
    val startMs: Long,
    val endMs: Long,
    /** permission / system_interrupt / zero_buffer / vendor_kill / route_change / resample_error */
    val reason: String
)

/** 夜间统计量 */
data class NightMetrics(
    val snoreCount: Int,
    val snoreDurationMs: Long,
    val snoreRatio: Double,
    val snoresPerHour: Double,
    val snoreSnrMedianDb: Double,
    val snoreSnrPeakDb: Double,
    val pauseCount: Int,
    val pauseDurationMs: Long,
    val pausesPerHour: Double,
    val breathDetectionRate: Double,
    val completeness: Double,
    val snrAvg: Double,
    val f1: Double,
    val f2: Double,
    val f3: Double,
    val f4: Double,
    /** 质量门限不通过时为 null —— 不给分，而不是给一个假数字 */
    val bi: Int?,
    /** 优秀 / 良好 / 一般 / 需关注 */
    val biLevel: String?,
    /** high / medium / low / very_low */
    val biConfidence: String,
    val lowSample: Boolean,
    val strengthP30Db: Double?,
    val strengthP75Db: Double?,
    /** 确认鼾声数（通过全部硬判据） */
    val confirmedSnoreCount: Int = 0,
    /** 疑似鼾声数（只差低频占比这一条） */
    val suspectedSnoreCount: Int = 0
)

/** 数据质量说明 */
data class DataQuality(
    val completeness: Double,
    val breathDetectionRate: Double,
    val interferenceRatio: Double,
    val longestGapMs: Long,
    val gaps: List<QualityGap>,
    /** 未通过质量门限时的原因（人类可读） */
    val blockedReason: String?,
    /**
     * 质量档位：
     * - full：整夜记录，分数可与其它夜晚比较
     * - short：短时记录，分数只反映这一段
     * - insufficient：数据不够，不给分
     */
    val tier: String = "full",
    /** 给用户看的补充说明（为什么是这个档位） */
    val note: String? = null,
    /**
     * 不给分的**机器可读原因**（给建议生成和 UI 分支用）：
     * `too_short` / `no_events` / `low_completeness` / `long_gap` /
     * `low_breath_rate` / `high_interference`；给了分时为 null。
     */
    val blockedCode: String? = null
)

/**
 * 诊断信息。
 *
 * **存在的意义**：用户说「我录了 2 分钟什么都没检测到」时，光说「数据不足」
 * 等于什么都没说。这个块把**检测管线每一级的计数和电平**都摊开，
 * 一眼就能看出是「没找到声音事件」还是「找到了但没通过判据」。
 */
data class Diagnostics(
    /** 分析帧总数 */
    val framesTotal: Int,
    /** 被标记为「数据缺失」的帧数 */
    val framesMissing: Int,
    /** 全夜噪声底（dBFS）：P10 / 中位 / 最高 */
    val noiseFloorP10Db: Double,
    val noiseFloorMedianDb: Double,
    val noiseFloorMaxDb: Double,
    /** 包络峰值（dBFS） */
    val peakLevelDb: Double,
    /** 最大的包络抬升量（dB）—— 决定能不能找到事件 */
    val maxProminenceDb: Double,
    /** 高于「噪声底 + 呼吸门限」的帧数 */
    val framesAboveThreshold: Int,
    /** 找到的发声事件总数 */
    val eventsFound: Int,
    /** 确认鼾声 / 疑似鼾声 / 呼吸 / 干扰事件 */
    val confirmedSnores: Int,
    val suspectedSnores: Int,
    val breaths: Int,
    val interferenceEvents: Int,
    val interferenceMs: Long,
    /** 所有事件的中位谱型 */
    val medianB1b2: Double,
    val medianCentroidHz: Double,
    val medianSfm: Double,
    val medianEventSnrDb: Double,
    /** 估计出的呼吸周期（毫秒），0 = 没估出来 */
    val respPeriodMs: Double,
    /** 每个判据各淘汰了多少个事件（中文原因 → 次数） */
    val rejectCounts: Map<String, Int>,
    /**
     * 下面几个「中位谱型」是按什么范围统计的：
     * - `snore_candidates`：只统计被判为打呼（确认或疑似）的事件
     * - `all_events`：没有任何打呼候选，退回统计全部事件
     */
    val medianScope: String = "all_events"
)

/** 一夜报告 */
data class NightReport(
    val algorithmVersion: String,
    val configHash: String,
    val durationMs: Long,
    val sleepDurationMs: Long,
    val snores: List<SnoreEvent>,
    val breaths: List<BreathEvent>,
    val pauses: List<PauseEvent>,
    val interference: List<InterferenceEvent>,
    val qualityGaps: List<QualityGap>,
    val metrics: NightMetrics,
    val quality: DataQuality,
    /** 检测管线诊断（排查「为什么没检测到」用） */
    val diagnostics: Diagnostics? = null
) {
    fun toJson(): String = buildString {
        append("{\n")
        append("  \"schema_version\": \"1.1\",\n")
        append("  \"algorithm_version\": \"").append(algorithmVersion).append("\",\n")
        append("  \"config_hash\": \"").append(configHash).append("\",\n")
        append("  \"duration_ms\": ").append(durationMs).append(",\n")
        append("  \"sleep_duration_ms\": ").append(sleepDurationMs).append(",\n")
        append("  \"metrics\": {")
        append("\"snore_count\": ").append(metrics.snoreCount)
        append(", \"snore_duration_ms\": ").append(metrics.snoreDurationMs)
        append(", \"snore_ratio\": ").append(fmt(metrics.snoreRatio))
        append(", \"snore_snr_median_db\": ").append(fmt(metrics.snoreSnrMedianDb))
        append(", \"snore_snr_peak_db\": ").append(fmt(metrics.snoreSnrPeakDb))
        append(", \"snores_per_hour\": ").append(fmt(metrics.snoresPerHour))
        append(", \"pause_count\": ").append(metrics.pauseCount)
        append(", \"pause_duration_ms\": ").append(metrics.pauseDurationMs)
        append(", \"pauses_per_hour\": ").append(fmt(metrics.pausesPerHour))
        append(", \"breath_detection_rate\": ").append(fmt(metrics.breathDetectionRate))
        append(", \"interference_ratio\": ").append(fmt(quality.interferenceRatio))
        append(", \"completeness\": ").append(fmt(metrics.completeness))
        append(", \"snr_avg\": ").append(fmt(metrics.snrAvg))
        append(", \"f1\": ").append(fmt(metrics.f1))
        append(", \"f2\": ").append(fmt(metrics.f2))
        append(", \"f3\": ").append(fmt(metrics.f3))
        append(", \"f4\": ").append(fmt(metrics.f4))
        append(", \"bi\": ").append(metrics.bi?.toString() ?: "null")
        append(", \"bi_level\": ").append(metrics.biLevel?.let { "\"" + it + "\"" } ?: "null")
        append(", \"bi_confidence\": \"").append(metrics.biConfidence).append("\"")
        append(", \"low_sample\": ").append(metrics.lowSample)
        append(", \"strength_p30_db\": ").append(metrics.strengthP30Db?.let { fmt(it) } ?: "null")
        append(", \"strength_p75_db\": ").append(metrics.strengthP75Db?.let { fmt(it) } ?: "null")
        append(", \"confirmed_snore_count\": ").append(metrics.confirmedSnoreCount)
        append(", \"suspected_snore_count\": ").append(metrics.suspectedSnoreCount)
        append("},\n")
        append("  \"quality\": {")
        append("\"tier\": \"").append(quality.tier).append("\"")
        append(", \"note\": ").append(quality.note?.let { "\"" + it + "\"" } ?: "null")
        append(", \"blocked_reason\": ").append(quality.blockedReason?.let { "\"" + it + "\"" } ?: "null")
        append(", \"blocked_code\": ").append(quality.blockedCode?.let { "\"" + it + "\"" } ?: "null")
        append("},\n")
        append("  \"events\": {\n")
        append("    \"snores\": [")
        snores.forEachIndexed { i, e ->
            if (i > 0) append(",")
            append("\n      {\"t\": ").append(e.startMs)
            append(", \"dur_ms\": ").append(e.durationMs)
            append(", \"snr_db\": ").append(fmt(e.snrDb))
            append(", \"level\": ").append(e.level)
            append(", \"tier\": \"").append(e.tier).append("\"")
            append(", \"phase_mismatch\": ").append(e.phaseMismatch)
            append(", \"second_snoarer\": ").append(e.secondSnoarer).append("}")
        }
        if (snores.isNotEmpty()) append("\n    ")
        append("],\n")
        append("    \"pauses\": [")
        pauses.forEachIndexed { i, e ->
            if (i > 0) append(",")
            append("\n      {\"t\": ").append(e.startMs)
            append(", \"dur_ms\": ").append(e.durationMs)
            append(", \"is_long\": ").append(e.isLong)
            append(", \"k_multiple\": ").append(fmt(e.kMultiple)).append("}")
        }
        if (pauses.isNotEmpty()) append("\n    ")
        append("],\n")
        append("    \"breaths\": [")
        breaths.forEachIndexed { i, e ->
            if (i > 0) append(",")
            append("\n      {\"t\": ").append(e.startMs)
            append(", \"dur_ms\": ").append(e.durationMs)
            append(", \"snr_db\": ").append(fmt(e.snrDb)).append("}")
        }
        if (breaths.isNotEmpty()) append("\n    ")
        append("],\n")
        append("    \"interference\": [")
        interference.forEachIndexed { i, e ->
            if (i > 0) append(",")
            append("\n      {\"t\": ").append(e.startMs)
            append(", \"dur_ms\": ").append(e.durationMs)
            append(", \"kind\": \"").append(e.kind).append("\"}")
        }
        if (interference.isNotEmpty()) append("\n    ")
        append("]\n  },\n")
        append("  \"diagnostics\": ")
        val d = diagnostics
        if (d == null) {
            append("null\n")
        } else {
            append("{\n")
            append("    \"frames_total\": ").append(d.framesTotal).append(",\n")
            append("    \"frames_missing\": ").append(d.framesMissing).append(",\n")
            append("    \"noise_floor_p10_db\": ").append(fmt(d.noiseFloorP10Db)).append(",\n")
            append("    \"noise_floor_median_db\": ").append(fmt(d.noiseFloorMedianDb)).append(",\n")
            append("    \"noise_floor_max_db\": ").append(fmt(d.noiseFloorMaxDb)).append(",\n")
            append("    \"peak_level_db\": ").append(fmt(d.peakLevelDb)).append(",\n")
            append("    \"max_prominence_db\": ").append(fmt(d.maxProminenceDb)).append(",\n")
            append("    \"frames_above_threshold\": ").append(d.framesAboveThreshold).append(",\n")
            append("    \"events_found\": ").append(d.eventsFound).append(",\n")
            append("    \"confirmed_snores\": ").append(d.confirmedSnores).append(",\n")
            append("    \"suspected_snores\": ").append(d.suspectedSnores).append(",\n")
            append("    \"breaths\": ").append(d.breaths).append(",\n")
            append("    \"interference_events\": ").append(d.interferenceEvents).append(",\n")
            append("    \"interference_ms\": ").append(d.interferenceMs).append(",\n")
            append("    \"median_b1b2\": ").append(fmt(d.medianB1b2)).append(",\n")
            append("    \"median_centroid_hz\": ").append(fmt(d.medianCentroidHz)).append(",\n")
            append("    \"median_sfm\": ").append(fmt(d.medianSfm)).append(",\n")
            append("    \"median_event_snr_db\": ").append(fmt(d.medianEventSnrDb)).append(",\n")
            append("    \"resp_period_ms\": ").append(fmt(d.respPeriodMs)).append(",\n")
            append("    \"median_scope\": \"").append(d.medianScope).append("\",\n")
            append("    \"reject_counts\": {")
            var first = true
            for ((k, v) in d.rejectCounts) {
                if (!first) append(", ")
                first = false
                append("\"").append(k).append("\": ").append(v)
            }
            append("}\n  }\n")
        }
        append("}\n")
    }
}

internal fun fmt(v: Double): String {
    if (v.isNaN() || v.isInfinite()) return "0"
    val r = (v * 1000.0).roundToInt() / 1000.0
    return r.toString()
}

internal fun clamp01(v: Double): Double = max(0.0, min(1.0, v))

internal fun percentile(values: List<Double>, p: Double): Double {
    if (values.isEmpty()) return 0.0
    val sorted = values.sorted()
    if (sorted.size == 1) return sorted[0]
    // mid-rank 百分位（与常见统计口径一致）
    val rank = p / 100.0 * (sorted.size - 1)
    val lo = floor(rank).toInt().coerceIn(0, sorted.size - 1)
    val hi = ceil(rank).toInt().coerceIn(0, sorted.size - 1)
    if (lo == hi) return sorted[lo]
    return sorted[lo] + (sorted[hi] - sorted[lo]) * (rank - lo)
}

internal fun median(values: List<Double>): Double = percentile(values, 50.0)
