package org.sleeptone.android.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import org.json.JSONObject
import org.sleeptone.android.MainViewModel
import org.sleeptone.android.data.NightEntity
import org.sleeptone.android.monitor.MonitorBus
import org.sleeptone.android.monitor.MonitorService
import org.sleeptone.android.update.UpdateViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    vm: MainViewModel = viewModel(),
    updateVm: UpdateViewModel = viewModel()
) {
    val context = LocalContext.current
    val nights by vm.nights.collectAsState()
    val monitor by vm.monitor.collectAsState()

    var micGranted by remember { mutableStateOf(hasMicPermission(context)) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        micGranted = hasMicPermission(context)
        if (micGranted) MonitorService.start(context)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text("SleepTone", style = MaterialTheme.typography.titleMedium)
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Background,
                    titleContentColor = OnBackground
                )
            )
        }
    ) { pad ->
        Column(
            modifier = Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            StatusCard(
                state = monitor,
                onStart = {
                    if (hasMicPermission(context)) {
                        MonitorService.start(context)
                    } else {
                        launcher.launch(requiredPermissions())
                    }
                },
                onStop = { MonitorService.stop(context) }
            )

            TipsCard()

            val latest = nights.firstOrNull()
            if (latest != null) {
                ReportCard(latest)
            }

            if (nights.size > 1) {
                HistoryCard(nights.drop(1))
            }

            UpdateCard(updateVm, nights.firstOrNull())

            Text(
                "SleepTone 是开源的睡眠声音分析工具，不提供医疗诊断，也不替代医生的判断。",
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp)
            )
        }
    }
}

@Composable
private fun StatusCard(
    state: MonitorBus.State,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Surface),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (state.running) Good else Outline)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (state.running) "正在监测" else "当前未监测",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            if (state.running) {
                Text(
                    "已录 ${formatDuration(state.elapsedMs)}",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    "采样率 ${state.sampleRate} Hz · 采集源 ${state.sourceName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(containerColor = Poor, contentColor = OnBackground),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("结束并生成报告")
                }
            } else {
                Text(
                    "睡前把手机放在床头，第二天早上点「结束」就能看到昨晚的打呼报告。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OnSurfaceVariant
                )
                Button(
                    onClick = onStart,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("开始监测")
                }
            }

            state.error?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun TipsCard() {
    Card(
        colors = CardDefaults.cardColors(containerColor = Surface),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("怎么放手机才准", style = MaterialTheme.typography.titleMedium)
            listOf(
                "手机放在床头，离头 30–50 厘米，不要被被子盖住",
                "录音时不要戴蓝牙耳机，耳机会把麦克风抢走",
                "尽量安静的环境，电视和人声会干扰判断"
            ).forEachIndexed { index, tip ->
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(SurfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "${index + 1}",
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(tip, style = MaterialTheme.typography.bodyMedium, color = OnSurfaceVariant)
                }
            }
        }
    }
}

/**
 * 报告卡。
 *
 * ## 最重要的一条规则：事实层永远显示
 *
 * 旧版本在数据质量不够时把**整张卡片**换成一句「时长不足」，
 * 结果用户录了 2 分钟，只看到一句提示——打呼时间点、次数、占比全被藏起来。
 * 那等于「App 什么都没干」。
 *
 * 现在分两块：
 * - **结论层**（BI 分数）：质量不够时不显示分数，但会说明为什么、接下来怎么做
 * - **事实层**（时长、次数、时间点、占比、中断、完整度、诊断）：**永远显示**
 */
