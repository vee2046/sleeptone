package org.sleeptone.cli

import org.sleeptone.core.NightReport
import org.sleeptone.core.SleepToneStream
import org.sleeptone.core.Wav
import java.io.File

/**
 * 命令行工具：读一段 WAV 录音，跑完整检测管线，输出夜间报告。
 *
 * 这个工具同时承担三个角色：
 * 1. 算法开发时的验证入口（不需要手机）
 * 2. 评测脚本的底座（见 docs/eval-plan.md）
 * 3. Android 端结果的**行为参照**——两端跑同一个 core 库，
 *    所以手机上的报告应该和这里跑出来的一模一样
 *
 * 用法：
 *   sleeptone <录音.wav>          人类可读的中文报告
 *   sleeptone <录音.wav> --json   输出 JSON（给脚本消费）
 */
fun main(args: Array<String>) {
    if (args.isEmpty() || args.contains("-h") || args.contains("--help")) {
        println("""
            SleepTone 命令行工具

            用法：
              sleeptone <录音.wav>            打印中文报告
              sleeptone <录音.wav> --json     输出 JSON

            说明：
              支持 WAV（PCM 8/16/24/32 bit、32/64 bit 浮点），单声道或多声道均可。
              多声道会自动下混为单声道。
        """.trimIndent())
        return
    }

    val fileArg = args.firstOrNull { !it.startsWith("--") }
    if (fileArg == null) {
        println("错误：没有指定录音文件。")
        return
    }

    val file = File(fileArg)
    if (!file.exists()) {
        println("错误：找不到文件 $fileArg")
        return
    }

    val audio = try {
        Wav.parse(file.readBytes())
    } catch (e: Exception) {
        println("错误：无法解析这个音频文件（${e.message}）")
        println("      请确认是 WAV 格式。")
        return
    }

    val jsonMode = args.contains("--json")
    // JSON 模式下 stdout 必须只有 JSON，进度信息走 stderr
    if (jsonMode) {
        System.err.println("正在分析：${file.name}（${fmtDuration(audio.durationMs)}，${audio.sampleRate} Hz，${audio.channels} 声道）")
    } else {
        println("正在分析：${file.name}（${fmtDuration(audio.durationMs)}，${audio.sampleRate} Hz，${audio.channels} 声道）")
    }

    val stream = SleepToneStream(inputRate = audio.sampleRate)
    // 分块喂入，和手机上的实时采集路径完全一致
    var offset = 0
    val chunk = 4096
    while (offset < audio.samples.size) {
        val end = minOf(offset + chunk, audio.samples.size)
        stream.push(audio.samples.copyOfRange(offset, end))
        offset = end
    }
    val report = stream.finish()

    if (jsonMode) {
        println(report.toJson())
    } else {
        printReport(report, stream.suggestions(report))
    }
}

