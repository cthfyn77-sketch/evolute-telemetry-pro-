package com.evolute.telemetrypro

import android.app.Application

class EvoluteTelemetryApplication : Application() {
    lateinit var coreRuntime: CoreApplicationRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        coreRuntime = CoreApplicationRuntime(applicationContext)
        coreRuntime.start()
    }
}