@Composable
private fun ReportCard(night: NightEntity) {
    val context = LocalContext.current
    val view = remember(night.id) { parseReport(night.reportJson) }
    val tier = view?.tier ?: "full"

    Card(
        colors = CardDefaults.cardColors(containerColor = Surface),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("最近一次记录", style = MaterialTheme.typography.titleMedium)
            Text(
                formatDateTime(night.startAt),
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant
            )

            // ---------------- 结论层 ----------------
            if (night.bi != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BiRing(night.bi, night.biLevel)
                    Spacer(Modifier.width(20.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(night.biLevel ?: "", style = MaterialTheme.typography.headlineSmall)
                        Text("分数越高越平稳", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                        Text(
                            "可信度：${confidenceName(night.biConfidence)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    }
                }

                if (tier == "short") {
                    NoticeBox(
                        view?.note ?: "这次记录不够长，这个分数只反映这一段。",
                        Fair
                    )
                }

                ComponentBars(night)
            } else {
                Text(
                    night.blockedReason ?: "这次的数据不足以给出分数。",
                    style = MaterialTheme.typography.bodyLarge
                )
                view?.note?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = OnSurfaceVariant)
                }
            }

            // ---------------- 事实层（永远显示） ----------------
            Text("这次录到的内容", style = MaterialTheme.typography.titleMedium)
            StatGrid(night, view)

            val events = view?.events.orEmpty()
            if (events.isNotEmpty()) {
                Text("打呼时间点", style = MaterialTheme.typography.titleMedium)
                EventTimeline(events)
            }

            view?.diag?.let { DiagnosticsBlock(it) }

            if (night.suggestions.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("建议", style = MaterialTheme.typography.titleMedium)
                    night.suggestions.split("\n").filter { it.isNotBlank() }.forEach {
                        Text("· $it", style = MaterialTheme.typography.bodyMedium, color = OnSurfaceVariant)
                    }
                }
            }

            OutlinedButton(
                onClick = { shareReport(context, night) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Share, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("导出这份报告")
            }

            Text(
                "本指标是实验性的，不构成医疗诊断。",
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant
            )
        }
    }
}

@Composable
private fun NoticeBox(text: String, accent: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceVariant)
            .padding(14.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = OnBackground)
    }
}

@Composable
private fun EventTimeline(events: List<Ev>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        events.take(30).forEach { e ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    formatClock(e.t),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Primary
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    eventLabel(e),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OnSurfaceVariant
                )
            }
        }
        if (events.size > 30) {
            Text(
                "…… 另有 ${events.size - 30} 次未列出",
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant
            )
        }
    }
}

private fun eventLabel(e: Ev): String {
    val kind = if (e.tier == "suspected") "疑似打呼" else "打呼"
    val level = when (e.level) {
        1 -> "轻"
        2 -> "中"
        3 -> "重"
        else -> ""
    }
    val dur = if (e.durMs < 1000) "${e.durMs} 毫秒" else "${(e.durMs / 1000.0f).round1()} 秒"
    return if (level.isEmpty()) "$kind · $dur" else "$kind · $level · $dur"
}

private fun Float.round1(): String {
    val v = (this * 10).toInt() / 10.0
    return if (v == v.toInt().toDouble()) v.toInt().toString() else v.toString()
}

/**
 * 检测诊断（可展开）。
 *
 * 存在的意义：用户说「我录了 2 分钟什么都没检测到」时，
 * 光说「数据不足」等于什么都没说。这里把**每一级的计数和电平**摊开。
 */
