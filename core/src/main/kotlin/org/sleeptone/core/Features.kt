package org.sleeptone.core

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 单帧（默认 320 ms）的声学特征。
 *
 * 频带划分（见 spec-core §1.2）：
 * - B0 20–50 Hz     结构/碰撞噪声
 * - B1 50–200 Hz    鼾声基频与软腭共振
 * - B2 200–1800 Hz  谐波带 + 气流摩擦
 * - B3 1800–4000 Hz 高频摩擦/喘鸣
 * - B4 4000–6400 Hz 噪声参考
 */
class FrameFeatures(
    val startMs: Long,
    /** 帧 RMS 电平（dBFS），由未加窗样本计算 */
    val rmsDb: Double,
    /** 各频带能量（dB，相对该帧总能量） */
    val bandDb: DoubleArray,
    /** B1 / (B1 + B2) —— 区分鼻/口腔型鼾声与人声 */
    val b1b2Ratio: Double,
    /** B2 / (B0+B1+B2+B3) —— 分母定义域固定为 B0–B3 */
    val b2TotalRatio: Double,
    /** 谱平坦度（几何均值/算术均值），0=纯音，1=白噪 */
    val sfm: Double,
    /** 功率加权谱质心（Hz） */
    val centroidHz: Double,
    /** 过零率 */
    val zcr: Double,
    /** 谱通量 */
    val flux: Double,
    /** 谱峰频率（Hz） */
    val peakHz: Double
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FrameFeatures) return false
        return startMs == other.startMs &&
            rmsDb == other.rmsDb &&
            bandDb.contentEquals(other.bandDb) &&
            b1b2Ratio == other.b1b2Ratio &&
            b2TotalRatio == other.b2TotalRatio &&
            sfm == other.sfm &&
            centroidHz == other.centroidHz &&
            zcr == other.zcr &&
            flux == other.flux &&
            peakHz == other.peakHz
    }

    override fun hashCode(): Int {
        var h = startMs.hashCode()
        h = 31 * h + rmsDb.hashCode()
        h = 31 * h + bandDb.contentHashCode()
        h = 31 * h + b1b2Ratio.hashCode()
        h = 31 * h + b2TotalRatio.hashCode()
        h = 31 * h + sfm.hashCode()
        h = 31 * h + centroidHz.hashCode()
        h = 31 * h + zcr.hashCode()
        h = 31 * h + flux.hashCode()
        h = 31 * h + peakHz.hashCode()
        return h
    }

    override fun toString(): String =
        "FrameFeatures(t=${startMs}ms rms=${fmt(rmsDb)}dB b1b2=${fmt(b1b2Ratio)} " +
            "b2tot=${fmt(b2TotalRatio)} sfm=${fmt(sfm)} centroid=${fmt(centroidHz)}Hz)"
}

/**
 * 帧特征提取器。
 *
 * **分块无关性**：内部维护样本缓冲，只有凑满一帧才出特征，且始终按固定 hop 步进。
 * 因此「一次喂 8 小时」与「每 4096 样本喂一次」产出的帧序列逐位相同 —— 这是
 * KR10「流式 == 离线」的硬要求（spec-core §9.2）。
 */
