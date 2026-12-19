package com.hermes.mobile.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** 负责准备 Linux 容器，并在其中安装 Node 与 DeepSeek Harness（dsh）。 */
class DshInstaller(
    private val onProgress: (EngineStage, Float?, String) -> Unit,
    /** 强制重装 dsh：即使 /usr/local/bin/dsh 还在也重新走一遍 npm install。 */
    private val force: Boolean = false,
    /** 容器命令的实时输出，界面据此展示进度细节。 */
    private val onOutput: (String) -> Unit = {},
    /** 当前安装步骤下标，界面用它高亮「安装步骤」里对应的一行。 */
    private val onStep: (Int) -> Unit = {},
) {

    companion object {

        /**
         * proot 在部分路径上把 rename 实现成 ENOSYS，dsh 的原子写（凭据、设置、会话）
         * 会直接失败。这里注入一个 Node 预加载脚本，把 ENOSYS 退化成「先删后改名」。
         */
        fun ensureRenameShim() {
            val file = File(RuntimePaths.supportDir(), "dsh-rename-shim.js")
            runCatching {
                file.parentFile?.mkdirs()
                // 冷启动每次重写一遍纯属浪费：内容一致就跳过
                if (!file.exists() || file.readText() != SHIM_SOURCE) {
                    file.writeText(SHIM_SOURCE)
                }
            }
        }

        /**
         * 容器镜像里没有 /etc/localtime，进程默认按 UTC 走（date、日志时间比手机慢 8 小时）。
         * 这里把容器时区同步成手机当前时区：写 /etc/timezone 并链接 /etc/localtime。
         */
        fun ensureTimezone() {
            runCatching {
                val rootfs = RuntimePaths.rootfs
                val id = java.util.TimeZone.getDefault().id
                val etc = File(rootfs, "etc").apply { mkdirs() }
                val timezone = File(etc, "timezone")
                if (!timezone.exists() || timezone.readText().trim() != id) {
                    timezone.writeText("$id\n")
                }
                val zoneFile = File(rootfs, "usr/share/zoneinfo/$id")
                if (!zoneFile.isFile) return
                val localtime = File(etc, "localtime")
                val target = "/usr/share/zoneinfo/$id"
                val current = runCatching {
                    java.nio.file.Files.readSymbolicLink(localtime.toPath()).toString()
                }.getOrNull()
                if (current == target) return
                localtime.delete()
                java.nio.file.Files.createSymbolicLink(localtime.toPath(), java.nio.file.Paths.get(target))
            }.onFailure { RuntimeLogger.append("同步容器时区失败：${it.message}") }
        }

        /**
         * 把 /usr/local/bin/dsh 从软链换成包装脚本。
         *
         * node 解析入口模块时会 realpath 一次，Android 9 的 App seccomp 策略会让这个
         * readlink 直接返回 ENOSYS（proot 拦不到，seccomp 先于 ptrace 生效），dsh 还没
         * 启动就崩。换成真实文件后入口不再经过软链，脚本内部直接 exec 真正的 bin.js。
         */
        fun ensureDshWrapper() {
            val entry = File(
                RuntimePaths.rootfs,
                "usr/local/lib/node_modules/@deepseek-ai/dsh/lib/bin.js",
            )
            val bin = RuntimePaths.dshBinary()
            if (!entry.exists()) return
            runCatching {
                if (bin.exists() && !java.nio.file.Files.isSymbolicLink(bin.toPath())) return
                bin.parentFile?.mkdirs()
                if (bin.exists()) bin.delete()
                // 容器内路径，不是宿主机路径
                bin.writeText(
                    "#!/bin/sh\nexec /usr/local/bin/node " +
                        "/usr/local/lib/node_modules/@deepseek-ai/dsh/lib/bin.js \"\$@\"\n",
                )
                bin.setExecutable(true, false)
                RuntimeLogger.append("dsh 入口已改为包装脚本")
            }.onFailure { RuntimeLogger.append("写入 dsh 包装脚本失败：${it.message}") }
        }

        /**
         * dsh 首次启动要建「默认工作区」，它默认去查系统文档目录（Linux 下调用 xdg-user-dir）。
         * 容器里没有这个命令，会直接报 “Unable to create default workspace”。
         * 这里用 --patch 把文档目录指到共享工作区：既不依赖外部命令，
         * 默认工作区也直接落在安卓侧能看到的那个文件夹里。
         */
        fun ensureWorkspacePatch() {
            val file = File(RuntimePaths.supportDir(), "dsh-workspace-patch.yml")
            val content = buildString {
                appendLine("- id: workspace-controller")
                appendLine("  config:")
                appendLine("    documentsDirectory: /root")
            }
            runCatching {
                file.parentFile?.mkdirs()
                // 用户可能自己往这个 patch 里加插件行：已存在就不再覆盖
                if (!file.exists() || file.readText().isBlank()) {
                    file.writeText(content)
                    RuntimeLogger.append("已写入工作区补丁：默认工作区落在共享目录（/root）")
                }
            }.onFailure { RuntimeLogger.append("写入工作区补丁失败：${it.message}") }
        }

        private const val SHIM_SOURCE = """// Android/proot: rename 可能返回 ENOSYS，这里退化成 unlink+rename，再退化成复制
const fs = require('fs');

function fallbackSync(src, dest) {
  try { fs.unlinkSync(dest); } catch (_) {}
  try { fs.renameSync.__orig(src, dest); return; } catch (_) {}
  fs.copyFileSync(src, dest);
  fs.unlinkSync(src);
}

const origSync = fs.renameSync;
fs.renameSync.__orig = origSync;
fs.renameSync = function (src, dest) {
  try { return origSync.call(fs, src, dest); }
  catch (e) {
    if (e && (e.code === 'ENOSYS' || e.code === 'EXDEV')) return fallbackSync(src, dest);
    throw e;
  }
};

const origAsync = fs.rename;
fs.rename = function (src, dest, cb) {
  origAsync.call(fs, src, dest, function (err) {
    if (!err) { if (cb) cb(null); return; }
    if (err && (err.code === 'ENOSYS' || err.code === 'EXDEV')) {
      try { fallbackSync(src, dest); if (cb) cb(null); return; }
      catch (e) { if (cb) cb(e); return; }
    }
    if (cb) cb(err);
  });
};

const origPromise = fs.promises.rename;
fs.promises.rename = async function (src, dest) {
  try { return await origPromise.call(fs.promises, src, dest); }
  catch (e) {
    if (e && (e.code === 'ENOSYS' || e.code === 'EXDEV')) { fallbackSync(src, dest); return; }
    throw e;
  }
};

// Android 9（API 28）的 App seccomp 策略会让 readlink 一律返回 ENOSYS，而 seccomp 先于
// ptrace 生效，proot 拦不到这个调用。node 解析入口模块、dsh 解析包路径都会因此直接崩。
// 这里只在 ENOSYS 时降级：readlink 视为「不是软链」，realpath 不再展开软链。
const path = require('path');

function notASymlink(p) {
  const err = new Error("EINVAL: invalid argument, readlink '" + p + "'");
  err.code = 'EINVAL';
  err.syscall = 'readlink';
  err.path = p;
  return err;
}

function unresolved(p, options) {
  const resolved = path.resolve(String(p));
  return options && options.encoding === 'buffer' ? Buffer.from(resolved) : resolved;
}

const origReadlinkSync = fs.readlinkSync;
fs.readlinkSync = function (p, options) {
  try { return origReadlinkSync.call(fs, p, options); }
  catch (e) { if (e && e.code === 'ENOSYS') throw notASymlink(p); throw e; }
};

const origReadlink = fs.readlink;
fs.readlink = function (p, options, cb) {
  if (typeof options === 'function') { cb = options; options = undefined; }
  origReadlink.call(fs, p, options, function (err, target) {
    if (err && err.code === 'ENOSYS') { process.nextTick(cb, notASymlink(p)); return; }
    cb(err, target);
  });
};

const origReadlinkPromise = fs.promises.readlink;
fs.promises.readlink = async function (p, options) {
  try { return await origReadlinkPromise.call(fs.promises, p, options); }
  catch (e) { if (e && e.code === 'ENOSYS') throw notASymlink(p); throw e; }
};

const origRealpathSync = fs.realpathSync;
const origRealpathNative = fs.realpathSync.native;
fs.realpathSync = function (p, options) {
  try { return origRealpathSync.call(fs, p, options); }
  catch (e) { if (e && e.code === 'ENOSYS') return unresolved(p, options); throw e; }
};
fs.realpathSync.native = function (p, options) {
  try { return origRealpathNative.call(fs, p, options); }
  catch (e) { if (e && e.code === 'ENOSYS') return unresolved(p, options); throw e; }
};

const origRealpath = fs.realpath;
fs.realpath = function (p, options, cb) {
  if (typeof options === 'function') { cb = options; options = undefined; }
  origRealpath.call(fs, p, options, function (err, resolved) {
    if (err && err.code === 'ENOSYS') { process.nextTick(cb, null, unresolved(p, options)); return; }
    cb(err, resolved);
  });
};

const origRealpathPromise = fs.promises.realpath;
fs.promises.realpath = async function (p, options) {
  try { return await origRealpathPromise.call(fs.promises, p, options); }
  catch (e) { if (e && e.code === 'ENOSYS') return unresolved(p, options); throw e; }
};
"""
    }

    suspend fun install(): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            RuntimePaths.ensureDirs()
            checkFreeSpace()

            onProgress(EngineStage.Configuring, null, "检查 proot 组件")
            onStep(0)
            ProotBootstrap.ensure()
            if (!ProotLauncher().prootExists()) {
                error("内置 proot 组件缺失：assets/proot/${ProotBootstrap.abi()}")
            }
            RuntimeLogger.append("proot 就绪：${RuntimePaths.prootBinary().absolutePath}")
            RuntimeLogger.append(
                "ABI=${ProotBootstrap.abi()} 内置镜像=${RootfsBundle.assetName()} " +
                    "可用=${RootfsBundle.available()}",
            )

            ensureRootfs()
            // 必须在任何 node 命令之前写入：ProotLauncher 给所有进程注入了
            // NODE_OPTIONS=--require 这个脚本，文件不存在时 node 会直接启动失败
            ensureRenameShim()
            ensureTimezone()
            if (RuntimePaths.dshInstalled() && !force) {
                // 镜像已带好 Node 且 Agent 已安装，只需要补齐 npm 包装脚本
                onStep(1)
                writeNpmWrappers()
                onStep(2)
                RuntimeLogger.append("检测到预装环境与 Agent，跳过安装")
            } else {
                onStep(1)
                installAgent(force)
                onStep(2)
            }
            ensureDshWrapper()
            ensureDependencies()

            onProgress(EngineStage.Ready, 1f, "引擎就绪")
            Result.success(Unit)
        } catch (t: Throwable) {
            RuntimeLogger.append("安装失败：${t.message}")
            onProgress(EngineStage.Failed, null, t.message ?: "未知错误")
            Result.failure(t)
        }
    }

    /**
     * 空间不足时解包会写到一半失败，容器里的可执行文件就会变成半截文件，
     * 表现成「Node 无法执行，退出码 127」这种看不出原因的错误，所以先拦一道。
     */
    private fun checkFreeSpace() {
        // 镜像解压后体积约为压缩包的 3 倍（Pro 档约 4GB），再预留 Agent / Office 等空间
        val bundledSize = RootfsBundle.size()
        val need = if (bundledSize > 0) {
            bundledSize * 3 + 256L * 1024 * 1024
        } else {
            1_600L * 1024 * 1024
        }
        val free = RuntimePaths.files.usableSpace
        if (free in 1 until need) {
            val needText = if (need >= 1024L * 1024 * 1024) {
                "%.1fGB".format(need / 1024.0 / 1024.0 / 1024.0)
            } else {
                "${need / 1024 / 1024}MB"
            }
            error(
                "存储空间不足：需要约 $needText，" +
                    "当前可用 ${free / 1024 / 1024}MB，请清理后重试",
            )
        }
        RuntimeLogger.append("可用空间 ${free / 1024 / 1024}MB")
    }

    private fun ensureRootfs() {
        val marker = File(RuntimePaths.rootfs, ".ready")
        if (marker.exists()) {
            RuntimeLogger.append("rootfs 已存在，跳过解包")
            installOfficeLibs()
            return
        }
        if (RuntimePaths.rootfs.exists() && RuntimePaths.rootfs.list()?.isNotEmpty() == true) {
            // 上次解包中断留下的半成品会导致后续全部失败，直接清掉重来
            RuntimeLogger.append("检测到未完成的 rootfs，清理后重新解包")
            RuntimePaths.rootfs.deleteRecursively()
            RuntimePaths.rootfs.mkdirs()
        }
        check(RootfsBundle.available()) { "安装包缺少内置 Linux 镜像：${RootfsBundle.assetName()}" }

        onProgress(EngineStage.Extracting, 0f, "解包内置 Linux 镜像")
        RuntimeLogger.append("解包内置镜像：${RootfsBundle.assetName()}")
        RootfsBundle.open().use { input ->
            TarGzExtractor(onProgress).extract(input, RootfsBundle.size(), RuntimePaths.rootfs)
        }
        // 马上要用容器里的 node 自检，NODE_OPTIONS 指向的 shim 必须先就位
        ensureRenameShim()
        ensureRuntimeLibs()
        // 镜像解出来但 node 跑不起来（例如缺 libatomic）时立刻说明原因
        val nodeCode = runInContainer(120, "/usr/local/bin/node", "-v")
        check(nodeCode == 0) {
            "内置镜像里的 Node 无法执行，退出码 $nodeCode${lastOutputHint()}"
        }

        check(File(RuntimePaths.rootfs, "usr").exists()) { "rootfs 解包后缺少 /usr 目录" }

        writeResolvConf()
        installOfficeLibs()
        marker.writeText(System.currentTimeMillis().toString())
        RuntimeLogger.append("容器自检通过")
    }

    /**
     * 每个档位都预装 python-pptx / python-docx / openpyxl（含 lxml、Pillow 等二进制依赖），
     * 让容器里可以直接做 PPT / Word / Excel 这类日常办公。
     *
     * 这部分单独打成 assets/office/<abi>.img 叠加包，而不是塞进 rootfs 镜像：
     * 镜像体积大，为了几十兆的 Python 包重打一遍既慢又没必要。
     */
    private fun installOfficeLibs() {
        val marker = File(RuntimePaths.rootfs, "root/.harnel-office-ready")
        if (marker.exists()) {
            RuntimeLogger.append("办公组件已预装，跳过")
            return
        }
        val asset = "office/${ProotBootstrap.abi()}.img"
        if (!RootfsBundle.hasAsset(asset)) {
            RuntimeLogger.append("未找到办公组件包 $asset，跳过")
            return
        }
        runCatching {
            val target = File(RuntimePaths.rootfs, "usr/local/lib/python3.12/dist-packages")
            target.mkdirs()
            onProgress(EngineStage.Configuring, null, "预装办公组件（python-pptx / python-docx / openpyxl）")
            val size = runCatching {
                RuntimePaths.appContext.assets.openFd(asset).use { it.length }
            }.getOrDefault(0L)
            RuntimePaths.appContext.assets.open(asset).use { input ->
                TarGzExtractor(onProgress).extract(input, size, target)
            }
            marker.writeText("ok")
            RuntimeLogger.append("办公组件已预装：python-pptx / python-docx / openpyxl")
        }.onFailure {
            // 办公组件装不上不该挡住 Agent 使用，记录后继续
            RuntimeLogger.append("办公组件安装失败：${it.message}")
        }
    }

    /**
     * node 的 arm64 官方构建链接了 libatomic，而 ubuntu-base 与 node 压缩包都不带这个库。
     * 缺了它 node 一启动就 `exit 127`（报 libatomic.so.1 找不到），这里按需从 assets 补进去。
     */
    private fun ensureRuntimeLibs() {
        val dir = File(RuntimePaths.rootfs, "usr/lib/aarch64-linux-gnu")
        val lib = File(dir, "libatomic.so.1.2.0")
        if (lib.exists() && lib.length() > 0) return
        val asset = "runtime/arm64-v8a/libatomic.so.1.2.0"
        if (!RootfsBundle.hasAsset(asset)) {
            RuntimeLogger.append("未找到 $asset，arm64 下 node 可能无法启动")
            return
        }
        runCatching {
            RootfsBundle.copyAsset(asset, lib)
            val link = File(dir, "libatomic.so.1")
            if (!link.exists()) {
                java.nio.file.Files.createSymbolicLink(
                    link.toPath(),
                    java.nio.file.Paths.get("libatomic.so.1.2.0"),
                )
            }
            RuntimeLogger.append("已补入 libatomic")
        }.onFailure { RuntimeLogger.append("补入 libatomic 失败：${it.message}") }
    }

    /**
     * 依赖预检：镜像里已经预装好全部依赖（标记文件在），什么都不用做。
     * 只有镜像缺件时才联网跑一键安装脚本。
     */
    fun ensureDependencies() {
        val script = File(RuntimePaths.supportDir(), "install-deps.sh")
        runCatching {
            RuntimePaths.appContext.assets.open("runtime/install-deps.sh").use { input ->
                script.parentFile?.mkdirs()
                script.outputStream().use { output -> input.copyTo(output) }
            }
            script.setExecutable(true, false)
        }.onFailure { RuntimeLogger.append("写入依赖安装脚本失败：${it.message}") }

        if (File(RuntimePaths.supportDir(), "deps-ready").exists() ||
            File(RuntimePaths.rootfs, "root/.hermes-deps-ready").exists()
        ) {
            RuntimeLogger.append("运行依赖已预装，跳过")
            return
        }
        onProgress(EngineStage.Configuring, null, "补装运行依赖")
        val code = runInContainer(1800, "/bin/sh", "/usr/local/share/harnel/install-deps.sh")
        if (code == 0) {
            RuntimeLogger.append("运行依赖安装完成")
        } else {
            // 不阻断安装：dsh 本身可用，只是部分工具会缺
            RuntimeLogger.append("运行依赖安装未完全成功（退出码 $code），可在日志页重试")
        }
    }

    /** Node 包里的 npm / npx 是相对软链，这里补成脚本，保证容器内可直接调用。 */
    private fun writeNpmWrappers() {
        val binDir = File(RuntimePaths.rootfs, "usr/local/bin")
        binDir.mkdirs()
        val wrappers = mapOf(
            "npm" to "/usr/local/lib/node_modules/npm/bin/npm-cli.js",
            "npx" to "/usr/local/lib/node_modules/npm/bin/npx-cli.js",
        )
        wrappers.forEach { (name, entry) ->
            val file = File(binDir, name)
            // Node 包里的 npm/npx 是指向 npm-cli.js 的符号链接：直接写会穿过链接，
            // 把真正的 npm-cli.js 覆盖成 shell 脚本，npm 就彻底坏了
            runCatching {
                if (java.nio.file.Files.isSymbolicLink(file.toPath()) || file.exists()) file.delete()
            }
            file.writeText("#!/bin/sh\nexec /usr/local/bin/node $entry \"\$@\"\n")
            file.setExecutable(true, false)
        }
        RuntimePaths.nodeBinary().setExecutable(true, false)
    }

    /** 安装 Agent（@deepseek-ai/dsh）：解包随 APK 内置的包。 */
    private fun installAgent(reinstall: Boolean) {
        if (RuntimePaths.dshInstalled() && !reinstall) {
            RuntimeLogger.append("检测到已安装的 Agent")
            return
        }
        check(AgentBundle.available()) { "安装包缺少内置 Agent：${AgentBundle.assetName()}" }
        writeResolvConf()
        removeAgentFiles()
        RuntimeLogger.append("解包内置 Agent：${AgentBundle.assetName()}")
        onProgress(EngineStage.Extracting, 0f, "解包内置 Agent")
        AgentBundle.open().use { input ->
            TarGzExtractor(onProgress).extract(input, AgentBundle.size(), RuntimePaths.rootfs)
        }
        markAgentExecutables()
        check(verifyAgent()) { "Agent 安装不完整${lastOutputHint()}" }
    }

    /**
     * 真正跑一次入口再判定安装成功。
     * 只看 package.json 是否存在的话，缺依赖（commander / zod / yaml 之类）的包
     * 也会被当成装好了，直到启动才报 ERR_MODULE_NOT_FOUND。
     */
    private fun verifyAgent(): Boolean {
        ensureDshWrapper()
        val code = runInContainer(
            180,
            "/usr/local/bin/node",
            "/usr/local/lib/node_modules/@deepseek-ai/dsh/lib/bin.js",
            "--version",
        )
        if (code == 0 && RuntimePaths.dshInstalled()) {
            RuntimeLogger.append("Agent 安装完成")
            return true
        }
        RuntimeLogger.append("Agent 安装不完整（退出码 $code）${lastOutputHint()}")
        return false
    }

    /** 解包后的可执行文件权限来自 tar，个别二进制需要显式补上执行位。 */
    private fun markAgentExecutables() {
        val modules = File(RuntimePaths.rootfs, "usr/local/lib/node_modules")
        listOf("@vscode/ripgrep/bin/rg").forEach { relative ->
            runCatching { File(modules, relative).setExecutable(true, false) }
        }
    }

    /** 重装 Agent 前清掉旧的模块目录与入口，避免旧文件残留。 */
    private fun removeAgentFiles() {
        runCatching { File(RuntimePaths.rootfs, "usr/local/lib/node_modules/@deepseek-ai").deleteRecursively() }
        runCatching { File(RuntimePaths.rootfs, "usr/local/bin/dsh").delete() }
    }

    /** 容器内没有 systemd-resolved，必须自己写 DNS，否则 apt 和 npm 都无法联网。 */
    fun writeResolvConf() {
        val conf = File(RuntimePaths.rootfs, "etc/resolv.conf")
        conf.parentFile?.mkdirs()
        conf.writeText(NetworkConfig.resolvConf())
    }

    /** 最近一次容器命令的输出尾部，失败时带进错误信息，界面上就能直接看到原因。 */
    private var lastOutput: List<String> = emptyList()

    private fun lastOutputHint(): String {
        val tail = lastOutput.takeLast(2).joinToString(" ｜ ")
        return if (tail.isBlank()) "" else "（$tail）"
    }

    private fun runInContainer(timeoutSeconds: Long, vararg command: String): Int {
        RuntimeLogger.append("执行：${command.joinToString(" ")}")
        val process = ProotLauncher().startMerged(*command)
        // 另起线程读输出：管道写满时进程会阻塞，直接 waitFor 会假超时
        val output = StringBuilder()
        val reader = Thread {
            runCatching {
                // npm 的进度条用 \r 刷新而不换行，只按行读的话安装期间一行都出不来；
                // 这里 \r 和 \n 都当分隔符，进度才能在界面上实时滚动
                val pending = StringBuilder()
                fun flushLine() {
                    val line = pending.toString().trim()
                    pending.setLength(0)
                    if (line.isEmpty()) return
                    onOutput(line)
                    output.appendLine(line)
                }
                process.inputStream.bufferedReader().use { stream ->
                    val chunk = CharArray(4096)
                    while (true) {
                        val read = stream.read(chunk)
                        if (read < 0) break
                        for (i in 0 until read) {
                            val c = chunk[i]
                            if (c == '\n' || c == '\r') flushLine() else pending.append(c)
                        }
                    }
                    flushLine()
                }
            }
        }.apply { isDaemon = true; start() }

        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            error("命令执行超时：${command.joinToString(" ")}")
        }
        reader.join(5_000)
        // 失败时真正有用的信息在末尾，只保留尾部
        lastOutput = output.lines().filter { it.isNotBlank() }.takeLast(60)
        lastOutput.forEach { RuntimeLogger.append("  $it") }
        return process.exitValue()
    }
}

