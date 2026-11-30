package org.sleeptone.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 迭代式 radix-2 FFT。输入实数，输出幅度谱（长度 n/2 + 1）。 */
object Fft {
    fun magnitude(signal: FloatArray): FloatArray {
        val n = signal.size
        require(n > 0 && (n and (n - 1)) == 0) { "FFT size must be a power of two, got $n" }
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        for (i in 0 until n) re[i] = signal[i].toDouble()

        // 位反转置换
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val t = re[i]; re[i] = re[j]; re[j] = t
            }
        }

        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wRe = cos(ang)
            val wIm = sin(ang)
            val half = len / 2
            var i = 0
            while (i < n) {
                var curRe = 1.0
                var curIm = 0.0
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * curRe - im[i + k + half] * curIm
                    val vIm = re[i + k + half] * curIm + im[i + k + half] * curRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextRe = curRe * wRe - curIm * wIm
                    curIm = curRe * wIm + curIm * wRe
                    curRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }

        val out = FloatArray(n / 2 + 1)
        for (i in out.indices) out[i] = sqrt(re[i] * re[i] + im[i] * im[i]).toFloat()
        return out
    }
}

/** 窗函数 */
object Windows {
    fun hann(n: Int): FloatArray {
        val w = FloatArray(n)
        if (n == 1) { w[0] = 1f; return w }
        for (i in 0 until n) {
            w[i] = (0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))).toFloat()
        }
        return w
    }

    fun blackman(n: Int): FloatArray {
        val w = FloatArray(n)
        if (n == 1) { w[0] = 1f; return w }
        for (i in 0 until n) {
            val x = 2.0 * PI * i / (n - 1)
            w[i] = (0.42 - 0.5 * cos(x) + 0.08 * cos(2 * x)).toFloat()
        }
        return w
    }
}

/**
 * 流式重采样器：FIR 低通（抗混叠）+ Catmull-Rom 三次插值。
 *
 * 设计要点：
 * - 低通截止取目标奈奎斯特频率的 0.9 倍，留出过渡带
 * - 归一化到输入采样率的 fc = 0.45 * outputRate / inputRate
 * - FIR 长度 63 taps，Blackman 窗，DC 增益归一
 * - 支持任意分块输入（App 的 AudioRecord 每次读的块大小不固定）
 *
 * **分块无关性**：这是 KR10「流式 == 离线」的硬要求。
 * FIR 保留跨块的历史样本，插值位置是全局递增的，
 * 因此「一次喂 8 小时」与「每 4096 样本喂一次」产出的样本流逐位相同。
 */
class StreamingResampler(
    private val inputRate: Int,
    private val outputRate: Int
) {
    private val taps: FloatArray
    private val ratio: Double
    private val center: Int
    private val passthrough: Boolean

    /** 待滤波输入：保存全局下标 [pendingStart, totalReceived) 的样本 */
    private var pending = FloatArray(0)
    /** pending[0] 对应的全局输入下标 */
    private var pendingStart = 0L
    /** 已收到的输入样本总数 */
    private var totalReceived = 0L
    /** 下一个待产出的滤波输出下标（全局） */
    private var emitted = 0L
    /** 滤波后尚未消费的样本 */
    private var filtered = FloatArray(0)
    /** 在 [filtered] 中的全局读取位置（相对 filtered 起点） */
    private var readPos = 0.0

    init {
        require(inputRate > 0 && outputRate > 0) { "invalid rates" }
        passthrough = inputRate == outputRate
        val fc = min(0.5, 0.45 * outputRate / inputRate)
        val n = 63
        center = n / 2
        val blackman = Windows.blackman(n)
        taps = FloatArray(n)
        var sum = 0.0
        for (i in 0 until n) {
            val m = i - center
            val sinc = if (m == 0) 1.0 else sin(PI * fc * m) / (PI * fc * m)
            val h = 2.0 * fc * sinc * blackman[i]
            taps[i] = h.toFloat()
            sum += h
        }
        // 归一到 DC 增益 1
        if (sum != 0.0) {
            for (i in taps.indices) taps[i] = (taps[i] / sum).toFloat()
        }
        ratio = inputRate.toDouble() / outputRate.toDouble()
    }

    /** 推入任意长度的输入样本，返回重采样后的样本。 */
    fun push(input: FloatArray): FloatArray {
        if (input.isEmpty()) return FloatArray(0)
        if (passthrough) return input.copyOf()

        // --- 1. 追加输入 ---
        val merged = FloatArray(pending.size + input.size)
        pending.copyInto(merged, 0, 0, pending.size)
        input.copyInto(merged, pending.size, 0, input.size)
        pending = merged
        totalReceived += input.size

        // --- 2. FIR 滤波 ---
        // 输出下标 g 需要输入 x[g-center .. g+center]，因此必须等到 center 个
        // 前瞻样本到齐才能算。
        //
        // 早期版本在块尾直接把「还没到的未来样本」当成 0，于是块边界附近的
        // 滤波结果与整块喂入不同 —— 分块无关性被破坏，KR10 失守。
        val produced = FloatArray(input.size + 8)
        var nOut = 0
        while (nOut < produced.size && emitted + center < totalReceived) {
            val base = (emitted + center - pendingStart).toInt()
            var acc = 0.0
            for (k in taps.indices) {
                val idx = base - k
                if (idx >= 0 && idx < pending.size) acc += taps[k] * pending[idx]
            }
            produced[nOut++] = acc.toFloat()
            emitted++
        }

        // --- 3. 拼接到滤波输出缓冲 ---
        val newFiltered = FloatArray(filtered.size + nOut)
        filtered.copyInto(newFiltered, 0, 0, filtered.size)
        produced.copyInto(newFiltered, filtered.size, 0, nOut)
        filtered = newFiltered

        // --- 4. Catmull-Rom 插值 ---
        val out = ArrayList<Float>(1024)
        while (readPos + 3.0 < filtered.size) {
            out.add(interpolate(readPos))
            readPos += ratio
        }

        // --- 5. 丢弃已消费的滤波输出 ---
        val drop = floor(readPos).toInt().coerceAtLeast(0)
        if (drop > 0) {
            val remaining = filtered.size - drop
            val trimmed = FloatArray(remaining)
            filtered.copyInto(trimmed, 0, drop, filtered.size)
            filtered = trimmed
            readPos -= drop
        }

        // --- 6. 收缩 pending（只保留滤波还需要的历史）---
        val keepFrom = emitted - center
        if (keepFrom > pendingStart) {
            val off = (keepFrom - pendingStart).toInt()
            val remaining = pending.size - off
            val trimmed = FloatArray(remaining)
            pending.copyInto(trimmed, 0, off, pending.size)
            pending = trimmed
            pendingStart = keepFrom
        }

        val result = FloatArray(out.size)
        for (i in out.indices) result[i] = out[i]
        return result
    }

    private fun interpolate(pos: Double): Float {
        val i = floor(pos).toInt()
        val f = pos - i
        val p0 = filtered[i]
        val p1 = filtered[i + 1]
        val p2 = filtered[i + 2]
        val p3 = filtered[i + 3]
        // Catmull-Rom
        val a = 2 * p0
        val b = p2 - p0
        val c = 2 * p0 - 5 * p1 + 4 * p2 - p3
        val d = -p0 + 3 * p1 - 3 * p2 + p3
        return 0.5f * ((a + b * f + c * f * f + d * f * f * f).toFloat())
    }
}
