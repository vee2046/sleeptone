package org.sleeptone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 核心算法测试。
 *
 * 用合成信号做「闭环」验证：
 * - 鼾声 = 110 Hz 谐波栈 + 快包络
 * - 呼吸 = 200–800 Hz 多正弦叠加 + 慢包络
 * - 底噪 = −50 dBFS 白噪
 *
 * 另外两条是结构性断言：
 * - BI 公式能复现文档里的示例（BI=80）
 * - 流式分块与整块结果**完全一致**（KR10 硬门禁）
 */
class CoreTest {

    // ------------------------------------------------------------------
    // 合成信号
    // ------------------------------------------------------------------

    private class Spec(
        val durationS: Double,
        val sampleRate: Int,
        val breathStarts: List<Double>,
        val snoreStarts: List<Double>,
        val eventLenS: Double,
        val noiseAmp: Double = 0.00316,   // −50 dBFS
        val breathAmp: Double = 0.05,     // ≈ −37 dBFS rms
        val snoreAmp: Double = 0.25,      // ≈ −22 dBFS rms
        val seed: Int = 20261129
    )

    private fun synth(spec: Spec): FloatArray {
        val n = (spec.durationS * spec.sampleRate).toInt()
        val out = FloatArray(n)
        val rnd = Random(spec.seed)

        // 底噪
        for (i in 0 until n) out[i] = ((rnd.nextDouble() * 2.0) - 1.0).toFloat() * spec.noiseAmp.toFloat()

        // 呼吸：200–800 Hz 的多正弦叠加（谱上近似带限噪声）
        val breathFreqs = DoubleArray(60) { 200.0 + rnd.nextDouble() * 600.0 }
        val breathPhases = DoubleArray(60) { rnd.nextDouble() * 2 * PI }
        val breathAmpEach = spec.breathAmp / kotlin.math.sqrt(60.0)

        // 鼾声：110 Hz 谐波栈（幅度 1/h），谐波落在 B1/B2
        val f0 = 110.0
        val harmonics = 12
        val harmAmp = DoubleArray(harmonics) { 1.0 / (it + 1) }
        val harmSum = harmAmp.sum()
        val snoreAmpEach = spec.snoreAmp / harmSum

        for (b in spec.breathStarts) {
            addBreath(out, spec.sampleRate, b, spec.eventLenS, breathFreqs, breathPhases, breathAmpEach)
        }
        for (s in spec.snoreStarts) {
            addSnore(out, spec.sampleRate, s, spec.eventLenS, f0, harmonics, harmAmp, snoreAmpEach)
        }
        return out
    }

    private fun addBreath(
        out: FloatArray,
        sr: Int,
        startS: Double,
        lenS: Double,
        freqs: DoubleArray,
        phases: DoubleArray,
        amp: Double
    ) {
        val start = (startS * sr).toInt()
        val len = (lenS * sr).toInt()
        for (i in 0 until len) {
            val idx = start + i
            if (idx >= out.size) break
            val t = i.toDouble() / sr
            // 升余弦包络：缓慢起落
            val env = 0.5 * (1.0 - cos(2 * PI * i / len))
            var v = 0.0
            for (k in freqs.indices) {
                v += amp * sin(2 * PI * freqs[k] * t + phases[k])
            }
            out[idx] += (v * env).toFloat()
        }
    }

    private fun addSnore(
        out: FloatArray,
        sr: Int,
        startS: Double,
        lenS: Double,
        f0: Double,
        harmonics: Int,
        harmAmp: DoubleArray,
        amp: Double
    ) {
        val start = (startS * sr).toInt()
        val len = (lenS * sr).toInt()
        for (i in 0 until len) {
            val idx = start + i
            if (idx >= out.size) break
            val t = i.toDouble() / sr
            // 快包络：鼾声起落比呼吸快
            val env = 0.5 * (1.0 - cos(2 * PI * i / len))
            var v = 0.0
            for (h in 0 until harmonics) {
                v += amp * harmAmp[h] * sin(2 * PI * f0 * (h + 1) * t)
            }
            out[idx] += (v * env).toFloat()
        }
    }

