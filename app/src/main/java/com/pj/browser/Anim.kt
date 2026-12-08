package com.pj.browser

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Button
import android.widget.ImageButton

/** Small helpers that give every screen the same soft, consistent motion. */
object Anim {

    /** Buttons shrink slightly while pressed and spring back on release. Never consumes the touch. */
    @SuppressLint("ClickableViewAccessibility")
    fun press(v: View, pressed: Float = 0.9f) {
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(pressed).scaleY(pressed).setDuration(90).setInterpolator(DecelerateInterpolator()).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(OvershootInterpolator(2.4f)).start()
            }
            false
        }
    }

    /** Adds [press] to every plain button in a layout (image buttons and buttons only - gesture areas are left alone). */
    fun pressAll(root: View) {
        if (root is ImageButton || root is Button) press(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) pressAll(root.getChildAt(i))
    }

    fun fadeIn(v: View, duration: Long = 220, startScale: Float = 0.96f) {
        v.animate().cancel()
        v.alpha = 0f
        v.scaleX = startScale
        v.scaleY = startScale
        v.visibility = View.VISIBLE
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(duration).setInterpolator(DecelerateInterpolator()).start()
    }

    fun fadeOut(v: View, duration: Long = 160, end: () -> Unit = {}) {
        v.animate().cancel()
        v.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(duration).withEndAction {
            v.visibility = View.GONE
            v.alpha = 1f
            v.scaleX = 1f
            v.scaleY = 1f
            end()
        }.start()
    }
}
