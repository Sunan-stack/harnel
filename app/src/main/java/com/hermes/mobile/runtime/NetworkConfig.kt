package com.hermes.mobile.runtime

import android.content.Context
import android.net.ConnectivityManager

/** 读取系统当前网络的 DNS，供容器内 /etc/resolv.conf 使用。 */
object NetworkConfig {

    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun dnsServers(): List<String> {
        val servers = mutableListOf<String>()
        runCatching {
            val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = manager.activeNetwork
            val properties = network?.let { manager.getLinkProperties(it) }
            properties?.dnsServers?.forEach { address ->
                address.hostAddress?.let { servers += it }
            }
        }
        if (servers.isEmpty()) {
            servers += listOf("223.5.5.5", "8.8.8.8")
        }
        return servers
    }

    fun resolvConf(): String = buildString {
        dnsServers().forEach { append("nameserver ").append(it).append('\n') }
    }
}