    /** 64 秒：呼吸每 4 秒一次（2,6,…,58），鼾声每 12 秒一次（4,16,28,40,52） */
    private fun defaultSpec(sampleRate: Int = 12800): Spec {
        val breaths = (0..14).map { 2.0 + 4.0 * it }
        val snores = (0..4).map { 4.0 + 12.0 * it }
        return Spec(durationS = 64.0, sampleRate = sampleRate, breathStarts = breaths, snoreStarts = snores, eventLenS = 1.2)
    }

    private fun relaxedConfig(): AlgorithmConfig = AlgorithmConfig().copy(
        qualityMinSleepMs = 10_000,
        qualityMinCompleteness = 0.0,
        qualityMinBreathRate = 0.0
    )

    // ------------------------------------------------------------------
    // 1. WAV 解析往返
    // ------------------------------------------------------------------

    @Test
    fun wavRoundTrip() {
        val sr = 16000
        val samples = FloatArray(8000) { (it % 100) / 100.0f - 0.5f }
        val bytes = encodeWav(samples, sr)
        val audio = Wav.parse(bytes)
        assertEquals(sr, audio.sampleRate)
        assertEquals(1, audio.channels)
        assertEquals(16, audio.bitsPerSample)
        assertEquals(samples.size, audio.samples.size)
        // 16 bit 量化误差 ≤ 2 LSB（编码用 32767 系数、解码用 32768 系数，合计约 1.5 LSB）
        for (i in samples.indices) {
            assertTrue("第 $i 个样本误差过大", kotlin.math.abs(samples[i] - audio.samples[i]) < 2.0 / 32768.0)
        }
        assertEquals(500L, audio.durationMs)
    }

    private fun encodeWav(samples: FloatArray, sampleRate: Int): ByteArray {
        val dataSize = samples.size * 2
        val out = ByteArray(44 + dataSize)
        fun str(off: Int, s: String) { for (i in s.indices) out[off + i] = s[i].toByte() }
        fun le32(off: Int, v: Int) {
            out[off] = (v and 0xFF).toByte()
            out[off + 1] = ((v shr 8) and 0xFF).toByte()
            out[off + 2] = ((v shr 16) and 0xFF).toByte()
            out[off + 3] = ((v shr 24) and 0xFF).toByte()
        }
        fun le16(off: Int, v: Int) {
            out[off] = (v and 0xFF).toByte()
            out[off + 1] = ((v shr 8) and 0xFF).toByte()
        }
        str(0, "RIFF"); le32(4, 36 + dataSize); str(8, "WAVE")
        str(12, "fmt "); le32(16, 16); le16(20, 1); le16(22, 1)
        le32(24, sampleRate); le32(28, sampleRate * 2); le16(32, 2); le16(34, 16)
        str(36, "data"); le32(40, dataSize)
        for (i in samples.indices) {
            val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt()
            le16(44 + i * 2, if (v < 0) v + 0x10000 else v)
        }
        return out
    }

    // ------------------------------------------------------------------
    // 2. 合成信号能被检出
    // ------------------------------------------------------------------

    @Test
    fun detectsSyntheticBreathsAndSnores() {
        val spec = defaultSpec()
        val audio = synth(spec)
        val stream = SleepToneStream(spec.sampleRate, relaxedConfig())
        stream.push(audio)
        val report = stream.finish()

        assertEquals("鼾声次数", 5, report.snores.size)
        assertEquals("呼吸次数", 15, report.breaths.size)
        assertTrue("干扰事件不应多于 1 个，实际 ${report.interference.size}", report.interference.size <= 1)
        assertTrue("睡眠时长应覆盖大部分录音", report.sleepDurationMs > 50_000)

        // 鼾声 SNR 应显著高于底噪
        val snr = report.snores.map { it.snrDb }
        assertTrue("鼾声 SNR 应 > 8 dB，实际 $snr", snr.all { it > 8.0 })
        // 鼾声的低频占比应明显高于呼吸（谱型判据 C1 的意义）
        assertTrue("鼾声 b1b2Ratio 应 ≥ 0.2", report.snores.all { it.b1b2Ratio >= 0.2 })
    }

