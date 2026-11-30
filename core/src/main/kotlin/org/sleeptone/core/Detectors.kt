package org.sleeptone.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

internal const val KIND_QUIET = 0
internal const val KIND_SNORE = 1
internal const val KIND_INTERFERENCE = 2

/** 中位秩百分位（p ∈ [0,100]）。空数组返回 0。 */
internal fun percentileMidRank(values: DoubleArray, p: Double): Double {
    if (values.isEmpty()) return 0.0
    values.sort()
    val n = values.size
    val rank = p / 100.0 * n
    val lo = floor(rank).toInt()
    val hi = ceil(rank).toInt()
    if (lo < 1) return values[0]
    if (hi > n) return values[n - 1]
    return (values[lo - 1] + values[hi - 1]) / 2.0
}

internal fun medianOf(values: DoubleArray): Double {
    if (values.isEmpty()) return 0.0
    values.sort()
    val mid = values.size / 2
    return if (values.size % 2 == 1) values[mid] else (values[mid - 1] + values[mid]) / 2.0
}

/** 环形滑动窗口（存最近 capacity 个值） */
internal class RollingSeries(private val capacity: Int) {
    private val buf = DoubleArray(max(1, capacity))
    private var head = 0
    private var count = 0

    fun add(v: Double) {
        buf[head] = v
        head = (head + 1) % buf.size
        if (count < buf.size) count++
    }

    fun size(): Int = count

    fun get(i: Int): Double = buf[(head - count + i + buf.size * 2) % buf.size]

    fun snapshot(): DoubleArray = DoubleArray(count) { get(it) }

    fun percentile(p: Double): Double {
        if (count == 0) return 0.0
        return percentileMidRank(snapshot(), p)
    }
}

/** 圆周角度工具 */
internal object Circular {
    /** 把任意实数折到 [0,1) */
    fun wrap01(x: Double): Double {
        val r = x % 1.0
        return if (r < 0.0) r + 1.0 else r
    }

    /** 两个角度（度）之间的最短夹角 */
    fun deltaDeg(a: Double, b: Double): Double {
        var d = abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d
    }

    /** 圆形均值，度，范围 [0,360) */
    fun meanDeg(angles: DoubleArray): Double {
        if (angles.isEmpty()) return 0.0
        var sx = 0.0
        var sy = 0.0
        for (a in angles) {
            val r = a * Math.PI / 180.0
            sx += cos(r)
            sy += sin(r)
        }
        var deg = atan2(sy, sx) * 180.0 / Math.PI
        if (deg < 0.0) deg += 360.0
        return deg
    }

    /** 结果向量长度 R ∈ [0,1]：1 = 全部同相，0 = 完全随机 */
    fun resultantLength(angles: DoubleArray): Double {
        if (angles.isEmpty()) return 0.0
        var sx = 0.0
        var sy = 0.0
        for (a in angles) {
            val r = a * Math.PI / 180.0
            sx += cos(r)
            sy += sin(r)
        }
        return sqrt(sx * sx + sy * sy) / angles.size
    }
}

/**
 * 逐帧特征序列。
 *
 * 每帧只存 8 个数（8 小时约 10 MB）——事实层缓冲、解读层延后，
 * 这样流式与离线走的是同一段代码，KR10 在结构上必然成立。
 */
internal class FrameSeries(capacity: Int = 1024) {
    var n = 0
        private set
    private var cap = max(16, capacity)

    private var startMs = LongArray(cap)
    private var rms = DoubleArray(cap)
    private var b1b2 = DoubleArray(cap)
    private var b2tot = DoubleArray(cap)
    private var sfm = DoubleArray(cap)
    private var centroid = DoubleArray(cap)
    private var b0db = DoubleArray(cap)
    private var b1db = DoubleArray(cap)
    private var missingFlags = BooleanArray(cap)

    fun add(f: FrameFeatures) {
        if (n >= cap) grow()
        startMs[n] = f.startMs
        rms[n] = f.rmsDb
        b1b2[n] = f.b1b2Ratio
        b2tot[n] = f.b2TotalRatio
        sfm[n] = f.sfm
        centroid[n] = f.centroidHz
        b0db[n] = f.bandDb[0]
        b1db[n] = f.bandDb[1]
        missingFlags[n] = false
        n++
    }

