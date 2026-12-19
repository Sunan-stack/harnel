package com.hermes.mobile.runtime

/** 引擎各个安装阶段。 */
enum class EngineStage {
    Idle,
    Extracting,
    Configuring,
    Ready,
    Failed,
}

data class EngineState(
    val stage: EngineStage = EngineStage.Idle,
    val progress: Float? = null,
    val title: String = "",
    val detail: String = "",
    /** 容器命令与解包过程的实时输出尾部，界面直接展示。 */
    val logs: List<String> = emptyList(),
    /** 本次安装开始的时间戳，界面据此显示已用时间与预计剩余。 */
    val startedAt: Long = 0L,
) {
    val isReady: Boolean get() = stage == EngineStage.Ready
    val isBusy: Boolean get() = stage == EngineStage.Extracting ||
        stage == EngineStage.Configuring

    val isFailed: Boolean get() = stage == EngineStage.Failed
}
