package org.sleeptone.core

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 强度分级与呼吸指数（BI）的计算。
 *
 * **两条铁律**：
 * 1. 分位只用于**夜内分级**；跨夜计分一律用绝对刻度。
 *    （把一组值换成自身 mid-rank 后均值恒为 0.5 —— 用分位算跨夜分数 = 常数）
 * 2. 质量不足时**不给分**，只给质量报告。宁可让用户重测，也不给一个假数字。
 */
internal object Metrics {

    /** 强度分级结果 */
    class LevelResult(
        val snores: List<SnoreEvent>,
        val p30: Double?,
        val p75: Double?,
        val lowSample: Boolean
    )

    /**
     * 强度分级。
     *
     * - 事件数 ≥ levelLowEvents（10）：用**当夜** P30/P75 相对分位（confidence = normal）
     * - 事件数 3–9：用绝对 dB 档（confidence = low）
     * - 事件数 < 3：不分级（level = 0，confidence = very_low）
     *
     * 相位不匹配（C2 未通过但 OPTIONAL 模式放行）→ 强度降一档。
     */
    fun assignLevels(snores: List<SnoreEvent>, cfg: AlgorithmConfig): LevelResult {
        if (snores.isEmpty()) return LevelResult(emptyList(), null, null, true)

        val snrs = snores.map { it.snrDb }
        val base: List<Int>
        var p30: Double? = null
        var p75: Double? = null
        val confidence: String

        if (snores.size >= cfg.levelLowEvents) {
            val a = percentile(snrs, 30.0)
            val b = percentile(snrs, 75.0)
            p30 = a
            p75 = b
            base = snrs.map { if (it <= a) 1 else if (it <= b) 2 else 3 }
            confidence = "normal"
        } else if (snores.size >= 3) {
            base = snrs.map {
                if (it < cfg.levelSnrLightDb) 1 else if (it < cfg.levelSnrHeavyDb) 2 else 3
            }
            confidence = "low"
        } else {
            base = List(snores.size) { 0 }
            confidence = "very_low"
        }

        val out = snores.mapIndexed { i, s ->
            var lvl = base[i]
            if (s.phaseMismatch && lvl > 1) lvl -= 1
            s.copy(level = lvl, levelConfidence = confidence)
        }
        return LevelResult(out, p30, p75, snores.size < cfg.levelLowEvents)
    }

    /** BI 等级名 */
    fun levelName(bi: Int): String = when {
        bi >= 85 -> "优秀"
        bi >= 70 -> "良好"
        bi >= 50 -> "一般"
        else -> "需关注"
    }

