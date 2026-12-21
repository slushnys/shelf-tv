package dev.shelf.tv.data

import android.content.Context
import java.util.UUID

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("shelf", Context.MODE_PRIVATE)

    val clientId: String
        get() = sp.getString(KEY_CLIENT_ID, null) ?: UUID.randomUUID().toString().also {
            sp.edit().putString(KEY_CLIENT_ID, it).apply()
        }

    var plexToken: String?
        get() = sp.getString(KEY_TOKEN, null)
        set(v) = sp.edit().putString(KEY_TOKEN, v).apply()

    /** clientIdentifier of the chosen Plex Media Server. */
    var serverId: String?
        get() = sp.getString(KEY_SERVER, null)
        set(v) = sp.edit().putString(KEY_SERVER, v).apply()

    var plexSkipped: Boolean
        get() = sp.getBoolean(KEY_SKIPPED, false)
        set(v) = sp.edit().putBoolean(KEY_SKIPPED, v).apply()

    /** Ordered package names pinned to the home dock; null = never configured. */
    var pinnedApps: List<String>?
        get() = sp.getString(KEY_PINNED, null)?.split('\n')?.filter { it.isNotBlank() }
        set(v) = sp.edit().putString(KEY_PINNED, v?.joinToString("\n")).apply()

    /** Hand playback to the official Plex app instead of Shelf's own player. */
    var playWithPlexApp: Boolean
        get() = sp.getBoolean("play_with_plex", false)
        set(v) = sp.edit().putBoolean("play_with_plex", v).apply()

    /** Muted trailers behind titles after a few seconds. */
    var backgroundTrailers: Boolean
        get() = sp.getBoolean("bg_trailers", true)
        set(v) = sp.edit().putBoolean("bg_trailers", v).apply()

    /** Match the TV's refresh rate to the film (24p judder-free). */
    var matchFrameRate: Boolean
        get() = sp.getBoolean("match_fps", true)
        set(v) = sp.edit().putBoolean("match_fps", v).apply()

    /** Video straight to the TV's video hardware (smoother 24p, less load). */
    var tunneling: Boolean
        get() = sp.getBoolean("tunneling", true)
        set(v) = sp.edit().putBoolean("tunneling", v).apply()

    /**
     * TrueHD Passthrough (experimental): Dolby TrueHD is offered and sent to the sound system as it is, although the TV
     * does not list it (the A80J lists neither TrueHD nor MAT). Off by default.
     */
    var trueHdPassthrough: Boolean
        get() = sp.getBoolean("truehd_passthrough", false)
        set(v) = sp.edit().putBoolean("truehd_passthrough", v).apply()

    /**
     * Play transition: true = the title's artwork dissolves into the film ("Artwork Dissolve"), false = straight to black
     * ("Cut to Black", the default). The key is new since 1.5.0, when the default flipped: a "play_dissolve" stored by
     * 1.3-1.4 (dissolve was the default, so it is mostly not a choice) is deliberately ignored: every install starts on Cut to Black.
     */
    var playDissolve: Boolean
        get() = sp.getBoolean("play_transition_dissolve", false)
        set(v) = sp.edit().putBoolean("play_transition_dissolve", v).apply()

    /**
     * Buffer the first seconds of what Play would start, while a title page is open or focus rests on a Home tile, so Play
     * starts faster. The key keeps its 1.4.0 name (the title page's setting), so the stored value carries over.
     */
    var preload: Boolean
        get() = sp.getBoolean("preload_title_page", true)
        set(v) = sp.edit().putBoolean("preload_title_page", v).apply()

    /**
     * Quality of the last-resort server conversion (the HLS transcode): true = up to 4K for a source above 1080p ("Up to 4K",
     * the default), false = always 1080p H.264 at 40 Mbps ("1080p"). A source at or below 1080p is asked for the same either way.
     */
    var conversionUpTo4k: Boolean
        get() = sp.getBoolean("conversion_up_to_4k", true)
        set(v) = sp.edit().putBoolean("conversion_up_to_4k", v).apply()

    /** Small network/buffer readout in the player. */
    var playbackStats: Boolean
        get() = sp.getBoolean("playback_stats", true)
        set(v) = sp.edit().putBoolean("playback_stats", v).apply()

    /** Library grid sort per library type ("movie", "show"): the Plex sort key last chosen; null = never chosen. */
    fun librarySort(type: String): String? = sp.getString("library_sort_$type", null)

    fun saveLibrarySort(type: String, sort: String) = sp.edit().putString("library_sort_$type", sort).apply()

    /** Subtitle size: 0 small, 1 medium, 2 large. */
    var subtitleSize: Int
        get() = sp.getInt("sub_size", 1)
        set(v) = sp.edit().putInt("sub_size", v).apply()

    /** Per show/movie: "audioLang\tsubLang" where subLang may be "off". */
    fun trackChoice(ownerKey: String): Pair<String?, String?>? =
        sp.getString("tracks_$ownerKey", null)?.split('\t')?.let { it.getOrNull(0)?.ifEmpty { null } to it.getOrNull(1)?.ifEmpty { null } }

    fun saveTrackChoice(ownerKey: String, audioLang: String?, subLang: String?) =
        sp.edit().putString("tracks_$ownerKey", "${audioLang ?: ""}\t${subLang ?: ""}").apply()

    /** Per show/movie: the audio track last picked explicitly (see AudioPick); null = none. Apart from [trackChoice], so older values stay readable. */
    fun audioPick(ownerKey: String): AudioPick? = AudioPick.parse(sp.getString("audio_pick_$ownerKey", null))

    fun saveAudioPick(ownerKey: String, pick: AudioPick) = sp.edit().putString("audio_pick_$ownerKey", pick.encode()).apply()

    /** Time of the newest crash already logged at startup (see CrashLog), so each is logged once. */
    var crashSeen: Long
        get() = sp.getLong("crash_seen", 0L)
        set(v) = sp.edit().putLong("crash_seen", v).apply()

    fun signOut() = sp.edit().remove(KEY_TOKEN).remove(KEY_SERVER).apply()

    private companion object {
        const val KEY_CLIENT_ID = "client_id"
        const val KEY_TOKEN = "plex_token"
        const val KEY_SERVER = "plex_server"
        const val KEY_SKIPPED = "plex_skipped"
        const val KEY_PINNED = "pinned_apps"
    }
}
