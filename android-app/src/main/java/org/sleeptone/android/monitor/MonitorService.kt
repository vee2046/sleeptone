package org.sleeptone.android.monitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.sleeptone.android.MainActivity
import org.sleeptone.android.BuildConfig
import org.sleeptone.android.R
import org.sleeptone.android.SleepToneApp
import org.sleeptone.android.audio.AudioCapture
import org.sleeptone.android.data.NightEntity
import org.sleeptone.core.NightReport
import org.sleeptone.core.SleepToneStream
import java.util.UUID

/**
 * 整夜监测的前台服务。
 *
 * 为什么必须是前台服务：
 * - Android 8 之后，后台进程会被回收，息屏就录不到了
 * - Android 14 之后，前台服务必须声明类型（这里是 microphone），
 *   并且必须在 App 处于前台时启动
 * - 用户必须能看到「正在录音」的状态，并且随时能一键停止
 */
class MonitorService : Service() {

    companion object {
        const val ACTION_START = "org.sleeptone.android.action.START"
        const val ACTION_STOP = "org.sleeptone.android.action.STOP"

        private const val CHANNEL_ID = "sleeptone_monitor"
        private const val NOTIF_ID = 1001
        private const val TAG = "SleepTone/Service"

        fun start(context: Context) {
            val intent = Intent(context, MonitorService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, MonitorService::class.java).setAction(ACTION_STOP)
            // 用 startForegroundService 而不是 startService：Android 8 之后
            // 后台调 startService 会抛 IllegalStateException。
            // onStartCommand 会立刻进前台，所以不会触发 FGS 超时。
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                Log.w(TAG, "停止指令发送失败", e)
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private var capture: AudioCapture? = null
    private var stream: SleepToneStream? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var ticker: Job? = null
    private var startedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 前台服务的第一条铁律：只要是通过 startForegroundService() 启动的，
        // 必须在 5 秒内调用 startForeground()，否则系统抛
        // ForegroundServiceDidNotStartInTimeException 并直接杀掉进程。
        //
        // 所以这里**无条件先进入前台**，再按 action 分支。
        // 早先的写法是先分支、后在 begin() 里进前台，结果「不认识的动作」
        // 这条路径没进前台就被 stopSelf() → 系统判超时 → App 崩溃。
        startForegroundCompat(buildNotification())

        when (intent?.action) {
            ACTION_START -> begin()
            ACTION_STOP -> end()
            else -> {
                // 被系统重启（进程被杀后重建）：没有缓冲数据可以续，直接收尾
                Log.w(TAG, "服务被重启但没有采集指令，停止")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ticker?.cancel()
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    // ------------------------------------------------------------------

    private fun begin() {
        if (MonitorBus.state.value.running) return

        // 前台状态已在 onStartCommand 里建立（startForegroundCompat）

        startedAt = System.currentTimeMillis()
        acquireWakeLock()

        val cap = AudioCapture()
        capture = cap

        val ok = cap.start { samples ->
            // 采集线程回调。stream 可能在第一块样本到达后才被创建，
            // 所以在锁内懒初始化，保证不丢样本。
            synchronized(lock) {
                val s = stream ?: SleepToneStream(cap.sampleRate).also { stream = it }
                s.push(samples)
            }
        }

        if (!ok) {
            MonitorBus.update(MonitorBus.State(running = false, error = "无法访问麦克风"))
            Log.e(TAG, "麦克风启动失败")
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        MonitorBus.update(
            MonitorBus.State(
                running = true,
                startedAt = startedAt,
                elapsedMs = 0L,
                sampleRate = cap.sampleRate,
                sourceName = cap.sourceName
            )
        )

        ticker = scope.launch {
            while (isActive) {
                delay(500)
                val elapsed = System.currentTimeMillis() - startedAt
                MonitorBus.update(
                    MonitorBus.state.value.copy(running = true, elapsedMs = elapsed)
                )
            }
        }
    }

    private fun end() {
        if (!MonitorBus.state.value.running && stream == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        ticker?.cancel()
        ticker = null
        capture?.stop()
        capture = null

        val report: NightReport?
        val suggestions: List<String>
        synchronized(lock) {
            val s = stream
            report = s?.finish()
            suggestions = if (s != null) s.suggestions(report!!) else emptyList()
            stream = null
        }

        releaseWakeLock()

        if (report != null) {
            save(report, suggestions)
        }

        MonitorBus.update(
            MonitorBus.state.value.copy(running = false, elapsedMs = System.currentTimeMillis() - startedAt)
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun save(report: NightReport, suggestions: List<String>) {
        val m = report.metrics
        val q = report.quality
        val appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        val entity = NightEntity(
            id = UUID.randomUUID().toString(),
            startAt = startedAt,
            endAt = System.currentTimeMillis(),
            durationMs = report.durationMs,
            sleepDurationMs = report.sleepDurationMs,
            snoreCount = m.snoreCount,
            snoreDurationMs = m.snoreDurationMs,
            snoreRatio = m.snoreRatio,
            snoreSnrMedianDb = m.snoreSnrMedianDb,
            pauseCount = m.pauseCount,
            pauseDurationMs = m.pauseDurationMs,
            breathDetectionRate = m.breathDetectionRate,
            completeness = q.completeness,
            bi = m.bi,
            biLevel = m.biLevel,
            biConfidence = m.biConfidence,
            blockedReason = q.blockedReason,
            suggestions = suggestions.joinToString("\n"),
            algorithmVersion = report.algorithmVersion,
            appVersion = appVersion,
            configHash = report.configHash,
            reportJson = reportJsonWithAppVersion(report, appVersion)
        )
        scope.launch(Dispatchers.IO) {
            try {
                (application as SleepToneApp).database.nightDao().insert(entity)
            } catch (e: Exception) {
                Log.e(TAG, "保存夜次报告失败", e)
            }
        }
    }

    /**
     * 导出的 JSON 额外带上 App 版本号。
     * core 不知道 App 的版本（core 是纯 Kotlin 库，将来可能给 iOS 用），
     * 所以这个字段由 App 层补。补失败就退回原始 JSON，不能因为补字段把整份报告丢掉。
     */
    private fun reportJsonWithAppVersion(report: NightReport, appVersion: String): String {
        return try {
            JSONObject(report.toJson())
                .put("app_version", appVersion)
                .toString()
        } catch (e: Exception) {
            Log.w(TAG, "给报告 JSON 补 app_version 失败，导出原始内容", e)
            report.toJson()
        }
    }

    // ------------------------------------------------------------------

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, MonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val contentIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setSmallIcon(R.drawable.ic_stat_monitor)
            .setContentIntent(contentIntent)
            .addAction(0, getString(R.string.notif_stop), stopIntent)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SleepTone:Monitor").apply {
                setReferenceCounted(false)
                acquire(12 * 60 * 60 * 1000L)
            }
        } catch (e: Exception) {
            Log.w(TAG, "WakeLock 获取失败", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.takeIf { it.isHeld }?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }
}