    /**
     * 汇总夜间指标 + 质量门限。
     *
     * ## 三档质量，而不是「有分 / 没分」两档
     *
     * 旧实现只有两档：门限不过 → `bi = null` → 界面把**整份报告**藏掉。
     * 结果用户录了 2 分钟，只看到一句「时长不足」——**事实层也被一起埋了**。
     *
     * 现在：
     * - `full`：录够 2 小时且质量过关 → 分数可与其它夜晚比较
     * - `short`：录够 10 分钟且有事件 → 给分，但注明「只反映这一段」
     * - `insufficient`：确实不够 → 不给分，但**事实层照常给出**
     *
     * @param breathCount 本夜识别到的呼吸事件数（用于判断「麦克风到底有没有在工作」）
     * @return metrics 与 quality
     */
    fun compute(
        snores: List<SnoreEvent>,
        pauses: List<PauseEvent>,
        durationMs: Long,
        sleepDurationMs: Long,
        completeness: Double,
        breathDetectionRate: Double,
        interferenceRatio: Double,
        longestGapMs: Long,
        gaps: List<QualityGap>,
        level: LevelResult,
        cfg: AlgorithmConfig,
        breathCount: Int = 0
    ): Pair<NightMetrics, DataQuality> {

        val snoreCount = snores.size
        val confirmedCount = snores.count { it.tier == "confirmed" }
        val suspectedCount = snoreCount - confirmedCount
        val snoreDurationMs = snores.sumOf { it.durationMs }

        // ---- 质量档位 ----
        val recordedMs = max(durationMs, sleepDurationMs)
        val recordedMinutes = recordedMs / 60_000
        val hasEvents = snoreCount >= cfg.qualityShortMinEvents || breathCount >= 3

        val tier: String
        val blocked: String?
        val note: String?
        val blockedCode: String?

        when {
            completeness < cfg.qualityMinCompleteness -> {
                tier = "insufficient"
                blocked = "数据完整度不足（${(completeness * 100).roundToInt()}%），请调整手机摆放位置后重测"
                note = "这次实际录到的内容都在下面，只是数据不足以给出分数。"
                blockedCode = "low_completeness"
            }
            longestGapMs > cfg.qualityMaxGapMs -> {
                tier = "insufficient"
                blocked = "存在超过 ${cfg.qualityMaxGapMs / 60_000} 分钟的连续缺失"
                note = "中间有一段数据没录上，这次实际录到的内容都在下面。"
                blockedCode = "long_gap"
            }
            snoreCount == 0 && breathCount < 3 -> {
                tier = "insufficient"
                blocked = if (recordedMs >= cfg.qualityMinSleepMs) {
                    "整段都没有检测到打呼或呼吸声"
                } else {
                    "这段录音里没有检测到任何声音事件"
                }
                note = "可能是环境太吵把声音盖住了，或者手机离得太远。" +
                    "下面「检测诊断」里的噪声底和事件数能看出是哪一种。"
                blockedCode = "no_events"
            }
            sleepDurationMs >= cfg.qualityMinSleepMs && breathDetectionRate < cfg.qualityMinBreathRate -> {
                tier = "insufficient"
                blocked = "呼吸声检出率过低，环境噪声可能盖过了呼吸声"
                note = "打呼和呼吸的事件仍列在下面，但缺少呼吸基准，分数不可信。"
                blockedCode = "low_breath_rate"
            }
            sleepDurationMs >= cfg.qualityMinSleepMs && interferenceRatio > cfg.qualityMaxInterferenceRatio -> {
                tier = "insufficient"
                blocked = "环境干扰占比过高（${(interferenceRatio * 100).roundToInt()}%）"
                note = "电视、人声等声音盖住了大部分录音，事件仍列在下面。"
                blockedCode = "high_interference"
            }
            sleepDurationMs >= cfg.qualityMinSleepMs -> {
                tier = "full"
                blocked = null
                note = "这是整夜记录，这个分数可以和其它夜晚比较。"
                blockedCode = null
            }
            recordedMs >= cfg.qualityShortSleepMs && hasEvents -> {
                tier = "short"
                blocked = null
                note = "这次只录了 $recordedMinutes 分钟，分数只反映这一段，不能当作整夜的结论。"
                blockedCode = null
            }
            else -> {
                tier = "insufficient"
                blocked = "只录了 $recordedMinutes 分钟，还不够给出一个稳定的分数"
                note = "录满 ${cfg.qualityShortSleepMs / 60_000} 分钟以上，就会给出「只反映本段」的分数。"
                blockedCode = "too_short"
            }
        }

        // ---- 分母 ----
        // 整夜用「睡眠时长」（有效活动跨度）；短时/数据不足档改用「录音时长」——
        // 短样本里活动跨度常常只有几十秒，用它算「每小时几次」会离谱地放大。
        val baseMs = if (tier == "full") sleepDurationMs else recordedMs
        val hours = if (baseMs > 0) baseMs / 3_600_000.0 else 0.0
        val snoreRatio = if (baseMs > 0) snoreDurationMs.toDouble() / baseMs else 0.0
        val snoresPerHour = if (hours > 0) snoreCount / hours else 0.0
        val snrList = snores.map { it.snrDb }
        val snrMedian = if (snrList.isEmpty()) 0.0 else median(snrList)
        val snrPeak = if (snrList.isEmpty()) 0.0 else snrList.max()
        val snrAvg = if (snrList.isEmpty()) 0.0 else snrList.average()
        val pauseCount = pauses.size
        val pauseDurationMs = pauses.sumOf { it.durationMs }
        val pausesPerHour = if (hours > 0) pauseCount / hours else 0.0

        // ---- BI 四个分项 ----
        val sat = cfg.biSaturation
        val w = cfg.biWeights
        val f1 = clamp01(1.0 - snoresPerHour / sat.snoresPerHour)
        val f2 = clamp01(1.0 - snoreRatio / sat.snoreRatio)
        val f3 = clamp01(1.0 - snrMedian / sat.snrDb)
        val f4 = clamp01(1.0 - pausesPerHour / sat.pausesPerHour)
        val rawBi = 100.0 * (w.f1 * f1 + w.f2 * f2 + w.f3 * f3 + w.f4 * f4)
        val biValue = rawBi.roundToInt().coerceIn(0, 100)

        // ---- 置信度 ----
        val biConfidence = when {
            tier == "insufficient" -> "very_low"
            tier == "short" -> if (snoreCount >= 3) "low" else "very_low"
            snoreCount >= 30 && completeness >= 0.90 && breathDetectionRate >= 0.75 -> "high"
            snoreCount >= 15 && completeness >= 0.80 -> "medium"
            snoreCount >= 3 -> "low"
            else -> "very_low"
        }

        val finalBi: Int? = if (tier == "insufficient") null else biValue
        val finalLevel: String? = if (tier == "insufficient") null else levelName(biValue)

        val metrics = NightMetrics(
            snoreCount = snoreCount,
            snoreDurationMs = snoreDurationMs,
            snoreRatio = snoreRatio,
            snoresPerHour = snoresPerHour,
            snoreSnrMedianDb = snrMedian,
            snoreSnrPeakDb = snrPeak,
            pauseCount = pauseCount,
            pauseDurationMs = pauseDurationMs,
            pausesPerHour = pausesPerHour,
            breathDetectionRate = breathDetectionRate,
            completeness = completeness,
            snrAvg = snrAvg,
            f1 = f1,
            f2 = f2,
            f3 = f3,
            f4 = f4,
            bi = finalBi,
            biLevel = finalLevel,
            biConfidence = biConfidence,
            lowSample = level.lowSample,
            strengthP30Db = level.p30,
            strengthP75Db = level.p75,
            confirmedSnoreCount = confirmedCount,
            suspectedSnoreCount = suspectedCount
        )

        val quality = DataQuality(
            completeness = completeness,
            breathDetectionRate = breathDetectionRate,
            interferenceRatio = interferenceRatio,
            longestGapMs = longestGapMs,
            gaps = gaps,
            blockedReason = blocked,
            tier = tier,
            note = note,
            blockedCode = blockedCode
        )

        return metrics to quality
    }

