package com.pj.browser

import android.app.Application

class PJApp : Application() {
    override fun onCreate() {
        super.onCreate()
        DownloadEngine.init(this)
    }
}
