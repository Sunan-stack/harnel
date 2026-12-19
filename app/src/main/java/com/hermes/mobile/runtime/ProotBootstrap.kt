package com.hermes.mobile.runtime

import android.content.Context
import java.io.File

/** 把随 APK 打包的 proot 组件释放到私有目录，供容器启动使用。 */
object ProotBootstrap {

    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** 与 APK 里 assets/proot 下的目录名保持一致。只支持 arm64-v8a。 */
    fun abi(): String = "arm64-v8a"

    fun ensure() {
        val proot = File(RuntimePaths.prefix, "bin/proot")
        val loader = File(RuntimePaths.prefix, "libexec/proot/loader")
        val libs = listOf("libtalloc.so.2", "libandroid-shmem.so").map { File(RuntimePaths.prefix, "lib/$it") }
        // 只看 proot 存在不够：上次释放中断会留下缺 loader/缺库的半成品，
        // 之后每次启动容器都会以「找不到 loader」失败，而且永远不会自愈
        if (proot.exists() && loader.exists() && libs.all { it.exists() }) return

        RuntimePaths.ensureDirs()
        val assetDir = "proot/${abi()}"
        copy("$assetDir/proot", proot, executable = true)
        copy("$assetDir/loader", loader, executable = true)
        libs.forEach { copy("$assetDir/lib/${it.name}", it) }
        RuntimeLogger.append("已释放 proot 组件（${abi()}）")
    }

    private fun copy(asset: String, target: File, executable: Boolean = false) {
        target.parentFile?.mkdirs()
        appContext.assets.open(asset).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        target.setReadable(true, false)
        if (executable) target.setExecutable(true, false)
    }
}