class FrameExtractor(
    private val sampleRate: Int,
    private val frameSize: Int,
    private val hop: Int
) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(frameSize > 0 && (frameSize and (frameSize - 1)) == 0) {
            "frameSize must be a power of two, got $frameSize"
        }
        require(hop in 1..frameSize) { "hop must be in 1..frameSize, got $hop" }
    }

    private val window = Windows.hann(frameSize)
    private val nBins = frameSize / 2 + 1

    /** 各频带的 bin 区间（左闭右开） */
    private val bandRanges: List<IntRange> = buildBandRanges()

    private var buffer = FloatArray(frameSize * 4)
    private var bufferLen = 0
    /** 已消费的样本总数 → 下一帧的起始样本下标 */
    private var consumedSamples = 0L
    private var prevMag: FloatArray? = null
    private val frameSamples = FloatArray(frameSize)
    private val windowed = FloatArray(frameSize)

    /** 累计产出的帧数 */
    var frameCount: Long = 0L
        private set

    private fun buildBandRanges(): List<IntRange> {
        fun bin(f: Double): Int = (f * frameSize / sampleRate).roundToInt()
        val edges = doubleArrayOf(20.0, 50.0, 200.0, 1800.0, 4000.0, 6400.0)
        val out = ArrayList<IntRange>(5)
        for (i in 0 until 5) {
            val lo = bin(edges[i]).coerceIn(0, nBins)
            val hi = bin(edges[i + 1]).coerceIn(0, nBins)
            out.add(lo until max(hi, lo + 1))
        }
        return out
    }

    /** 推入任意长度样本，返回本次凑齐的帧特征。 */
    fun push(chunk: FloatArray): List<FrameFeatures> {
        if (chunk.isEmpty()) return emptyList()
        ensureCapacity(bufferLen + chunk.size)
        chunk.copyInto(buffer, bufferLen, 0, chunk.size)
        bufferLen += chunk.size

        val out = ArrayList<FrameFeatures>()
        while (bufferLen >= frameSize) {
            out.add(extractFrame())
            // 前进 hop 个样本（保留重叠）
            bufferLen -= hop
            consumedSamples += hop
            if (bufferLen > 0) {
                buffer.copyInto(buffer, 0, hop, hop + bufferLen)
            }
        }
        return out
    }

    private fun ensureCapacity(need: Int) {
        if (need <= buffer.size) return
        var cap = buffer.size
        while (cap < need) cap *= 2
        val nb = FloatArray(cap)
        buffer.copyInto(nb, 0, 0, bufferLen)
        buffer = nb
    }

    private fun extractFrame(): FrameFeatures {
        buffer.copyInto(frameSamples, 0, 0, frameSize)

        // 1) RMS（未加窗）
        var sumSq = 0.0
        for (i in 0 until frameSize) {
            val v = frameSamples[i].toDouble()
            sumSq += v * v
        }
        val rms = sqrt(sumSq / frameSize)
        val rmsDb = 20.0 * log10(max(rms, 1e-7))

        // 2) 加窗后做 FFT
        for (i in 0 until frameSize) {
            windowed[i] = frameSamples[i] * window[i]
        }
        val mag = Fft.magnitude(windowed)
        val prev = prevMag
        prevMag = mag

        // 3) 频带能量
        val bandPower = DoubleArray(5)
        for (b in 0 until 5) {
            var p = 0.0
            val r = bandRanges[b]
            for (i in r) {
                val m = mag[i].toDouble()
                p += m * m
            }
            bandPower[b] = p
        }
        var total = 0.0
        for (b in 0 until 4) total += bandPower[b]   // B0..B3

        val b1 = bandPower[1]
        val b2 = bandPower[2]
        val b1b2Denom = b1 + b2
        val b1b2Ratio = if (b1b2Denom > 1e-12) b1 / b1b2Denom else 0.0
        val b2TotalRatio = if (total > 1e-12) b2 / total else 0.0

        val bandDb = DoubleArray(5) { b ->
            val denom = max(total, 1e-12)
            10.0 * log10(max(bandPower[b] / denom, 1e-12))
        }

        // 4) 谱平坦度（功率谱，几何均值/算术均值）
        var logSum = 0.0
        var arithSum = 0.0
        var count = 0
        for (i in 1 until nBins) {
            val p = mag[i].toDouble()
            val pw = p * p
            if (pw > 1e-20) {
                logSum += log10(pw)
                arithSum += pw
                count++
            }
        }
        val sfm = if (count > 0 && arithSum > 0.0) {
            val gm = 10.0.pow(logSum / count)
            (gm / (arithSum / count)).coerceIn(0.0, 1.0)
        } else 0.0

        // 5) 功率加权谱质心 + 谱峰
        var num = 0.0
        var den = 0.0
        var peakIdx = 1
        var peakVal = -1.0
        val binWidth = sampleRate.toDouble() / frameSize
        for (i in 1 until nBins) {
            val m = mag[i].toDouble()
            val p = m * m
            val f = i * binWidth
            num += f * p
            den += p
            if (m > peakVal) {
                peakVal = m
                peakIdx = i
            }
        }
        val centroidHz = if (den > 1e-12) num / den else 0.0
        val peakHz = peakIdx * binWidth

        // 6) 谱通量
        var flux = 0.0
        if (prev != null) {
            for (i in 1 until nBins) {
                val d = mag[i] - prev[i]
                if (d > 0.0) flux += d
            }
        }

        // 7) 过零率
        var zc = 0
        for (i in 1 until frameSize) {
            val a = frameSamples[i - 1]
            val b = frameSamples[i]
            if ((a >= 0f) != (b >= 0f)) zc++
        }
        val zcr = zc.toDouble() / frameSize

        val startMs = consumedSamples * 1000L / sampleRate
        frameCount++
        return FrameFeatures(
            startMs = startMs,
            rmsDb = rmsDb,
            bandDb = bandDb,
            b1b2Ratio = b1b2Ratio,
            b2TotalRatio = b2TotalRatio,
            sfm = sfm,
            centroidHz = centroidHz,
            zcr = zcr,
            flux = flux,
            peakHz = peakHz
        )
    }

    /** 已消费的样本数（用于对齐时间轴） */
    fun consumedSamples(): Long = consumedSamples

    /** 缓冲中尚未成帧的样本数 */
    fun pendingSamples(): Int = bufferLen

    /** 样本数 → 毫秒 */
    fun msOf(samples: Long): Long = samples * 1000L / sampleRate

    companion object {
        /** 帧结束时刻（毫秒）= 起始 + 帧长 */
        fun frameEndMs(f: FrameFeatures, frameSize: Int, sampleRate: Int): Long =
            f.startMs + frameSize * 1000L / sampleRate
    }
}
