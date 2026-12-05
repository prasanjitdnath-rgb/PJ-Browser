package com.pj.browser

import android.content.Context
import android.view.View
import android.webkit.WebView

/**
 * WebView that keeps rendering and playing media while the app is minimised or the screen is
 * locked (only when "Background play" is enabled in Browser Settings).
 */
class PJWebView(context: Context) : WebView(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        if (Prefs.bgPlay && visibility != View.VISIBLE) super.onWindowVisibilityChanged(View.VISIBLE)
        else super.onWindowVisibilityChanged(visibility)
    }
}
