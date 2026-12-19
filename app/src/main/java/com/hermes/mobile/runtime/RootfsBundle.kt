package com.hermes.mobile.runtime

import android.content.Context
import java.io.File
import java.io.InputStream

/**
 * 随 APK 打包的预装 rootfs 镜像（assets/rootfs/<abi>.img）。
 *
 * 首次启动直接解包即可用，无需联网下载 Ubuntu、Node 或安装 dsh。
 */
object RootfsBundle {

    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * 镜像用 .img 扩展名：aapt 会把 .tar.gz 当成可压缩资源处理（改名并解压），
     * 导致这里按原名找不到文件。
     */
    fun assetName(): String = "rootfs/${ProotBootstrap.abi()}.img"

    fun available(): Boolean = runCatching {
        appContext.assets.open(assetName()).close()
        true
    }.getOrDefault(false)

    /** assets 下的辅助文件是否存在（例如运行时库补丁）。 */
    fun hasAsset(path: String): Boolean = runCatching {
        appContext.assets.open(path).close()
        true
    }.getOrDefault(false)

    /** 把 assets 下的辅助文件写到目标路径。 */
    fun copyAsset(path: String, target: File) {
        target.parentFile?.mkdirs()
        appContext.assets.open(path).use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
    }

    fun open(): InputStream = appContext.assets.open(assetName())

    /** 未压缩时才能拿到长度；拿不到就返回 0，进度条退化为不确定态。 */
    fun size(): Long = runCatching {
        appContext.assets.openFd(assetName()).use { it.length }
    }.getOrDefault(0L)
}