    // ------------------------------------------------------------------
    // 3. BI 公式复现文档示例
    // ------------------------------------------------------------------

    @Test
    fun biFormulaMatchesDocumentedExample() {
        // 文档示例：8 小时、47 次鼾声（每次 1.6 s）、SNR 中位数 16 dB、3 次中断 → BI = 80
        val snores = (0 until 47).map {
            SnoreEvent(
                startMs = it * 600_000L,
                durationMs = 1600L,
                snrDb = 16.0,
                level = 2,
                levelConfidence = "normal",
                phaseMismatch = false,
                phaseGate = "unavailable",
                phaseErrorDeg = null,
                secondSnoarer = false,
                b1b2Ratio = 0.5,
                centroidHz = 220.0
            )
        }
        val pauses = (0 until 3).map {
            PauseEvent(startMs = it * 9_000_000L, durationMs = 11_000L, isLong = false, kMultiple = 2.6)
        }
        val cfg = AlgorithmConfig()
        val level = Metrics.assignLevels(snores, cfg)
        val (metrics, quality) = Metrics.compute(
            snores = snores,
            pauses = pauses,
            durationMs = 8 * 3_600_000L,
            sleepDurationMs = 8 * 3_600_000L,
            completeness = 1.0,
            breathDetectionRate = 0.9,
            interferenceRatio = 0.0,
            longestGapMs = 0L,
            gaps = emptyList(),
            level = level,
            cfg = cfg
        )
        assertNull("质量门限应通过", quality.blockedReason)
        assertEquals(80, metrics.bi)
        assertEquals("良好", metrics.biLevel)
        assertEquals(0.804, metrics.f1, 0.001)
        assertEquals(0.990, metrics.f2, 0.001)
        assertEquals(0.360, metrics.f3, 0.001)
        assertEquals(0.925, metrics.f4, 0.001)
    }

    @Test
    fun qualityGateBlocksScore() {
        val cfg = AlgorithmConfig()
        val snores = (0 until 47).map {
            SnoreEvent(it * 600_000L, 1600L, 16.0, 2, "normal", false, "unavailable", null, false, 0.5, 220.0)
        }
        val level = Metrics.assignLevels(snores, cfg)
        val (metrics, quality) = Metrics.compute(
            snores = snores,
            pauses = emptyList(),
            durationMs = 8 * 3_600_000L,
            sleepDurationMs = 8 * 3_600_000L,
            completeness = 0.3,                 // 完整度不足
            breathDetectionRate = 0.9,
            interferenceRatio = 0.0,
            longestGapMs = 0L,
            gaps = emptyList(),
            level = level,
            cfg = cfg
        )
        assertNotNull("完整度不足时应拦下", quality.blockedReason)
        assertNull("质量不足时不得给出分数", metrics.bi)
        assertNull(metrics.biLevel)
    }

    // ------------------------------------------------------------------
    // 4. 流式 == 整块（KR10 硬门禁）
    // ------------------------------------------------------------------

    @Test
    fun streamingChunksEqualWholeBuffer() {
        val spec = defaultSpec()
        val audio = synth(spec)
        val cfg = relaxedConfig()

        val whole = SleepToneStream(spec.sampleRate, cfg)
        whole.push(audio)
        val r1 = whole.finish()

        val chunked = SleepToneStream(spec.sampleRate, cfg)
        var i = 0
        val chunk = 1000
        while (i < audio.size) {
            val end = minOf(i + chunk, audio.size)
            chunked.push(audio.copyOfRange(i, end))
            i = end
        }
        val r2 = chunked.finish()

        assertEquals("事件序列必须逐项相同", r1.toJson(), r2.toJson())
    }

    @Test
    fun streamingChunksEqualWholeBufferAfterResampling() {
        // 输入采样率 ≠ 目标采样率：走重采样器，验证重采样器本身也是分块无关的
        val spec = defaultSpec(sampleRate = 44100)
        val audio = synth(spec)
        val cfg = relaxedConfig()

        val whole = SleepToneStream(spec.sampleRate, cfg)
        whole.push(audio)
        val r1 = whole.finish()

        val chunked = SleepToneStream(spec.sampleRate, cfg)
        var i = 0
        while (i < audio.size) {
            val end = minOf(i + 4096, audio.size)
            chunked.push(audio.copyOfRange(i, end))
            i = end
        }
        val r2 = chunked.finish()

        assertEquals("重采样路径下也必须逐项相同", r1.toJson(), r2.toJson())
        assertTrue("重采样后仍应检出鼾声", r1.snores.size >= 3)
    }

