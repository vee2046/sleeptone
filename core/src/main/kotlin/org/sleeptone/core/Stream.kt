package org.sleeptone.core

import kotlin.math.max
import kotlin.math.min

/**
 * 一夜音频的流式处理器。
 *
 * **设计选择：事实层缓冲，解读层延后。**
 *
 * 每帧只存 7 个 double + 1 个 long（8 小时 ≈ 10 MB），所有判定（鼾声段、
 * 呼吸峰、相位锁相、中断、BI）都在 [finish] 时统一算。
 *
 * 这样做的好处是**流式路径与离线路径走的是同一段代码**，
 * 所以 KR10「流式结果 == 离线结果」不是靠测试保证的，而是**结构上必然成立**。
 *
 * 代价：报告要等整夜结束才出。实时出报告不是 MVP 的要求。
 */
class SleepToneStream(
    inputRate: Int,
    val config: AlgorithmConfig = AlgorithmConfig(),
    val algorithmVersion: String = ALGORITHM_VERSION
) {
    private val resampler: StreamingResampler? =
        if (inputRate == config.sampleRate) null else StreamingResampler(inputRate, config.sampleRate)
    private val extractor = FrameExtractor(config.sampleRate, config.frameSize, config.frameHop)
    private val frames = FrameSeries()

    /** 输出样本计数（重采样后） */
    private var outSamples = 0L

    /** 连续零样本计数（用于识别「采集失效」，见 spec §1.4 iOS 全零缓冲） */
    private var zeroRun = 0L
    private var zeroRunStartOut = -1L

    /** 全零区间（毫秒），结束检测后写进质量报告 */
    private val zeroRanges = ArrayList<LongArray>()

    /** 外部报告的数据缺失区间（例如权限被撤、系统中断） */
    private val externalGaps = ArrayList<QualityGap>()

    /** 连续零样本达到该长度即判定为采集失效 */
    private val zeroRunLimitMs = 2000L

    /**
     * 推入任意长度的单声道样本（取值范围 -1..1）。
     * 支持任意分块 —— 分块方式不影响结果。
     */
    fun push(samples: FloatArray) {
        if (samples.isEmpty()) return
        val out = resampler?.push(samples) ?: samples
        trackZeros(out)
        val fs = extractor.push(out)
        for (f in fs) frames.add(f)
        outSamples += out.size
    }

    /** 记录一段数据缺失（例如 App 侧检测到系统中断 / 权限被撤） */
    fun markGap(startMs: Long, endMs: Long, reason: String) {
        externalGaps.add(QualityGap(startMs, endMs, reason))
    }

    /**
     * 结束处理，产出一夜报告。
     */
    fun finish(): NightReport {
        // 标记全零区间对应的帧为「缺失」
        for (r in zeroRanges) frames.markMissing(r[0], r[1])

        val det = Detector.detect(frames, config)

        // 完整度：实际被分析覆盖的时长 ÷ 应有时长
        val expectedMs = outSamples * 1000L / config.sampleRate
        val analyzedMs = if (frames.n > 0) {
            (frames.n - 1) * config.hopMs.toLong() + config.frameMs
        } else 0L
        val completeness = if (expectedMs > 0) {
            (analyzedMs.toDouble() / expectedMs).coerceIn(0.0, 1.0)
        } else 0.0

        // 合并质量缺失区间：全零 + 外部报告
        val gaps = ArrayList<QualityGap>()
        for (r in zeroRanges) gaps.add(QualityGap(r[0], r[1], "zero_buffer"))
        gaps.addAll(externalGaps)
        gaps.sortBy { it.startMs }
        val longestGapMs = gaps.maxOfOrNull { it.endMs - it.startMs } ?: 0L

        val level = Metrics.assignLevels(det.snores, config)
        val (metrics, quality) = Metrics.compute(
            snores = level.snores,
            pauses = det.pauses,
            durationMs = expectedMs,
            sleepDurationMs = det.sleepDurationMs,
            completeness = completeness,
            breathDetectionRate = det.breathDetectionRate,
            interferenceRatio = det.interferenceRatio,
            longestGapMs = longestGapMs,
            gaps = gaps,
            level = level,
            cfg = config,
            breathCount = det.breaths.size
        )

        return NightReport(
            algorithmVersion = algorithmVersion,
            configHash = config.configHash(),
            durationMs = expectedMs,
            sleepDurationMs = det.sleepDurationMs,
            snores = level.snores,
            breaths = det.breaths,
            pauses = det.pauses,
            interference = det.interference,
            qualityGaps = gaps,
            metrics = metrics,
            quality = quality,
            diagnostics = det.diagnostics
        )
    }

    /** 建议列表（≤3 条） */
    fun suggestions(report: NightReport): List<String> = Metrics.suggestions(
        metrics = report.metrics,
        quality = report.quality,
        pauses = report.pauses,
        interference = report.interference,
        cfg = config
    )

    // -----------------------------------------------------------------------
    // 全零检测
    // -----------------------------------------------------------------------

    /**
     * 检测连续全零缓冲。
     *
     * **这不是「安静」，是「采集失效」** —— iOS 上 AVAudioEngine 的 tap
     * 数小时后可能开始返回全零（见 spec §1.4）。若当成安静处理，
     * 后半夜的数据会静默丢失，报告看起来还「正常」。
     */
    private fun trackZeros(out: FloatArray) {
        if (out.isEmpty()) return
        val limit = zeroRunLimitMs * config.sampleRate / 1000
        for (i in out.indices) {
            if (out[i] == 0f) {
                zeroRun++
                if (zeroRun == 1L) zeroRunStartOut = outSamples + i
            } else {
                if (zeroRun >= limit) {
                    val startOut = zeroRunStartOut
                    val endOut = outSamples + i
                    zeroRanges.add(
                        longArrayOf(
                            startOut * 1000L / config.sampleRate,
                            endOut * 1000L / config.sampleRate
                        )
                    )
                }
                zeroRun = 0
                zeroRunStartOut = -1L
            }
        }
        // 收尾时仍在零段
        if (zeroRun >= limit && zeroRunStartOut >= 0) {
            zeroRanges.add(
                longArrayOf(
                    zeroRunStartOut * 1000L / config.sampleRate,
                    (outSamples + out.size) * 1000L / config.sampleRate
                )
            )
            zeroRun = 0
            zeroRunStartOut = -1L
        }
    }
}
