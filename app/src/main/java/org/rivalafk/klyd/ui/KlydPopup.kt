/*
 * Copyright (c) 2026 Klyd Project
 * KlydPopup.kt is part of Klyd.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.rivalafk.klyd.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.view.ContextThemeWrapper
import org.rivalafk.klyd.R

/**
 * The one and only transient in-app message. It replaces system toasts with a YouTube-style
 * floating pill: dark rounded card, one or two lines, optional icon or progress spinner.
 *
 * The popup lives in its own window, so it also shows above dialogs and bottom sheets. Only one
 * popup is visible at a time; a new message replaces the previous one.
 */
object KlydPopup {
    private const val BOTTOM_OFFSET_DP = 88
    private const val MAX_TEXT_WIDTH_DP = 320
    private const val MIN_TEXT_WIDTH_DP = 160

    private val mainHandler = Handler(Looper.getMainLooper())
    private var current: Toast? = null
    private var refreshRunnable: Runnable? = null

    @JvmStatic
    fun show(
        context: Context,
        @StringRes message: Int,
        showProgress: Boolean = false,
        @DrawableRes icon: Int? = null,
        long: Boolean = false,
        persistent: Boolean = false,
    ) {
        show(context, context.getString(message), showProgress, icon, long, persistent)
    }

    /** Show a progress popup that stays until [dismiss] is called. */
    @JvmStatic
    fun showPersistent(
        context: Context,
        @StringRes message: Int,
        showProgress: Boolean = true,
    ) {
        show(context, context.getString(message), showProgress, null, true, true)
    }

    @JvmStatic
    fun show(
        context: Context,
        message: CharSequence,
        showProgress: Boolean = false,
        @DrawableRes icon: Int? = null,
        long: Boolean = false,
        persistent: Boolean = false,
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { show(context, message, showProgress, icon, long) }
            return
        }

        refreshRunnable?.let(mainHandler::removeCallbacks)
        refreshRunnable = null

        val app = context.applicationContext
        val themed = ContextThemeWrapper(app, R.style.Theme_Klyd_Mono)
        val view = LayoutInflater.from(themed).inflate(R.layout.view_klyd_popup, null)
        view.findViewById<TextView>(R.id.popup_text).apply {
            text = message
            val density = resources.displayMetrics.density
            val screenWidth = resources.displayMetrics.widthPixels
            maxWidth =
                (screenWidth - 112 * density)
                    .toInt()
                    .coerceIn((MIN_TEXT_WIDTH_DP * density).toInt(), (MAX_TEXT_WIDTH_DP * density).toInt())
        }
        view.findViewById<View>(R.id.popup_progress).apply {
            visibility = if (showProgress) View.VISIBLE else View.GONE
        }
        view.findViewById<ImageView>(R.id.popup_icon).apply {
            visibility = if (icon != null) View.VISIBLE else View.GONE
            if (icon != null) setImageResource(icon)
        }

        // Toast windows do not animate custom views, so slide/fade the pill in ourselves.
        view.alpha = 0f
        view.translationY = app.resources.displayMetrics.density * 10f
        view.scaleX = 0.96f
        view.scaleY = 0.96f
        view.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }

                override fun onViewDetachedFromWindow(v: View) = Unit
            }
        )

        current?.cancel()
        val toast =
            Toast(app).apply {
                duration = if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                setGravity(
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
                    0,
                    (BOTTOM_OFFSET_DP * app.resources.displayMetrics.density).toInt(),
                )
                setView(view)
            }
        current = toast
        toast.show()
        if (persistent) {
            val refresh =
                object : Runnable {
                    override fun run() {
                        if (current === toast) {
                            toast.show()
                            mainHandler.postDelayed(this, REFRESH_MS)
                        }
                    }
                }
            refreshRunnable = refresh
            mainHandler.postDelayed(refresh, REFRESH_MS)
        } else {
            mainHandler.postDelayed(
                {
                    if (current === toast) current = null
                },
                if (long) 4_000L else 2_500L,
            )
        }
    }

    /** Hide the current popup, if any. */
    @JvmStatic
    fun dismiss() {
        refreshRunnable?.let(mainHandler::removeCallbacks)
        refreshRunnable = null
        current?.cancel()
        current = null
    }

    private const val REFRESH_MS = 2_800L
}
