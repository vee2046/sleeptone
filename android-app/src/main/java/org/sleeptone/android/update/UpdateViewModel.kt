package org.sleeptone.android.update

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.sleeptone.android.BuildConfig
import java.io.File

/**
 * 「关于与更新」的状态机。
 *
 * ```
 * Idle ──check()──> Checking ──┬─> UpToDate
 *                               ├─> Available ──download()──> Downloading ──> ReadyToInstall
 *                               └─> Failed
 * ```
 */
class UpdateViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = UpdatePrefs(app)
    private val downloader = UpdateDownloader(app.cacheDir)

    /** 更新界面当前显示的状态 */
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val latest: AppVersion) : State
        data class Available(val release: ReleaseInfo) : State
        data class Downloading(val downloaded: Long, val total: Long) : State
        data class ReadyToInstall(val file: File, val release: ReleaseInfo) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** 当前这个 App 的版本 */
    val currentVersion: AppVersion =
        AppVersion(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

    /** 仓库地址 */
    val repo: String get() = prefs.repo

    /** 是否在启动时自动检查 */
    val autoCheck: Boolean get() = prefs.autoCheck

    /** 上次检查时间 */
    val lastCheckAt: Long get() = prefs.lastCheckAt

    fun setRepo(value: String) {
        prefs.repo = value
    }

    fun setAutoCheck(enabled: Boolean) {
        prefs.autoCheck = enabled
    }

    /**
     * 检查更新。
     *
     * @param manual 手动点的检查会弹窗提示；后台自动检查失败就静默，不打扰
     */
    fun check(manual: Boolean) {
        if (_state.value is State.Checking) return
        _state.value = State.Checking
        viewModelScope.launch {
            val result = UpdateChecker(prefs.repo).check(currentVersion)
            prefs.lastCheckAt = System.currentTimeMillis()
            _state.value = when (result) {
                is UpdateChecker.Result.NotConfigured ->
                    State.Failed("还没填 GitHub 仓库地址，点下面「仓库地址」改一下")
                is UpdateChecker.Result.UpToDate ->
                    State.UpToDate(result.latest)
                is UpdateChecker.Result.Available -> {
                    if (result.release.version.code == prefs.ignoredVersionCode) {
                        State.UpToDate(result.current)
                    } else {
                        // 之前已经下过这个包 → 直接回到「可以安装」，
                        // 不用让用户再点一次「下载更新」。
                        val file = downloadedFile(result.release)
                        val ready = withContext(Dispatchers.IO) {
                            file.exists() &&
                                downloader.canReuse(file, result.release.apkSizeBytes)
                        }
                        if (ready) {
                            State.ReadyToInstall(file, result.release)
                        } else {
                            State.Available(result.release)
                        }
                    }
                }
                is UpdateChecker.Result.Failed ->
                    if (manual) State.Failed(result.reason) else State.Idle
            }
        }
    }

    /** 下载新版本 */
    fun download(release: ReleaseInfo) {
        _state.value = State.Downloading(0, release.apkSizeBytes)
        viewModelScope.launch {
            val name = "sleeptone-v${release.version.name}-${release.version.code}.apk"
            val result = downloader.download(release.apkUrl, name, release.apkSizeBytes) { done, total ->
                _state.value = State.Downloading(done, total)
            }
            _state.value = when (result) {
                is UpdateDownloader.Result.Success ->
                    State.ReadyToInstall(result.file, release)
                is UpdateDownloader.Result.Failed ->
                    State.Failed(result.reason)
            }
        }
    }

    /** 已下载的更新包在缓存里的文件名 */
    private fun downloadedFile(release: ReleaseInfo): File =
        File(
            File(getApplication<Application>().cacheDir, "updates"),
            "sleeptone-v${release.version.name}-${release.version.code}.apk"
        )

    /** 用户点「以后再说」：这个版本不再提示 */
    fun ignore(release: ReleaseInfo) {
        prefs.ignoredVersionCode = release.version.code
        _state.value = State.Idle
    }

    /** 清掉「以后再说」的记录 */
    fun clearIgnored() {
        prefs.ignoredVersionCode = 0
    }

    /** 回到初始状态（比如用户点了「关闭」） */
    fun reset() {
        if (_state.value !is State.Downloading) _state.value = State.Idle
    }

    companion object {
        /** 启动后延迟多久做自动检查（毫秒）。先让 App 渲染出来，别让网络拖慢启动。 */
        const val AUTO_CHECK_DELAY_MS = 4_000L
    }
}
