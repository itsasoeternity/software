package com.instantshare.app

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        engine = Engine(this)
    }

    companion object {
        lateinit var engine: Engine
            private set
    }
}
