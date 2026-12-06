package com.pj.browser

import android.content.Context
import android.view.View
import android.webkit.WebView

/**
 * WebView that keeps rendering and playing media while the app is minimised, the screen is locked,
 * or the tab is hidden behind another tab (only with "Background play" enabled in Browser Settings).
 */
class PJWebView(context: Context) : WebView(context) {
    /** True while this tab sits hidden behind another tab but should keep playing. */
    @Volatile var keepAlive = false

    override fun onWindowVisibilityChanged(visibility: Int) {
        if (Prefs.bgPlay && visibility != View.VISIBLE) super.onWindowVisibilityChanged(View.VISIBLE)
        else super.onWindowVisibilityChanged(visibility)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        if (Prefs.bgPlay && keepAlive && visibility != View.VISIBLE) super.onVisibilityChanged(changedView, View.VISIBLE)
        else super.onVisibilityChanged(changedView, visibility)
    }
}
