/*
 * Copyright (c) 2026 Klyd Project
 * CrashReporter.kt is part of Klyd.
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

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess
import org.rivalafk.klyd.BuildConfig

/**
 * Sends anonymous crash, ANR, error and unexpected-exit logs to log.rival-afk.com.
 *
 * Reports are first written to `filesDir/crash-reports` and uploaded on a single background
 * thread, so a failed connection never blocks the app and failed reports are retried on the next
 * launch. This class deliberately avoids Timber/logcat writes to prevent recursion.
 */
object CrashReporter {
    /** Change here if the log endpoint path differs on the server. */
    const val ENDPOINT = "https://log.rival-afk.com/ingest"

    private const val TAG = "KlydCrashReporter"
    private const val REPORT_DIR = "crash-reports"
    private const val MAX_REPORTS_PER_SESSION = 25
    private const val DEDUPE_WINDOW_MS = 5_000L
    private const val ANR_CHECK_MS = 6_000L
    private const val ANR_TIMEOUT_MS = 4_000L
    private const val MAX_STACK_CHARS = 16_000

    @Volatile private var context: Context? = null
    @Volatile private var installed = false
    @Volatile private var cleanExit = false
    @Volatile private var foregroundActivity: String? = null

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "klyd-log-upload").apply { isDaemon = true }
    }
    private val reportCount = AtomicInteger(0)
    private val dedupe = ConcurrentHashMap<String, Long>()
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    fun init(app: Application) {
        if (installed) return
        installed = true
        context = app.applicationContext
        installUncaughtHandler()
        installLifecycleCallbacks(app)
        executor.execute { retryPending() }
        startAnrWatchdog()
    }

    private fun installUncaughtHandler() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            // Save first, upload only after the next launch. The process can be killed at any
            // moment after this handler returns, so an in-flight HTTP request is unreliable.
            try {
                report(
                    kind = "crash",
                    throwable = throwable,
                    message = "Uncaught exception on thread ${thread.name}",
                    extras = mapOf("thread" to thread.name),
                    deferUpload = true,
                )
            } catch (_: Throwable) {
                saveFallback("crash", thread.name, throwable)
            }
            try {
                val handler = previousHandler
                if (handler != null) {
                    handler.uncaughtException(thread, throwable)
                } else {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    exitProcess(1)
                }
            } catch (_: Throwable) {
                android.os.Process.killProcess(android.os.Process.myPid())
                exitProcess(1)
            }
        }
    }

    private fun installLifecycleCallbacks(app: Application) {
        app.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) = Unit

                override fun onActivityStarted(activity: Activity) = Unit

                override fun onActivityResumed(activity: Activity) {
                    foregroundActivity = activity.javaClass.name
                }

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) {
                    val name = activity.javaClass.name
                    if (foregroundActivity == name && !activity.isFinishing && !cleanExit) {
                        report(
                            kind = "unexpected_exit",
                            throwable = null,
                            message = "Activity was destroyed without finishing: $name",
                            extras = mapOf("activity" to name),
                        )
                    }
                    if (foregroundActivity == name) foregroundActivity = null
                }
            },
        )
    }

    private fun startAnrWatchdog() {
        val mainHandler = Handler(Looper.getMainLooper())
        val responded = AtomicBoolean(true)
        Thread(
            Runnable {
                while (true) {
                    responded.set(false)
                    mainHandler.post { responded.set(true) }
                    try {
                        Thread.sleep(ANR_TIMEOUT_MS)
                    } catch (_: InterruptedException) {
                        return@Runnable
                    }
                    if (!responded.get()) {
                        val traces =
                            Thread.getAllStackTraces().entries.joinToString("\n\n") { (thread, stack) ->
                                "${thread.name} [${thread.state}]\n" +
                                    stack.joinToString("\n") { element -> "    at $element" }
                            }
                        report(
                            kind = "anr",
                            throwable = null,
                            message = "UI thread unresponsive for ${ANR_TIMEOUT_MS}ms",
                            extras = mapOf("threads" to traces),
                            deferUpload = true,
                        )
                        Thread.sleep(ANR_CHECK_MS)
                    } else {
                        Thread.sleep(ANR_CHECK_MS - ANR_TIMEOUT_MS)
                    }
                }
            },
            "klyd-anr-watchdog",
        ).apply {
            isDaemon = true
            start()
        }
    }

    /** Called by the Timber tree and by explicit catch blocks for ordinary errors. */
    fun reportError(message: String?, throwable: Throwable?) {
        report(kind = "error", throwable = throwable, message = message)
    }

    fun report(
        kind: String,
        throwable: Throwable?,
        message: String?,
        extras: Map<String, String> = emptyMap(),
        deferUpload: Boolean = false,
    ) {
        val ctx = context ?: return
        if (reportCount.incrementAndGet() > MAX_REPORTS_PER_SESSION) return

        val now = System.currentTimeMillis()
        val signature = "$kind|${message?.take(160)}|${throwable?.javaClass?.name}"
        val last = dedupe.putIfAbsent(signature, now) ?: 0L
        if (now - last < DEDUPE_WINDOW_MS) return
        dedupe[signature] = now

        // Put the context into the message itself: rlog's list/tail only show the message, not
        // the extra JSON fields, so version/device/screen must be visible right there.
        val contextInfo =
            "v${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) | " +
                "${Build.MANUFACTURER} ${Build.MODEL} | API ${Build.VERSION.SDK_INT} | " +
                "screen=${foregroundActivity ?: "none"}"
        val cause = throwable?.let { "${it.javaClass.simpleName}: ${it.message}" }
        val detailedMessage = listOfNotNull(message, contextInfo, cause).joinToString(" | ")
        val payload =
            buildJson(
                kind = kind,
                now = now,
                message = detailedMessage,
                throwable = throwable,
                extras = extras,
            )
        val dir = File(ctx.filesDir, REPORT_DIR)
        if (!dir.exists() && !dir.mkdirs()) return
        val file = File(dir, "log-${now}-${reportCount.get()}.json")
        try {
            file.writeText(payload)
            if (!deferUpload) executor.execute { upload(file) }
        } catch (_: Exception) {
            saveFallback(kind, message.orEmpty(), throwable)
        }
    }

    /**
     * Low-allocation, synchronous last-chance writer used when the regular path fails inside an
     * uncaught-exception handler (for example on a StackOverflowError or a full disk).
     */
    private fun saveFallback(kind: String, info: String, throwable: Throwable?) {
        val ctx = context ?: return
        try {
            val dir = File(ctx.filesDir, REPORT_DIR)
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, "fallback-${System.currentTimeMillis()}-${reportCount.incrementAndGet()}.json")
            val stack = StringBuilder()
            try {
                throwable?.stackTrace?.take(40)?.forEach { stack.append(it).append('\n') }
            } catch (_: Throwable) {
                // Even stack traversal can fail in extreme cases.
            }
            val contextInfo =
                "v${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) | " +
                    "${Build.MANUFACTURER} ${Build.MODEL} | API ${Build.VERSION.SDK_INT} | " +
                    "screen=${foregroundActivity ?: "none"}"
            val safeInfo = "$info | $contextInfo".replace("\n", " ").replace("\"", "'")
            val safeStack = stack.toString().replace("\n", "\\n").replace("\"", "'")
            val json =
                "{\"type\":\"$kind\",\"level\":\"error\",\"project\":\"klyd\"," +
                    "\"timestamp\":\"${System.currentTimeMillis()}\"," +
                    "\"app_version\":\"${BuildConfig.VERSION_NAME}\"," +
                    "\"version_code\":\"${BuildConfig.VERSION_CODE}\"," +
                    "\"device\":\"${Build.MANUFACTURER} ${Build.MODEL}\"," +
                    "\"android\":\"API ${Build.VERSION.SDK_INT}\"," +
                    "\"foreground_activity\":\"${foregroundActivity.orEmpty()}\"," +
                    "\"message\":\"$safeInfo\",\"stacktrace\":\"$safeStack\"}"
            FileOutputStream(file).use { it.write(json.toByteArray()) }
        } catch (_: Throwable) {
            // Nothing left to try.
        }
    }

    private fun buildJson(
        kind: String,
        now: Long,
        message: String?,
        throwable: Throwable?,
        extras: Map<String, String>,
    ): String {
        val timestamp =
            try {
                SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
                    .apply { timeZone = TimeZone.getTimeZone("UTC") }
                    .format(Date(now))
            } catch (_: Exception) {
                now.toString()
            }
        val stack =
            throwable?.stackTraceToString()?.take(MAX_STACK_CHARS).orEmpty()
        val fields = linkedMapOf<String, String>()
        fields["type"] = kind
        fields["level"] = "error"
        fields["project"] = "klyd"
        fields["timestamp"] = timestamp
        fields["app_version"] = BuildConfig.VERSION_NAME
        fields["version_code"] = BuildConfig.VERSION_CODE.toString()
        fields["package"] = BuildConfig.APPLICATION_ID
        fields["debug"] = BuildConfig.DEBUG.toString()
        fields["device"] = "${Build.MANUFACTURER} ${Build.MODEL}"
        fields["android"] = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        fields["foreground_activity"] = foregroundActivity.orEmpty()
        fields["message"] = message.orEmpty()
        fields["stacktrace"] = stack
        extras.forEach { (key, value) -> fields[key] = value }
        return fields.entries.joinToString(prefix = "{", postfix = "}") { (key, value) ->
            "${quote(key)}:${quote(value)}"
        }
    }

    private fun quote(value: String): String =
        "\"" +
            value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t") +
            "\""

    private fun retryPending() {
        val ctx = context ?: return
        val dir = File(ctx.filesDir, REPORT_DIR)
        dir.listFiles()?.sortedBy { it.name }?.forEach { upload(it) }
    }

    private fun upload(file: File) {
        if (!file.exists()) return
        var connection: HttpURLConnection? = null
        try {
            connection = URL(ENDPOINT).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.doOutput = true
            connection.outputStream.use { output -> output.write(file.readBytes()) }
            val code = connection.responseCode
            if (code in 200..299) file.delete()
        } catch (_: Exception) {
            // Keep the file so retryPending() can upload it on the next launch.
        } finally {
            connection?.disconnect()
        }
    }

    /** Call when the user exits normally so lifecycle teardown is not reported as a crash. */
    fun markCleanExit() {
        cleanExit = true
    }

    fun onProcessTerminated() {
        if (!cleanExit) {
            report(
                kind = "unexpected_exit",
                throwable = null,
                message = "Process terminated unexpectedly",
                deferUpload = true,
            )
        }
    }
}
