package dev.shelf.tv.data

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

class Prefs(private val sp: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("shelf", Context.MODE_PRIVATE))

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

    /**
     * The media server Shelf shows: ServerKind.PLEX or ServerKind.JELLYFIN; null = never chosen (an install from before
     * Jellyfin, or a first run before the choice): [activeBackend] reads it as Plex, so an existing install stays on Plex.
     */
    var backend: String?
        get() = sp.getString(KEY_BACKEND, null)
        set(v) = sp.edit().putString(KEY_BACKEND, v).apply()

    val activeBackend: String get() = backend ?: dev.shelf.tv.server.ServerKind.PLEX

    /**
     * The Jellyfin sign-in (kept while Plex is the active one, and the other way round); null = not signed in. Its address,
     * token and user are written together and only here, so a token is only ever sent to the address it was issued for.
     */
    var jellyfin: JellyfinLogin?
        get() {
            val url = sp.getString(KEY_JF_URL, null) ?: return null
            val token = sp.getString(KEY_JF_TOKEN, null) ?: return null
            val user = sp.getString(KEY_JF_USER, null) ?: return null
            return JellyfinLogin(url, token, user, sp.getString(KEY_JF_SERVER, null).orEmpty(), sp.getString(KEY_JF_NAME, null) ?: "Jellyfin", sp.getString(KEY_JF_USER_NAME, null))
        }
        set(v) = sp.edit().apply {
            if (v == null) {
                // The address stays, as the one the sign-in screen offers again.
                sp.getString(KEY_JF_URL, null)?.let { u -> if (!sp.contains(KEY_JF_ADDRESS)) putString(KEY_JF_ADDRESS, u) }
                remove(KEY_JF_TOKEN).remove(KEY_JF_USER).remove(KEY_JF_USER_NAME)
            } else {
                putString(KEY_JF_URL, v.url).putString(KEY_JF_TOKEN, v.token).putString(KEY_JF_USER, v.userId)
                    .putString(KEY_JF_SERVER, v.serverId).putString(KEY_JF_NAME, v.name).putString(KEY_JF_USER_NAME, v.userName)
            }
        }.apply()

    /**
     * The Jellyfin address last typed or found, for the sign-in screen (else the signed-in one's). Apart from the sign-in
     * ([jellyfin]): an address picked or typed before signing in there never pairs the old token with the new host.
     */
    var jellyfinAddress: String?
        get() = sp.getString(KEY_JF_ADDRESS, null) ?: sp.getString(KEY_JF_URL, null)
        set(v) = sp.edit().putString(KEY_JF_ADDRESS, v).apply()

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

    /**
     * "7.1 from Plex": a Jellyfin title's TrueHD or other 7.1 track the TV cannot play is played from Plex's copy of the
     * title when Plex is signed in and has it (Plex converts to E-AC3 7.1, Jellyfin to 5.1). Watched state stays on Jellyfin.
     * Opt-in: off, a Jellyfin title plays only from Jellyfin. The key is not stage 2's `jf_surround_from_plex` (on by
     * default then), so nothing stored by that build turns it on.
     */
    var surroundFromPlex: Boolean
        get() = sp.getBoolean("jf_plex_surround_opt_in", false)
        set(v) = sp.edit().putBoolean("jf_plex_surround_opt_in", v).apply()

    /** The Plex Watchlist as a row on Home (shown only with a Plex sign-in). */
    var watchlistOnHome: Boolean
        get() = sp.getBoolean("watchlist_on_home", true)
        set(v) = sp.edit().putBoolean("watchlist_on_home", v).apply()

    /**
     * The sign-in at Seerr: its address and session cookie, written together and only here, so the cookie only ever goes to
     * the address that gave it. Cleared with the Plex account it was made with.
     */
    var seerrSession: dev.shelf.tv.seerr.SeerrSession?
        get() {
            val base = sp.getString(KEY_SEERR_URL, null) ?: return null
            val cookie = sp.getString(KEY_SEERR_COOKIE, null) ?: return null
            return dev.shelf.tv.seerr.SeerrSession(base, cookie, sp.getInt(KEY_SEERR_USER, 0), sp.getString(KEY_SEERR_NAME, null).orEmpty())
        }
        set(v) = sp.edit().apply {
            if (v == null) remove(KEY_SEERR_URL).remove(KEY_SEERR_COOKIE).remove(KEY_SEERR_USER).remove(KEY_SEERR_NAME)
            else putString(KEY_SEERR_URL, v.base).putString(KEY_SEERR_COOKIE, v.cookie).putInt(KEY_SEERR_USER, v.userId).putString(KEY_SEERR_NAME, v.userName)
        }.apply()

    /** The Seerr address last typed, for its screen. */
    var seerrAddress: String?
        get() = sp.getString("seerr_address", null)
        set(v) = sp.edit().putString("seerr_address", v).apply()

    /**
     * The films Shelf had deleted (ui/FilmDeletion.kt), as JSON. Written before the setter returns: Shelf may be gone the
     * next moment, and the library still lists the film.
     */
    var deletedFilms: String?
        get() = sp.getString("deleted_films", null)
        @android.annotation.SuppressLint("ApplySharedPref")
        set(v) { sp.edit().putString("deleted_films", v).commit() }

    /** The deletes whose end is not known yet (ui/FilmDeletion.kt), as JSON. On the disk before Seerr is asked for the delete. */
    var openDeletes: String?
        get() = sp.getString("open_deletes", null)
        @android.annotation.SuppressLint("ApplySharedPref")
        set(v) { sp.edit().putString("open_deletes", v).commit() }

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

    /** Per show/movie: the subtitle track last picked in the player's panel (see SubtitlePick); null = none. It counts only while [trackChoice] has subtitles on. */
    fun subtitlePick(ownerKey: String): SubtitlePick? = SubtitlePick.parse(sp.getString("subtitle_pick_$ownerKey", null))

    fun saveSubtitlePick(ownerKey: String, pick: SubtitlePick) = sp.edit().putString("subtitle_pick_$ownerKey", pick.encode()).apply()

    /** Time of the newest crash already logged at startup (see CrashLog), so each is logged once. */
    var crashSeen: Long
        get() = sp.getLong("crash_seen", 0L)
        set(v) = sp.edit().putLong("crash_seen", v).apply()

    fun signOut() = sp.edit().remove(KEY_TOKEN).remove(KEY_SERVER).apply()

    private companion object {
        const val KEY_BACKEND = "backend"
        const val KEY_JF_URL = "jf_url"
        const val KEY_JF_ADDRESS = "jf_address"
        const val KEY_JF_TOKEN = "jf_token"
        const val KEY_JF_USER = "jf_user"
        const val KEY_JF_USER_NAME = "jf_user_name"
        const val KEY_JF_SERVER = "jf_server_id"
        const val KEY_JF_NAME = "jf_server_name"
        const val KEY_CLIENT_ID = "client_id"
        const val KEY_TOKEN = "plex_token"
        const val KEY_SERVER = "plex_server"
        const val KEY_SKIPPED = "plex_skipped"
        const val KEY_PINNED = "pinned_apps"
        const val KEY_SEERR_URL = "seerr_url"
        const val KEY_SEERR_COOKIE = "seerr_cookie"
        const val KEY_SEERR_USER = "seerr_user_id"
        const val KEY_SEERR_NAME = "seerr_user_name"
    }
}

/** A Jellyfin sign-in: the server's [url] (base URL), the user's [token] and [userId], and the server's own id and name. */
data class JellyfinLogin(val url: String, val token: String, val userId: String, val serverId: String, val name: String, val userName: String?)
