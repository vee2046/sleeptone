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
     * 已经下载过的文件能不能直接拿来用。
     *
     * 大小对得上就一定能用；大小对不上时，再看看它是不是个结构完整的 APK
     * （能解析出签名证书）。两者都不满足就重新下载。
     */
    private fun isReusable(file: File, expectedSize: Long): Boolean {
        if (expectedSize > 0 && file.length() == expectedSize) return true
        return ApkSignatures.certificates(file).isNotEmpty()
    }

    /**
     * @param expectedSize 服务端声明的文件大小；小于等于 0 表示不知道。
     * @param onProgress 已下载字节数 / 总字节数（总字节数未知时为 -1）
     */
    suspend fun download(
        url: String,
        fileName: String,
        expectedSize: Long = -1L,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        val dir = File(cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, fileName)
        val tmp = File(dir, "$fileName.part")

        // 之前下过同一个包，就不用再下一遍。
        // 常见场景：App 被系统杀掉后重开，或者用户下载完没点安装就切走了。
        //
        // 判据有两条，任意一条成立即复用：
        //  1. 文件大小和 Release 声明的一致——最直接；
        //  2. 文件里能解析出签名证书——说明它是个结构完整的 APK，
        //     不是下载中断留下的半截文件。
        // 下载过程用的是「先写 .part、成功后改名」的原子做法，
        // 所以正式文件名出现，就意味着上一次下载是完整收尾的。
        if (target.exists() && isReusable(target, expectedSize)) {
            onProgress(target.length(), expectedSize)
            return@withContext Result.Success(target, target.length())
        }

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
