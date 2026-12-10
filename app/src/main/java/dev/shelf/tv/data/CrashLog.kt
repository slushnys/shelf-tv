package dev.shelf.tv.data

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import dev.shelf.tv.BuildConfig
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The last few uncaught exceptions, kept in app-private files: logcat rolls and the system's crash records
 * age out long before anyone looks at a TV that died overnight. Writing happens only as the process dies.
 */
object CrashLog {
    private const val TAG = "Shelf"
    private const val KEEP = 3
    /** A crash this soon after the process started is a startup crash: the next start skips the cached Home. */
    private const val EARLY_MS = 15_000L

    class Report(val time: Long, val version: String, val thread: String, val uptimeMs: Long, val trace: String) {
        val firstLine: String get() = trace.lineSequence().firstOrNull().orEmpty()
        val early: Boolean get() = uptimeMs < EARLY_MS
    }

    /** Completed once per start (by [reportPrevious]) with the crash the previous run ended in, null if it ended otherwise. */
    private val previous = CompletableFuture<Report?>()

    private fun dir(context: Context) = File(context.filesDir, "crashes")

    /** Hooks the process-wide handler. No IO here: the files are touched only when a crash happens. */
    fun install(context: Context) {
        val app = context.applicationContext
        val chained = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                write(dir(app), thread, e)
            } catch (_: Throwable) {
                // Nothing may go wrong in here: the process still has to die the normal way.
            }
            chained?.uncaughtException(thread, e)
        }
    }

    private fun write(dir: File, thread: Thread, e: Throwable) {
        val now = System.currentTimeMillis()
        val uptime = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
        val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
        dir.mkdirs()
        File(dir, "crash-$now.txt").writeText("time=$now\nversion=${BuildConfig.VERSION_NAME}\nthread=${thread.name}\nuptimeMs=$uptime\n\n$trace")
        dir.listFiles { f -> f.name.startsWith("crash-") }?.sortedBy { it.name }?.dropLast(KEEP)?.forEach { it.delete() }
    }

    /** The newest crash on file, or null. Reads a file: call off the main thread. */
    fun last(context: Context): Report? = runCatching {
        val file = dir(context).listFiles { f -> f.name.startsWith("crash-") }?.maxByOrNull { it.name } ?: return null
        val (head, trace) = file.readText().split("\n\n", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val fields = head.lines().associate { line -> line.substringBefore('=') to line.substringAfter('=', "") }
        Report(
            time = fields["time"]?.toLongOrNull() ?: return null,
            version = fields["version"].orEmpty(),
            thread = fields["thread"].orEmpty(),
            uptimeMs = fields["uptimeMs"]?.toLongOrNull() ?: Long.MAX_VALUE,
            trace = trace.trim(),
        )
    }.getOrNull()

    /** Logs a crash under the Shelf tag, a few lines per entry (logcat cuts long ones). */
    fun log(r: Report) {
        Log.e(TAG, "crash of Shelf ${r.version} on thread ${r.thread}, ${r.uptimeMs / 1000}s after the process started (time ${r.time}):")
        r.trace.lines().chunked(20).forEach { Log.e(TAG, it.joinToString("\n")) }
    }

    /**
     * Once per start, off the main thread: logs the crash the previous run ended in (if not logged before) and answers
     * [previousRunCrashedEarly]. Always completes that answer, whatever goes wrong.
     */
    fun reportPrevious(context: Context) {
        var found: Report? = null
        try {
            val prefs = Prefs(context)
            val r = last(context)
            if (r != null && r.time > prefs.crashSeen) {
                prefs.crashSeen = r.time
                log(r)
                found = r
            }
        } catch (e: Throwable) {
            Log.w(TAG, "crash report", e)
        } finally {
            previous.complete(found)
        }
    }

    /** True when the run before this one crashed within seconds of starting. Blocks briefly: call off the main thread. */
    fun previousRunCrashedEarly(): Boolean =
        runCatching { previous.get(2, TimeUnit.SECONDS) }.getOrNull()?.early == true
}
