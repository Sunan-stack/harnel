package com.hermes.mobile

import android.app.Application
import com.hermes.mobile.runtime.NetworkConfig
import com.hermes.mobile.runtime.ProotBootstrap
import com.hermes.mobile.runtime.RootfsBundle
import com.hermes.mobile.runtime.RuntimeLogger
import com.hermes.mobile.runtime.RuntimePaths

class HermesApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        RuntimePaths.init(this)
        ProotBootstrap.init(this)
        RootfsBundle.init(this)
        NetworkConfig.init(this)
        RuntimeLogger.init(this)
    }
}
