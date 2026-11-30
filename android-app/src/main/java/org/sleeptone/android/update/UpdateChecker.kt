package org.sleeptone.android.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * 检查 GitHub Release 有没有新版本。
 *
 * ## 这个 App 唯一的网络请求
 *
 * 录音、分析、出报告**全程本地**，不联网、不上传。
 * 整个 App 只会向 `api.github.com` 发两种请求：
 * 1. 查最新版本号（[check]）
 * 2. 下载 APK（[UpdateDownloader]）
 *
 * 请求里不带任何用户数据——没有设备信息、没有录音、没有报告内容。
 */
class UpdateChecker(private val repo: String) {

    /** 检查结果 */
    sealed interface Result {
        /** 仓库地址没填 */
        data object NotConfigured : Result

        /** 已经是最新版 */
        data class UpToDate(val current: AppVersion, val latest: AppVersion) : Result

        /** 有新版本可装 */
        data class Available(val current: AppVersion, val release: ReleaseInfo) : Result

        /** 查不到（网络问题 / 仓库不存在 / 没有发布过） */
        data class Failed(val reason: String) : Result
    }

    private val apiBase get() = "https://api.github.com/repos/$repo"

    suspend fun check(current: AppVersion): Result = withContext(Dispatchers.IO) {
        if (!isRepoConfigured(repo)) return@withContext Result.NotConfigured

        val body = try {
            get("$apiBase/releases/latest")
        } catch (e: HttpError) {
            return@withContext Result.Failed(e.message ?: "查不到版本")
        } catch (e: Exception) {
            return@withContext Result.Failed("连不上 GitHub：${e.message ?: "网络异常"}")
        }

        val root = try {
            JSONObject(body)
        } catch (e: Exception) {
            return@withContext Result.Failed("GitHub 返回的内容看不懂")
        }

        val tag = root.optString("tag_name")
        val notes = root.optString("body").trim()
        val publishedAt = root.optString("published_at")

        val assets = parseAssets(root.optJSONArray("assets"))
        val apk = ReleaseParser.pickApkAsset(assets)
            ?: return@withContext Result.Failed("这个 Release 里没有可安装的 APK")

        val version = resolveVersion(assets, apk) ?: return@withContext Result.Failed(
            "读不出这个 Release 的版本号"
        )

        if (!version.isNewerThan(current)) {
            return@withContext Result.UpToDate(current, version)
        }

        Result.Available(
            current = current,
            release = ReleaseInfo(
                tag = tag,
                version = version,
                notes = notes,
                apkUrl = apk.downloadUrl,
                apkSizeBytes = apk.sizeBytes,
                publishedAt = publishedAt
            )
        )
    }

    /**
     * 定版本号。
     *
     * 优先用 CI 生成的 `sleeptone-release.json`（权威），
     * 拿不到就退回解析 APK 附件名（脚本生成，也守规矩）。
     */
    private fun resolveVersion(assets: List<AssetInfo>, apk: AssetInfo): AppVersion? {
        val manifest = assets.firstOrNull { it.name == ReleaseParser.MANIFEST_ASSET }
        if (manifest != null) {
            try {
                val json = get(manifest.downloadUrl)
                ReleaseParser.parseManifestJson(json)?.let { return it }
            } catch (e: Exception) {
                // 拿不到就退回附件名，不影响主流程
            }
        }
        return ReleaseParser.parseAssetName(apk.name)
    }

    private fun parseAssets(arr: JSONArray?): List<AssetInfo> {
        if (arr == null) return emptyList()
        val out = ArrayList<AssetInfo>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name")
            val url = o.optString("browser_download_url")
            if (name.isBlank() || url.isBlank()) continue
            out.add(AssetInfo(name, url, o.optLong("size")))
        }
        return out
    }

    private fun get(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "SleepTone-Android")
        }
        try {
            val code = conn.responseCode
            if (code == 404) throw HttpError("找不到仓库或 Release：$repo")
            if (code == 403 || code == 429) throw HttpError("GitHub 访问太频繁，稍后再试")
            if (code !in 200..299) throw HttpError("GitHub 返回了 $code")
            return conn.inputStream.use { input ->
                BufferedReader(InputStreamReader(input)).readText()
            }
        } finally {
            conn.disconnect()
        }
    }

    private class HttpError(message: String) : Exception(message)

    companion object {
        /** `owner/repo` 才算配置好了；占位符和空串都算没配 */
        fun isRepoConfigured(repo: String?): Boolean {
            val r = repo?.trim().orEmpty()
            if (r.isEmpty()) return false
            if (r.contains("OWNER") || r.contains("REPO")) return false
            return r.count { it == '/' } == 1 && r.length > 3
        }
    }
}
