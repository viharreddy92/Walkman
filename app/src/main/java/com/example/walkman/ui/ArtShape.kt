package com.example.walkman.ui

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView

/** Rounded-corner clipping for artwork ImageViews that works below API 31. */
object ArtShape {

    /** Clip [view] to a rounded rectangle with [radiusDp] corners. */
    fun clipRounded(view: ImageView, radiusDp: Float) {
        val px = radiusDp * view.resources.displayMetrics.density
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, px)
            }
        }
        view.clipToOutline = true
    }

    /** Clip [view] to an oval (for circular artist artwork). */
    fun clipCircle(view: ImageView) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setOval(0, 0, v.width, v.height)
            }
        }
        view.clipToOutline = true
    }
}
