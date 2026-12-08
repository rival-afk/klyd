/*
 * Copyright (c) 2026 Klyd Project
 * RemoteErrorTree.kt is part of Klyd.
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

package org.rivalafk.klyd.util

import android.util.Log
import timber.log.Timber

/** Forwards ERROR/ASSERT logs to [CrashReporter] so real errors are uploaded automatically. */
class RemoteErrorTree : Timber.Tree() {
    override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
        if (priority < Log.ERROR) return
        CrashReporter.reportError(
            message = if (tag.isNullOrEmpty()) message else "[$tag] $message",
            throwable = t,
        )
    }
}