    private fun grow() {
        val nc = cap * 2
        startMs = startMs.copyOf(nc)
        rms = rms.copyOf(nc)
        b1b2 = b1b2.copyOf(nc)
        b2tot = b2tot.copyOf(nc)
        sfm = sfm.copyOf(nc)
        centroid = centroid.copyOf(nc)
        b0db = b0db.copyOf(nc)
        b1db = b1db.copyOf(nc)
        missingFlags = missingFlags.copyOf(nc)
        cap = nc
    }

    /**
     * 标记 [fromMs, toMs) 区间内的帧为「数据缺失」。
     *
     * 缺失帧的语义是「**这段数据不存在**」，不是「这段很安静」。
     * 两者必须区分：把采集失效当成安静，会凭空造出一次「呼吸中断」；
     * 把采集失效当成信号，会让噪声底被 -140 dB 拖垮。
     */
    fun markMissing(fromMs: Long, toMs: Long) {
        for (i in 0 until n) {
            val t = startMs[i]
            if (t >= fromMs && t < toMs) missingFlags[i] = true
        }
    }

    fun isMissing(i: Int): Boolean = missingFlags[i]

    fun startMs(i: Int): Long = startMs[i]
    fun rms(i: Int): Double = rms[i]
    fun b1b2(i: Int): Double = b1b2[i]
    fun b2tot(i: Int): Double = b2tot[i]
    fun sfm(i: Int): Double = sfm[i]
    fun centroid(i: Int): Double = centroid[i]
    fun b0db(i: Int): Double = b0db[i]
    fun b1db(i: Int): Double = b1db[i]
}

internal class DetectionResult(
    val snores: List<SnoreEvent>,
    val breaths: List<BreathEvent>,
    val pauses: List<PauseEvent>,
    val interference: List<InterferenceEvent>,
    val sleepDurationMs: Long,
    val breathDetectionRate: Double,
    val interferenceRatio: Double,
    val respPeriodMs: Double,
    val diagnostics: Diagnostics
)

/**
 * 检测器。
 *
 * ## 架构：先找「事件」，再判「是什么」
 *
 * 早期版本在**帧级**分类（这帧是鼾声/呼吸/干扰），结果呼吸和鼾声互相抢帧：
 * 呼吸段能量高到超过鼾声门限时会被判成鼾声，而呼吸检测又只认「安静帧」，
 * 两者互相饿死。
 *
 * 现在改成：
 * 1. 噪声底 → 2. 包络 → 3. 找包络峰（= 一次发声事件）→ 4. 按**该事件自己的**谱型分类
 *
 * 这样一次呼吸和一次鼾声即使挨得很近，也能被拆成两个独立的峰分别判定。
 */
internal object Detector {

