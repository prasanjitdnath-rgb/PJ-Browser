package com.pj.browser

import android.app.Application

class PJApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        ResumeStore.init(this)
        DownloadEngine.init(this)
        AdBlocker.migrate()
        AdBlocker.preload(this)
    }
}
