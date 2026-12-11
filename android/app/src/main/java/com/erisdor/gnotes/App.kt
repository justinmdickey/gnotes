package com.erisdor.gnotes

import android.app.Application

class App : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        com.erisdor.gnotes.ui.Shortcuts.publish(this)
        container.network.start()
    }
}
