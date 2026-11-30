package org.sleeptone.android.audio

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log

/**
 * 麦克风采集。
 *
 * 关键取舍：**优先用 UNPROCESSED 采集源**。
 *
 * 默认的 MIC 源会启用自动增益（AGC）和噪声抑制（NS），而 NS 的算法目标
 * 正是抑制低电平的准周期成分——那恰恰是我们要找的呼吸声。所以一旦降级到
 * MIC，检测到的就是被处理过的信号，不是环境声本身。
 *
 * 降级顺序：UNPROCESSED → VOICE_RECOGNITION → MIC（最后兜底，且会在界面上标明）。
 */
class AudioCapture {

    companion object {
        private const val TAG = "SleepTone/Audio"
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private val RATES = intArrayOf(44100, 48000, 32000, 22050, 16000)
        private val CHUNK = 4096
    }

    @Volatile
    var sampleRate: Int = 0
        private set

    @Volatile
    var sourceName: String = ""
        private set

    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    /** 启动采集。返回 false 表示没有可用麦克风。 */
    fun start(onSamples: (FloatArray) -> Unit): Boolean {
        for (rate in RATES) {
            val minBuf = AudioRecord.getMinBufferSize(rate, CHANNEL, ENCODING)
            if (minBuf <= 0) continue
            val bufSize = maxOf(minBuf * 2, rate * 2)
            for (src in sourceOrder()) {
                val rec = try {
                    AudioRecord(src, rate, CHANNEL, ENCODING, bufSize)
                } catch (e: Exception) {
                    Log.w(TAG, "AudioRecord 创建失败 src=$src rate=$rate", e)
                    null
                } ?: continue

                if (rec.state != AudioRecord.STATE_INITIALIZED) {
                    rec.release()
                    continue
                }
                record = rec
                sampleRate = rate
                sourceName = sourceLabel(src)
                try {
                    rec.startRecording()
                } catch (e: IllegalStateException) {
                    Log.w(TAG, "startRecording 失败", e)
                    rec.release()
                    record = null
                    continue
                }
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    rec.release()
                    record = null
                    continue
                }
                running = true
                thread = Thread({ readLoop(rec, onSamples) }, "sleeptone-capture").also { it.start() }
                Log.i(TAG, "采集启动：${sourceName} @ ${rate} Hz")
                return true
            }
        }
        Log.e(TAG, "没有可用的麦克风采集配置")
        return false
    }

    fun stop() {
        running = false
        val rec = record
        if (rec != null) {
            try {
                rec.stop()
            } catch (_: Exception) {
                // 已经停了就算了
            }
        }
        thread?.join(2000)
        thread = null
        rec?.release()
        record = null
    }

    private fun readLoop(rec: AudioRecord, onSamples: (FloatArray) -> Unit) {
        val shorts = ShortArray(CHUNK)
        val buf = FloatArray(CHUNK)
        while (running) {
            val n = try {
                rec.read(shorts, 0, shorts.size, AudioRecord.READ_BLOCKING)
            } catch (e: Exception) {
                Log.w(TAG, "读取失败", e)
                -1
            }
            if (n <= 0) continue
            for (i in 0 until n) buf[i] = shorts[i] / 32768f
            onSamples(buf.copyOf(n))
        }
    }

    private fun sourceOrder(): IntArray = intArrayOf(
        MediaRecorder.AudioSource.UNPROCESSED,
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.MIC
    )

    private fun sourceLabel(src: Int): String = when (src) {
        MediaRecorder.AudioSource.UNPROCESSED -> "UNPROCESSED"
        MediaRecorder.AudioSource.VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        MediaRecorder.AudioSource.MIC -> "MIC"
        else -> "SOURCE_$src"
    }
}