/** 极简 tar.gz 解包器：只处理普通文件、目录、软链与硬链，足够还原 Debian rootfs。 */
private class TarGzExtractor(
    private val onProgress: (EngineStage, Float?, String) -> Unit,
) {

    private var entries = 0
    private var lastReportAt = 0L
    private var counting: CountingInputStream? = null

    fun extract(archive: File, destination: File) {
        archive.inputStream().buffered(1024 * 1024).use { raw ->
            extract(raw, archive.length(), destination)
        }
    }

    /** 支持直接从 assets 流式解包，避免把几百 MB 的镜像先落到磁盘。 */
    fun extract(source: InputStream, totalBytes: Long, destination: File) {
        destination.mkdirs()
        val total = totalBytes.coerceAtLeast(1)
        var consumed = 0L
        var pendingLongName: String? = null
        var pendingLongLink: String? = null
        entries = 0
        lastReportAt = 0L
        // 进度必须按压缩流的读取量算：tar 解压后比压缩包大 3 倍以上，
        // 拿解压字节数去比压缩包大小，进度会在 30% 左右就显示 100% 并卡住
        val stream = CountingInputStream(source)
        counting = stream

        // 1MB 缓冲：解包几百 MB 的镜像时，64KB 的读次数太多，是冷启动的主要开销之一
        GZIPInputStream(stream, 1024 * 1024).use { input ->
            val header = ByteArray(512)
            while (true) {
                if (!readFully(input, header)) break
                if (header.all { it == 0.toByte() }) break
                consumed += 512
                entries++

                val size = parseSize(header)
                val type = header[156].toInt().toChar()
                if (type == 'L' || type == 'K') {
                    val text = readString(input, size.toInt()).trimEnd('\u0000')
                    if (type == 'L') pendingLongName = text else pendingLongLink = text
                    skipFully(input, align512(size) - size)
                    consumed += align512(size)
                    report(consumed, total)
                    continue
                }
                if (type == 'x') {
                    // POSIX PAX 扩展头：解析 path / linkpath，兼容默认 Python tarfile 等工具打出的镜像
                    val payload = readPayload(input, size.toInt())
                    parsePaxHeaders(payload).forEach { (key, value) ->
                        when (key) {
                            "path" -> pendingLongName = value
                            "linkpath" -> pendingLongLink = value
                        }
                    }
                    skipFully(input, align512(size) - payload.size)
                    consumed += align512(size)
                    report(consumed, total)
                    continue
                }
                if (type == 'g') {
                    skipFully(input, align512(size))
                    consumed += align512(size)
                    report(consumed, total)
                    continue
                }
                // 字符设备、块设备、FIFO 在 App 私有目录里无法创建，直接跳过
                if (type == '3' || type == '4' || type == '6') {
                    skipFully(input, align512(size))
                    consumed += align512(size)
                    continue
                }

                val rawName = pendingLongName ?: buildString {
                    append(readString(header, 0, 100))
                    val prefix = readString(header, 345, 155)
                    if (prefix.isNotEmpty()) {
                        append(prefix)
                        append('/')
                    }
                }
                val rawLink = pendingLongLink ?: readString(header, 157, 100)
                pendingLongName = null
                pendingLongLink = null

                val cleanName = rawName.removePrefix("./").trimEnd('/')
                if (cleanName.isEmpty()) {
                    skipFully(input, align512(size))
                    consumed += align512(size)
                    continue
                }
                val target = File(destination, cleanName)
                when (type) {
                    '5' -> {
                        prepareTarget(target, wantDir = true)
                        target.mkdirs()
                    }
                    '2' -> {
                        target.parentFile?.mkdirs()
                        prepareTarget(target, wantDir = false, removeFile = true)
                        runCatching {
                            java.nio.file.Files.createSymbolicLink(target.toPath(), File(rawLink).toPath())
                        }
                        skipFully(input, align512(size))
                        consumed += align512(size)
                    }
                    '1' -> {
                        target.parentFile?.mkdirs()
                        prepareTarget(target, wantDir = false)
                        val source = File(destination, rawLink)
                        runCatching { source.copyTo(target, overwrite = true) }
                        // 硬链复制出来的是新文件，默认没有执行位，需要按条目权限补回
                        val mode = parseOctal(header, 100, 8)
                        if ((mode and 0b111_000_000L) != 0L || source.canExecute()) {
                            target.setExecutable(true)
                        }
                        skipFully(input, align512(size))
                        consumed += align512(size)
                    }
                    else -> {
                        target.parentFile?.mkdirs()
                        prepareTarget(target, wantDir = false)
                        FileOutputStream(target).use { output ->
                            copyExactly(input, output, size)
                        }
                        // tar 按 512 字节对齐，必须跳过补位，否则后续条目全部错位
                        skipFully(input, align512(size) - size)
                        val mode = parseOctal(header, 100, 8)
                        if ((mode and 0b111_000_000L) != 0L) {
                            target.setExecutable(true)
                        }
                        consumed += align512(size)
                    }
                }
                report(consumed, total)
            }
        }
        onProgress(EngineStage.Extracting, 1f, "解包完成")
    }

    /** 解析 PAX 记录：每条记录形如 "字节长度 key=value\n"，长度按字节计。 */
    private fun parsePaxHeaders(payload: ByteArray): Map<String, String> {
        val result = mutableMapOf<String, String>()
        var index = 0
        while (index < payload.size) {
            var space = index
            while (space < payload.size && payload[space] != ' '.code.toByte()) space++
            if (space >= payload.size) break
            val length = String(payload, index, space - index, Charsets.US_ASCII).toIntOrNull() ?: break
            if (length <= 0 || index + length > payload.size) break
            var end = index + length
            if (end > space + 1 && payload[end - 1] == '\n'.code.toByte()) end--
            val record = String(payload, space + 1, end - (space + 1), Charsets.UTF_8)
            val eq = record.indexOf('=')
            if (eq > 0) result[record.substring(0, eq)] = record.substring(eq + 1)
            index += length
        }
        return result
    }

    private fun readPayload(input: InputStream, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(bytes, offset, length - offset)
            if (read < 0) break
            offset += read
        }
        return if (offset == length) bytes else bytes.copyOf(offset)
    }

    /**
     * 同名条目类型冲突（文件覆盖目录、软链覆盖文件等）时先清理旧目标。
     * 普通文件条目允许直接覆盖写；软链条目必须删掉旧文件后再创建。
     */
    private fun prepareTarget(target: File, wantDir: Boolean, removeFile: Boolean = false) {
        val path = target.toPath()
        val isLink = runCatching { java.nio.file.Files.isSymbolicLink(path) }.getOrDefault(false)
        val exists = target.exists() || isLink
        if (!exists) return
        if (wantDir) {
            if (isLink || !target.isDirectory) {
                if (isLink) target.delete() else target.deleteRecursively()
            }
        } else if (isLink) {
            target.delete()
        } else if (target.isDirectory) {
            target.deleteRecursively()
        } else if (removeFile) {
            target.delete()
        }
    }

    private fun report(consumed: Long, total: Long) {
        val read = counting?.bytesRead ?: consumed
        val now = System.currentTimeMillis()
        // 镜像有几万个条目，逐条上报会把界面刷到卡死：按时间限频即可
        if (now - lastReportAt < 150L) return
        lastReportAt = now
        val progress = if (total > 1) (read.toFloat() / total).coerceIn(0f, 1f) else null
        val percent = progress?.let { (it * 100).toInt() }
        onProgress(
            EngineStage.Extracting,
            progress,
            if (percent != null) "解包镜像 $percent% · 已处理 $entries 项" else "解包镜像 · 已处理 $entries 项",
        )
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private fun skipFully(input: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) {
                if (input.read() < 0) return
                remaining -= 1
            } else {
                remaining -= skipped
            }
        }
    }

    private fun copyExactly(input: InputStream, output: FileOutputStream, count: Long) {
        var remaining = count
        val buffer = ByteArray(64 * 1024)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) break
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun align512(size: Long): Long = ((size + 511) / 512) * 512

    private fun parseOctal(header: ByteArray, offset: Int, length: Int): Long {
        val text = readString(header, offset, length).trim().trim('\u0000')
        if (text.isEmpty()) return 0
        return text.toLongOrNull(8) ?: 0
    }

    /** 兼容 GNU tar 的 base-256 数值编码（最高位为 1 时）。 */
    private fun parseSize(header: ByteArray): Long {
        if ((header[124].toInt() and 0x80) != 0) {
            var value = 0L
            for (index in 125 until 136) {
                value = (value shl 8) or (header[index].toLong() and 0xFF)
            }
            return value
        }
        return parseOctal(header, 124, 12)
    }

    private fun readString(header: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val limit = minOf(offset + length, header.size)
        while (end < limit && header[end] != 0.toByte()) end++
        return String(header, offset, end - offset, Charsets.UTF_8)
    }

    private fun readString(input: InputStream, length: Int): String {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(bytes, offset, length - offset)
            if (read < 0) break
            offset += read
        }
        return String(bytes, 0, offset, Charsets.UTF_8)
    }
}

/** 统计底层压缩流已经读了多少字节，解包进度要用它而不是解压后的字节数。 */
private class CountingInputStream(private val delegate: InputStream) : InputStream() {

    var bytesRead: Long = 0
        private set

    override fun read(): Int {
        val value = delegate.read()
        if (value >= 0) bytesRead++
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = delegate.read(buffer, offset, length)
        if (read > 0) bytesRead += read
        return read
    }

    override fun close() = delegate.close()
}