private fun printReport(report: NightReport, suggestions: List<String>) {
    val m = report.metrics
    val q = report.quality
    val d = report.diagnostics

    println()
    println("=".repeat(52))
    println("  夜间报告")
    println("=".repeat(52))

    // ── 结论层（受质量门限约束）────────────────────────────────
    println()
    println("【结论】")
    println("  数据档位      ${tierName(q.tier)}")
    if (m.bi == null) {
        println("  呼吸指数      本次不评分")
        println("  原因          ${q.blockedReason ?: "未知"}")
    } else {
        println("  呼吸指数      ${m.bi} / 100   （${m.biLevel}）")
        println("  方向          分数越高表示夜间呼吸越平稳")
        println("  置信度        ${confidenceName(m.biConfidence)}")
    }
    q.note?.let { println("  说明          $it") }

    // ── 事实层（永远显示，跟质量门限无关）───────────────────────
    println()
    println("【事实】")
    println("  录音时长      ${fmtDuration(report.durationMs)}")
    println("  有效记录时长  ${fmtDuration(report.sleepDurationMs)}")
    println("  打呼次数      ${m.confirmedSnoreCount} 次确认" +
        (if (m.suspectedSnoreCount > 0) " + ${m.suspectedSnoreCount} 次疑似" else ""))
    println("  打呼总时长    ${fmtDuration(m.snoreDurationMs)}")
    println("  占有效时长    ${pct(m.snoreRatio)}")
    println("  每小时        ${"%.1f".format(m.snoresPerHour)} 次")
    println("  强度中位数    ${"%.1f".format(m.snoreSnrMedianDb)} dB")
    println("  强度峰值      ${"%.1f".format(m.snoreSnrPeakDb)} dB")
    println("  呼吸事件      ${report.breaths.size} 次")
    println("  呼吸检出率    ${pct(m.breathDetectionRate)}")
    println("  呼吸中断      ${m.pauseCount} 次（共 ${fmtDuration(m.pauseDurationMs)}）")
    println("  环境干扰      ${pct(q.interferenceRatio)}")
    println("  数据完整度    ${pct(q.completeness)}")
    if (q.gaps.isNotEmpty()) {
        println("  最长缺失      ${fmtDuration(q.longestGapMs)}")
        println("  缺失片段：")
        for (g in q.gaps.take(5)) {
            println("    ${fmtClock(g.startMs)} – ${fmtClock(g.endMs)}  ${g.reason}")
        }
    }

    if (m.bi != null) {
        println()
        println("  分项（1 = 好，0 = 差）：")
        println("    频次        ${"%.3f".format(m.f1)}")
        println("    占比        ${"%.3f".format(m.f2)}")
        println("    强度        ${"%.3f".format(m.f3)}")
        println("    中断        ${"%.3f".format(m.f4)}")
        if (m.lowSample) {
            println("  提示          本夜打呼样本偏少，分数仅供参考")
        }
    }

    // ── 诊断层（回答「为什么没检测到」）─────────────────────────
    if (d != null) {
        println()
        println("【诊断】（为什么是这个结果）")
        println("  分析帧        ${d.framesTotal} 帧（缺失 ${d.framesMissing} 帧）")
        println("  噪声底        P10 ${"%.1f".format(d.noiseFloorP10Db)} dB / " +
            "中位 ${"%.1f".format(d.noiseFloorMedianDb)} dB / " +
            "最高 ${"%.1f".format(d.noiseFloorMaxDb)} dB")
        println("  包络峰值      ${"%.1f".format(d.peakLevelDb)} dB")
        println("  最大起伏      ${"%.1f".format(d.maxProminenceDb)} dB" +
            "（要大于 6 dB 才可能找到事件）")
        println("  高出门限的帧  ${d.framesAboveThreshold} 帧")
        println("  找到的事件    ${d.eventsFound} 个" +
            "（鼾声 ${d.confirmedSnores} + 疑似 ${d.suspectedSnores}，" +
            "呼吸 ${d.breaths}，干扰 ${d.interferenceEvents}）")
        println("  事件中位谱型  低频占比 ${"%.3f".format(d.medianB1b2)} / " +
            "质心 ${"%.1f".format(d.medianCentroidHz)} Hz / " +
            "平坦度 ${"%.3f".format(d.medianSfm)}" +
            if (d.medianScope == "snore_candidates") "（只统计打呼候选）" else "（没有打呼候选，统计全部事件）")
        println("  事件中位信噪  ${"%.1f".format(d.medianEventSnrDb)} dB")
        if (d.respPeriodMs > 0) {
            println("  呼吸周期      ${"%.0f".format(d.respPeriodMs)} ms")
        }
        if (d.rejectCounts.isNotEmpty()) {
            println("  被淘汰的事件：")
            for ((reason, count) in d.rejectCounts.entries.sortedByDescending { it.value }) {
                println("    ${reason}  ${count} 个")
            }
        }
    }

    if (suggestions.isNotEmpty()) {
        println()
        println("【建议】")
        for (s in suggestions) println("  · $s")
    }

    println()
    println("【打呼时间点】")
    if (report.snores.isEmpty()) {
        println("  （没有检出）")
    } else {
        for (e in report.snores.take(30)) {
            val tier = if (e.tier == "suspected") "[疑似] " else ""
            val flag = if (e.phaseMismatch) "  [相位不符]" else ""
            println("  ${fmtClock(e.startMs)}  ${"%.1f".format(e.snrDb)} dB  $tier${e.durationMs / 1000} 秒$flag")
        }
        if (report.snores.size > 30) println("  …… 共 ${report.snores.size} 次")
    }

    println()
    println("算法版本 ${report.algorithmVersion} · 配置 ${report.configHash}")
    println("本报告是实验性指标，不构成医疗诊断。")
    println("=".repeat(52))
}

private fun tierName(tier: String): String = when (tier) {
    "full" -> "整夜记录（分数可与其它夜晚比较）"
    "short" -> "短时记录（分数只反映这一段）"
    else -> "数据不足（不给分）"
}

private fun confidenceName(c: String): String = when (c) {
    "high" -> "高"
    "medium" -> "中"
    "low" -> "低"
    else -> "很低"
}

private fun pct(v: Double): String = "${(v * 100).toInt()}%"

private fun fmtDuration(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return when {
        h > 0 -> "${h} 小时 ${m} 分"
        m > 0 -> "${m} 分 ${s} 秒"
        else -> "${s} 秒"
    }
}

private fun fmtClock(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return "%02d:%02d:%02d".format(h, m, s)
}