    fun detect(frames: FrameSeries, cfg: AlgorithmConfig): DetectionResult {
        val n = frames.n
        if (n == 0) {
            return DetectionResult(
                emptyList(), emptyList(), emptyList(), emptyList(), 0L, 0.0, 0.0, 0.0,
                Diagnostics(
                    framesTotal = 0, framesMissing = 0,
                    noiseFloorP10Db = 0.0, noiseFloorMedianDb = 0.0, noiseFloorMaxDb = 0.0,
                    peakLevelDb = 0.0, maxProminenceDb = 0.0, framesAboveThreshold = 0,
                    eventsFound = 0, confirmedSnores = 0, suspectedSnores = 0,
                    breaths = 0, interferenceEvents = 0, interferenceMs = 0L,
                    medianB1b2 = 0.0, medianCentroidHz = 0.0, medianSfm = 0.0,
                    medianEventSnrDb = 0.0, respPeriodMs = 0.0, rejectCounts = emptyMap()
                )
            )
        }

        // ---------- 1. 噪声底 ----------
        // 缺失帧不参与统计：全零帧电平是 -140 dB，混进 P10 会把门限拖到下限。
        val noise = DoubleArray(n)
        val win = max(1, (cfg.baseWindowS * 1000.0 / cfg.hopMs).toInt())
        val ring = RollingSeries(win)
        val rmsValues = ArrayList<Double>(n)
        var framesMissing = 0
        for (i in 0 until n) {
            if (frames.isMissing(i)) {
                framesMissing++
            } else {
                ring.add(frames.rms(i))
                rmsValues.add(frames.rms(i))
            }
            noise[i] = if (ring.size() == 0) cfg.noiseFloorAbsDb
            else max(ring.percentile(cfg.noisePercentile), cfg.noiseFloorAbsDb)
        }

        // ---------- 2. 包络（3 帧滑动平均，缺失帧跳过） ----------
        val env = DoubleArray(n)
        var framesAboveThreshold = 0
        var peakEnvDb = Double.MIN_VALUE
        for (i in 0 until n) {
            var s = 0.0
            var c = 0
            for (k in max(0, i - 2)..i) {
                if (frames.isMissing(k)) continue
                s += frames.rms(k)
                c++
            }
            env[i] = if (c > 0) s / c else cfg.noiseFloorAbsDb
            if (!frames.isMissing(i)) {
                if (env[i] > peakEnvDb) peakEnvDb = env[i]
                if (env[i] >= noise[i] + cfg.breathMarginDb) framesAboveThreshold++
            }
        }
        if (peakEnvDb == Double.MIN_VALUE) peakEnvDb = 0.0

        // ---------- 3. 找包络峰 = 发声事件 ----------
        val peaks = findPeaks(frames, env, noise, cfg)

        // ---------- 4. 逐事件分类 ----------
        val snoreSegs = ArrayList<Seg>()
        val breathSegs = ArrayList<Seg>()
        val interSegs = ArrayList<Seg>()
        val rejectCounts = LinkedHashMap<String, Int>()
        var confirmedSnores = 0
        var suspectedSnores = 0

        for (p in peaks) {
            val seg = buildSeg(frames, env, noise, p.lo, p.hi, cfg)
            val cls = classify(seg, cfg)
            when (cls.label) {
                "snore" -> {
                    snoreSegs.add(seg)
                    seg.tier = cls.tier
                    seg.note = if (cls.reason.isEmpty()) null else cls.reason
                    if (cls.tier == "confirmed") confirmedSnores++ else suspectedSnores++
                }
                "breath" -> breathSegs.add(seg)
                else -> interSegs.add(seg)
            }
            if (cls.reason.isNotEmpty()) {
                rejectCounts[cls.reason] = (rejectCounts[cls.reason] ?: 0) + 1
            }
        }

        // ---------- 5. 呼吸周期 T（两遍鲁棒中位数） ----------
        val respPeriodMs = estimatePeriod(breathSegs.map { it.startMs })

        // ---------- 6. 相位锁相 C2（整夜统一评估） ----------
        // 直方图必须来自**候选鼾声段的起始时刻**；若来自呼吸事件，所有相位都落 0（退化）。
        val phaseEval = evaluatePhase(snoreSegs, breathSegs, respPeriodMs, cfg)
        val finalSnores = applyPhase(snoreSegs, phaseEval, cfg)

        // ---------- 7. 干扰事件（合并相邻的同类干扰） ----------
        val interference = buildInterference(interSegs)

        // ---------- 8. 睡眠时长 ----------
        val sleepDurationMs = computeSleepDuration(breathSegs, finalSnores)

        // ---------- 9. 呼吸中断 ----------
        val pauses = detectPauses(breathSegs, finalSnores, interSegs, frames, respPeriodMs, cfg)

        // ---------- 10. 近场第二声源 ----------
        val withSecond = markSecondSnoarer(finalSnores)

        // ---------- 11. 派生指标 ----------
        val analyzedMs = frames.startMs(n - 1) + cfg.frameMs
        val interMs = interference.sumOf { it.durationMs }
        val interferenceRatio = if (analyzedMs > 0) interMs.toDouble() / analyzedMs else 0.0

        val expectedBreaths = if (respPeriodMs > 0 && sleepDurationMs > 0) {
            sleepDurationMs.toDouble() / respPeriodMs
        } else {
            0.0
        }
        val breathDetectionRate = if (expectedBreaths > 0) {
            min(1.0, breathSegs.size / expectedBreaths)
        } else if (breathSegs.isEmpty()) {
            0.0
        } else {
            1.0
        }

        // ---------- 12. 诊断信息 ----------
        val rmsArr = rmsValues.toDoubleArray()
        // 「中位谱型」优先按打呼候选统计（用户问「为什么没认出打呼」时看的就是这个）；
        // 一个打呼候选都没有时，退回统计全部事件。
        val scopeSegs = if (snoreSegs.isNotEmpty()) snoreSegs else (breathSegs + interSegs)
        val medianScope = if (snoreSegs.isNotEmpty()) "snore_candidates" else "all_events"
        val eventB1b2 = DoubleArray(scopeSegs.size)
        var ei = 0
        for (s in scopeSegs) eventB1b2[ei++] = s.medB1b2
        val eventCentroid = DoubleArray(eventB1b2.size)
        var ci = 0
        for (s in scopeSegs) eventCentroid[ci++] = s.medCentroid
        val eventSfm = DoubleArray(eventB1b2.size)
        var si = 0
        for (s in scopeSegs) eventSfm[si++] = s.medSfm
        val eventSnr = DoubleArray(eventB1b2.size)
        var ri = 0
        for (s in scopeSegs) eventSnr[ri++] = s.snrDb

        val diagnostics = Diagnostics(
            framesTotal = n,
            framesMissing = framesMissing,
            noiseFloorP10Db = if (rmsArr.isEmpty()) 0.0 else percentileMidRank(rmsArr, 10.0),
            noiseFloorMedianDb = if (rmsArr.isEmpty()) 0.0 else medianOf(rmsArr),
            noiseFloorMaxDb = if (rmsArr.isEmpty()) 0.0 else rmsArr.max(),
            peakLevelDb = peakEnvDb,
            maxProminenceDb = if (peaks.isEmpty()) 0.0 else peaks.map { it.prominenceDb }.max(),
            framesAboveThreshold = framesAboveThreshold,
            eventsFound = peaks.size,
            confirmedSnores = confirmedSnores,
            suspectedSnores = suspectedSnores,
            breaths = breathSegs.size,
            interferenceEvents = interference.size,
            interferenceMs = interMs,
            medianB1b2 = if (eventB1b2.isEmpty()) 0.0 else medianOf(eventB1b2),
            medianCentroidHz = if (eventCentroid.isEmpty()) 0.0 else medianOf(eventCentroid),
            medianSfm = if (eventSfm.isEmpty()) 0.0 else medianOf(eventSfm),
            medianEventSnrDb = if (eventSnr.isEmpty()) 0.0 else medianOf(eventSnr),
            respPeriodMs = respPeriodMs,
            rejectCounts = rejectCounts,
            medianScope = medianScope
        )

        return DetectionResult(
            snores = withSecond,
            breaths = breathSegs.map { BreathEvent(it.startMs, it.durationMs, it.snrDb) },
            pauses = pauses,
            interference = interference,
            sleepDurationMs = sleepDurationMs,
            breathDetectionRate = breathDetectionRate,
            interferenceRatio = interferenceRatio,
            respPeriodMs = respPeriodMs,
            diagnostics = diagnostics
        )
    }