    // ------------------------------------------------------------------
    // 5. 采集失效 ≠ 安静
    // ------------------------------------------------------------------

    @Test
    fun silentSegmentIsTreatedAsMissingNotQuiet() {
        // 一段 40 秒的呼吸 + 10 秒全零 + 20 秒呼吸
        val sr = 12800
        val spec = Spec(
            durationS = 70.0,
            sampleRate = sr,
            breathStarts = (0..6).map { 2.0 + 4.0 * it },
            snoreStarts = listOf(30.0),
            eventLenS = 1.2
        )
        val audio = synth(spec)
        // 把 40–50 s 整段抹成 0（模拟 iOS 全零缓冲）
        for (i in (40 * sr) until (50 * sr)) audio[i] = 0f

        val stream = SleepToneStream(sr, relaxedConfig())
        stream.push(audio)
        val report = stream.finish()

        assertTrue("应记录到采集失效区间", report.qualityGaps.any { it.reason == "zero_buffer" })
        assertEquals("采集失效不得被算成呼吸中断", 0, report.pauses.size)
    }

    // ------------------------------------------------------------------
    // 6. 事实层永远有结论（用户反馈的核心问题）
    // ------------------------------------------------------------------

    /**
     * 短时记录（不足 2 小时）也必须给出事件，而不是只丢一句「时长不足」。
     *
     * 用户原话：「只要开始，就要执行检测，不管时间长短都应该有数据，
     * 至少要有打呼噜声音的判断吧？比如几点分几秒有呼噜声之类的。」
     */
    @Test
    fun shortRecordingStillReportsEvents() {
        val spec = defaultSpec()
        val audio = synth(spec)
        // 默认配置：2 小时以下不给整夜分，但**事实层必须照常给出**
        val stream = SleepToneStream(spec.sampleRate, AlgorithmConfig())
        stream.push(audio)
        val report = stream.finish()

        assertEquals("短时记录也必须列出打呼事件", 5, report.snores.size)
        assertTrue("事件必须带时间点", report.snores.all { it.startMs >= 0 })
        assertEquals("insufficient 档位", "insufficient", report.quality.tier)
        assertNotNull("必须说明为什么没给分", report.quality.blockedReason)
        assertNotNull("必须给出下一步说明", report.quality.note)
        // 事实层一个都不能少
        assertEquals("呼吸事件也必须列出", 15, report.breaths.size)
        assertTrue("诊断信息必须存在", report.diagnostics != null)
        assertTrue("诊断信息必须有帧数", report.diagnostics!!.framesTotal > 0)
    }

    /**
     * 录够 10 分钟（短时档）要给分数，但必须注明「只反映这一段」。
     */
    @Test
    fun shortTierGivesScoreWithCaveat() {
        val spec = defaultSpec()
        val audio = synth(spec)
        val cfg = AlgorithmConfig().copy(
            qualityMinSleepMs = 60 * 60 * 1000L,   // 整夜档要求 1 小时（这段只有 64 秒）
            qualityShortSleepMs = 30_000            // 短时档 30 秒
        )
        val stream = SleepToneStream(spec.sampleRate, cfg)
        stream.push(audio)
        val report = stream.finish()

        assertEquals("short", report.quality.tier)
        assertNotNull("短时档也必须给分", report.metrics.bi)
        assertNull("短时档不该被拦下", report.quality.blockedReason)
        assertTrue("必须注明只反映本段", report.quality.note!!.contains("只反映这一段"))
        assertTrue("短时档置信度不得标高", report.metrics.biConfidence == "low" || report.metrics.biConfidence == "very_low")
    }

