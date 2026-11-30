package org.sleeptone.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import org.sleeptone.android.data.NightEntity
import org.sleeptone.android.monitor.MonitorBus

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val dao = (app as SleepToneApp).database.nightDao()

    val nights: StateFlow<List<NightEntity>> = dao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val monitor: StateFlow<MonitorBus.State> = MonitorBus.state
}