@Composable
private fun DiagnosticsBlock(diag: Diag) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "收起检测诊断" else "没检测到东西？展开诊断看看")
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceVariant)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DiagLine("分析帧数", "${diag.framesTotal} 帧（缺失 ${diag.framesMissing}）")
                DiagLine("环境噪声底", "P10 ${diag.noiseP10} dB · 中位 ${diag.noiseMedian} dB")
                DiagLine("录音峰值", "${diag.peakLevel} dB")
                DiagLine("最大起伏", "${diag.maxProminence} dB")
                DiagLine(
                    "找到的发声事件",
                    "${diag.eventsFound} 个（确认鼾声 ${diag.confirmed} · 疑似 ${diag.suspected} · 呼吸 ${diag.breaths}）"
                )
                DiagLine("事件中位低频占比", diag.medianB1b2)
                DiagLine("事件中位谱质心", "${diag.medianCentroid} Hz")
                if (diag.rejectCounts.isNotEmpty()) {
                    Text(
                        "各判据淘汰了多少事件",
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    diag.rejectCounts.forEach { (reason, count) ->
                        DiagLine(reason, "$count 次")
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagLine(label: String, value: String) {
    Row {
        Text(label, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, color = OnBackground)
    }
}

@Composable
private fun BiRing(bi: Int, level: String?) {
    val color = biColor(bi)
    Box(modifier = Modifier.size(124.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 13.dp.toPx()
            val arcSize = Size(size.width - stroke, size.height - stroke)
            val topLeft = Offset(stroke / 2f, stroke / 2f)
            drawArc(
                color = SurfaceVariant,
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round)
            )
            drawArc(
                color = color,
                startAngle = 135f,
                sweepAngle = 270f * bi / 100f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(stroke, cap = StrokeCap.Round)
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "$bi",
                style = MaterialTheme.typography.displayLarge,
                color = color,
                fontWeight = FontWeight.Light
            )
            Text(level ?: "", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
        }
    }
}

@Composable
private fun ComponentBars(night: NightEntity) {
    val json = night.reportJson
    fun f(key: String): Float {
        val marker = "\"$key\":"
        val i = json.indexOf(marker)
        if (i < 0) return 0f
        val rest = json.substring(i + marker.length)
        val end = rest.indexOfFirst { it == ',' || it == '}' }
        val value = if (end < 0) rest else rest.substring(0, end)
        return value.trim().toDoubleOrNull()?.toFloat() ?: 0f
    }
    val items = listOf(
        Triple("频次", f("f1"), "打呼次数越少越好"),
        Triple("占比", f("f2"), "打呼时长占比越低越好"),
        Triple("强度", f("f3"), "打呼响度相对底噪越低越好"),
        Triple("中断", f("f4"), "呼吸中断次数越少越好")
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEach { (name, value, hint) ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row {
                    Text(name, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.weight(1f))
                    Text("${(value * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, color = OnSurfaceVariant)
                }
                LinearProgressIndicator(
                    progress = { value },
                    color = Primary,
                    trackColor = SurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                )
                Text(hint, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
            }
        }
    }
}

@Composable
private fun StatGrid(night: NightEntity, view: ReportView?) {
    val snoreText = if (view != null && view.suspectedSnoreCount > 0) {
        "${night.snoreCount} 次（其中疑似 ${view.suspectedSnoreCount} 次）"
    } else {
        "${night.snoreCount} 次"
    }
    val stats = listOf(
        "录音时长" to formatDuration(night.durationMs),
        "有效记录" to formatDuration(night.sleepDurationMs),
        "打呼次数" to snoreText,
        "打呼时长占比" to "${(night.snoreRatio * 100).toInt()}%",
        "呼吸中断" to "${night.pauseCount} 次",
        "呼吸检出率" to "${(night.breathDetectionRate * 100).toInt()}%",
        "数据完整度" to "${(night.completeness * 100).toInt()}%",
        "环境干扰" to "${((view?.interferenceRatio ?: 0.0) * 100).toInt()}%"
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        stats.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { (label, value) ->
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                        Text(value, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryCard(nights: List<NightEntity>) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Surface),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("历史记录", style = MaterialTheme.typography.titleMedium)
            nights.take(20).forEach { night ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(formatDateTime(night.startAt), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "打呼 ${night.snoreCount} 次 · 占比 ${(night.snoreRatio * 100).toInt()}%",
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    }
                    Text(
                        night.bi?.toString() ?: "—",
                        style = MaterialTheme.typography.headlineSmall,
                        color = biColor(night.bi)
                    )
                }
            }
        }
    }
}

// ----------------------------------------------------------------------
// 报告 JSON 解析
// ----------------------------------------------------------------------

private class Ev(
    val t: Long,
    val durMs: Long,
    val snrDb: Double,
    val level: Int,
    val tier: String
)

private class Diag(
    val framesTotal: Int,
    val framesMissing: Int,
    val noiseP10: String,
    val noiseMedian: String,
    val peakLevel: String,
    val maxProminence: String,
    val eventsFound: Int,
    val confirmed: Int,
    val suspected: Int,
    val breaths: Int,
    val medianB1b2: String,
    val medianCentroid: String,
    val rejectCounts: List<Pair<String, Int>>
)

private class ReportView(
    val tier: String,
    val note: String?,
    val blockedReason: String?,
    val interferenceRatio: Double,
    val confirmedSnoreCount: Int,
    val suspectedSnoreCount: Int,
    val events: List<Ev>,
    val diag: Diag?
)

private fun JSONObject.strOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

private fun parseReport(json: String): ReportView? {
    if (json.isBlank()) return null
    return try {
        val root = JSONObject(json)
        val metrics = root.optJSONObject("metrics")
        val quality = root.optJSONObject("quality")
        val diagObj = root.optJSONObject("diagnostics")

        val events = ArrayList<Ev>()
        root.optJSONObject("events")?.optJSONArray("snores")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                events.add(
                    Ev(
                        t = o.optLong("t"),
                        durMs = o.optLong("dur_ms"),
                        snrDb = o.optDouble("snr_db", 0.0),
                        level = o.optInt("level"),
                        tier = o.optString("tier", "confirmed")
                    )
                )
            }
        }

        val diag = diagObj?.let { d ->
            val rejects = ArrayList<Pair<String, Int>>()
            d.optJSONObject("reject_counts")?.let { rc ->
                val keys = rc.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    rejects.add(k to rc.optInt(k))
                }
            }
            Diag(
                framesTotal = d.optInt("frames_total"),
                framesMissing = d.optInt("frames_missing"),
                noiseP10 = fmtDb(d.optDouble("noise_floor_p10_db")),
                noiseMedian = fmtDb(d.optDouble("noise_floor_median_db")),
                peakLevel = fmtDb(d.optDouble("peak_level_db")),
                maxProminence = fmtDb(d.optDouble("max_prominence_db")),
                eventsFound = d.optInt("events_found"),
                confirmed = d.optInt("confirmed_snores"),
                suspected = d.optInt("suspected_snores"),
                breaths = d.optInt("breaths"),
                medianB1b2 = fmtNum(d.optDouble("median_b1b2")),
                medianCentroid = fmtNum(d.optDouble("median_centroid_hz")),
                rejectCounts = rejects
            )
        }

        ReportView(
            tier = quality?.optString("tier") ?: "full",
            note = quality?.strOrNull("note"),
            blockedReason = quality?.strOrNull("blocked_reason"),
            interferenceRatio = metrics?.optDouble("interference_ratio", 0.0) ?: 0.0,
            confirmedSnoreCount = metrics?.optInt("confirmed_snore_count", 0) ?: 0,
            suspectedSnoreCount = metrics?.optInt("suspected_snore_count", 0) ?: 0,
            events = events,
            diag = diag
        )
    } catch (e: Exception) {
        null
    }
}