    // ------------------------------------------------------------------
    // 事件峰检测
    // ------------------------------------------------------------------

    /** 一个发声事件（包络峰） */
    internal class Peak(val lo: Int, val hi: Int, val prominenceDb: Double)

    private fun findPeaks(
        frames: FrameSeries,
        env: DoubleArray,
        noise: DoubleArray,
        cfg: AlgorithmConfig
    ): List<Peak> {
        val n = frames.n
        val w = max(1, cfg.breathSearchWindowMs / cfg.hopMs)
        val out = ArrayList<Peak>()
        var lastPeak = Long.MIN_VALUE

        for (i in 0 until n) {
            if (frames.isMissing(i)) continue
            val level = env[i]
            if (level < noise[i] + cfg.breathMarginDb) continue

            // 局部极大：前后 w 帧内不能比自己高
            var isMax = true
            for (k in max(0, i - w)..min(n - 1, i + w)) {
                if (k == i || frames.isMissing(k)) continue
                if (env[k] > level) {
                    isMax = false
                    break
                }
            }
            if (!isMax) continue

            // 显著度：峰比两侧的谷高出多少
            var trough = Double.MAX_VALUE
            for (k in max(0, i - w)..min(n - 1, i + w)) {
                if (k == i || frames.isMissing(k)) continue
                if (env[k] < trough) trough = env[k]
            }
            if (trough == Double.MAX_VALUE) trough = noise[i]
            val prominence = level - trough
            if (prominence < cfg.breathProminenceDb) continue

            // 与上一个峰的最小间隔
            val t = frames.startMs(i)
            if (lastPeak != Long.MIN_VALUE && t - lastPeak < cfg.breathMinIntervalMs) continue

            // 事件范围：从峰向两侧走到跌破门限
            var lo = i
            while (lo > 0 && !frames.isMissing(lo - 1) && env[lo - 1] >= noise[lo - 1] + cfg.breathMarginDb) lo--
            var hi = i
            while (hi < n - 1 && !frames.isMissing(hi + 1) && env[hi + 1] >= noise[hi + 1] + cfg.breathMarginDb) hi++

            out.add(Peak(lo, hi, prominence))
            lastPeak = t
        }
        return out
    }

