package com.hermes.mobile.runtime

import java.io.InputStream

/**
 * 随 APK 内置的 Agent 包：assets/agent/<abi>.agent（gzip 压缩的 tar）。
 * 首次安装直接解包，不用联网下载。
 * 扩展名不能带 .gz：aapt 会把 .gz 资源自动解压改名，AssetManager 就找不到原文件了。
 */
object AgentBundle {

    fun assetName(): String = "agent/${ProotBootstrap.abi()}.agent"

    /** 用 open() 判断存在性：大文件未做 4 字节对齐时 openFd 会抛异常，不能据此判定缺失。 */
    fun available(): Boolean =
        runCatching { RuntimePaths.appContext.assets.open(assetName()).close() }.isSuccess

    fun size(): Long =
        runCatching { RuntimePaths.appContext.assets.openFd(assetName()).use { it.length } }
            .getOrDefault(0L)

    fun open(): InputStream = RuntimePaths.appContext.assets.open(assetName())
}
