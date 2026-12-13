package com.calmbreakout

import android.app.Application

class TradingApp : Application() {
    companion object {
        lateinit var engine: Engine
            private set
    }

    override fun onCreate() {
        super.onCreate()
        Notifier.createChannels(this)
        engine = Engine(this)
    }
}