    // ------------------------------------------------------------------
    // 事件聚合
    // ------------------------------------------------------------------

    internal class Seg(
        val startMs: Long,
        val durationMs: Long,
        val snrDb: Double,
        val peakEnvDb: Double,
        val medB1b2: Double,
        val medB2tot: Double,
        val medSfm: Double,
        val medCentroid: Double,
        val medB0db: Double,
        val medB1db: Double,
        val label: String,
        /** confirmed / suspected */
        var tier: String = "confirmed",
        /** 给用户看的说明 */
        var note: String? = null
    )

    private fun buildSeg(
        frames: FrameSeries,
        env: DoubleArray,
        noise: DoubleArray,
        lo: Int,
        hi: Int,
        cfg: AlgorithmConfig
    ): Seg {
        val count = hi - lo + 1
        val b1b2s = DoubleArray(count)
        val b2tots = DoubleArray(count)
        val sfms = DoubleArray(count)
        val cents = DoubleArray(count)
        val b0s = DoubleArray(count)
        val b1s = DoubleArray(count)
        var peak = Double.MIN_VALUE
        for (k in lo..hi) {
            val j = k - lo
            b1b2s[j] = frames.b1b2(k)
            b2tots[j] = frames.b2tot(k)
            sfms[j] = frames.sfm(k)
            cents[j] = frames.centroid(k)
            b0s[j] = frames.b0db(k)
            b1s[j] = frames.b1db(k)
            if (env[k] > peak) peak = env[k]
        }
        val startMs = frames.startMs(lo)
        // 有效段：去掉末尾 100 ms 拖尾
        val endMs = frames.startMs(hi) + cfg.frameMs - 100
        val durationMs = max(0L, endMs - startMs)
        val snr = peak - noise[lo]
        return Seg(
            startMs = startMs,
            durationMs = durationMs,
            snrDb = snr,
            peakEnvDb = peak,
            medB1b2 = medianOf(b1b2s),
            medB2tot = medianOf(b2tots),
            medSfm = medianOf(sfms),
            medCentroid = medianOf(cents),
            medB0db = medianOf(b0s),
            medB1db = medianOf(b1s),
            label = ""
        )
    }

    /**
     * 事件分类结果。
     *
     * [reason] 是**淘汰原因**（中文），会进诊断统计——用户问「为什么什么都没检测到」时，
     * 这张表就是答案。
     */
    internal class Classification(
        val label: String,
        val tier: String,
        val reason: String
    )

