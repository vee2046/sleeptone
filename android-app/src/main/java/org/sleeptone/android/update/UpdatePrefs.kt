package org.sleeptone.android.update

import android.content.Context
import org.sleeptone.android.BuildConfig

/**
 * 更新相关的本地设置。
 *
 * 用 SharedPreferences 而不是 DataStore：这个 App 已经在用 Room，
 * 但这里只有两三个小字段，不值得再引一套异步存储。
 */
class UpdatePrefs(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("sleeptone_update", Context.MODE_PRIVATE)

    /**
     * GitHub 仓库地址（`owner/repo`）。
     *
     * 默认值来自构建时写进 [BuildConfig.GITHUB_REPO] 的配置，
     * 用户也可以在 App 里改成别的仓库（比如自己 fork 的版本）。
     */
    var repo: String
        get() = sp.getString(KEY_REPO, null)?.takeIf { it.isNotBlank() } ?: BuildConfig.GITHUB_REPO
        set(value) {
            sp.edit().putString(KEY_REPO, value.trim()).apply()
        }

    /**
     * 启动时自动检查更新。
     *
     * 默认**开**：这是 App 唯一的网络请求，且不带任何用户数据。
     * 用户可以在「关于与更新」里关掉，关掉后只有手动点「检查更新」才联网。
     */
    var autoCheck: Boolean
        get() = sp.getBoolean(KEY_AUTO, true)
        set(value) {
            sp.edit().putBoolean(KEY_AUTO, value).apply()
        }

    /** 上次检查时间（毫秒），用于「上次检查：…」文案 */
    var lastCheckAt: Long
        get() = sp.getLong(KEY_LAST_CHECK, 0L)
        set(value) {
            sp.edit().putLong(KEY_LAST_CHECK, value).apply()
        }

    /** 用户点过「以后再说」的版本号；这个版本不再反复提示 */
    var ignoredVersionCode: Int
        get() = sp.getInt(KEY_IGNORED, 0)
        set(value) {
            sp.edit().putInt(KEY_IGNORED, value).apply()
        }

    private companion object {
        const val KEY_REPO = "repo"
        const val KEY_AUTO = "auto_check"
        const val KEY_LAST_CHECK = "last_check_at"
        const val KEY_IGNORED = "ignored_version_code"
    }
}