private fun fmtDb(v: Double): String {
    if (v.isNaN() || v.isInfinite()) return "—"
    val r = Math.round(v * 10.0) / 10.0
    return if (r == Math.floor(r) && !r.isInfinite()) "${r.toInt()}" else "$r"
}

private fun fmtNum(v: Double): String {
    if (v.isNaN() || v.isInfinite()) return "—"
    val r = Math.round(v * 1000.0) / 1000.0
    return "$r"
}

/**
 * 导出报告（分享文件；失败则退回剪贴板）。
 *
 * 用户反馈「什么都没检测到」时，只有拿到这份 JSON 才能定位问题，
 * 所以导出是**排查链路的一部分**，不是可有可无的功能。
 */
private fun shareReport(context: Context, night: NightEntity) {
    if (night.reportJson.isBlank()) {
        Toast.makeText(context, "这份记录没有可导出的数据", Toast.LENGTH_SHORT).show()
        return
    }
    try {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val file = File(dir, "sleeptone-${night.startAt}.json")
        file.writeText(night.reportJson)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "SleepTone 报告")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "导出报告"))
    } catch (e: Exception) {
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SleepTone 报告", night.reportJson))
            Toast.makeText(context, "已复制报告内容到剪贴板", Toast.LENGTH_LONG).show()
        } catch (e2: Exception) {
            Toast.makeText(context, "导出失败", Toast.LENGTH_SHORT).show()
        }
    }
}

// ----------------------------------------------------------------------

private fun hasMicPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

private fun requiredPermissions(): Array<String> {
    val list = mutableListOf(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        list.add(Manifest.permission.POST_NOTIFICATIONS)
    }
    return list.toTypedArray()
}

internal fun formatDuration(ms: Long): String {
    val totalMinutes = ms / 60_000
    val h = totalMinutes / 60
    val m = totalMinutes % 60
    return when {
        h > 0 -> "$h 小时 $m 分"
        m > 0 -> "$m 分钟"
        else -> "不到 1 分钟"
    }
}

private fun formatDateTime(ts: Long): String =
    SimpleDateFormat("M 月 d 日 HH:mm", Locale.getDefault()).format(Date(ts))

private fun formatClock(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return String.format(Locale.getDefault(), "%02d:%02d:%02d", h, m, s)
}

internal fun confidenceName(c: String): String = when (c) {
    "high" -> "高"
    "medium" -> "中"
    "low" -> "低"
    else -> "很低"
}