    /**
     * 事件分类。
     *
     * 判据顺序有讲究：**先排除明确的干扰**，再判鼾声，最后才是呼吸。
     * 「呼吸」是兜底类——只要不是鼾声也不是干扰，且时长像呼吸，就当呼吸。
     */
    private fun classify(seg: Seg, cfg: AlgorithmConfig): Classification {
        // --- 明确的干扰 ---
        if (seg.medSfm >= 0.60 && seg.medCentroid >= 400.0) {
            return Classification("music", "", "背景音乐（谱形平坦且质心偏高）")
        }
        if (seg.medCentroid >= 1200.0 && seg.medB1b2 < 0.15) {
            return Classification("voice", "", "人声（质心高、低频占比低）")
        }
        if (seg.medB0db > seg.medB1db + 3.0) {
            return Classification("collision", "", "碰撞声（低频结构噪声突出）")
        }
        if (seg.medCentroid >= 700.0 && seg.medSfm >= 0.35) {
            return Classification("cough", "", "咳嗽类瞬态")
        }

        val durSnore = seg.durationMs in cfg.minSnoreMs.toLong()..cfg.maxSnoreMs.toLong()
        val durBreath = seg.durationMs in cfg.minBreathMs.toLong()..cfg.maxBreathMs.toLong()

        if (durSnore) {
            val failLowFreq = seg.medB1b2 < cfg.b1b2RatioMin
            val failHighFreq = seg.medB2tot > cfg.b2TotalRatioMax
            val failFlatness = seg.medSfm > cfg.sfmMax
            val failSnr = seg.snrDb < cfg.minSnrDb

            // 全部硬判据通过 → 确认鼾声
            if (!failLowFreq && !failHighFreq && !failFlatness && !failSnr) {
                return Classification("snore", "confirmed", "")
            }

            // 只差「低频占比」这一条 → 疑似鼾声（真机上最常失灵的一条）
            if (failLowFreq && !failHighFreq && !failFlatness && !failSnr &&
                seg.medB1b2 >= cfg.b1b2SuspectMin
            ) {
                return Classification("snore", "suspected", "低频占比偏低，标为疑似打呼")
            }

            // 其余情况：记下具体淘汰原因
            val reasons = ArrayList<String>(4)
            if (failLowFreq) reasons.add("低频占比不足")
            if (failHighFreq) reasons.add("高频占比过高")
            if (failFlatness) reasons.add("谱形太像噪声")
            if (failSnr) reasons.add("信噪比不足")
            val why = reasons.joinToString("、")
            if (durBreath) return Classification("breath", "", why)
            return Classification(
                if (seg.durationMs < cfg.minSnoreMs) "movement" else "other", "", why
            )
        }

        // --- 呼吸：兜底 ---
        if (durBreath) return Classification("breath", "", "")

        // --- 其余：非发声（翻身、碰撞余波等）---
        return Classification(
            if (seg.durationMs < cfg.minSnoreMs) "movement" else "other", "",
            "时长不在呼吸/鼾声范围"
        )
    }

    // ------------------------------------------------------------------
    // 呼吸周期
    // ------------------------------------------------------------------

    /** 两遍鲁棒中位数：先取中位数，再只保留 [0.5T,1.5T] 内的间隔重算 */
    private fun estimatePeriod(starts: List<Long>): Double {
        if (starts.size < 2) return 0.0
        val iv = ArrayList<Double>(starts.size - 1)
        for (i in 0 until starts.size - 1) iv.add((starts[i + 1] - starts[i]).toDouble())
        if (iv.isEmpty()) return 0.0
        val arr = iv.toDoubleArray()
        val t0 = medianOf(arr)
        if (t0 <= 0) return 0.0
        val keep = iv.filter { it >= 0.5 * t0 && it <= 1.5 * t0 }
        if (keep.size < 2) return t0
        return medianOf(keep.toDoubleArray())
    }

    // ------------------------------------------------------------------
    // 相位锁相 C2
    // ------------------------------------------------------------------

    internal class PhaseEval(
        val gate: String,            // "ok" | "unavailable" | "disabled"
        val targetDeg: Double,
        val errorDeg: DoubleArray,   // 与各候选段一一对应
        val concentration: Double
    )

