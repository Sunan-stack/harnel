package com.hermes.mobile.runtime

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.ServerSocket

/**
 * 在容器里常驻运行 `dsh web`，并把它的本地地址交给 WebView。
 * 进程只启动一次；页面重建、切后台都不会重启服务。
 */
object DshServer {

    enum class Phase { Stopped, Starting, Running, Failed }

    data class State(
        val phase: Phase = Phase.Stopped,
        val url: String? = null,
        val detail: String = "未启动",
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    // 以下字段会在主线程、boot 线程、看门狗线程之间共享，必须保证可见性
    @Volatile
    private var process: Process? = null

    @Volatile
    private var starting = false

    @Volatile
    private var port: Int = EngineConfig.WEB_PORT

    @Volatile
    private var token: String? = null

    @Volatile
    private var lastRetryAt = 0L

    @Volatile
    private var watchdog: Thread? = null

    /** 连续自愈次数：探活成功即清零，超过上限就停在 Failed，不再无限重启。 */
    @Volatile
    private var autoRestarts = 0

    /** 每次 start/stop 递增：上一轮还没结束的 boot 线程发现代数变化就立刻退出，不再改状态。 */
    @Volatile
    private var generation = 0

    private const val BOOT_TIMEOUT_MS = 360_000L
    // 就绪检测要快：1 秒一轮会让「dsh 已就绪」到「界面出现」凭空多等近 1 秒
    private const val POLL_INTERVAL_MS = 300L
    private const val RETRY_COOLDOWN_MS = 30_000L
    private const val WATCHDOG_INTERVAL_MS = 30_000L
    private const val MAX_AUTO_RESTARTS = 3

    private fun stateFile(): File = File(RuntimePaths.rootfs, "root/.dsh-web-state")

    @Synchronized
    fun start() {
        // Failed 只能由用户手动重试或自愈流程（先 stop 再 start）恢复，避免页面事件无意重拉
        if (starting || _state.value.phase == Phase.Running || _state.value.phase == Phase.Failed) return
        if (!RuntimePaths.dshInstalled()) {
            _state.value = State(Phase.Failed, null, "尚未安装 Harnel Agent")
            return
        }
        starting = true
        val gen = ++generation
        _state.value = State(Phase.Starting, null, "正在启动 Harnel…")
        EngineService.start(RuntimePaths.appContext)
        Thread({ boot(gen) }, "dsh-web").apply { isDaemon = true }.start()
    }

    /** 401 自愈用：带冷却，避免和手动重试互相触发形成重启风暴。 */
    fun retry() = restart(force = false)

    /** 用户手动点「重新启动」：绕过冷却，立即重启，并给自动自愈重新计数。 */
    fun retryNow() {
        autoRestarts = 0
        restart(force = true)
    }

    /** 健康检查触发的自愈：不受手动重试冷却限制，但自身有 60 秒以上的间隔。 */
    private fun restart(force: Boolean) {
        val now = System.currentTimeMillis()
        // 防止 401 自愈与手动重试互相触发，形成重启风暴
        if (!force && now - lastRetryAt < RETRY_COOLDOWN_MS) return
        lastRetryAt = now
        stop()
        start()
    }

    @Synchronized
    fun stop() {
        generation++
        watchdog?.interrupt()
        watchdog = null
        runCatching {
            process?.let { p ->
                p.destroy()
                // 等旧进程真的退出再换端口重起：否则短时间内会有两个 dsh 同时读写同一个 rootfs。
                // 主线程调用（退出应用、授权回调）不能等，否则会卡住界面。
                val canWait = android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
                if (canWait && !p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                    p.destroyForcibly().waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
        }
        process = null
        token = null
        starting = false
        stateFile().delete()
        _state.value = State(Phase.Stopped, null, "已停止")
    }

    private fun boot(gen: Int) {
        fun stale() = gen != generation
        try {
            runCatching { EngineRuntime.refreshDns() }
            DshInstaller.ensureRenameShim()
            // 镜像里的 dsh 入口是软链，Android 9 下 readlink 会被 seccomp 拦成 ENOSYS
            DshInstaller.ensureDshWrapper()
            // 默认工作区固定为 /root（即安卓共享目录），而不是去查容器里没有的 xdg-user-dir
            DshInstaller.ensureWorkspacePatch()
            // 容器时区跟随手机，否则 date / 日志时间会按 UTC 显示
            DshInstaller.ensureTimezone()
            // 上次启动的服务可能还在跑：端口可连且日志里还有对应 token 就复用
            val cachedPort = readStatePort()
            if (cachedPort != null) {
                port = cachedPort
                val logText = runCatching { RuntimePaths.dshLogFile().readText() }.getOrDefault("")
                val cachedToken = parseToken(logText)
                // probe() 把 401 也算监听：必须再带 token 请求一次，否则失效的 token
                // 会被当成就绪地址交给 WebView，表现为反复 401 重启
                if (cachedToken != null && probe() && tokenUsable(cachedToken)) {
                    if (stale()) return
                    token = cachedToken
                    val url = buildUrl(cachedToken)
                    writeState(port, url)
                    markRunning(url, "复用已运行的 dsh web：$url")
                    return
                }
            }
            if (stale()) return

            // 新进程会生成新的访问 token：必须先清空旧值，否则探活（401 也算监听）会立刻把
            // 旧 token 当成就绪地址交给 WebView，导致反复 401 重启
            token = null
            val log = RuntimePaths.dshLogFile()
            log.parentFile?.mkdirs()
            log.writeText("")
            // 只有确实有残留进程（上次留了状态文件，或首选端口被占）才需要清理，
            // 否则这两步在冷启动里是纯等待
            if (cachedPort != null || portInUse(EngineConfig.WEB_PORT)) {
                killLeftoverDsh()
                Thread.sleep(300)
            }

            verifySharedMount()

            // dsh 的配置与设置都落在 /root/.dsh：启动前先把它修到可用状态
            runCatching {
                val configDir = File(RuntimePaths.rootfs, "root/.dsh")
                configDir.mkdirs()
                // proot 下 dsh 的文件锁在进程退出后不会释放，残留的 .lock 会让设置写入一直超时，
                // 表现就是「在设置里改了语言/主题，过一会又变回去」
                configDir.walkTopDown()
                    .filter { it.isFile && it.name.endsWith(".lock") }
                    .forEach { lock ->
                        if (lock.delete()) RuntimeLogger.append("清理残留锁 ${lock.name}")
                    }
                // dsh 的配置 patch 文件必须是顶层 YAML 数组：缺失时 UI 的设置（语言等）写不进去，
                // 空文件又会让 dsh 启动直接失败，这里统一补成合法的空数组
                val patchFile = File(configDir, "cordis.patch.yml")
                if (!patchFile.exists() || patchFile.readText().isBlank()) {
                    patchFile.writeText("[]\n")
                    RuntimeLogger.append("已初始化配置文件 cordis.patch.yml = []")
                }
            }

            if (stale()) return
            port = findFreePort()
            process = ProotLauncher().startLogging(
                log,
                RuntimePaths.dshGuestPath(), "web",
                "--patch", RuntimePaths.workspacePatchGuestPath(),
                "--port", port.toString(),
                "--no-open",
            )
            RuntimeLogger.append("dsh web 已启动（端口 $port），等待就绪…")

            val startedAt = System.currentTimeMillis()
            val deadline = startedAt + BOOT_TIMEOUT_MS
            var lastNotice = 0L
            var lastLogSize = -1L
            while (System.currentTimeMillis() < deadline) {
                if (stale()) return
                Thread.sleep(POLL_INTERVAL_MS)
                if (stale()) return
                val exited = runCatching { process?.isAlive == false }.getOrDefault(false)
                // proot 下每次读文件都有固定开销：日志没变就不读，避免和 dsh 自己的加载抢 I/O
                val size = log.length()
                if (size != lastLogSize) {
                    lastLogSize = size
                    val current = parseToken(log.readText())
                    if (current != null) token = current
                }
                val url = buildUrl(token)
                // 必须先拿到 token：没有 token 的地址会被 dsh 拒绝（401），WebView 会白屏
                if (token != null && probe()) {
                    if (stale()) return
                    writeState(port, url)
                    markRunning(url, "dsh web 就绪：$url")
                    return
                }
                // 首次启动要装/编译插件，这里给出可见的等待进度
                val elapsed = (System.currentTimeMillis() - startedAt) / 1000
                if (elapsed - lastNotice >= 5) {
                    lastNotice = elapsed
                    _state.value = State(
                        Phase.Starting,
                        null,
                        "正在启动 Harnel…${stageHint(log)}",
                    )
                }
                if (exited) break
            }

            if (stale()) return
            val exitCode = runCatching { process?.exitValue() }.getOrNull()
            val reason = failureReason(log, exitCode)
            _state.value = State(Phase.Failed, null, "启动失败：\n$reason")
            RuntimeLogger.append("dsh web 启动失败：$reason")
            // 失败现场完整进日志页，卡片只展示提炼后的关键行
            runCatching {
                log.readLines().filter { it.isNotBlank() }.takeLast(40)
                    .forEach { RuntimeLogger.append("  dsh> $it") }
            }
            diagnoseNativeBinding()
        } catch (t: Throwable) {
            if (!stale()) {
                RuntimeLogger.append("dsh web 启动异常：${t.message}")
                _state.value = State(Phase.Failed, null, t.message ?: "启动异常")
            }
        } finally {
            if (!stale()) starting = false
        }
    }

    /** 启动失败时在容器里探一次原生模块：文件在不在、能不能 require。 */
    private fun diagnoseNativeBinding() {
        runCatching {
            val script = """
                const fs = require('fs');
                const path = require('path');
                const base = '/usr/local/lib/node_modules';
                const packs = fs.readdirSync(base).filter((n) => n.startsWith('node-addon-require-builtin-linux'));
                console.log('packs=' + packs.join(','));
                for (const pkg of packs) {
                  const dir = path.join(base, pkg, 'prebuilt');
                  console.log(pkg + ' prebuilt=' + (fs.existsSync(dir) ? fs.readdirSync(dir).join(',') : 'missing'));
                  if (!fs.existsSync(dir)) continue;
                  for (const f of fs.readdirSync(dir)) {
                    const file = path.join(dir, f);
                    try {
                      console.log('stat ' + f + ' size=' + fs.statSync(file).size + ' mode=' + (fs.statSync(file).mode & 0o777).toString(8));
                      require(file);
                      console.log('load-ok ' + f);
                    } catch (e) {
                      console.log('load-fail ' + f + ' ' + (e && e.message ? e.message : String(e)));
                    }
                  }
                }
            """.trimIndent()
            val probe = ProotLauncher().startMerged("/usr/local/bin/node", "-e", script)
            val out = StringBuilder()
            val reader = Thread {
                runCatching { probe.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }
            }.apply { isDaemon = true; start() }
            if (!probe.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)) probe.destroyForcibly()
            reader.join(3_000)
            out.lines().filter { it.isNotBlank() }.takeLast(20)
                .forEach { RuntimeLogger.append("  diag> $it") }
        }
    }

    private fun markRunning(url: String, logLine: String) {
        _state.value = State(Phase.Running, url, "运行中")
        RuntimeLogger.append(logLine)
        startWatchdog()
    }

    /** 运行期健康检查：dsh 崩溃后界面会停在失效页，这里探测到就自动拉起。 */
    private fun startWatchdog() {
        watchdog?.interrupt()
        watchdog = Thread({
            var failures = 0
            while (!Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(WATCHDOG_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (_state.value.phase != Phase.Running) continue
                if (probe()) {
                    failures = 0
                    autoRestarts = 0
                } else if (++failures >= 2) {
                    failures = 0
                    if (autoRestarts >= MAX_AUTO_RESTARTS) {
                        RuntimeLogger.append("dsh 已连续 $autoRestarts 次自愈失败，停止自动重启")
                        _state.value = State(Phase.Failed, null, "服务反复崩溃，已停止自动重启")
                        return@Thread
                    }
                    autoRestarts++
                    // 递增退避：30s、60s、120s，避免起不来时每 30 秒重建一轮 proot
                    val backoff = WATCHDOG_INTERVAL_MS shl (autoRestarts - 1)
                    RuntimeLogger.append(
                        "dsh 健康检查连续失败，${backoff / 1000}s 后进行第 $autoRestarts 次自动重启",
                    )
                    try {
                        Thread.sleep(backoff)
                    } catch (_: InterruptedException) {
                        return@Thread
                    }
                    restart(force = true)
                }
            }
        }, "dsh-watchdog").apply { isDaemon = true; start() }
    }

    /** 把 dsh 日志的最后一行带进等待文案，让用户知道卡在哪个阶段。 */
    private fun stageHint(log: File): String {
        val last = runCatching {
            log.readLines().lastOrNull { it.isNotBlank() }
        }.getOrNull()?.trim().orEmpty()
        if (last.isEmpty()) return ""
        val text = if (last.length > 60) last.take(60) + "…" else last
        return "\n$text"
    }

    /**
     * 从日志里挑出真正有用的报错行。
     * 直接取最后 8 行只会拿到 node 的调用栈，看不到「Cannot find module 'xxx'」这句关键信息。
     */
    private fun failureReason(log: File, exitCode: Int?): String {
        val lines = runCatching { log.readLines() }
            .getOrDefault(emptyList())
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (lines.isEmpty()) {
            return if (exitCode != null) {
                "dsh 进程已退出（退出码 $exitCode），没有输出任何日志"
            } else {
                "等待 ${BOOT_TIMEOUT_MS / 1000} 秒仍未就绪"
            }
        }
        val keys = listOf(
            "Error", "Cannot find module", "ERR_", "error while loading",
            "ENOSPC", "EACCES", "No usable", "No prebuilt", "prebuilt",
            "optional-package", "local-build", "message:",
        )
        val errors = lines.filter { line -> keys.any { line.contains(it) } }
            .map { if (it.length > 200) it.take(200) + "…" else it }
            .distinct()
            .takeLast(8)
        if (errors.isEmpty()) return lines.takeLast(6).joinToString("\n")
        val text = errors.joinToString("\n")
        return if (text.contains("ERR_MODULE_NOT_FOUND")) {
            "$text\nAgent 依赖不完整，请点「重新安装」"
        } else {
            text
        }
    }

    /**
     * 启动前实测共享工作区，两个方向都要过：
     * 容器写 → 安卓侧读得到；安卓侧写 → 容器读得到。
     * proot 对无权访问的 bind 只会打印警告并继续跑，不实测的话「没挂上」是静默的。
     *
     * 这次自检要额外起一个 proot 实例，冷启动里白占两三秒。所以结果会记下来：
     * 目录没变、镜像没换、目录现在依然可写，就直接沿用上次通过的结论。
     */
    private fun verifySharedMount() {
        val dir = RuntimePaths.sharedDir
        if (mountRecentlyVerified(dir)) {
            RuntimeLogger.append("共享工作区已挂载（沿用上次自检结果）：${dir.absolutePath}")
            return
        }
        val outName = ".hermes-mount-out"
        val inName = ".hermes-mount-in"
        val hostOut = File(dir, outName)
        val hostIn = File(dir, inName)
        runCatching { hostOut.delete() }
        runCatching { hostIn.writeText("from-android") }

        val output = StringBuilder()
        val script = "echo from-container > /root/$outName; " +
            "cat /root/$inName 2>/dev/null; " +
            // 顺带探测挂载点支持哪些操作，dsh 建工作区失败时这里能直接看出原因
            "cd /root && mkdir -p .cap/sub 2>&1 | sed 's/^/mkdir:/'; " +
            "echo x > .cap/f 2>&1 | sed 's/^/write:/'; " +
            "ln -s f .cap/link 2>&1 | sed 's/^/symlink:/'; " +
            "ln f .cap/hard 2>&1 | sed 's/^/hardlink:/'; " +
            "mv .cap/f .cap/f2 2>&1 | sed 's/^/rename:/'; " +
            "chmod 700 .cap/f2 2>&1 | sed 's/^/chmod:/'; " +
            "rm -rf .cap; " +
            // dsh 建默认工作区时会 realpath 工作目录，挂载点上这一步最容易出问题
            "/usr/local/bin/node -e \"require('fs').promises.realpath('/root')" +
            ".then(p=>console.log('realpath:'+p)).catch(e=>console.log('realpath-err:'+e.code))\""
        val code = runCatching {
            val process = ProotLauncher().startMerged("/bin/sh", "-c", script)
            val reader = Thread {
                runCatching { process.inputStream.bufferedReader().forEachLine { output.appendLine(it) } }
            }.apply { isDaemon = true; start() }
            val finished = process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            // 等输出读完再判断，否则 proot 的告警可能还没进缓冲区
            reader.join(3_000)
            finished
        }.getOrDefault(false)

        val containerToHost = code &&
            runCatching { hostOut.exists() && hostOut.readText().trim() == "from-container" }
                .getOrDefault(false)
        val hostToContainer = output.toString().contains("from-android")
        val mounted = containerToHost && hostToContainer

        RuntimeLogger.append(
            if (mounted) {
                "共享工作区已挂载（双向）：${dir.absolutePath} ⇄ 容器 /root"
            } else {
                "共享工作区挂载异常：容器→安卓=$containerToHost 安卓→容器=$hostToContainer，" +
                    "源目录 ${dir.absolutePath}"
            },
        )
        if (mounted) {
            runCatching {
                mountCacheFile().writeText("${dir.absolutePath}\n${rootfsKey()}\n")
            }
        }
        val detail = output.toString().trim()
        val capability = detail.lines().filter { it.contains(':') && it.length < 120 }
        if (capability.isNotEmpty()) {
            RuntimeLogger.append("挂载点能力：${capability.joinToString(" | ")}")
        }
        if (!mounted) {
            if (detail.isNotEmpty()) RuntimeLogger.append("挂载自检输出：${detail.take(300)}")
            // 失败时保留现场，方便直接从安卓侧确认文件到底落在哪
            RuntimeLogger.append(
                "挂载自检现场：安卓侧=${dir.list()?.joinToString().orEmpty()} " +
                    "镜像侧=${File(RuntimePaths.rootfs, "root/workspace").list()?.joinToString().orEmpty()}",
            )
        }
        runCatching { hostOut.delete() }
        runCatching { hostIn.delete() }
    }

    /** 挂载自检结果的缓存文件：目录没变、镜像没换时不必每次冷启动都重跑一遍自检。 */
    private fun mountCacheFile(): File = File(RuntimePaths.files, ".mount-verified")

    /** 重装镜像后 .ready 时间戳变化，挂载自检缓存随之失效。 */
    private fun rootfsKey(): String =
        "${RootfsBundle.size()}-${File(RuntimePaths.rootfs, ".ready").lastModified()}"

    private fun mountRecentlyVerified(dir: File): Boolean = runCatching {
        val cache = mountCacheFile()
        if (!cache.isFile) return@runCatching false
        val lines = cache.readLines()
        lines.size >= 2 &&
            lines[0] == dir.absolutePath &&
            lines[1] == rootfsKey() &&
            dir.isDirectory &&
            dir.canWrite()
    }.getOrDefault(false)

    private fun portInUse(candidate: Int): Boolean = runCatching {
        ServerSocket(candidate, 1, java.net.InetAddress.getByName("127.0.0.1")).use { false }
    }.getOrDefault(true)

    /**
     * 清理上次异常退出残留的 dsh 进程。
     * Android 的 toybox 没有 pkill，只能自己扫 /proc；同 uid 才读得到 cmdline，
     * 正好只覆盖本应用拉起来的子进程。
     */
    private fun killLeftoverDsh() {
        val self = android.os.Process.myPid()
        File("/proc").listFiles()?.forEach { dir ->
            val pid = dir.name.toIntOrNull() ?: return@forEach
            if (pid == self) return@forEach
            val cmdline = runCatching { File(dir, "cmdline").readBytes() }.getOrNull() ?: return@forEach
            val text = String(cmdline).replace('\u0000', ' ').trim()
            if (!text.contains("lib/bin.js")) return@forEach
            RuntimeLogger.append("清理残留进程 $pid：$text")
            runCatching { android.os.Process.killProcess(pid) }
        }
    }

    /** 上次异常退出可能留下占端口的进程，这里从首选端口向后找一个可用的。 */
    private fun findFreePort(): Int {
        for (candidate in EngineConfig.WEB_PORT until EngineConfig.WEB_PORT + 20) {
            val free = runCatching {
                ServerSocket(candidate, 1, java.net.InetAddress.getByName("127.0.0.1")).use { true }
            }.getOrDefault(false)
            if (free) return candidate
        }
        return EngineConfig.WEB_PORT
    }

    private fun buildUrl(token: String?): String {
        val base = "http://127.0.0.1:$port/"
        return if (token.isNullOrBlank()) base else "$base?token=$token"
    }

    /** 状态文件内容为「端口 地址」，复用旧服务时只需要端口。 */
    private fun readStatePort(): Int? {
        val text = runCatching { stateFile().readText() }.getOrDefault("")
        return text.trim().split(" ", limit = 2).firstOrNull()?.toIntOrNull()
    }

    private fun writeState(port: Int, url: String) {
        runCatching {
            stateFile().parentFile?.mkdirs()
            stateFile().writeText("$port $url")
        }
    }

    /** dsh 启动时会打印带 token 的访问地址。 */
    private fun parseToken(log: String): String? =
        Regex("http://127\\.0\\.0\\.1:${port}/\\?token=([A-Za-z0-9_\\-]+)")
            .find(log)
            ?.groupValues
            ?.getOrNull(1)

    /** 带 token 请求一次首页：只有 200/30x 才算这个 token 还能用（401 说明已失效）。 */
    private fun tokenUsable(candidate: String): Boolean = runCatching {
        java.net.Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress("127.0.0.1", port), 2_000)
            socket.soTimeout = 3_000
            socket.getOutputStream().write(
                "GET /?token=$candidate HTTP/1.0\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
                    .toByteArray(),
            )
            socket.getOutputStream().flush()
            val statusLine = socket.getInputStream().bufferedReader().readLine().orEmpty()
            statusLine.contains(" 200") || statusLine.contains(" 302") || statusLine.contains(" 303")
        }
    }.getOrDefault(false)

    /** 直接用裸 TCP 探活，避免 HttpURLConnection 的跳转/鉴权策略干扰。 */
    private fun probe(): Boolean = runCatching {
        java.net.Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress("127.0.0.1", port), 2_000)
            socket.soTimeout = 3_000
            socket.getOutputStream().write(
                "GET / HTTP/1.0\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n".toByteArray(),
            )
            socket.getOutputStream().flush()
            val statusLine = socket.getInputStream().bufferedReader().readLine().orEmpty()
            // 不带 token 返回 401 也说明服务已在监听；带 token 的首访是 303
            statusLine.contains(" 200") || statusLine.contains(" 302") ||
                statusLine.contains(" 303") || statusLine.contains(" 401")
        }
    }.getOrDefault(false)
}
