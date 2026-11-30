package org.sleeptone.android.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 下载新版本的 APK。
 *
 * 下载到 `cacheDir/updates/`，不写外部存储——用户点「安装」时
 * 通过 FileProvider 授权给系统安装器，读完即弃。
 */
class UpdateDownloader(private val cacheDir: File) {

    /** 下载结果 */
    sealed interface Result {
        data class Success(val file: File, val bytes: Long) : Result
        data class Failed(val reason: String) : Result
    }

    /**
     * @param onProgress 已下载字节数 / 总字节数（总字节数未知时为 -1）
     */
    suspend fun download(
        url: String,
        fileName: String,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        val dir = File(cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, fileName)
        val tmp = File(dir, "$fileName.part")

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.android.package-archive")
                setRequestProperty("User-Agent", "SleepTone-Android")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext Result.Failed("下载失败，服务器返回 $code")
            }
            val total = conn.contentLengthLong
            var read = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        read += n
                        onProgress(read, total)
                    }
                    out.flush()
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            Result.Success(target, read)
        } catch (e: Exception) {
            tmp.delete()
            Result.Failed("下载失败：${e.message ?: "网络异常"}")
        } finally {
            conn?.disconnect()
        }
    }
}