    /**
     * 整夜统一评估相位锁相。
     *
     * 相位是**整夜统计量**，不是逐事件因果量，所以放在 finish() 里一次算完。
     * 这样每个候选段都能拿到真实的 C2 评估，不会出现「前 20 秒没模板」的空洞。
     */
    private fun evaluatePhase(
        snoreSegs: List<Seg>,
        breathSegs: List<Seg>,
        respPeriodMs: Double,
        cfg: AlgorithmConfig
    ): PhaseEval {
        if (cfg.phaseGate == PhaseGate.DISABLED) {
            return PhaseEval("disabled", 0.0, DoubleArray(snoreSegs.size), 0.0)
        }
        if (snoreSegs.size < cfg.phaseMinBreaths || respPeriodMs <= 0 || breathSegs.isEmpty()) {
            return PhaseEval("unavailable", 0.0, DoubleArray(snoreSegs.size), 0.0)
        }

        // 相位网格以**第一个呼吸事件**为原点
        val tRef = breathSegs.minOf { it.startMs }
        val angles = DoubleArray(snoreSegs.size)
        for (i in snoreSegs.indices) {
            val rel = (snoreSegs[i].startMs - tRef).toDouble() / respPeriodMs
            angles[i] = Circular.wrap01(rel) * 360.0
        }

        // 集中度 R：全部分布的相位一致性。R 太低说明相位随机 → C2 不携带信息。
        val r = Circular.resultantLength(angles)
        if (r < cfg.phaseMinConcentration) {
            return PhaseEval("unavailable", 0.0, DoubleArray(snoreSegs.size), r)
        }

        // 目标相位 = 众数 bin ±2 bin 内的圆形均值
        val bins = cfg.phaseHistogramBins
        val hist = IntArray(bins)
        for (a in angles) {
            val b = ((a / 360.0) * bins).toInt().coerceIn(0, bins - 1)
            hist[b]++
        }
        var modeBin = 0
        for (b in 1 until bins) if (hist[b] > hist[modeBin]) modeBin = b
        val sel = ArrayList<Double>()
        for (i in angles.indices) {
            val b = ((angles[i] / 360.0) * bins).toInt().coerceIn(0, bins - 1)
            var d = abs(b - modeBin)
            if (d > bins / 2) d = bins - d
            if (d <= 2) sel.add(angles[i])
        }
        val target = if (sel.isEmpty()) Circular.meanDeg(angles) else Circular.meanDeg(sel.toDoubleArray())
        return PhaseEval("ok", target, angles.map { Circular.deltaDeg(it, target) }.toDoubleArray(), r)
    }

    private fun applyPhase(segs: List<Seg>, eval: PhaseEval, cfg: AlgorithmConfig): List<SnoreEvent> {
        val out = ArrayList<SnoreEvent>(segs.size)
        for (i in segs.indices) {
            val s = segs[i]
            val gate = eval.gate
            val error = if (gate == "ok") eval.errorDeg[i] else null
            val mismatch = gate == "ok" && error != null && error > cfg.phaseToleranceDeg
            if (cfg.phaseGate == PhaseGate.REQUIRED && gate == "ok" && mismatch) {
                // 严格要求下，相位不符的段不算鼾声
                continue
            }
            out.add(
                SnoreEvent(
                    startMs = s.startMs,
                    durationMs = s.durationMs,
                    snrDb = s.snrDb,
                    level = 0,
                    levelConfidence = "",
                    phaseMismatch = mismatch,
                    phaseGate = gate,
                    phaseErrorDeg = error,
                    secondSnoarer = false,
                    b1b2Ratio = s.medB1b2,
                    centroidHz = s.medCentroid,
                    tier = s.tier,
                    note = s.note
                )
            )
        }
        return out
    }

    // ------------------------------------------------------------------
    // 干扰 / 睡眠时长 / 中断 / 第二声源
    // ------------------------------------------------------------------

    private fun buildInterference(segs: List<Seg>): List<InterferenceEvent> {
        if (segs.isEmpty()) return emptyList()
        val sorted = segs.sortedBy { it.startMs }
        val out = ArrayList<InterferenceEvent>()
        var cur = sorted[0]
        for (s in sorted.drop(1)) {
            // 间隔很短且标签相同 → 合并
            if (s.startMs - (cur.startMs + cur.durationMs) < 500 && s.label == cur.label) {
                val newEnd = max(cur.startMs + cur.durationMs, s.startMs + s.durationMs)
                cur = Seg(
                    cur.startMs, newEnd - cur.startMs, max(cur.snrDb, s.snrDb),
                    max(cur.peakEnvDb, s.peakEnvDb), cur.medB1b2, cur.medB2tot, cur.medSfm,
                    cur.medCentroid, cur.medB0db, cur.medB1db, cur.label
                )
            } else {
                out.add(InterferenceEvent(cur.startMs, cur.durationMs, cur.label))
                cur = s
            }
        }
        out.add(InterferenceEvent(cur.startMs, cur.durationMs, cur.label))
        return out
    }

