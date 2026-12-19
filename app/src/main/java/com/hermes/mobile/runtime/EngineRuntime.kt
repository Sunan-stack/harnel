package com.hermes.mobile.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** 引擎的全局状态：是否已安装、当前安装进度。 */
object EngineRuntime {

    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state

    /** 实时输出保留的行数，够界面滚动展示即可。 */
    private const val MAX_LOG_LINES = 40

    /** 输出与进度回调可能每秒上千次，限频后再推给界面，否则界面只会被刷到卡住。 */
    private const val MIN_EMIT_INTERVAL_MS = 120L

    fun refresh() {
        val ready = File(RuntimePaths.rootfs, ".ready").exists()
        val installed = ready && RuntimePaths.dshInstalled()
        _state.value = if (installed) {
            EngineState(EngineStage.Ready, 1f, "引擎就绪", "${com.hermes.mobile.AppTier.name} 已就绪")
        } else if (ready) {
            EngineState(
                EngineStage.Idle,
                null,
                "尚未安装 Agent",
                "Linux 环境已就绪，点击开始安装将解包内置 Agent",
            )
        } else {
            EngineState(EngineStage.Idle, null, "尚未安装", "首次使用需要先准备 Linux 运行时")
        }
    }

    suspend fun install(): Result<Unit> = guarded { doRun(false) }

    /** 强制重装 dsh：先停掉正在运行的服务，再从内置包重新解包 Agent。 */
    suspend fun reinstall(): Result<Unit> = guarded {
        DshServer.stop()
        EngineService.stop(RuntimePaths.appContext)
        _state.value = EngineState(EngineStage.Idle, null, "等待重新安装", "")
        doRun(true)
    }

    private val installing = AtomicBoolean(false)

    /** 安装状态切换有一瞬间不是 isBusy，连续点击可能触发第二次安装，这里兜底互斥。 */
    private suspend fun guarded(block: suspend () -> Result<Unit>): Result<Unit> {
        if (!installing.compareAndSet(false, true)) {
            return Result.failure(IllegalStateException("安装正在进行中"))
        }
        try {
            return block()
        } finally {
            installing.set(false)
        }
    }

    private suspend fun doRun(force: Boolean): Result<Unit> {
        val startedAt = System.currentTimeMillis()
        val logs = ArrayDeque<String>()
        var lastEmit = 0L
        var step = 0
        var lastStep = -1

        fun push(line: String) {
            if (line.isBlank()) return
            val text = line.trim()
            // 下载进度每秒会回调很多次，同一行内容重复入队只会把真正的日志挤掉
            if (text == logs.lastOrNull()) return
            logs.addLast(text)
            while (logs.size > MAX_LOG_LINES) logs.removeFirst()
        }

        fun emit(stage: EngineStage, progress: Float?, message: String) {
            val now = System.currentTimeMillis()
            // 阶段变化、步骤推进、收尾进度和终态必须立刻反映到界面；其余按间隔限频
            val mustEmit = stage != _state.value.stage ||
                step != lastStep ||
                progress == 1f ||
                stage == EngineStage.Ready ||
                stage == EngineStage.Failed
            if (!mustEmit && now - lastEmit < MIN_EMIT_INTERVAL_MS) return
            lastEmit = now
            lastStep = step
            _state.value = EngineState(
                stage = stage,
                progress = progress,
                title = message.ifBlank { _state.value.title },
                detail = logs.lastOrNull().orEmpty(),
                logs = logs.toList(),
                startedAt = startedAt,
            )
        }

        val installer = DshInstaller(
            onProgress = { stage, progress, message ->
                if (message.isNotBlank()) push(message)
                emit(stage, progress, message)
            },
            onOutput = { line ->
                push(line)
                val current = _state.value
                emit(current.stage, current.progress, current.title)
            },
            onStep = { index ->
                step = index
                val current = _state.value
                emit(current.stage, current.progress, current.title)
            },
            force = force,
        )
        val result = installer.install()
        if (result.isSuccess) refresh()
        return result
    }

    /** 安装过程中网络变化时刷新容器 DNS。 */
    fun refreshDns() {
        runCatching { DshInstaller(onProgress = { _, _, _ -> }).writeResolvConf() }
    }

    /** 手动补装运行依赖（日志页入口）：后台执行一键安装脚本，过程写进日志。 */
    fun ensureDependencies() {
        Thread({
            runCatching { DshInstaller(onProgress = { _, _, _ -> }).ensureDependencies() }
                .onFailure { RuntimeLogger.append("补装依赖失败：${it.message}") }
        }, "deps").apply { isDaemon = true }.start()
    }
}
