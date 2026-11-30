package org.sleeptone.android.monitor

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 监测状态的全局广播。
 *
 * 用一个进程内的 StateFlow，而不是绑定服务：界面只要「知道现在录没录」，
 * 不需要跟服务双向通信。真正要传的是音频样本，那条路必须走服务。
 */
object MonitorBus {

    data class State(
        val running: Boolean = false,
        val startedAt: Long = 0L,
        val elapsedMs: Long = 0L,
        val sampleRate: Int = 0,
        val sourceName: String = "",
        val error: String? = null
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    internal fun update(s: State) {
        _state.value = s
    }
}
