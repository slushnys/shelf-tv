package dev.shelf.tv.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Test hooks set over adb as system properties (`adb shell setprop debug.shelf.<name> <value>`), read through getprop: unset
 * (the normal case) they change nothing.
 */
object DebugProps {
    /**
     * `debug.shelf.noaudio=1`: every player Shelf builds (the film's, a background trailer's) has its audio track type off,
     * so no audio output is ever opened: for tests on a TV that must stay silent. Read at the app's start and each time
     * Shelf comes to the foreground ([refresh]), so set it and bring Shelf to the front (or restart it) before playing; the
     * log says when it is on. Without an audio track Media3 does not tunnel the video. YouTube's player (YoutubeTrailer) can only be
     * told to be muted.
     */
    @Volatile var noAudio = false
        private set

    /** [name]'s value ("" when unset or unreadable). Blocking: a process start, tens of ms. Never on the main thread. */
    fun read(name: String): String = runCatching {
        val p = ProcessBuilder("/system/bin/getprop", name).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { r -> r.readText() }.trim().also { p.waitFor() }
    }.getOrDefault("")

    /** Reads the hooks kept here again, off the main thread. */
    suspend fun refresh() {
        val on = withContext(Dispatchers.IO) { read("debug.shelf.noaudio") } == "1"
        if (on != noAudio) Log.w("Shelf", "debug.shelf.noaudio=${if (on) "1: every player is built without audio" else "off: players have audio again"}")
        else if (on) Log.w("Shelf", "debug.shelf.noaudio=1: every player is built without audio")
        noAudio = on
    }
}
