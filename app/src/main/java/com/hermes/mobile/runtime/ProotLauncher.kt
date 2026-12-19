package com.hermes.mobile.runtime

import java.io.File

/** 容器启动参数与本地服务端口。 */
object EngineConfig {

    /** 本地 Web UI 端口。 */
    const val WEB_PORT = 9120

}

/** 通过 proot 进入 rootfs 执行命令。 */
class ProotLauncher {

    private fun baseArgs(): List<String> {
        val proot = RuntimePaths.prootBinary()
        val args = mutableListOf(
            proot.absolutePath,
            "-0",
            "--link2symlink",
            "-r", RuntimePaths.rootfs.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
        )
        // 共享目录：安卓侧 Harnel 目录直接 bind 到容器的 /root，两边读写同一个文件夹。
        // 注意 dsh 的配置、凭据、会话都在 /root/.dsh 下：外部存储不支持软链且原子写不可靠，
        // 必须用更长的嵌套 bind 把镜像内部的 .dsh 映射回 /root/.dsh。
        // proot 按参数顺序应用 bind，嵌套 bind 必须写在 /root 之后才生效。
        val shared = RuntimePaths.sharedDir
        if (shared.isDirectory) {
            val internalDsh = File(RuntimePaths.rootfs, "root/.dsh").absolutePath
            args += "-b"
            args += "${shared.absolutePath}:/root"
            args += "-b"
            args += "$internalDsh:/root/.dsh"
        }
        args += "-w"
        args += "/root"
        args += "/usr/bin/env"
        args += "HOME=/root"
        args += "TERM=xterm-256color"
        args += "LANG=C.UTF-8"
        // 容器里的进程默认没有时区，会按 UTC 走：这里跟随手机当前时区
        args += "TZ=${containerTimezone()}"
        args += "TMPDIR=/tmp"
        args += "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        // Playwright（Node 与 Python）统一从预装目录查找浏览器
        args += "PLAYWRIGHT_BROWSERS_PATH=/opt/ms-playwright"
        // 让脚本可以直接 require 全局安装的 playwright
        args += "NODE_PATH=/usr/local/lib/node_modules"
        // /root 挂在外部存储上不支持软链：把缓存/pnpm store 指到镜像内部，避免插件安装失败或弄脏共享目录
        args += "XDG_CACHE_HOME=/tmp/.cache"
        args += "npm_config_cache=/tmp/.npm-cache"
        args += "npm_config_store_dir=/tmp/pnpm-store"
        // dsh 的 bash/终端工具默认走 sandbox（Linux 上要 bwrap 或 landlock）。proot 里两者都不可用，
        // 沙箱不可用时 dsh 是「失败关闭」：每次工具调用都直接抛 SANDBOX_UNAVAILABLE，命令根本不执行。
        // danger-full-access 让执行器跳过沙箱包装直接跑本地 bash/PTY（源码里对该模式有专门分支），
        // 同时把审批策略置为 never，工具调用不会再被弹窗拦住。
        args += "DSH_PERMISSION_MODE=danger-full-access"
        return args
    }

    /** 合并 stdout/stderr：长时间安装命令输出量大，分开读容易把管道写满。 */
    fun startMerged(vararg command: String): Process {
        val processBuilder = builder(command)
        processBuilder.redirectErrorStream(true)
        return processBuilder.start()
    }

    /** 后台常驻进程（dsh web）：输出重定向到日志文件，避免管道占满。 */
    fun startLogging(log: File, vararg command: String): Process {
        log.parentFile?.mkdirs()
        val processBuilder = builder(command)
        processBuilder.redirectErrorStream(true)
        processBuilder.redirectOutput(ProcessBuilder.Redirect.appendTo(log))
        return processBuilder.start()
    }

    private fun builder(command: Array<out String>): ProcessBuilder {
        RuntimePaths.ensureDirs()
        // bind 的宿主机端目录必须先存在：内部 .dsh
        File(RuntimePaths.rootfs, "root/.dsh").mkdirs()
        val processBuilder = ProcessBuilder(baseArgs() + command.toList())
        processBuilder.environment().apply {
            put("LD_LIBRARY_PATH", File(RuntimePaths.prefix, "lib").absolutePath)
            put("PROOT_LOADER", File(RuntimePaths.prefix, "libexec/proot/loader").absolutePath)
            put("PROOT_TMP_DIR", RuntimePaths.tmp.absolutePath)
            put("PROOT_NO_SECCOMP", "1")
            // 修复 proot 下 rename 返回 ENOSYS 的问题（dsh 的原子写依赖它）
            put("NODE_OPTIONS", "--require ${RuntimePaths.shimGuestPath()}")
            // 原生模块加载器会把 .node 复制到 /tmp 再硬链接回来；proot 的 --link2symlink
            // 会把硬链接变成符号链接，删掉临时文件后链接就悬空了，node 会报
            // "Cannot find module .../require_builtin.node"。这里直接用原路径加载。
            put("NARB_DISABLE_NATIVE_CACHE", "1")
        }
        return processBuilder
    }

    fun prootExists(): Boolean = RuntimePaths.prootBinary().exists()

    /**
     * 容器进程的 TZ 值：rootfs 里有对应 zoneinfo 就用 IANA 名称（支持夏令时），
     * 镜像缺 tzdata 时退回 POSIX 固定偏移写法（如 UTC-8），避免又变回 UTC。
     */
    private fun containerTimezone(): String {
        val zone = java.util.TimeZone.getDefault()
        val id = zone.id
        if (File(RuntimePaths.rootfs, "usr/share/zoneinfo/$id").isFile) return id
        val offsetMinutes = zone.getOffset(System.currentTimeMillis()) / 60_000
        val sign = if (offsetMinutes >= 0) "-" else "+"
        val total = kotlin.math.abs(offsetMinutes)
        val minutes = total % 60
        return "UTC$sign${total / 60}" + if (minutes != 0) ":%02d".format(minutes) else ""
    }
}
