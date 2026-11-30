package org.sleeptone.android.update

/**
 * App 版本（用户可见的发布版本）。
 *
 * - [name] 语义化版本，例如 `0.2.0`
 * - [code] 构建号，单调递增整数，例如 `2`
 *
 * 判断「是不是更新的版本」**只看 code**，不看 name：
 * 用户可能拿到一个 `0.2.1` 但 code 反而更小的包（换分支构建的），
 * 那不应该被当成升级。
 */
data class AppVersion(val name: String, val code: Int) {

    fun display(): String = "$name ($code)"

    /** 比 [other] 新吗？code 相同视为同一个版本。 */
    fun isNewerThan(other: AppVersion): Boolean = code > other.code

    companion object {
        /** 解析 `0.2.0` / `v0.2.0` 这样的字符串，失败返回 null。 */
        fun parseName(text: String?): String? {
            if (text.isNullOrBlank()) return null
            val t = text.trim().removePrefix("v")
            return t.takeIf { it.matches(Regex("\\d+(?:\\.\\d+)*")) }
        }
    }
}

/** GitHub Release 里的一个附件 */
data class AssetInfo(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

/**
 * 一次可安装的发布。
 *
 * 只包含 App 真正需要的字段，不把整个 GitHub JSON 到处传。
 */
data class ReleaseInfo(
    val tag: String,
    val version: AppVersion,
    val notes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val publishedAt: String
)

/**
 * 解析 Release 里的附件。
 *
 * ## 附件命名规则
 *
 * CI 发布的 APK 一律叫 `sleeptone-v<版本名>-<构建号>.apk`，
 * 例如 `sleeptone-v0.2.0-2.apk`。
 *
 * 之所以把版本号编进文件名而不是只靠 tag：
 * tag 是人写的，可能写成 `v0.2.0` 也可能写成 `release-0.2.0`；
 * 而文件名是脚本生成的，一定守规矩。App 只认文件名，
 * 这样即使以后改了 tag 规则也不会影响更新。
 *
 * 另外 CI 还会附带一个 `sleeptone-release.json`，里面是权威版本信息；
 * 有它就用它，没有就退回解析文件名。
 */
object ReleaseParser {

    const val ASSET_PREFIX = "sleeptone-"
    const val APK_SUFFIX = ".apk"
    const val MANIFEST_ASSET = "sleeptone-release.json"

    private val ASSET_REGEX =
        Regex("^sleeptone-v?(\\d+(?:\\.\\d+)*)-(\\d+)\\.apk$")

    /**
     * 从附件名里解析版本。
     *
     * `sleeptone-v0.2.0-2.apk` → `AppVersion("0.2.0", 2)`
     */
    fun parseAssetName(name: String): AppVersion? {
        val m = ASSET_REGEX.matchEntire(name.trim()) ?: return null
        val versionName = m.groupValues[1]
        val code = m.groupValues[2].toIntOrNull() ?: return null
        return AppVersion(versionName, code)
    }

    /**
     * 挑出可安装的 APK 附件。
     *
     * 一个 Release 里可能有多个 APK（比如 debug 和 release），
     * 这里优先挑版本号最大的那个——用户要的是最新的。
     */
    fun pickApkAsset(assets: List<AssetInfo>): AssetInfo? =
        assets.filter { it.name.endsWith(APK_SUFFIX) && it.name.startsWith(ASSET_PREFIX) }
            .mapNotNull { asset -> parseAssetName(asset.name)?.let { asset to it } }
            .maxByOrNull { it.second.code }
            ?.first

    /**
     * 解析 CI 生成的 `sleeptone-release.json`。
     *
     * 格式：
     * ```json
     * { "version_name": "0.2.0", "version_code": 2, "apk_asset": "sleeptone-v0.2.0-2.apk" }
     * ```
     */
    fun parseManifestJson(json: String): AppVersion? {
        val name = extractString(json, "version_name") ?: return null
        val code = extractInt(json, "version_code") ?: return null
        return AppVersion(name, code)
    }

    // 用正则而不是 org.json：这个文件是纯逻辑、可以跑 JVM 单测，
    // 而 org.json 在纯 JVM 测试环境里是 Android 的桩实现（抛异常）。
    private fun extractString(json: String, key: String): String? =
        Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(json)?.groupValues?.get(1)

    private fun extractInt(json: String, key: String): Int? =
        Regex("\"$key\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toIntOrNull()

    private val LINK_REGEX = Regex("\\[([^\\]]*)]\\([^)]*\\)")
    private val BOLD_REGEX = Regex("\\*\\*(.+?)\\*\\*")

    /**
     * 把 Release 说明（Markdown）转成手机上能直接读的纯文本。
     *
     * Release 说明是人手写的 Markdown，App 里没有 Markdown 渲染器，
     * 直接显示会出现 `## 标题`、`- 列表`、`**加粗**`、反引号这类原始标记。
     * 这里做一次保守清洗：去掉标记符、保留文字与结构，不试图做完整排版。
     */
    fun toPlainText(markdown: String): String {
        val out = StringBuilder()
        var inFence = false
        for (raw in markdown.lines()) {
            var line = raw.trim()
            if (line.startsWith("```")) {
                inFence = !inFence
                continue
            }
            if (inFence) {
                out.append("  ").append(line).append('\n')
                continue
            }
            if (line.isEmpty()) {
                // 连续空行压成一个
                if (!out.isEmpty() && !out.endsWith("\n\n")) out.append('\n')
                continue
            }
            line = line.trimStart('#').trim()
            line = line.trimStart('>').trim()
            if (line.startsWith("- ") || line.startsWith("* ") || line.startsWith("+ ")) {
                line = "· " + line.drop(2)
            }
            line = BOLD_REGEX.replace(line) { it.groupValues[1] }
            line = line.replace("`", "")
            line = LINK_REGEX.replace(line) { it.groupValues[1] }
            out.append(line).append('\n')
        }
        return out.toString().trim()
    }
}
