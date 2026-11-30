package org.sleeptone.core

/**
 * 极简 WAV 解析器。
 *
 * **纯 Kotlin 实现，不 import 任何 `java.*`** —— 这样以后把 core 整体挪进
 * KMP 的 commonMain（或别的平台）时不需要任何 FFI 或平台适配层。
 *
 * 支持：
 * - PCM 8 / 16 / 24 / 32 bit（整数，小端）
 * - IEEE float 32 / 64 bit
 * - WAVE_FORMAT_EXTENSIBLE（0xFFFE，取 SubFormat GUID 的前 2 字节）
 * - 多声道自动下混为单声道
 *
 * 文件读写不属于这里 —— core 不碰 IO，IO 放在 cli / android-app。
 */
class WavAudio(
    val sampleRate: Int,
    val channels: Int,
    /** 已下混为单声道，范围大致 [-1, 1] */
    val samples: FloatArray,
    val bitsPerSample: Int,
    /** 1 = PCM 整数，3 = IEEE float */
    val sampleFormat: Int
) {
    val durationMs: Long
        get() = if (sampleRate <= 0) 0L else samples.size.toLong() * 1000L / sampleRate

    val frameCount: Int get() = samples.size
}

object Wav {
    private const val FMT_PCM = 1
    private const val FMT_FLOAT = 3
    private const val FMT_EXTENSIBLE = 0xFFFE

    class WavFormatException(message: String) : Exception(message)

    fun parse(bytes: ByteArray): WavAudio {
        if (bytes.size < 12) throw WavFormatException("文件太短（${bytes.size} 字节），不是合法 WAV")
        if (tag(bytes, 0) != "RIFF") throw WavFormatException("不是 RIFF 文件（缺少 RIFF 头）")
        if (tag(bytes, 8) != "WAVE") throw WavFormatException("不是 WAVE 文件")

        var sampleRate = 0
        var channels = 0
        var bits = 0
        var format = 0
        var dataOffset = -1
        var dataSize = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = tag(bytes, pos)
            val size = u32(bytes, pos + 4).toInt()
            val body = pos + 8

            if (size < 0 || body.toLong() + size.toLong() > bytes.size.toLong()) {
                // 块被截断：能救多少救多少，data 块至少按剩余字节处理
                val avail = bytes.size - body
                if (id == "data" && avail > 0) {
                    dataOffset = body
                    dataSize = avail
                }
                break
            }

            when (id) {
                "fmt " -> {
                    if (size < 16) throw WavFormatException("fmt 块太短")
                    format = u16(bytes, body)
                    channels = u16(bytes, body + 2)
                    sampleRate = u32(bytes, body + 4).toInt()
                    bits = u16(bytes, body + 14)
                    if (format == FMT_EXTENSIBLE && size >= 26) {
                        // SubFormat GUID 的头 2 字节才是真正的 format tag
                        format = u16(bytes, body + 24)
                    }
                }
                "data" -> {
                    dataOffset = body
                    dataSize = size
                }
            }

            // chunk 按偶数字节对齐：奇数长度后面跟一个 pad 字节
            pos = body + size + (size and 1)
        }

        if (dataOffset < 0) throw WavFormatException("WAV 里没有 data 块")
        if (channels <= 0) throw WavFormatException("声道数非法：$channels")
        if (sampleRate <= 0) throw WavFormatException("采样率非法：$sampleRate")
        if (bits <= 0 || bits % 8 != 0) throw WavFormatException("位深非法：$bits")

        val bytesPerSample = bits / 8
        val isFloat = format == FMT_FLOAT
        if (!isFloat && format != FMT_PCM) {
            throw WavFormatException("暂不支持的 WAV 编码 format=$format（只支持 PCM 与 IEEE float）")
        }
        if (isFloat && bytesPerSample != 4 && bytesPerSample != 8) {
            throw WavFormatException("浮点 WAV 的位深非法：$bits")
        }
        if (!isFloat && bytesPerSample != 1 && bytesPerSample != 2 && bytesPerSample != 3 && bytesPerSample != 4) {
            throw WavFormatException("PCM WAV 的位深非法：$bits")
        }

        val frameBytes = bytesPerSample * channels
        val frameCount = dataSize / frameBytes
        val mono = FloatArray(frameCount)

        for (f in 0 until frameCount) {
            var acc = 0f
            for (c in 0 until channels) {
                val off = dataOffset + (f * channels + c) * bytesPerSample
                acc += decodeSample(bytes, off, bits, isFloat)
            }
            mono[f] = acc / channels.toFloat()
        }

        return WavAudio(
            sampleRate = sampleRate,
            channels = channels,
            samples = mono,
            bitsPerSample = bits,
            sampleFormat = format
        )
    }

    private fun decodeSample(b: ByteArray, off: Int, bits: Int, isFloat: Boolean): Float = when {
        isFloat && bits == 32 -> Float.fromBits(u32(b, off).toInt())
        isFloat && bits == 64 -> Double.fromBits(u32(b, off)).toFloat()
        bits == 8 -> ((b[off].toInt() and 0xFF) - 128) / 128f
        bits == 16 -> u16(b, off).toShort() / 32768f
        bits == 24 -> {
            val raw = (b[off].toInt() and 0xFF) or
                ((b[off + 1].toInt() and 0xFF) shl 8) or
                ((b[off + 2].toInt() and 0xFF) shl 16)
            // 符号扩展：24 bit 的最高位是符号位
            val signed = if (raw and 0x800000 != 0) raw or -0x1000000 else raw
            signed / 8388608f
        }
        bits == 32 -> u32(b, off).toInt() / 2147483648f
        else -> 0f
    }

    private fun tag(b: ByteArray, i: Int): String {
        val sb = StringBuilder(4)
        for (k in 0 until 4) sb.append((b[i + k].toInt() and 0xFF).toChar())
        return sb.toString()
    }

    private fun u16(b: ByteArray, i: Int): Int =
        (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, i: Int): Long {
        val lo = (b[i].toLong() and 0xFF) or ((b[i + 1].toLong() and 0xFF) shl 8)
        val hi = (b[i + 2].toLong() and 0xFF) or ((b[i + 3].toLong() and 0xFF) shl 8)
        return lo or (hi shl 16)
    }
}