    /**
     * 给 CLI / App 用的纯文本建议（≤3 条，只用 MVP 已采集的数据）。
     *
     * 按质量档位分场景：
     * - insufficient：说清**为什么没给分** + 下一步怎么做，而不是只丢一句「重测」
     * - short：提醒这只是这一段的结论
     * - full：正常给生活建议
     */
    fun suggestions(
        metrics: NightMetrics,
        quality: DataQuality,
        pauses: List<PauseEvent>,
        interference: List<InterferenceEvent>,
        cfg: AlgorithmConfig
    ): List<String> {
        val out = ArrayList<String>(3)

        if (quality.tier == "insufficient") {
            out.add(
                quality.blockedReason
                    ?: "这次的数据不足以给出分数。"
            )
            // 按「缺的是什么」给下一步，而不是不分青红皂白地叫人重测
            when (quality.blockedCode) {
                "too_short" -> {
                    out.add(
                        "这段录音里已经检测到 ${metrics.snoreCount} 段打呼声（时间点见下方列表）。" +
                            "录满 ${cfg.qualityShortSleepMs / 60_000} 分钟以上，就会给出「只反映本段」的分数。"
                    )
                }
                "no_events" -> {
                    out.add("把手机放到床头、离嘴 30–50 厘米，录一段有说话声的环境试试能不能被识别到。")
                }
                "high_interference" -> {
                    out.add("关掉电视或让同睡者保持安静，可以显著提升数据质量。")
                }
                else -> {
                    out.add("调整手机摆放位置（放床头 30–50 cm，不要被被褥覆盖）或换一个更安静的环境后重测")
                }
            }
            return out.take(3)
        }

        if (quality.tier == "short") {
            out.add("这次记录不够长，这个分数只反映这一段；想要能和其它夜晚比较的分数，请整夜录制。")
        }

        val longPauses = pauses.count { it.isLong }
        if (longPauses >= 2) {
            out.add("录音中有多段较长的安静间隔。若近期持续存在，建议自行咨询专业人士。")
        }
        if (quality.interferenceRatio > 0.40) {
            out.add("关掉电视或让同睡者保持安静，可以显著提升数据质量")
        }
        if (metrics.completeness < 0.80) {
            out.add("调整手机摆放位置或换一个更安静的环境后重测")
        }
        if (out.isEmpty()) {
            out.add("今晚尝试在固定的入睡时间上床，减少后半夜的集中打呼时段")
        }
        return out.take(3)
    }
}