    /**
     * 什么都没录到 → 不给分，且必须说清楚「没检测到任何声音」。
     *
     * 这条守着最危险的 bug：旧公式在「零鼾声」时会算出 BI=100「优秀」，
     * 麦克风坏了反而满分。
     */
    @Test
    fun silenceDoesNotScorePerfect() {
        val sr = 12800
        val n = sr * 30
        val rnd = Random(4242)
        // 只有底噪，没有任何发声事件
        val audio = FloatArray(n) { ((rnd.nextDouble() * 2.0) - 1.0).toFloat() * 0.003f }
        val cfg = AlgorithmConfig().copy(qualityShortSleepMs = 10_000, qualityMinSleepMs = 60 * 60 * 1000L)
        val stream = SleepToneStream(sr, cfg)
        stream.push(audio)
        val report = stream.finish()

        assertEquals("insufficient", report.quality.tier)
        assertNull("没有事件时绝不能给分", report.metrics.bi)
        assertNotNull("必须说明没检测到声音", report.quality.blockedReason)
        assertTrue(
            "说明里要点出「没有检测到」",
            report.quality.blockedReason!!.contains("没有检测到")
        )
    }

    // ------------------------------------------------------------------
    // 7. KR11：任何时长、任何内容都必须有事实结论
    // ------------------------------------------------------------------

    /**
     * 矩阵回归：长度 {20 s, 90 s} × 内容 {静音, 只有呼吸, 有打呼}。
     *
     * 核心断言不是「分数是多少」，而是**报告永远不是空白**：
     * 要么给分、要么给理由、要么给诊断，三者至少齐备。
     */
    @Test
    fun kr11EveryRecordingHasFacts() {
        val sr = 12800
        val durations = listOf(20.0, 90.0)
        val contents = listOf("silence", "breath", "snore")

        for (dur in durations) {
            for (content in contents) {
                val label = "长度=${dur}s 内容=$content"
                val breaths = when (content) {
                    "silence" -> emptyList<Double>()
                    "breath" -> (0 until (dur / 4.0).toInt()).map { 2.0 + 4.0 * it }
                    else -> (0 until (dur / 4.0).toInt()).map { 2.0 + 4.0 * it }
                }
                val snores = when (content) {
                    "snore" -> (0 until (dur / 12.0).toInt()).map { 4.0 + 12.0 * it }
                    else -> emptyList<Double>()
                }
                val spec = Spec(
                    durationS = dur,
                    sampleRate = sr,
                    breathStarts = breaths,
                    snoreStarts = snores,
                    eventLenS = 1.2
                )
                val audio = synth(spec)
                val stream = SleepToneStream(sr, AlgorithmConfig())
                stream.push(audio)
                val report = stream.finish()

                // 1) 档位必须明确
                assertTrue("$label 档位必须是三档之一，实际 ${report.quality.tier}",
                    report.quality.tier in listOf("full", "short", "insufficient"))
                // 2) 事实层永远在场
                assertTrue("$label 录音时长必须 > 0", report.durationMs > 0)
                assertTrue("$label 完整度必须是有效数字", report.metrics.completeness >= 0.0)
                assertNotNull("$label 诊断块必须存在", report.diagnostics)
                assertTrue("$label 诊断块必须有帧数", report.diagnostics!!.framesTotal > 0)
                // 3) 要么给分、要么给理由——绝不允许两者都没有
                val hasScore = report.metrics.bi != null
                val hasReason = report.quality.blockedReason != null
                assertTrue("$label 既没有分数也没有理由，等于空白报告", hasScore || hasReason)
                // 4) 档位说明必须写清楚
                assertNotNull("$label 必须给出档位说明", report.quality.note)
                // 5) 有内容就要有事件
                if (snores.isNotEmpty()) {
                    assertTrue("$label 有打呼内容却没检出事件", report.snores.isNotEmpty())
                    assertTrue("$label 事件必须带时间点", report.snores.all { it.startMs >= 0 })
                }
                if (breaths.isNotEmpty()) {
                    assertTrue("$label 有呼吸内容却没检出事件", report.breaths.isNotEmpty())
                }
                if (content == "silence") {
                    assertTrue("$label 静音内容不得凭空产生打呼事件", report.snores.isEmpty())
                }
            }
        }
    }
}
