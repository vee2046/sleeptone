package org.sleeptone.android.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sleeptone.android.data.NightEntity
import org.sleeptone.android.update.ReleaseParser
import org.sleeptone.android.update.UpdateInstaller
import org.sleeptone.android.update.UpdateViewModel
import org.sleeptone.core.ALGORITHM_VERSION
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「关于与更新」卡片。
 *
 * 这里回答三个问题：
 * 1. 我现在用的是哪个版本？（App 版本 / 算法版本 / 参数指纹，三者含义不同）
 * 2. 有没有新版本？（检查 GitHub Release）
 * 3. 什么时候会联网？（只有这里，一次查版本号 + 一次下载，不含任何用户数据）
 */
@Composable
fun UpdateCard(
    vm: UpdateViewModel,
    latestNight: NightEntity?
) {
    val context = LocalContext.current
    val state by vm.state.collectAsState()
    var editingRepo by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // 启动后延迟几秒自动检查一次，别让网络拖慢冷启动
    LaunchedEffect(Unit) {
        if (vm.autoCheck) {
            delay(UpdateViewModel.AUTO_CHECK_DELAY_MS)
            vm.check(manual = false)
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Surface),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.SystemUpdate, contentDescription = null, tint = Primary)
                Spacer(Modifier.width(8.dp))
                Text("关于与更新", style = MaterialTheme.typography.titleMedium)
            }

            // ---------------- 版本三件套 ----------------
            VersionLine("App 版本", vm.currentVersion.display())
            VersionLine("算法版本", ALGORITHM_VERSION)
            VersionLine(
                "参数指纹",
                latestNight?.configHash?.takeIf { it.isNotBlank() } ?: "还没有记录"
            )

            Spacer(Modifier.height(2.dp))

            // ---------------- 仓库地址 ----------------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("仓库地址", style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { editingRepo = true }) {
                    Text(
                        vm.repo,
                        style = MaterialTheme.typography.bodySmall,
                        color = Primary
                    )
                }
            }

            // ---------------- 自动检查开关 ----------------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("启动时自动检查更新", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "关掉的话，只有你点「检查更新」才会联网",
                        style = MaterialTheme.typography.bodySmall,
                        color = OnSurfaceVariant
                    )
                }
                Switch(
                    checked = vm.autoCheck,
                    onCheckedChange = { vm.setAutoCheck(it) }
                )
            }

            // ---------------- 状态区 ----------------
            when (val s = state) {
                is UpdateViewModel.State.Idle -> Unit

                is UpdateViewModel.State.Checking ->
                    Text(
                        "正在检查新版本…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = OnSurfaceVariant
                    )

                is UpdateViewModel.State.UpToDate -> {
                    Text(
                        "已经是最新版本（${s.latest.display()}）",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Good
                    )
                    vm.lastCheckAt.takeIf { it > 0 }?.let {
                        Text(
                            "上次检查：${formatCheckTime(it)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    }
                }

                is UpdateViewModel.State.Available -> {
                    NoticeLine("发现新版本 ${s.release.version.display()}", Good)
                    val notes = ReleaseParser.toPlainText(s.release.notes)
                    if (notes.isNotBlank()) {
                        Text(
                            notes.take(600),
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { vm.download(s.release) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Primary,
                                contentColor = OnBackground
                            )
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("下载更新")
                        }
                        TextButton(onClick = { vm.ignore(s.release) }) {
                            Text("以后再说")
                        }
                    }
                }

                is UpdateViewModel.State.Downloading -> {
                    val total = s.total
                    if (total > 0) {
                        LinearProgressIndicator(
                            progress = { (s.downloaded.toFloat() / total).coerceIn(0f, 1f) },
                            color = Primary,
                            trackColor = SurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "正在下载 ${formatBytes(s.downloaded)} / ${formatBytes(total)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    } else {
                        LinearProgressIndicator(
                            color = Primary,
                            trackColor = SurfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "正在下载…",
                            style = MaterialTheme.typography.bodySmall,
                            color = OnSurfaceVariant
                        )
                    }
                }

                is UpdateViewModel.State.ReadyToInstall -> {
                    NoticeLine("下载完成，可以安装了", Good)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (!UpdateInstaller.canInstallPackages(context)) {
                                    UpdateInstaller.openInstallPermissionSettings(context)
                                    toast(context, "请先允许「安装未知来源应用」，再回来点「安装」")
                                } else {
                                    // 验签要读文件，别卡住界面；失败原因必须告诉用户，不能闷声不响
                                    scope.launch {
                                        val error = withContext(Dispatchers.IO) {
                                            UpdateInstaller.install(context, s.file)
                                        }
                                        if (error != null) toast(context, error)
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Primary,
                                contentColor = OnBackground
                            )
                        ) {
                            Icon(Icons.Filled.SystemUpdate, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("安装")
                        }
                        TextButton(onClick = { vm.reset() }) {
                            Text("关闭")
                        }
                    }
                    if (!UpdateInstaller.canInstallPackages(context)) {
                        Text(
                            "第一次安装需要先允许「安装未知来源应用」，点上面的按钮去开。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Fair
                        )
                    }
                }

                is UpdateViewModel.State.Failed -> {
                    NoticeLine(s.message, Fair)
                    TextButton(onClick = { vm.check(manual = true) }) {
                        Text("再试一次")
                    }
                }
            }

            // ---------------- 手动检查按钮 ----------------
            if (state !is UpdateViewModel.State.Checking && state !is UpdateViewModel.State.Downloading) {
                OutlinedButton(
                    onClick = { vm.check(manual = true) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.SystemUpdate, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("检查更新")
                }
            }

            Text(
                "录音和分析全程只在这台手机上，不上传。这个 App 唯一的网络请求就是上面这次「查版本号」和下载新版本，请求里不含任何录音或报告内容。",
                style = MaterialTheme.typography.bodySmall,
                color = OnSurfaceVariant
            )
        }
    }

    if (editingRepo) {
        RepoDialog(
            initial = vm.repo,
            onDismiss = { editingRepo = false },
            onConfirm = {
                vm.setRepo(it)
                editingRepo = false
                vm.check(manual = true)
            }
        )
    }
}

@Composable
private fun VersionLine(label: String, value: String) {
    Row {
        Text(label, style = MaterialTheme.typography.bodySmall, color = OnSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = OnBackground,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun NoticeLine(text: String, accent: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SurfaceVariant)
            .padding(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = OnBackground)
    }
}

@Composable
private fun RepoDialog(
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("GitHub 仓库地址") },
        text = {
            Column {
                Text(
                    "格式是 用户名/仓库名。新版本会从这个仓库的 Release 里找。",
                    style = MaterialTheme.typography.bodySmall,
                    color = OnSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text("owner/repo") }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }) { Text("保存并检查") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

private fun formatBytes(v: Long): String = when {
    v <= 0 -> "0 B"
    v < 1024 -> "$v B"
    v < 1024 * 1024 -> "${v / 1024} KB"
    else -> String.format(Locale.getDefault(), "%.1f MB", v / 1024.0 / 1024.0)
}

private fun formatCheckTime(ts: Long): String =
    SimpleDateFormat("M 月 d 日 HH:mm", Locale.getDefault()).format(Date(ts))

/** 弹一句提示。失败原因必须让人看见，不能闷声不响 */
private fun toast(context: android.content.Context, message: String) {
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}
