package com.hermes.mobile.runtime

import android.content.Context
import java.io.File

/** 运行时在设备上的固定目录结构，全部位于 App 私有空间内。 */
object RuntimePaths {

    /** 共享工作区目录名，落在 /storage/emulated/0 下。 */
    private const val SHARED_DIR_NAME = "Harnel"

    private lateinit var context: Context

    @Volatile
    private var cachedSharedDir: File? = null

    fun init(context: Context) {
        this.context = context.applicationContext
    }

    val appContext: Context get() = context

    val files: File get() = context.filesDir
    val prefix: File get() = File(files, "usr")
    val rootfs: File get() = File(files, "rootfs")
    val tmp: File get() = File(files, "tmp")
    val logs: File get() = File(files, "logs")
    val logFile: File get() = File(logs, "engine.log")

    /** proot 可执行文件：随 APK 打包的组件会被释放到 usr/bin/proot。 */
    fun prootBinary(): File = File(prefix, "bin/proot")

    /** 容器内的 Node 与 dsh 可执行文件（apt/npm 默认装到 /usr/local）。 */
    fun nodeBinary(): File = File(rootfs, "usr/local/bin/node")
    fun dshBinary(): File = File(rootfs, "usr/local/bin/dsh")

    fun dshInstalled(): Boolean = nodeBinary().exists() && dshBinary().exists()

    fun dshGuestPath(): String = "/usr/local/bin/dsh"

    /**
     * 容器内给宿主脚本/补丁用的目录。容器 /root 已挂载到安卓共享目录，
     * 这些内部文件不能放在 /root 下，否则会被挂载盖住。
     */
    fun supportDir(): File = File(rootfs, "usr/local/share/harnel")

    fun shimGuestPath(): String = "/usr/local/share/harnel/dsh-rename-shim.js"

    fun workspacePatchGuestPath(): String = "/usr/local/share/harnel/dsh-workspace-patch.yml"

    /**
     * 安卓端的共享目录：容器里的 /root 会 bind 到这里，
     * 安卓侧（文件管理器、adb、MTP）和容器里的 dsh 读写的是同一个文件夹。
     *
     * 固定用 /storage/emulated/0/Harnel（targetSdk 28 + 存储权限即可直接读写）。
     * 目录不可写时依次退回应用外部目录、私有目录，并把实际落点写进日志，
     * 避免「以为挂在共享目录」的静默错位。
     */
    val sharedDir: File
        get() = cachedSharedDir ?: synchronized(this) {
            cachedSharedDir ?: resolveSharedDir().also { cachedSharedDir = it }
        }

    /** 存储权限授予后调用，让下次解析重新挑目录。 */
    fun resetSharedDir() {
        synchronized(this) { cachedSharedDir = null }
    }

    /** 期望的共享目录：/storage/emulated/0/Harnel */
    fun preferredSharedDir(): File =
        File(android.os.Environment.getExternalStorageDirectory(), SHARED_DIR_NAME)

    private fun resolveSharedDir(): File {
        val candidates = listOf(
            preferredSharedDir(),
            File(context.getExternalFilesDir(null) ?: files, "workspace"),
            File(files, "workspace"),
        )
        for (dir in candidates) {
            if (isWritable(dir)) return dir
        }
        return File(files, "workspace").apply { mkdirs() }
    }

    /** 真写一次再删掉，只看 canWrite 在 FUSE 上不可靠。 */
    private fun isWritable(dir: File): Boolean = runCatching {
        dir.mkdirs()
        val probe = File(dir, ".harnel-probe")
        probe.writeText("ok")
        probe.delete()
        true
    }.getOrDefault(false)

    /** 容器内 dsh web 的日志，用于解析访问地址与 token。 */
    fun dshLogFile(): File = File(rootfs, "root/dsh-web.log")

    fun ensureDirs() {
        // rootfs 内的子目录不在这里建：否则首次安装时 rootfs 里会多出空目录，
        // 被 ensureRootfs 误判成「未完成的 rootfs」而白白删掉重建
        listOf(files, prefix, tmp, logs, rootfs).forEach { it.mkdirs() }
    }
}
