/*
 * Copyright (c) 2026 Klyd Project
 * WidthFixMaterialButton.kt is part of Klyd.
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
 
package org.rivalafk.klyd.playback.ui.button

import android.content.Context
import android.util.AttributeSet
import androidx.annotation.AttrRes
import androidx.annotation.DrawableRes
import com.google.android.material.R
import org.rivalafk.klyd.ui.RippleFixMaterialButton

/**
 * [org.rivalafk.klyd.ui.RippleFixMaterialButton] that works around another bug where switching the
 * icon during a press breaks width expansion animations.
 *
 * @author rival-afk (rival-afk)
 */
open class WidthFixMaterialButton
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    @AttrRes defStyleAttr: Int = R.attr.materialButtonStyle,
) : RippleFixMaterialButton(context, attrs, defStyleAttr) {
    private var pendingIconRes: Int? = null
    private var appliedIconRes: Int? = null
    private var iconSwapDrawable: AnimatedIconDrawable? = null

    private val applyPendingIconRunnable =
        object : Runnable {
            override fun run() {
                if (isPressed) {
                    postOnAnimation(this)
                    return
                }
                val iconRes = pendingIconRes ?: return
                pendingIconRes = null
                applyIcon(iconRes, animate = true)
            }
        }

    override fun setIconResource(@DrawableRes iconRes: Int) {
        setIconResourceAnimated(iconRes)
    }

    /**
     * Change the icon through [AnimatedIconDrawable] so the swap cross-fades while the button
     * keeps a constant measured icon width. While pressed the swap waits for release, which also
     * preserves the width-expansion workaround this class exists for.
     */
    fun setIconResourceAnimated(@DrawableRes iconRes: Int, animate: Boolean = true) {
        if (iconRes == appliedIconRes && iconSwapDrawable != null) {
            pendingIconRes = null
            removeCallbacks(applyPendingIconRunnable)
            return
        }
        if (isPressed) {
            pendingIconRes = iconRes
            removeCallbacks(applyPendingIconRunnable)
            postOnAnimation(applyPendingIconRunnable)
            return
        }
        removeCallbacks(applyPendingIconRunnable)
        applyIcon(iconRes, animate)
    }

    private fun applyIcon(@DrawableRes iconRes: Int, animate: Boolean) {
        val swap = iconSwapDrawable
        if (swap == null) {
            val drawable = AnimatedIconDrawable(context)
            drawable.show(iconRes, animate = false)
            iconSwapDrawable = drawable
            super.setIcon(drawable)
        } else {
            swap.show(iconRes, animate && isLaidOut && isAttachedToWindow)
        }
        appliedIconRes = iconRes
        pendingIconRes = null
    }

    fun clearPendingIcon() {
        removeCallbacks(applyPendingIconRunnable)
        pendingIconRes = null
        appliedIconRes = null
    }
}