    /** 睡眠时长 = 呼吸事件 ∪ 鼾声段 的活动区间跨度 */
    private fun computeSleepDuration(breaths: List<Seg>, snores: List<SnoreEvent>): Long {
        val all = ArrayList<Long>()
        for (b in breaths) {
            all.add(b.startMs)
            all.add(b.startMs + b.durationMs)
        }
        for (s in snores) {
            all.add(s.startMs)
            all.add(s.startMs + s.durationMs)
        }
        if (all.isEmpty()) return 0L
        return all.max() - all.min()
    }

    /**
     * 呼吸中断。
     *
     * 相对判据：gap > pauseK × 夜内中位呼吸间隔，且 > pauseMinMs 绝对下限。
     * 绝对 10 s 阈值会把「手机离得远」误读成「呼吸停了」。
     *
     * 另外：gap 里若出现鼾声或干扰，说明呼吸只是被盖住了，不是真停了。
     */
    private fun detectPauses(
        breaths: List<Seg>,
        snores: List<SnoreEvent>,
        interference: List<Seg>,
        frames: FrameSeries,
        respPeriodMs: Double,
        cfg: AlgorithmConfig
    ): List<PauseEvent> {
        if (breaths.size < 2 || respPeriodMs <= 0) return emptyList()
        val sorted = breaths.sortedBy { it.startMs }
        val minGap = max(cfg.pauseMinMs.toDouble(), cfg.pauseK * respPeriodMs)
        val out = ArrayList<PauseEvent>()

        for (i in 0 until sorted.size - 1) {
            val a = sorted[i]
            val b = sorted[i + 1]
            val gapStart = a.startMs + a.durationMs
            val gapEnd = b.startMs
            val gap = (gapEnd - gapStart).toDouble()
            if (gap < minGap) continue

            // gap 区间内不能有鼾声（有鼾声 = 呼吸被盖住，不是停了）
            val coveredBySnore = snores.any { it.startMs < gapEnd && it.startMs + it.durationMs > gapStart }
            if (coveredBySnore) continue
            // 也不能有干扰（电视/说话 = 环境太吵，不是呼吸停了）
            val coveredByInter = interference.any { it.startMs < gapEnd && it.startMs + it.durationMs > gapStart }
            if (coveredByInter) continue
            // 也不能有采集缺失
            if (hasMissingIn(frames, gapStart, gapEnd)) continue

            val isLong = gap >= cfg.longPauseMs
            out.add(PauseEvent(gapStart, gap.toLong(), isLong, gap / respPeriodMs))
        }
        return out
    }

    private fun hasMissingIn(frames: FrameSeries, fromMs: Long, toMs: Long): Boolean {
        for (i in 0 until frames.n) {
            val t = frames.startMs(i)
            if (t >= fromMs && t < toMs && frames.isMissing(i)) return true
        }
        return false
    }

    /**
     * 近场第二声源（同睡伴侣打呼）。
     *
     * 两段挨得很近、谱型差异明显 → 是两个独立声源，不是同一次鼾声的延续。
     * 归给 SNR 更高的那个，另一个标 secondSnoarer。
     */
    private fun markSecondSnoarer(snores: List<SnoreEvent>): List<SnoreEvent> {
        if (snores.size < 2) return snores
        val out = snores.toMutableList()
        for (i in out.indices) {
            for (j in out.indices) {
                if (i == j) continue
                val a = out[i]
                val b = out[j]
                if (a.secondSnoarer) continue
                val gap = b.startMs - (a.startMs + a.durationMs)
                if (gap < 0 || gap > 2000) continue
                if (abs(a.b1b2Ratio - b.b1b2Ratio) <= 0.15) continue
                // SNR 低的那个标为第二声源
                if (a.snrDb < b.snrDb) {
                    out[i] = copyWithSecond(a, true)
                } else {
                    out[j] = copyWithSecond(b, true)
                }
            }
        }
        return out
    }

    private fun copyWithSecond(e: SnoreEvent, flag: Boolean): SnoreEvent = SnoreEvent(
        startMs = e.startMs,
        durationMs = e.durationMs,
        snrDb = e.snrDb,
        level = e.level,
        levelConfidence = e.levelConfidence,
        phaseMismatch = e.phaseMismatch,
        phaseGate = e.phaseGate,
        phaseErrorDeg = e.phaseErrorDeg,
        secondSnoarer = flag,
        b1b2Ratio = e.b1b2Ratio,
        centroidHz = e.centroidHz,
        tier = e.tier,
        note = e.note
    )
}
