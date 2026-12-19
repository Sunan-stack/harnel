package com.hermes.mobile.feature.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hermes.mobile.runtime.EngineRuntime
import com.hermes.mobile.runtime.EngineState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class SetupViewModel : ViewModel() {

    val state: StateFlow<EngineState> = EngineRuntime.state

    fun install() {
        if (EngineRuntime.state.value.isBusy) return
        viewModelScope.launch {
            EngineRuntime.install()
        }
    }

    /** 强制重装 dsh（服务启动失败后的恢复入口）。 */
    fun reinstall() {
        if (EngineRuntime.state.value.isBusy) return
        viewModelScope.launch {
            EngineRuntime.reinstall()
        }
    }
}
