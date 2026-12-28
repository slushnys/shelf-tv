# Changelog

All notable changes to Shelf. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), versions follow [SemVer](https://semver.org/).
Every release is an annotated git tag `vX.Y.Z`; the app's `versionName`/`versionCode` live in `app/build.gradle.kts`.

Verification levels used below:
- **built**: `./gradlew :app:assembleRelease` (R8) passes.
- **installed**: installed on the target TV with `scripts/install.sh`, launched, no entries in the crash log.
- **eyeballed**: the behaviour was checked by a person on the TV.

## [Unreleased]

### Open items
- **1.11.0, to check on the TV** (`adb logcat -s Shelf`, `-s ShelfPlayer`; the rest of it was seen there, see its Verification):
  - after a real Delete: the film gone from Jellyfin some minutes later, and still "Watched" on its page the next day.
  - the server switched off during a film, Back, the TV restarted, the server on again: `reports owed from the last run: 1`, `report sent late key=...`, and the film's place is right.
- **Delete, known limits:**
  - One notice at a time: when two films end within seconds of each other, the later notice takes the place of the earlier one.
  - With Seerr's Auto-Request on, a deleted film that is still on the Watchlist is requested again by Seerr.
  - With Plex and Jellyfin on the same files, the other server's grids can show the film until that server notices.
  - Two editions of one film in Plex share an id: both are away for the 3 minutes, then the one that is left comes back.
  - Seerr's entry can name an old title number until its next library scan (a film that was added anew): Shelf refuses to delete it until then and says so.
  - A Jellyfin sign-in kept from before offers Delete after the next connect, when the server has said that the user administers it.
  - A film with a file that cannot be read (its drive is off) is not deleted.
  - A film that was deleted and added again while Shelf was off, before Shelf had looked: Shelf says that it was not deleted.
  - Seerr's entry is known for an old one by the number the film had in Radarr when Shelf deleted it. A film deleted elsewhere (in Radarr, by hand) still reads "Downloaded" until Seerr's nightly job.
- **Places kept for the server, known limits:** 50 titles at most, the oldest goes. The server's and the TV's clocks may be 2 minutes apart: a title watched on another device within that time is overwritten. When Shelf is ended between the server's answer and the next write (milliseconds), the same place is sent once more. Signing in to Plex again, also with the same account, forgets the places kept for Plex. Whether a real Jellyfin sets `LastPlayedDate` at the end of a viewing or only at its start is not checked.
- **Still in memory only:** the audio or subtitle choice set on Plex for a direct stream is put back when the film is left; when Shelf is ended before that, Plex keeps it for that title.
- **1.8.0, still to check on the TV** (installed and walked there in silent mode, see its Verification; `adb logcat -s Shelf`):
  - Undo of a Download within 5 s; a show with seasons already there or requested: the shape of `requests[].seasons[]` is assumed. With Seerr's Auto-Request on (turn it off in Settings first), every title added downloads. Seerr keeps the Plex token Shelf signs in with.
  - a trailer's sound through the sound system, standby during one; its picture coming to the front from the muted one without a black frame; "Find Trailer on YouTube" opens the search in the YouTube app.
  - a film added in the Plex app on the phone is on Home within a minute; Add and Remove on the TV show in the Plex app; a title of the list that the library has (`watchlist match on plex: <held> of <asked>`, mark "Ready").
  - after Speak the first result has the focus.
  - Sign In to Plex Again (Settings, Watchlist; there only while plex.tv refuses the sign-in): read, never walked, it needs a real account.
  - fluency of the Watchlist row with 20-30 titles.
- **Watchlist, known limits:** a Plex library matched by legacy agents (no `plex://` guids) is not recognised as holding a title, so Download is offered (Seerr then answers that it is there); a requested show asks for no further season until Seerr has finished the first; a Jellyfin library's titles cannot be added from their menu (no Plex id), only through Search or the phone.
- **1.10.1, still to check on the TV with the remote:** a series from the second or third card of Up Next through two episodes, Back: the focus is on that show's next episode.
- **1.10.0, still to check on the TV** (`adb logcat -s Shelf`; the rest of it was checked there on 2026-12-27, see its Verification):
  - Speak (it works there, see 1.10.1): a second title spoken replaces the first; the keyboard's and the remote's microphone replace the selected words too; Back or HOME while it listens.
  - a film with sound right after a YouTube trailer (`passthrough=yes tunneling=yes` as before); a trailer that starts with an advertisement.
- **YouTube's player, known limits:** a title Seerr names no trailer for opens YouTube's search as before; the owner of a video can forbid embedding, it then opens in the YouTube app; an advertisement cannot be skipped with the remote; on the TV its picture comes 5-6 s after OK the first time, about 4 s later on; nothing of it stays in Shelf's process there (143 MB before, 138 after), its page's process stays cached (85 MB, Android takes it back when it needs it); when Android updates its WebView, it restarts every app that has used it, Shelf included, a playing film too (a process of its own would avoid both and open more slowly).
- **Left as it is after the cold review of 1.10.0:** a quick double OK in a playing film or trailer pauses and resumes (the rule of the double OK is for presses that do harm); in a YouTube trailer Right skips 10 s, in one of Plex's own it goes on to the next title. When Plex does not answer at the end of an episode and the next one is watched to its end too, Up Next keeps the first one's card until Plex answers.
- **Up Next for the seconds between leaving the player and the refresh** (found by reading, it rights itself): on Jellyfin an episode left within its first 5% comes to the front and goes back behind the titles in progress, and after Next with a quick Back a card can be missing or stay too long (`upNextAfterPlaying` goes by the row's old position); on Plex an older episode played for a few seconds from a menu stands in for the show's card.
- **Android 12 keeps the speech service bound after each listening**, until the TV restarts (`RemoteSpeechRecognitionService` forgets the listener with the answer or the cancel, `destroy()` then does nothing): the microphone is closed, the TV's own voice screen does the same. Newer versions let it go. Not Shelf's to fix.
- **1.9.1, still to check on the TV with the remote:** Play on a tile, a title page and an episode card; Play/Pause while Spotify plays (it must stay Spotify's); hold Up in Movies; hold Back in a film.
- **A start that stays on its spinner, seen only on the emulator** (1.9.0 too, a few of about 20 starts from a saved position): the seek to the keyframe (`onTracksChanged` in `ui/PlayerScreen.kt`) flushes the decoder before it has taken in its setup data (`flushed work; ignored` in the codec's log), and no picture follows. None in 7 starts on the TV. Its sign there: `keyframe start` with no `start kind=` after it.
- **1.9.0, still to check on the TV** (`adb logcat -s ShelfPlayer`, `-s Shelf`):
  - with the remote: hold Right and Left through a film and an episode (speed, stopping near a target; revert `scrubSpeed` if it feels wrong); the tab bar's 0.9 s rest before a tab opens; two Backs to leave two screens (0.3 s apart or more).
  - with sound: a start, a seek, pause and resume, an episode switch (nothing of the tunneled start changed on purpose, but none of it ran with sound).
  - a title with markers: Skip Intro (`seek skip key=... to=...ms`, the pill does not return), Skip Credits to a scene after them, the countdown that holds while paused; "Still watching?" after 3 episodes by themselves (`still watching? key=...`).
  - a subtitle picked ("English (Full)") comes back on resume and on the next episode (`start subtitle stream=... saved pick selected here`).
  - the server switched off: "Up Next - Plex is not answering. Showing what was here at ..." after 5 s, gone by itself; a grid and a title page that load again; a TrueHD title through a wake with late Wi-Fi (`direct stream decision not answered ... asked again`, no "Converted by Plex"); `report sent late`.
  - Sign Out asks first (on the real account: press Cancel).
- **Left from the 1.9.0 review:** two libraries of one kind (two movie libraries) are shown one after the other in a grid, so its A-Z order is false across them; a server that answers Home but keeps failing one part makes Home ask every minute while in use.
- **Proposed, not built (2026-12-25):** the full description of a title (the summary is cut after 3-4 lines and cannot be opened); cast and related titles under a title page; chapters; a subtitle delay and an audio delay in the player; a media session (voice "pause", a phone's remote); a letter jump and an Unwatched filter in the grids; a muted background trailer with baked-in black bars shows a hard edge behind the tab bar; following Plex's relay back to the local address; "↑ Audio & Subtitles" is shown with the controls up, where Up first hides them (one press more than the hint says).
- **1.7.0, first on the TV:** install the released build and check the crash log; a real Jellyfin sign-in (Media Server → "Jellyfin: Enter the server's address"; picking the server found uses the saved sign-in while it works); a Plex film and its TrueHD track (E-AC3 7.1, badge "Audio converted by Plex, E-AC3 7.1"); hold a seek through a long Jellyfin title (thumbnails, no crash).
- **A Jellyfin server that moves to another address is not followed:** Shelf shows "Could not reach Jellyfin" until the server is picked again in Settings → Media Server, which asks for a new sign-in there.
- **Jellyfin under a base path** (a reverse proxy, `https://host/jellyfin`): `readsInParallel` and `isDirectStreamPath` match only `/Videos/…` at the root, so direct play reads over one connection and a refused direct stream is not recognised as a refusal. Found by reading, not tried.
- **Jellyfin stage 1, not yet checked on the TV:** a pick of the English AC3 track (stream 5) in the player panel (the adb key presses closed the panel instead); a Plex title's start after switching back from Jellyfin (`starttrace … surfaceSets=1`, `preload=hit`); Quick Connect and password sign-in through the screens (the TV was signed in with the debug hook); first run on a fresh install (one server found → its sign-in opens by itself); resume of a half-watched Jellyfin title and its position on other clients; an episode's next/previous and the episode strip; a TV with an AAC 5.1 or TrueHD-only title on Jellyfin (the fallback and the message).
- **Jellyfin stage 2 and its review, to check on the TV** (`adb logcat -s ShelfPlayer`, `-s Shelf` for `plex twin`/`plex streams`): Dune Part Two on Jellyfin, 7.1 from Plex off (the default now): TrueHD picked: `direct stream params … VideoCodec=hevc … AudioStreamIndex=4`, `direct stream start … on=Jellyfin`, no `from plex`; the badge reads "Audio converted by Jellyfin, E-AC3 5.1", the stats line "Jellyfin direct stream", the row "Jellyfin, E-AC3 5.1"; the Jellyfin dashboard shows the video direct and the audio converted, DD+ 5.1, `vdec=OMX.dolby.vision.dvhe.stn.decoder`, signalType=3, no `direct stream video differs`; a seek. Then Settings → Playback → 7.1 from Plex on, Dune's page, Play with the TrueHD pick saved: `plex twin key=… media=<i> of <n>` before or right after Play, no `not found in 3000ms`, `direct stream params … from plex key=… media=<i>`, then either `plex takes audio=<asked>…: as asked, nothing selected on plex` or `selected on its part for the session` followed by `plex streams part=… set` and, once playing, `plex streams part=… put back … done`; `direct stream start … on=Plex … from plex stream=… ch=8`; the badge "Audio converted by Plex, E-AC3 7.1", the sound system Dolby Digital Plus 7.1; a seek: a new session, the old one stopped on Plex; Back; the Plex app on another device still shows Dune's audio as before. A subtitle picked that Plex's copy lacks: `… has no match there: jellyfin's conversion carries it`. Media3 picks the Dolby Vision decoder for Jellyfin's MKV (TV, 2026-12-22, silent run). Position and sidecar subtitles after a seek: the stream counts from the target's whole second while its video starts at the keyframe before (0.9 s earlier in a Mac test), so the clock and sidecar cues can be off by up to a keyframe interval, as in Plex's direct stream. Trickplay thumbnails while scrubbing a Jellyfin title; Skip Credits on Dune and Skip Intro on Rick and Morty S8E9; "Remove from Up Next" absent on a Next Up entry. The second Media Server scan on the TV listed only Jellyfin (the first, minutes earlier, both): scan several times (Search Again, also while a scan runs); both servers each time, and `-s Shelf` shows `discovery: found again on a second probe` when the first probe missed one. The Search keyboard: adb D-pad keys moved nothing once the field had focus, because Compose leaves a field only for a real D-pad (see the dual backend review); Left and Right with adb still move the cursor.
- **Dual backend review, to check on the TV with sound** (2026-12-22; the silent run is in the review's verification line): Quick Connect to the end (the code approved in another Jellyfin app: Home appears by itself) and a password sign-in (Next goes to the password, Done signs in, a wrong password says so); the TV has been signed in with an API key through the debug hook so far, so a real user's sign-in is itself new. The TrueHD pick on Jellyfin with sound: the badge "Audio converted by Jellyfin, E-AC3 5.1", the row on two lines, `passthrough=yes tunneling=yes`, Dolby Vision picture modes. The Jellyfin dashboard during it: Shelf's session with the video direct and the audio converted.
- **Jellyfin's server writes the whole remux while it converts** (not Shelf's to fix): with "Throttle transcodes" off (it is, `EnableThrottling=false`) ffmpeg copies the rest of the film into the transcode folder as fast as it can encode the audio, at every direct stream session (each seek starts one; the one before is deleted). A 70 GB film needs that much free space there. Turn on Dashboard → Playback → Transcoding → Throttle transcodes, and watch the folder's size during a TrueHD title; whether the throttle holds a progressive stream back is not checked.
- **Jellyfin, later:** Jellyfin's own WebSocket for live Home refresh (Home refreshes on wake, on resume and after playback; not built in this review: it cannot be checked without changing user data from another client); IMDb scores (Jellyfin's CommunityRating is TMDB's and is not shown as IMDb); an HLS transcode for video the TV cannot play; a paused title sends no progress reports (Jellyfin's dashboard may drop the session after 5 minutes; the position was saved at the pause).
- **Eyeball 1.6.0 on the TV** (built, lint clean, unit tests; none of it has run on the TV. `adb logcat -s ShelfPlayer`, `-s Shelf` where noted):
  - **Embedded subtitles in the direct stream** (a title in direct stream: pick its TrueHD track, or play an AAC 5.1 title). Up lists Off, the sidecar files and the file's own streams, named as in direct play ("English (Full)"). Pick an embedded one:
    - `direct stream subtitle stream=<id> lang=<l> codec=<c>`, then `direct stream params … subtitles=embedded … subtitleStreamID=<id> advancedSubtitles=text …` (its `X-Plex-Client-Profile-Extra` now ends the target with `subtitleCodec=srt,ass,pgs,dvbsub`), then `direct stream decision … video=copy … sub=copy|transcode <codec> stream=<id> container=mkv`, then `direct stream start … subtitle stream=<id>`. The text shows and is in sync; a seek keeps it (the next `start` names the same stream); Off hides it at once without a new session; a sidecar pick too.
    - If the server would burn it in (`video=transcode` or `sub=burn`): `direct stream subtitle stream=<id> refused key=…: …: without it`, then a second decision with `video=copy sub=-`, and the picture plays without it. Settle it with `adb shell "setprop debug.shelf.ds '<k=v>'"` (read at each new session, max 91 chars, clear with `''`): `subtitles=sidecar`, `subtitles=segmented`, `subtitleCodec=srt` (replaces the codec list in the profile; not sent itself), `advancedSubtitles=` (removes it). Try an SRT, an ASS and a PGS stream once each.
    - The choice is remembered: pick a subtitle, Back, play the next episode: the same language starts.
  - **Faster direct stream seeks:** press →→→ and then → again within 0.4 s: one `direct stream start` for the burst. A second seek in the same title logs `direct stream decision … (reused) …` and `direct stream params` → `direct stream start` is shorter than in 1.5.16 (it had the decision round trip in it). While the session loads the last frame stays (no black), the spinner shows after 0.5 s, there is no "Paused" label, and picture and sound go on together when it starts.
  - **AAC 5.1/7.1 as surround:** an AAC 5.1 title: `audio fallback step=directstream code=ERROR_CODE_AUDIO_TRACK_INIT_FAILED`, `multichannel PCM refused key=… stream=<id>: direct stream, stereo downmix if it fails`, `direct stream decision … audio=transcode eac3 ch=6`, `audio fallback step=directstream ok … passthrough=yes`; the sound system names Dolby Digital Plus 5.1, the badges say "Audio converted by server", the track's row says "converted". The next AAC 5.1 title (or episode) in the same run: `start audio stream=<id> … is multichannel PCM, refused here before … : direct stream`, with no refused start. Stereo AAC stays plain direct play (no such line).
    - The fallback: `setprop debug.shelf.ds 'path='` (the decision fails), play an AAC 5.1 title: `direct stream not used key=…: …: stereo downmix`, `audio fallback step=downmix: direct stream unavailable key=…`, `audio fallback step=downmix ok … ch=2`; seeks stay in direct play (no flapping); badges read "Original quality". Clear the property and the next title tries the stream again. Server switched off: the same.
  - **HLS in 4K** (reach the last resort: `setprop debug.shelf.ds 'path='` and a title the TV cannot play the audio of): `transcode request key=… quality=up to 4K (2160p, hevc accepted)` for a 4K source, and the Plex dashboard shows a transcode of 3840x2160 (HEVC or H.264) at up to 80 Mbps, the badges say "4K" and the real size; Settings → Playback → Conversion Quality "1080p": `quality=1080p`, as before. A 1080p source logs `quality=1080p` either way. If the server stalls or refuses the 4K request, switch to 1080p and report what the server answered.
  - **Keyframe start:** resume a half-watched 4K title from Home, from its page and by an episode switch: `keyframe start key=… asked=<saved>ms at=<keyframe>ms` and `start kind=… startAt=<saved>ms actualStart=<ms>ms`; compare `ready` and `firstFrame` with a 1.5.16 resume (~2 s to picture; `adb logcat -s ShelfPlayer | grep "start kind="`); `preload=hit:title` or `hit:home` still appears with no second `preload start`. The ± seek keys land on the nearest keyframe since 1.6.1. If it is worse or odd, revert 88607cb.
  - **Audit fixes:** TV Recently Added: the show with the newest episode is first, and `adb logcat -s Shelf | grep "recently added"` is silent (a line there means the server did not take `episode.addedAt` and Shelf used the show's own date); Mark as Watched on an old movie's page and on an episode of a show page that is not in the Home rows: the button and the marks change at once; Settings → Sign Out: focus lands on "Connect Plex"; reordering an app (hold OK, ← →) and Up Next after playing: tiles glide to their new place instead of jumping.
  - **CI:** the first run of `.github/workflows/ci.yml` on GitHub passes (Android SDK and licence step).
- **Direct stream (1.5.14): the request works with the default parameters** (TV, 2026-12-11, key 2979, PMS decision `code=1001 video=copy hevc 3840x2160 audio=transcode eac3 ch=8 container=mkv`; played as `mode=directstream`, E-AC3 `ch=8 enc=6 passthrough=yes tunneling=yes`, HEVC 3840x2160; reached from a pick and from the audio fallback; a pick of the AC3 track returned to direct play). Still to check, `adb logcat -s ShelfPlayer`:
  - a title whose start language is only an unplayable track starts in direct stream by itself; badges "4K HDR10 Audio converted by server"; the sound system names Dolby Digital Plus 7.1
  - if the decision is not `video=copy`: `adb shell "setprop debug.shelf.ds '<k=v&k=v>'"` (read at each new session, a seek is enough; max 91 chars; clear with `''`), in this order: `maxVideoBitrate=200000`, `X-Plex-Client-Profile-Name=Chrome`, both, `videoQuality=99&maxVideoBitrate=200000`
  - seek (new session at the target), pause over a minute (`direct stream ping ok`), Back (`direct stream stop`), standby and wake, next episode, resume position, Skip Credits (a session at the very end)
  - a pick back to a directly playable track returns to direct play at the same position
  - sidecar subtitles in sync after a start at an offset (the file's embedded ones: see the 1.6.0 list)
  - plain direct play and the 1080p HLS transcode unchanged
- **TrueHD (also as Dolby MAT or IEC61937) cannot leave this TV from an app**, on firmware S136 and S158, Digital audio out Auto 1 and Auto 2, eARC on, Sonos Arc Ultra: an AudioTrack for encodings 14, 19 and 13 is refused ("Cannot create AudioTrack"), E-AC3 5.1/7.1, E-AC3-JOC and DTS-HD are accepted, PCM is stereo (probe run with `app_process`, 2026-12-11). The official Plex app plays such a track as server-made E-AC3 (Sonos: "Dolby Digital Plus 7.1"). TrueHD reaches the sound system only from a device on an HDMI input. The TrueHD Passthrough setting stays for other TVs; with it on here a TrueHD pick costs two refused attempts first.
- **Eyeball 1.5.10-1.5.11 on the TV** (`adb logcat -s ShelfPlayer`; the downmix step itself is confirmed, see 1.5.11):
  - track panel names: "English (Full)" style for titled tracks, sidecar subtitles unchanged
  - the downmix level: centre and surrounds at -3 dB, scaled so it cannot clip, so it is quieter than a passthrough track
  - a second 5.1 AAC title in the same run: no `audio fallback` line, `ch=2` in its starttrace
  - a title whose audio the TV can neither decode nor pass through: `no playable audio track … transcode`, not a silent film; a file with no audio stream still plays
  - any transcode: badges show the real resolution ("HD  Converted by server"); Up lists every audio language, a pick logs `transcode audio stream=…` and plays it from the same position; the Plex dashboard shows the old session ending at the pick and at Back
- **Eyeball 1.5.9 on the TV** (only the crash log and Home after a restart were checked):
  - fades: rows rising at power-on/wake, the title page's rise, the hero when focus moves across tiles (ModulateAlpha now: look for a progress bar or badge showing through its poster mid-fade, a hero line popping)
  - hero "x min left" right after leaving playback
  - Movies: pick A-Z, switch tabs and back, restart Shelf: still A-Z, grid position matches
  - Wi-Fi off for more than 15 s mid-film: "Can't reach the server… Press OK", OK resumes in Original quality (no transcode)
  - boot or wake with Wi-Fi late: Home refreshes by itself; two servers: the saved one unreachable, then back
  - Search with the server off: "Search failed", not "No results"
- **The 2026-12-05 22:43 crash of 1.5.8** (TV exit-info: APP CRASH during playback, 421 MB PSS) has no stack trace: cause unknown. 1.5.9 records the next one (Settings → Last Crash, `adb logcat -s Shelf`).
- **Release signing:** the public APK is signed with this machine's debug key; a real key means one uninstall/reinstall for every existing install.
- **Audio track switch:** once, a switch made ~1.5 s after a seek (English E-AC3 → Russian AC3) left the new track unstarted: the video ran on without sound, and switching back showed the spinner. A clean switch plays sound both ways (TV, 2026-12-04, AudioFlinger tracks active); watch for it after a seek.
- **Eyeball 1.5.5 on the TV:** the episode strip's feel (slide, scrim, card size, the progress bar rising with it); a switch from a card, then every key still responds; Artwork Dissolve with the sound gate; a season's first/last episode shows the other season's card ("S6 · E1 · Title"); subtitles with two lines in each layer (hidden, controls, strip); MediaPrevious on a remote that has it.
- **Eyeball 1.5.2-1.5.3 on the TV:** player track panel → Back (and after choosing a track): seek, Up and Back respond at once; hold OK on a show-page episode: D-pad moves through the menu, no "Go to Show", Back returns to the episode.
- **Eyeball 1.1–1.2 on the TV.** Checklist:
  - hold the D-pad on a row; switch tabs and press Down right away; go Home → Detail → Back (the title must not dim or move)
  - background trailer fade-in
  - playback: seek far into a 4K remux, next-episode auto-advance, HOME during a movie, end of a movie, scrubbing thumbnails
  - Movies tab: sort switch
  - launching an app (zoom from the tile); screensaver
- **Upstream behaviour changes from the 1.2.0 upgrade to check:**
  - Compose 1.13 click sounds on `clickable` (follows the TV's system sound setting; opt out with `SoundEffectOnInteraction(enabled = false)`)
  - Media3 stuck-player detection: an error after 10 s in READY with no progress
  - tv-material 1.1 card rendering (edges, text sharpness on focus)
  - the Search keyboard
- **Eyeball 1.5.0 on the TV:**
  - hold a direction across a Home row: no `preload start`
  - rest on a Recently Added movie, OK: page opens, `preload=hit:title` on Play with no second `preload start`; a Recently Added episode whose show page plays a different episode: the Home preload is replaced
  - leave Home for Settings/Search/a page that does not adopt, HOME, screensaver: `preload dropped`
  - browsing Home with preload on: no dropped frames, no network churn (the SoC is slow)
  - Play Transition reads Cut to Black on first launch after the upgrade; Artwork Dissolve still works when selected
- **Eyeball 1.4.1 on the TV:** a show page while Plex is unreachable (Mark Watched takes focus, `load failed` in `adb logcat -s Shelf`).
- **Still to check from 1.4.0** (preload hit and drop-on-leave are confirmed by the TV's log, see the 1.4.0 verification line):
  - Play from a show's page (only movie pages were measured), and `preload=miss` timings for comparison (Start Over, or Play from a Home row)
  - the page's background trailer is unaffected while a preload runs (no stutter, no audio glitch)
  - lingering minutes on the page, then Play: it still starts (a dropped idle connection must recover through the normal retry)
  - Settings → Playback → Preload on Title Page off: `preload=off`, behaviour as 1.3.1
  - a title page for a title that only transcodes: nothing is preloaded
- **Eyeball 1.3.1 on the TV:**
  - screensaver (or standby) over a paused movie, then wake: seek, play and Back must work at once; same with the track panel open; same on Detail and Home (a tile must be focused)
  - time to first picture on a 4K remux: `adb logcat -s ShelfPlayer | grep "start kind="`; compare `ready` and `firstFrame` with the old 4-5 s, and `prefetch=hit` when playing from Detail
  - dissolve: no visible early pop at the first frame on an HDR title (steady-frame wait is now at most 500 ms); watch for a re-stall at the 1 s start threshold on a slow link
  - the focus restore is not proven on the TV: if keys still die after a wake, `adb logcat | grep -i "no window has focus"` and check whether the window focus regain arrives at all
- **Eyeball 1.3.0 on the TV:**
  - Play from Up Next, Detail and a library grid: the artwork must be on screen at once (no black), with the title and a spinner after ~0.5 s, then dissolve into the film (since 1.5.5: once the sound plays); try an HDR/4K remux (the dissolve should wait out the HDR switch)
  - Play with the title's art not yet loaded (first launch, or straight from Search): black until the art arrives
  - Back and HOME while loading and mid-dissolve; a playback error (message over the artwork)
  - next-episode switch (auto and the Next Episode pill): artwork fades over the last frame, dissolves at the new first frame
  - Skip Intro/Credits pill (text over the white plate looks lighter mid-fade), buffering spinner
  - new rows/tiles fading in (pin an app, search results, a sort change in the library grid)
- **Known small gaps:**
  - A resume or an episode switch took ~2 s to picture and sound (the TV's passthrough audio starts with the tunneled video's first in-time frame): 1.6.0 starts at the keyframe before the saved position, see the 1.6.0 list for what to check.
  - `animateItem`'s fade-*out* (removed tiles, replaced search results) still renders into an offscreen buffer: Compose 1.13 gives no compositing control for it, and nothing else keeps a removed item on screen. Fade-ins are buffer-free.
  - The artwork cover is drawn as two plain draws (art, scrim), so mid-dissolve the scrim fades with the art instead of staying under it. Visible only for the 0.45 s of the dissolve.
  - The artwork is instant only when Backdrop already showed it (the cover reuses its decoded bitmap, last 3 kept). Otherwise it is loaded from Coil, and the screen is black until then.
  - Library-grid watched marks refresh lazily: the visible window is patched after a data change.
  - `restoreDisplayMode` runs when the player is disposed, not during the exit's black dip. This is a no-op on the target TV, which has a single display mode.

### Decided, not doing (2026-12-04)
- Coil 3 (new package and API, little gain here) and OkHttp 5 (Coil 2 is built against OkHttp 4).
- Migrating the deprecated APIs kept with suppressed warnings: `BringIntoViewSpec.scrollAnimationSpec` (ui/Scrolling.kt, still honoured by Compose 1.13), `LazyListPrefetchStrategy(nestedPrefetchItemCount)` (HomeScreen `rememberRow`), the `focusRestorer { … }` lambda (DetailScreen `focusRestorerLazy`), `BasicTextField(value, onValueChange)` (SearchScreen). Each replacement changes behaviour for no visible gain; revisit only if a Compose upgrade drops them.

## [1.11.1] - 2026-12-28

Delete with one question and nothing else to close; the free space is the one of now. Asked for after the first real delete on the TV.

### Changed
- **Delete asks one question and shows nothing else that has to be closed.** Its answers are Cancel, which has the focus, and Delete. Delete closes the card at once: a line on the film's page says that the film is being deleted, then the page becomes the one with Download. From the hold-OK menu the film's tile says "Deleting" until it goes. When the film could not be deleted, or that is not known yet, the reason is a line on its page until the page is left, and a notice anywhere else. All checks are as before.
- The line on a title's page that said "159 GB free" says whose space that is: "159 GB free on the server."
- That number is read again whenever such a page is opened or come back to, and once more a minute after a film was deleted. It could be old for ten minutes and longer.

### Fixed
- A notice waits until Shelf is in front again: what ended in standby or behind another app was said to nobody.
- A film that Plex had dropped by itself before Seerr's answer came made Shelf ask the server for it again and read Home anew twice for nothing. "No such title" is an answer now, on every title's page.
- The buttons stay where they are when a deleted film's page becomes the page with Download, unless that page has more to say (a film without a description in the library).

### Verification
- Built (R8), lint without errors, 416 unit tests.
- On the Android TV emulator (Android 14) against pretend servers: Cancel, Back and a double OK on Delete send nothing; each yes sends one DELETE for the named film, from its page, Up Next, the Watchlist row, the grid and Search, also when the page is left, with HOME, standby, a restart, or pressed again. Refused and not known, from the page and from a menu. The free space 159, then 233 GB about a minute after a delete.
- Read before the release by somebody who had not written it: no way to delete without a yes, and none to send two for one. Five small findings, all fixed and walked again: a deleted film's page came back after its trailer; a notice ran out in standby; an OK held down while the menu closed by itself pressed the next tile; the free space of a page that was open already was not read again; Home read anew for nothing while Plex still lists the film.
- On the TV (installed 2026-12-28, 16:15): Home comes up whole with the film's place kept, crash log empty. The question about a film from Up Next, against the real Seerr and Radarr, left with Back: nothing sent. "210 GB free on the server", which is what the server had. Search left scrolled down, HOME, Find a Movie: Speak has the focus and the keys work (this was dead in 1.10.1). A real Delete with this version was not done there.
- Commits: 69a298c to 6a94eeb.

## [1.11.0] - 2026-12-28

Delete a film from the TV and still know that it was watched; Search never opens dead; what a cold review of the whole found.

### Added
- **Delete a film from the TV.** The last entry of a film's hold-OK menu and the last button of its title page. Shelf asks Seerr about the film, then names it in the question and says whether it is watched; the first answer keeps it. Seerr tells Radarr to delete the file. The film is found by its TMDB number, never by its title. Films only, and only in a Plex server the account owns or a Jellyfin server the user administers. It needs Seerr with a default Radarr server and an account that may manage requests there; without them Shelf says what is missing and deletes nothing.
- **Watched stays without the file.** Before a watched film is deleted, Shelf makes sure the Plex account online says "watched" and sets the mark there if it is missing; when that is not confirmed, nothing is deleted. A title that is not in the library shows "Watched" on its page, and the tick on its tile in the Watchlist row and in Search, where the account's mark is known.
- A deleted film leaves every row, grid, search and saved Home at once and stays away while the library still lists it. After 3 minutes Shelf asks the library for its file, again and again until it answers, also after a restart: when there is one, the film is shown again. Another copy of the film is shown again by itself, the deleted one stays away.
- When Seerr gives no clear answer (none at all, or trouble with Radarr, which it gives up on after 10 s), the film stays on screen and Shelf says that it does not know yet. It looks again after 3 minutes and then says once whether the film was deleted, also when Shelf or the TV was restarted in between, even in the middle of the delete (it is on disk before Seerr is asked). Until then the film's page says so too and offers no Download. Shelf never sends a delete a second time by itself.
- A film that went that way can be downloaded again. Seerr keeps calling it available until its nightly job, and closes a request for it with nothing fetched: pressing Download sets Seerr's entry to "unknown" first (this needs the right to manage requests, as Delete does), then requests. When that fails, nothing is requested and the page says why. An entry with another Radarr number is a new download and is left alone.
- Nothing is deleted when what was asked about is not what would go: another Seerr or account connected since the question, a Seerr entry that names another title of the library, a watched mark that changed since the question.

### Fixed
- **A screen left scrolled down no longer opens dead.** In 1.10.1 Search (Find a Movie, the magnifier, the remote's Search key) that had been left below its first rows opened with its old results and no focus: every key but Back did nothing, each time, until Shelf restarted. A list or grid comes back at the scroll it was left at, so Speak was not there to take the focus. Search opened anew now starts at its top; one come back to is as it was left, as before. Settings, the Media Server list and Choose Apps go to their top the same way when the row or app left on is gone (an uninstalled app).
- The root's safety net also steps in when a screen on top has not taken the focus from Home's tile, instead of only when nothing has it.
- **The place in a film is not lost when Shelf restarts before the server is back.** Where a title was left, or that it was watched to its end, was kept in memory only while the server did not answer: after a restart of Shelf or the TV the old place came back. It is on disk now (`reports.json`), Home and the title page show it from the first picture, and the server is told when it answers. A film that was playing when Shelf was ended counts as left there. A report goes only to the server and user it was made for, a sign-out forgets it, and when the title was watched on another device since, that place stays.
- **Download when Seerr has no default server.** Seerr approves a request that names no server and then sends it nowhere when no Radarr (or Sonarr) is its "Default Server": the title stayed "Requested" for ever. Shelf now names the server when there is only one that fits, and says where to choose one when there are several (`requestServer`). Naming a server counts in Seerr only for an account that may manage requests or use advanced ones; for another account a default has to be set.
- A request that Seerr closes at once is not shown as "Requested" any more; the page says that nothing is downloaded.
- A title page that has nothing to show has Go Back and Try Again; it had nothing to select.
- A long message stays longer (4 s as before for a short one, up to 10 s), so it can be read to its end.
- "1 app on the home screen" and "1 second", not "1 apps" and "1 seconds".

### Verification
- Built (R8), lint without errors, 412 unit tests.
- On the Android TV emulator (Android 14) against pretend servers, before and after. Search, Settings and Choose Apps left scrolled down: dead before, then with a focus each time. The place in a film and in an episode over a restart with the server away (stopped, watched to its end, Shelf ended while it played): lost before, then on Home at once and told to the server once; a film also on Jellyfin; a newer place from another device stays. Everyday use after that: a film for a while, Mark as Watched, an episode to its end and the next one by itself, a plain delete, a plain download.
- Delete there: confirmed; refused for each reason (not in Seerr, no TMDB number, no file, no default Radarr server, 403, 404, 409, Seerr or the library away); not known, with a restart then and in the middle of it; the film's page in each state; then Download, up to Radarr taking the film. One DELETE for each yes, for the named film.
- Read before the merge by somebody who had not written it: no way to delete without a yes; ten findings, all fixed (the last of them, Shelf ended in the middle of a delete, after the cold review). Then a cold review of the whole by somebody who did not know what had changed: no crash, three faults, all where a server fails and Shelf is restarted or left with an old answer. They are fixed above.
- How Seerr answers (a failed delete leaves its entry as it was, a request for an available title fetches nothing, "unknown" frees it) was read in the program files of Seerr 3.5.2.
- On the TV (installed 2026-12-28, 13:16): Home comes up whole, crash log empty. **The first real delete, by the person who had asked for it:** `film delete: confirmed, watched=true`, against a real Plex, Seerr and Radarr; the file is gone. The marks of the Watchlist's titles do not come with the list there: all 5 were asked for one by one. **The first real Download:** requested on the TV, its percent on the tile, the file there after 36 minutes, then played. Not with a real Jellyfin yet.
- Unit tests only: a sign-out or another server while a delete is not known. Read only: the focus of the Media Server list.
- Commits: 69cbd87 (Search), aa04d95 to 00cdc2e (Delete), 1d7b550 to 9e92f08 (after the cold review).

## [1.10.1] - 2026-12-27

What a cold review of 1.10.0 found, walked by somebody who did not know what had changed.

### Fixed
- **After several episodes in a row, Back landed on another title.** Started from any card but the first, the refresh during play took that card away and the focus went to its neighbour: OK there would have started the wrong title. The focus now follows the show from episode to episode, by themselves, with Next or from the strip, also when Home's refresh comes late or fails; Up Next shows at once what Plex will send (`leftInUpNext`, `upNextAfterPlaying`, `focusAfterChange`).
- **Speak threw away words it had shown** when the speech service then ended with "no match", a timeout or no connection. They are searched, as after silence; only Stop, Back, an arrow or leaving drops them.
- **Remove and Add again on a title's page, then Back:** the focus was on the neighbour, not on the title that was back (`FocusMemory.returned`, for every list).
- **Home's hero could show a title that is not on Home**: after Search, after the Movies tab, after the last title of the Watchlist was removed. The grids did the same after Search.
- **Codes on screen** ("HTTP 403", "SocketTimeoutException", Seerr's "status code 502"): plain sentences now, the detail is in the log. "Last Crash" in Settings says when; OK writes the trace to the log as before.
- "Find a Movie" and the "+" of Choose Apps were black on dark grey while not focused.
- The line after the microphone question was only true after a refusal for good; now it is in both cases. The empty Watchlist no longer promises that OK listens.

### Verification
- Built (R8), lint without errors, 333 unit tests.
- On the Android TV emulator against pretended servers, before and after: the focus after the next episode 0 of 3, then 6 of 6; Next, a refresh that fails or comes 7 s late, from the show's page, left in the credits 3 of 3 each; the strip, three episodes in a row, from Search, HOME, a report sent late, the last episode once each. Remove and Add 0 of 3, then 6 of 6. The hero 0 of 3 in each of its three cases, then 6 of 6. Speak's errors 7, 6 and 2 after a word: searched.
- An independent reading of the change: nothing wrong with Plex; three rare cases in which Up Next is off for the seconds until the refresh (see `[Unreleased]`). The next episode, Remove and Add, the hero after Search and Speak's "no match" walked once more on the release's own debug build, crash log empty.
- On the TV (installed 2026-12-27, 21:12): Home comes up whole with Up Next in order and the film's place kept, no lock on the screen, crash log empty. None of the fixes was walked there. **Speak with a voice, by the person who had reported it (21:17):** the microphone allowed, `voice: ready` 0.7 s after `listening`, `results` with the end of speech, the microphone closed at once: the TV's own speech service answers Shelf. A film with sound: `passthrough=yes tunneling=yes`, first frame 1.8 s after OK.
- Jellyfin: unit tests only.

## [1.10.0] - 2026-12-27

Trailers from YouTube play inside Shelf, and searching by voice takes one press.

### Added
- **A title's YouTube trailer plays in Shelf**, full screen with sound, and one Back returns to the button it was opened with (before: the YouTube app, five Backs away). For titles that are not in the library, when Plex has no trailer and Seerr names one: YouTube's own embedded player in a WebView that lives only while the trailer is open (`ui/YoutubeTrailer.kt`). OK and Play/Pause pause, Left and Right move 10 s, at its end it closes. A video whose owner forbids embedding opens in the YouTube app as before; anything else that fails returns with a short message.
- A press on Trailer waits for Seerr's answer (up to 10 s, "Looking for the trailer of ...") instead of opening YouTube's search because it came too early, and asks again when Seerr did not answer before.

### Fixed
- **Speak opened a box that gave nothing back** (seen on the TV, twice in its log: Google's voice screen heard the words, had a final result, and stayed open with them). Shelf now listens itself, through the TV's default speech service (`ui/VoiceListener.kt`): the words show in the field as they are heard, the final ones are searched at once and the first result takes the focus. Stop, Back, an arrow, HOME and standby end the listening and bring the old words back. The first press asks for the microphone (`RECORD_AUDIO`, new). Another app's voice screen is opened only on a device without a speech service.
- **Old words had to be deleted before the next search.** Entering the field, or OK on it, now selects them all: the first letter typed or phrase spoken to the keyboard replaces them, one Delete clears them. Left and Right keep them and move the cursor.
- **The screensaver never came again after Shelf was left and come back to with a film open** (seen on the TV: a film paused for 26 minutes with the screen on, after a wake from the screensaver). As an app comes back, Android makes the window's "keep the screen on" of that moment permanent; Shelf now takes it off again (`onPostResume`). It held on Home too, until Shelf was restarted.

### Verification
- Built (R8), lint without errors, 324 unit tests (new: `SearchRulesTest`, `TrailerRulesTest`).
- An independent review of each half found six faults, all fixed: an earlier search took the focus from Stop while Speak listened again; a trailer's sound went on for the length of the screen's fade; a second press made elsewhere was lost while the first waited; Seerr was not asked again after a failure; the YouTube app could open over another one; music playing before hid an advertisement.
- On the Android TV emulator (Android 14, WebView 113) against pretended servers and with a public trailer: the trailer from the page and from the menu, pause, skips, double and held OK, its end, HOME, standby, another app in front, quick Backs while it loads, error 150, no network, the page's process killed, no WebView; sound gone 0.15 s after Back. Speak with a stand-in speech service: words, seven error codes, silence, Stop, Back, HOME, standby, the permission given, refused and refused for good; the field typed over, cleared and corrected with a real (`uinput`) D-pad. The screen's lock with a film playing, paused, left, and after another app in front, before the fix (stays) and after (goes).
- On the TV (installed 2026-12-27, 19:09): starts in 0.8 s, Home comes up as it was, crash log empty, the screen is no longer kept on. Then in silent mode (19:19 to 19:38), crash log empty:
  - Search with the TV's own keyboard: one letter replaces the selected words, one Delete clears them, OK brings the keyboard back. The microphone question comes on the first Speak ("While using the app" is its top button; Back counts as a No on Android 12). Speak with a voice is not tried there.
  - the screensaver came by itself after 10 minutes over a paused film; after the wake no `SCREEN_BRIGHT_WAKE_LOCK 'WindowManager'`, playing (held), paused and on Home neither.
  - a YouTube trailer four times (AV1 on the TV's own decoder, `OMX.MTK.VIDEO.DECODER.AV1`, started 4.0 s after OK the first time, 2.8 and 2.7 s later), once with its sound and the TV muted: one audio track, none after Back; the focus back on Trailer each time, the decoder let go with Back.
- On top of 1.9.1 (fba39e0): `voice-search` (c389c72, 9a534af), `trailer-in-shelf` (8d9270c).

## [1.9.1] - 2026-12-27

Five faults a scan of the whole code found; nothing new is asked of the servers, no setting was added.

### Fixed
- **A held Up in Movies and TV Shows jumped to the last column** (seen on the TV: from column 3 to column 7). The key outran the scroll: of a row that is not laid out yet the grid builds one tile at a time, the last one first, and the focus took it. A held key's repeats now wait for the row (`keepsColumn`, `gridWaitsFor`); single presses are not held back.
- **The remote's Play did nothing outside the player.** On a tile it now plays the film or episode, or opens a show's page (and that of a title not in the library); on a title page it does what Play does, on an episode card it plays that episode. A second press within 0.7 s counts for nothing. While another app plays sound (Spotify), Play/Pause stays that app's key, with a muted trailer behind the screen too.
- **A held Back left the film from any layer**: its repeats went through the controls and out. It is one Back now.
- **Player set to "Plex app" with that app not installed: Play did nothing.** Shelf plays the title itself, and Settings says "Plex app - not installed on this TV, so Shelf plays".
- **Posters in the grids came late on a slower connection**: those of the next two rows were loaded one after the other, and OkHttp allowed 5 requests to a server at once. Now 7 at a time (a row), 16 to a server, and a row that is passed is no longer loaded.

### Verification
- Built (R8), lint without errors, 309 unit tests (new: `gridWaitsFor`). An independent review of the diff found two gaps in the Play key while music plays (over a muted trailer; on a page that failed to load), both fixed.
- On the Android TV emulator against a pretended Plex server: Play once, held, and twice (210 to 620 ms apart) on a film, on a show, a title page, an episode card, a Watchlist title, an app tile, the tab bar and an open menu; with another program's sound, with and without a trailer behind; Back held in five states of the player; "Plex app" chosen without that app. A walk down a grid, how long a poster on screen stays blank: with a 90 ms round trip median 126 -> 1 ms, 90th percentile 219 -> 12 ms; with 10 ms about as before.
- **On the TV (installed, release build 1.9.1, 2026-12-27, silent: `debug.shelf.noaudio=1`), crash log empty:** start `Displayed +788ms`; Up held 0.6 and 0.78 s from columns 3 and 5 of Movies stays in its column; Play on Up Next: the film's first picture after 0.6 s, 7 starts of 7; Back held with the controls up hides them and the film goes on. Frames as with 1.9.0, measured the same way (`dumpsys gfxinfo`, median / 95th percentile): Home down and up 20/21 ms, sideways 21/36, the TV Shows grid 17/19. Right after an install they are higher for a minute (32-34 ms).
- User data after the tests: the saved position of the film used is 2 s earlier than before.
- **Not on the TV:** the real remote's Play and a held Back with it; anything with sound; Play/Pause while Spotify plays; Play on a page or an episode card.
- One commit, on top of 1.9.0 (59d0299).

## [1.9.0] - 2026-12-25

A review of the whole experience: three cold readings of the code (player, screens, state), measurements and a walk on the TV, then a cold review of the merged result on the emulator. What they proved is fixed here. Nothing new is asked of the servers; no setting was added.

### Fixed: focus and screens
- **Show page: Right to a season not opened yet, then Down at once, left nothing focused**; every arrow key was dead and only Back worked (reproduced on the TV). A list that changes under the focus now hands it on (`KeepFocus`, `focusAfterChange`): seasons, a page's buttons, every Home row, the grids, search results.
- **Show page: after the episodes the title stayed cut off at the top** (reproduced on the TV). Focus on the buttons brings the header back into view; a scrolled page that is left takes its title with it.
- Down into a season's episodes lands on the episode Play names, not on the card under the pill; a page opened anew starts on Play, on the season with the next episode (found on the TV: it entered the season visited last time).
- **A pass along the tab bar to Search or Settings no longer opens Movies and TV Shows on the way**: a tab opens after 0.9 s on its pill, or at once on OK or Down. Back from Settings returns to the tab the pass began from.
- **Back goes to the top first** on a Home or a grid that is scrolled down; the next Back does what Back did.
- After Mark as Watched the focus no longer jumps to the row's first tile a second later (`refocusAfterRefresh` is gone): it moves only when its tile has left, then to the neighbour. A title watched to its end hands the focus to the first Up Next card, where the show's next episode comes.
- A title page's Play is there from the first frame (a show's had no button until its data came, and keys went to the hidden Home); the second half of a double OK on a poster no longer starts the film.
- **Marking a whole show or season asks first** ("Mark all 72 episodes as watched?", Cancel first), from the page and the hold-OK menu.
- The title's logo is there in a page's first frame when Home already showed it (the text title flashed over it); its fade no longer recomposes per frame.
- New titles at the front of Up Next or Recently Added no longer arrive off the left edge of a row that rests at its start.
- Search: the keyboard's Search key hides the keyboard and lands on the first result.
- An app tile's move mode ends when the tile loses the focus (HOME left it wiggling).

### Fixed: player
- **Skip Intro could land before the intro's end and loop**; the step back after a long pause could land ahead. A skip takes a keyframe from 1 s before to 4 s after its target, else the exact place; its pill does not return. `SeekMode` in `ui/PlayerRules.kt`.
- **The Next Episode countdown ran on while paused or in standby** and started the next episode. It counts only while the film plays on screen. Nothing starts from a paused player, on a wake, or after a fallback (they forced play).
- **Credits**: every credits marker is used, with its end. Skip Credits goes to the marker's end when film follows it (a scene after the credits was skipped). The countdown runs only in final credits with nothing after them. **An episode without a credits marker is no longer cut about 20 s before its end**: "Next Episode" is offered in its last 30 s and the switch comes at the end of the file. After Back on the pill the end still goes to the next episode.
- **Pause means pause while loading**: OK and Play/Pause went by "is it moving now" and started a buffering film instead of pausing it. A held OK counts once.
- Keys pressed while the player leaves do nothing (OK restarted the sound under Home's fade).
- **The subtitle track picked comes back**, not just its language (`SubtitlePick` beside `AudioPick`); the saved audio pick no longer trusts a stream id alone (on Jellyfin the id is the place in the file).
- A title left in its final credits is not brought to the front of Up Next for a second; on Jellyfin it is marked watched, so the show's next episode comes.
- Errors: a message of a failed load no longer stays over the next episode; OK tries a failed load again; direct play tells a refused file (401, 403, 404) at once instead of "Can't reach the server" after half a minute (`ParallelHttpDataSource` now throws the status); no error-code names on screen.
- An episode switch keeps the next episode's prefetched metadata (`reportStopped` cleared all of it first).
- **Hold-to-seek is driven by time, not by key repeats**: it starts at 60 s of film a second and reaches max(120, length / 20) after 3 s; it stops 30 s before the end. It was 200 to 2400 s a second: a 2-hour film in about 4 s. A tap stays 10 s. To be judged with the remote: `scrubSpeed`.
- Sidecar subtitles are listed while the server converts the sound.

### Added
- **"Ends at 02:26"** beside the remaining time.
- **"Still watching?"** after 3 episodes that started by themselves with no key pressed: the film waits at its end; OK goes on, Back leaves.
- **Home says when the server does not answer**, after 5 s: "Up Next - Plex is not answering. Showing what was here at 21:40." Settings, Account says the same. "Nothing in progress" only once Home was really read.

### Fixed: state
- **One failed library read removed its Home row and saved the loss** for the next start. A part that fails keeps what was shown, such a reading is not saved and is asked for again (`ui/HomeRules.kt`). Jellyfin's Next Up and Plex's hub the same.
- **A grid or a title page that failed to load loads again by itself** when the server answers (it stayed on its error until the tab was left); a library of which only the first pages came says "The rest did not load" instead of passing for the whole.
- After any failed refresh Home is asked for again (4 s, 8 s ... a minute), only while Shelf is in use; a 503 or 401 was never retried. Wi-Fi coming up between two tries is used at once, at the saved address first.
- "None" (no logo, no score, no trailer) is asked again after a day; a failed lookup is not kept as "none". Trailer addresses are dropped with the server they belong to.
- Another Plex server standing in: the rows and caches of the first are cleared, and its Home is never saved as the own server's.
- Plex's live updates: one refresh when the socket opens again, a deletion counts, a running refresh is no longer cancelled by each event.
- App pins survive an app that is updating or an input that is not listed at that moment; the pinned apps are on screen at a cold start before the other packages are read.
- **Screensaver**: clock and title move at every slide and are dimmer (they stood on the same pixels of an OLED for hours); a picture that fails to load no longer cuts the screen to black.
- The spotlight of a grid title is no longer replaced by an Up Next title at every refresh.

### Fixed after the cold review of the merged result
- **A film whose sound the server converts (TrueHD) fell to a full re-encode for its whole length** when the decision request got no answer once (a wake with the network 3 s late, a seek during an outage). No answer (IOException, timeout, 5xx, 408, 429) is asked again and ends in an error with OK; only a real refusal starts a fallback (`requestFailure`). An audio or subtitle choice that did not reach Plex is sent again.
- **The last position was sent once and lost if that failed**; a seek while paused was never reported. The newest report of a title that got no answer is kept and sent when the server answers again (`ui/PlaybackReports.kt`; in memory only), and Play in between starts from it.
- One failed season read at an episode's start meant no Next Episode until its end, and the player then left for Home. "Failed" is kept apart from "none" and asked again (server back, Next, Down, the last stretch, the end of the file).
- Picking a subtitle while the server converts the sound could select another audio track of that language on Plex (a commentary), for other Plex apps too: a pick now saves only its own kind.
- A player error stayed when the server was back, and over a film that a seek had started again. Every start of a stream ends it, one try comes by itself when the server answers, and the text stands on a dark plate.
- Pause pressed while the first title loads is honoured. "Play from Beginning", then Next, then Previous no longer starts the first episode at zero again.
- **A quick double Back lost the place** (my "Back goes to the top first" made it): on the place come back to, a second Back within 0.7 s does nothing; with a further screen to close only a bounce under 0.3 s is dropped.
- **A quick double OK on "Choose Apps" removed an app**; on "Connect Plex" it pressed "Skip for Now". Every screen opened or closed by a press ignores the second half (`strayOk`).
- **With nothing in Up Next, what Home says was scrolled out of sight** (server away, signed out, "Could not reach Plex" with its Retry): the line stays in view and its button has the focus. This closes the open item "Home with the server away and nothing saved".
- Search keeps its results when a repeat of the same words fails, and asks again when the server is back or on the Search key.
- A show page says "Plex did not answer" when that is why a season is empty or Play has nothing.
- **Sign Out asks first** (Cancel first), for both servers.
- Down from the Movies or TV Shows pill lands on the active sort, not on another one.

### Verification
- Built (R8), lint without errors, 308 unit tests (the new rules as pure functions: `PlayerRules`, `PlaybackReports`, `HomeRules`, `FocusRules`, `SubtitlePick`, `AppPins`; some against a pretended server on 127.0.0.1).
- On the Android TV emulator against pretended Plex servers, by the engineers (before and after each focus fix) and by a cold review of the merged result (its 14 proved faults: 13 fixed above and repeated there by the engineer, or unit tested; see Open items for the one left).
- **On the TV (installed, release build 1.9.0, 2026-12-25, silent: `debug.shelf.noaudio=1`), crash log empty:** cold start `Displayed +817ms` with the apps in the first frame; Dune from Up Next: `start kind=play ... ready=384 preload=hit:home`, pause, taps forward and back, "Ends at", standby and wake (paused at the same place), a seek while paused saved, keys during the exit do nothing; Rick and Morty S5E9 (no markers on this server): "Next Episode" with no countdown in the last 30 s, a paused end starts nothing, left at 94 percent: Home comes back on the next episode's card, first and focused; show page: Down lands on the next episode, Up brings the title back, Right then Down at once keeps the focus, opened again it enters the season with the next episode; the tab bar pass to Settings and Back; Back to the top; a double Back from a page keeps the tile; a double OK on Choose Apps unpins nothing; the screensaver's texts move between slides.
- User data after the tests: S5E9 was marked unwatched again from its menu (Up Next is in its first order); Dune's saved position is 2 s earlier than before.
- **Not on the TV:** anything with sound (tunneling, passthrough, the sound gate); hold-to-seek with the real remote; Skip Intro and a credits countdown (no title with markers was at hand); "Still watching?"; the subtitle pick coming back; the server away, late Wi-Fi, a 503, a late report; Sign Out's question (never pressed on the real account); Jellyfin at run time; Search.
- Commits f997db3 to the release commit, on top of 1.8.0.

## [1.8.0] - 2026-12-24

The Plex Watchlist on Home: see on the TV what was saved on the phone, watch the trailers with sound, ask Seerr for the ones worth having, remove the rest. The list belongs to the Plex account, so it is the same with Plex or Jellyfin as the server.

### Added
- **Watchlist row** on Home, after Apps (Settings, Watchlist, Watchlist on Home): every movie and show of the account's Plex Watchlist, newest added first, read again every minute while Home is open and at once on wake, resume and HOME (`If-None-Match`, so an unchanged list costs one small answer). Kept in `watchlist.json`, so it is there on the first frame and while plex.tv is away; a failed read never empties it. Marks: "Ready" (in the library, not started), "In 4 s", "Requested", "42%". Its last tile, "Find a Movie", opens Search.
- **A page for titles the library does not have**: Trailer, Download, Add to / Remove from Watchlist, and one line that says what happens. A title of the list that is in the library opens the library's page, which has Trailer and Remove from Watchlist as long as the title is not started. Hold OK offers the same on the poster; Add to Watchlist is in the menu of a Plex library's titles too.
- **Trailers with sound**, full screen, from the muted one's own player (no second decoder): OK pauses, Left and Right go along the list and Home's row goes with them, Back or the trailer's end returns to the title. When Plex has none, the button opens the one Seerr names, or a search, in the YouTube app.
- **Download through Seerr** (`seerr/`): found by itself on the media server's machine (port 5055) or typed once under Settings, Watchlist, Downloads. The first Download signs in there with the Plex account; before that press nothing but Seerr's public status is asked. 5 seconds to undo; then Requested, the percent and time left, Downloaded, and Play once the server lists it. Shows ask which season. Seerr's own words when it refuses (quota, permission). Quality is Seerr's default profile, shown with the free space.
- **What the library has is never offered for Download**: it is asked when a page opens, again while the 5 seconds run, and every 5 minutes for the marks on Home; a library that does not answer is not "not in the library".
- **Auto-Request guard**: with Seerr's Auto-Request on, everything put on the list downloads by itself. It is read again at every add; Shelf says so and turns it off from Settings (only its two fields change).
- **Search finds what the library lacks**: "In Your Library" and "Not in Your Library", with the year under each result and a mark on titles already on the list. It opens on Speak, after Speak the first result has the focus, and Down from the field goes to it.
- Debug builds: `--es debug_cloud http://<host>:<port>` replaces plex.tv's online services (AGENTS.md).

### Changed and fixed
- **The tab bar takes focus on the tab that is open.** It went to the tab last focused, and a tab opens by taking focus: after passing over TV Shows on the way to Settings, a tile that left Home under the focus (Remove from Up Next too) switched to TV Shows.
- **A quick double OK counts once** where the second press would do harm: it opened a page twice (Back then needed two presses), marked a title watched and unwatched, and after a menu entry it pressed the tile behind the menu (an Up Next card started to play). A hold still opens the menu.
- **Closing the hold-OK menu no longer moves the page.** Focus went to a poster of the row above for a moment, so Home scrolled there and back, sometimes not all the way.
- Right at the end of a short row stays there; it jumped to the Search icon.
- A Mark as Watched or Remove from Up Next the server refuses is said; it was silent.
- A trailer lookup that failed is asked again; it hid the title's trailer until Shelf restarted. A trailer still being looked up when the TV goes to sleep does not start.
- **Speak** starts the TV's voice input directly; with two apps that answer it and no default, Android would show its chooser.
- Signing in to Plex again beside a running server (Settings, Watchlist, when plex.tv refuses the old sign-in) leaves the server as it is.

### Verification
- Built (R8), lint without errors, 184 unit tests (the list and its pending changes, every download state, seasons, sign-in and sign-out, search headings, addresses, the requests' bodies), some against a pretended plex.tv, Plex server and Seerr.
- Walked on an Android TV emulator against pretended servers, on Plex and on Jellyfin, by the builder and by an independent review; what both found is fixed and each case was repeated there, where it matters with the network's answers up to 1.5 s late. The main path and the last corrected cases also with an R8 build.
- Installed on the TV over 1.7.0 and walked over adb in silent mode (`debug.shelf.noaudio=1`), no crash: the real Watchlist in 0.8 s, then `unchanged`; Seerr found with no sign-in; a title's page; two trailers full screen, Left, Back to the page and to the right poster; the hold-OK menu, the page still while it closes; Speak opens Google's voice input with no chooser; a typed search; 1 janky frame of 267 along the Watchlist row, as in the other rows.
- **Not yet on the TV: sound, Download with the real Seerr, Add and Remove on the real list**: see Open items. Commits 44507d4 to a1c7da7.

## [1.7.0] - 2026-12-22

Jellyfin as a second media server: Shelf shows a Plex or a Jellyfin library, chosen at first launch or in Settings → Media Server. An install signed in to Plex stays on Plex.

### Added: Jellyfin, stage 1
- **A media server abstraction** (`server/MediaClient.kt`): Home, pages, search, art, direct play and playback reports go through the server's client. PlexClient is one (unchanged requests); Plex-only parts (plex.tv sign-in, direct stream, HLS transcode, notification socket, online trailers) stay on it. Jellyfin items map into the existing models with every id namespaced `jf:` (Prefs `tracks_`/`audio_pick_` keys, focus memory, logo/IMDb caches); Jellyfin has its own `home-jellyfin.json`, Plex keeps `home.json`.
- **Jellyfin** (`jellyfin/`, OkHttp + kotlinx-serialization, endpoints checked against the 12.4 server's OpenAPI): sign-in by address (`http://` and `:8096` added when only a host is typed) with Quick Connect, or user name and password; Home (Continue Watching = `/UserItems/Resume` + `/Shows/NextUp`, Recently Added per library, Movies/TV grids with the three sorts), pages with seasons and episodes, search, art and logos, mark watched/unwatched; direct play of the original file (`/Videos/<id>/stream?static=true`, read with the parallel reader like Plex's parts), preload, the Dolby Vision surface wait, sidecar subtitles for external text files, the file's own tracks; reports to `/Sessions/Playing`, `/Playing/Progress`, `/Playing/Stopped`; resume from the user's saved position. No server conversion yet (`converts = false`): no direct stream, transcode, trickplay or skip intro; a track the TV cannot play is not offered, a refused one falls back to a track it plays, else the title stops with "This title needs the server to convert it…".
- **Server choice and LAN discovery** (`server/Discovery.kt`): first run (no server chosen, no Plex sign-in) opens Media Server: a TCP probe of 8096/32400 on the TV's /24 (300 ms, 64 at a time) with `/System/Info/Public` and `/identity`, plus Jellyfin's UDP broadcast and Plex GDM, deduped by server id. One server found: its sign-in opens by itself; several: the user picks; none: address or plex.tv. Settings → Media Server switches at any time; both sign-ins are kept. An install signed in to Plex stays on Plex (only the new Media Server row in Settings shows).
- Debug builds: `adb shell am start -n dev.shelf.tv/.MainActivity --es debug_jellyfin http://<host>:8096 --es debug_token <token or API key> [--es debug_user <userId>]`.
- Verification: built, lint clean, unit tests (Jellyfin mapping, URLs, ticks, auth header, addresses, sorts, id namespacing, report body, discovery parsing/dedupe/choice rule, parallel-reader URL rule). Against the live server from the Mac: sign-in with an API key, sections, Continue Watching, Recently Added, grids, Dune's page and streams, seasons and episodes of two shows, search. On the TV (installed, release build, 2026-12-21): Jellyfin Home, title page, TV Shows grid; Dune direct play `vdec=OMX.dolby.vision.dvhe.stn.decoder`, `signalType=3`, `preload=hit:title`, `surfaceSets=1`, AC3 5.1 passthrough; the server's `/Sessions` showed Shelf in DirectPlay, then nothing after Back (stopped reported); a full LAN scan took 2427-2456 ms and found both servers; Settings → Media Server → Plex switched back to the Plex server (Account Connected); crash log empty.

### Added: Jellyfin, stage 2
- **Jellyfin direct stream** (`JellyfinClient.directStream`, `jellyfinDirectStreamParams`): audio the TV cannot play (TrueHD, multichannel AAC and the rest the direct-play steps hand on) plays as `/Videos/<id>/stream.mkv?Static=false&VideoCodec=<the file's own>&AllowVideoStreamCopy=true&AudioCodec=eac3&AllowAudioStreamCopy=false&AudioBitrate=1536000&MaxAudioChannels=6&AudioStreamIndex=<n>&StartTimeTicks=<whole seconds>`: the video copied (Dolby Vision RPU and enhancement layer kept, checked from the Mac: config 7.6, 200/200 frames with RPU NALs), E-AC3 5.1 (ffmpeg's encoder has no 7.1). The Plex state machine runs it unchanged: `MediaClient.converts` is now the direct stream on both servers, `transcodes` the HLS transcode (Plex only), and `directStream()` returns a `DirectStreamPlan` (URL, logged request, Plex's decision and refusal, subtitle carried, timestamps). A fresh session per seek, the old one stopped and awaited first (`DELETE /Videos/ActiveEncodings?DeviceId&PlaySessionId`, Authorization header), the 4xx/no-retry-loop rules and the saved TrueHD pick work as on Plex; a paused stream is pinged (`/Sessions/Playing/Ping`). An embedded subtitle is muxed in (`SubtitleMethod=Embed&SubtitleStreamIndex=<n>`; subrip checked from the Mac), else `SubtitleMethod=Drop` and the sidecar files. The track panel offers the unplayable tracks again, marked "converted, 5.1" (a 7.1 track) or "converted". With no HLS transcode, a direct stream that fails ends as before: a track the TV plays, else "This title needs a conversion the server can't make for Shelf."
- **7.1 from Plex** (Settings → Playback, shown with both servers signed in; `Prefs.surroundFromPlex`; **opt-in, off by default since the stage 2 review**, see below): a Jellyfin title's track above 5.1 that needs converting plays from Plex's direct stream of the same title (E-AC3 7.1), when Plex has it. Looked up once per title at the player's start (`ShelfViewModel.plexTwin`): the Plex server (the saved one, else plex.tv's first), a Plex search by title, then the candidates' `includeGuids=1` ids against Jellyfin's ProviderIds (imdb/tmdb/tvdb; `server/CrossServer.kt`); an episode by its show the same way, then season and episode number. The track is mapped by language, codec and channels (never by id); no timeline or watched state goes to Plex, progress stays on Jellyfin (the part's stream choice: see the stage 2 review). The session is stopped and pinged on Plex. Plex refusing or failing it: Jellyfin's 5.1 conversion for the rest of the title (`direct stream from plex … jellyfin's conversion`).
- **Trickplay scrub thumbnails**: the item's `Trickplay` (the width nearest 320) as `PlexPart.tiles`; `ScrubThumbs` is the scrubber's source for both servers (Plex's BIF implements it); a sheet `/Videos/<id>/Trickplay/<width>/<n>.jpg` is fetched once (three kept) and only the thumbnail's region decoded (`BitmapRegionDecoder`). 219 of 227 movies and episodes on the server have trickplay (Dune: 995 at 10 s).
- **Skip Intro / Skip Credits** from media segments: `/MediaSegments/<id>?includeSegmentTypes=Intro&includeSegmentTypes=Outro` beside the item; the first Intro and Outro become the player's existing intro/credits markers (Plex's already came with `includeMarkers=1`). Dune has an Outro only, Rick and Morty S8E9 both.

### Changed and fixed (stage 2 review)
- **Jellyfin plays only from Jellyfin by default**: "7.1 from Plex" is opt-in (off). Its key is new (`jf_plex_surround_opt_in`), so nothing the stage 2 build stored turns it on. On the TV with stage 2, a TrueHD pick on Jellyfin's Dune went to Plex (ch=8, Dolby Vision decoder, signalType=3) while the badge only said "Audio converted by server".
- **What plays is named, on both servers**: the badge after the quality badges reads "Direct play", "Audio converted by Plex, E-AC3 7.1" / "Audio converted by Jellyfin, E-AC3 5.1" (the codec and channels of the audio really arriving), or "Converted by Plex" (HLS); a converted video badge names Dolby Vision when the stream kept it. A converted track's row says who converts it and to what ("Plex, E-AC3 7.1", "Jellyfin, E-AC3 5.1"; the one streaming: what arrives). The stats line starts with the server sending the stream and the mode ("Jellyfin direct play", "Plex direct stream").
- 7.1 from Plex (when on):
  - **No race at the start**: the lookup starts with the title page (and the next episode's countdown); a direct stream that starts while it runs (a saved TrueHD pick, a start language with no playable track, refused multichannel PCM) waits for it, 3 s at most. Past that, Jellyfin's 5.1 for the whole title (`plex twin key=…: not found in 3000ms`): no change of server mid-title.
  - **Nothing left changed on Plex**: the track is asked for by id (`audioStreamID`); only when Plex's decision names another stream is the matching one selected on the part (read fresh first), and the user's choice is put back once the session plays (`plex streams part=… put back …`), on leaving and in the background. Selections and restores are serialized; a restore waits while a new session is being asked for.
  - **The right copy**: of the Plex title's copies, the one as long as Jellyfin's file (±5 s; then the same size class and Dolby Vision) is streamed (`mediaIndex`); none that long: no twin (`plex twin key=…: … has no copy of …ms`).
  - **The subtitle comes first**: an embedded subtitle with no match on Plex, or one Plex would burn in, plays from Jellyfin's 5.1 with the subtitle (`direct stream from plex not used … subtitle stream=… has no match there`).
- Sign-out on a 401 (Plex or Jellyfin) clears the trailer URLs, the Plex stand-in, the twins (a lookup in flight is cancelled) and the prefetched metadata, as Settings → Sign Out does.
- No raw exception message on screen or in the logs where it could quote an answer: library grids ("Couldn't load library: HTTP 500"), `request`, `refresh`, `connect`, `link` (plex.tv's resources and PIN answers carry tokens), episode scores, the direct stream ping, Plex's failed decision, recently added: `safeError` (the HTTP status or the exception's kind). Plex's HTTP error text (`PlexHttpException`) never had the query (token) in it.
- LAN discovery: a host where one server answered is probed again on the other's port (1.5 s connect); the UDP questions (Jellyfin, GDM) go out twice, 0.5 s apart; Search Again cancels the running scan and waits for it to end before its own.
- Trickplay: a sheet is downloaded once even while scrubbing cancels the thumbnail's request at every step (the download is no longer the request's: it started over and never arrived); a sheet pushed out of the three kept is recycled.
- Jellyfin's direct stream logs `direct stream video differs` when the video arriving is not the file's codec, or lost Dolby Vision (Jellyfin has no decision to read).
- Verification: built (R8), lint clean, 125 unit tests (twin copy by length, part selection change and restore, re-probe targets, the badges and row notes, Dolby Vision badge, copied-video check, `mediaIndex`, opt-in default). Nothing of it has run on the TV yet.

### Changed and fixed (dual backend review, 2026-12-22)
- **Jellyfin sign-in screen** (was never on the TV; it was signed in through the debug hook):
  - It had no focus when it opened from the Media Server list (the list was replaced without entering the new screen for focus: `replaceTop`), and none after each step (address → code → password), where the focused field had gone.
  - A focused text field brings up the TV's keyboard, which takes the lower half: the screen is laid out from the top, as Search is, so the fields and buttons stay visible. With Quick Connect on, the code stands alone with a "Sign In with a Password" button (a user-name field with focus put the keyboard over the code); "Use Quick Connect" leads back. "Connecting…" has a Cancel.
  - Next on the keyboard moves from the user name to the password (it did nothing).
  - Up and Down leave a text field for keys from a virtual device too (Search's field as well): Compose only moves focus out of a field for a real D-pad, which is why adb's key presses "moved nothing" once Search's field had focus. An adb artefact, not a fault of the remote.
- **Media Server list**: once the scan ends, focus goes to the first server found (it stayed on "Jellyfin: enter the server's address") unless a key was pressed meanwhile. A Jellyfin server found at another address than the saved sign-in's (a new DHCP lease) opens its sign-in there when the saved address no longer answers as that server; before, picking it connected to the dead address for ever. A token still only goes to the address it was issued for.
- First run left without a choice: Home's button reads "Choose a Server" and opens the list, not the plex.tv link.
- **The token in Jellyfin URLs is `ApiKey`**, not `api_key`: the server here (12.4, legacy authorization off, its default) answers `api_key` with 401 wherever it asks for a sign-in (`/Users/<id>`, trickplay; checked from the Mac). Direct play and `stream.mkv` played only because those routes ask for none. The direct stream's request is now the signed-in device's, so the server ties its conversion to Shelf's session.
- **Playback reports during Jellyfin's direct stream** say `PlayMethod=Transcode` in the stream's own `PlaySessionId` (were DirectPlay in another session). On the TV: the dashboard's session showed `Transcode`, video direct, audio eac3 6 ch, `AudioCodecNotSupported`.
- **A Jellyfin direct stream that fails mid-title** (a decoder or parse error, a refused start that is no 4xx, audio the TV will not take) goes back to direct play with the best track the TV plays in the same language (`no server conversion …: the direct stream failed, direct play with audio stream=…`); it ended the title with "This title needs a conversion the server can't make for Shelf" although the AC3 track was there. Plex is unchanged (its HLS transcode).
- 7.1 from Plex (opt-in): when Plex converts another audio stream than the one asked for even after it was selected on the part (a server that honours neither `audioStreamID` nor `mediaIndex`), the title plays Jellyfin's 5.1 of the right track instead of Plex's 7.1 of a wrong one.
- The track panel's rows take two lines: "English (Original) · Dolby TrueHD · 7.1 · Jellyfin, E-AC3 5.1" was cut after "Dolby TrueHD…", hiding who converts what.
- `debug.shelf.noaudio=1` (AGENTS.md): every player without an audio track, for tests on a TV that must stay silent.
- Checked and left as it is: episodes of virtual seasons (all 10 shows on the server, 26 seasons, 20 of them virtual: `/Items?parentId=<season>` returns the same episodes as `/Shows/<id>/Episodes?seasonId=`); a paused `stream.mkv` reader (120 s without reading or a ping: the connection stayed open and went on).
- Verification: built (R8), lint clean, 129 unit tests (sign-in steps, the report body, same address, `ApiKey` URLs). Installed on the TV 2026-12-22, **silently** (`debug.shelf.noaudio=1`, so no audio output, and without it no tunneling): Media Server list (2 servers in 2555 ms), the sign-in screen's address, Quick Connect code and password steps with the keyboard (screenshots; the fields stay above the keyboard; adb Down left the field); Dune Part Two on Jellyfin: direct play `vdec=OMX.dolby.vision.dvhe.stn.decoder`, `onReceiveHdrSignal signalType=3`, `preload=hit:home`, trickplay `count=995`; the TrueHD pick: `direct stream params … AudioStreamIndex=4 … ApiKey=redacted`, `direct stream start … on=Jellyfin`, the Dolby Vision decoder for Jellyfin's MKV (`video/dolby-vision dvhe.07.06`, no `direct stream video differs`); a seek: new session, the old one stopped; the AC3 pick back to direct play; Back: stopped reported, no session left. Dune Part Two's saved position, play count and last-played date were put back afterwards. **Not checked:** anything about the sound (passthrough, the "E-AC3 5.1" in the badge, which needs the audio format), tunneled playback, Quick Connect's approval and a password sign-in (the sign-in was not completed), the moved-server pick, the stream-failure fallback (not provoked).

### Fixed (stage 1 audit)
- The Jellyfin address typed or picked before signing in is kept apart from the sign-in (`jf_address` beside `jf_url`): a token is only ever sent to the address it was issued for, so a pick of another server no longer sends the old token there and signs out on its 401.
- Home's status strip and empty grids, and Search, name the server shown ("Connecting to Jellyfin…", "Connect Jellyfin" opens the Jellyfin sign-in) instead of Plex.
- LAN discovery keeps the address the TCP probe reached over the one a Jellyfin UDP reply names (`FoundServer.reached`); probes have a 3 s call timeout and read at most 64 KB.
- "Remove from Up Next" is not offered for a Jellyfin Next Up entry (no saved position to clear, Jellyfin has no hide).
- Sign-out and a server switch clear the trailer URLs (they carry the token), the Plex stand-in server and its title matches, and drop the preload.
- No raw exception message in logs or on screen in the Jellyfin paths (`safeError`: an HTTP status or the exception's kind; a decoder's message quotes the JSON it read, which can be a sign-in answer).
- Verification: built (R8), lint clean (0 errors), 116 unit tests (direct stream parameters, tile math, segment markers, provider ids, cross-server matching and track mapping, safe errors, the address/token separation, discovery dedupe, the direct stream request path). From the Mac against the server: the stream.mkv parameters (200, video/x-matroska, HEVC + E-AC3 6 ch, timestamps from 0), `SubtitleMethod=Embed` with subrip, the stop (204), Dune's trickplay and segments. On the TV (installed, release build, 2026-12-21): Settings → Media Server → Jellyfin switched, Jellyfin Home and Search ("Search everything on your Jellyfin server."), back to Plex; crash log empty. **No playback was run on the TV**: the adb key presses did not move focus out of Search once its keyboard had been up (see Open items).

### Fixed (release review)
- Scrubbing a Jellyfin title could crash Shelf: a trickplay sheet pushed out of the three kept while a thumbnail was being cut from it threw on its width and height, outside the catch (`TileThumbs.image`). Found by reading, not seen on the TV.

### Changed
- README and INSTALL_WITH_AI.md: Jellyfin's requirements and first launch.
- `versionName 1.7.0` / `versionCode 30`.

Verification: built (R8), lint clean (0 errors), 129 unit tests pass. The build before the release review ran on the TV with sound (2026-12-22): a Jellyfin episode (AVC, AC3 5.1, `passthrough=yes tunneling=yes`) and Dune Part Two (`vdec=OMX.dolby.vision.dvhe.stn.decoder`, AC3 5.1 passthrough, `surfaceSets=1`) in direct play; the TrueHD pick started `on=Jellyfin` and played as E-AC3 (`enc=6`), the AC3 pick went back to direct play; crash log empty. **Not checked:** this exact build on the TV (it was off the network at release time; it differs from the one that ran by the scrub fix and the version), a real Jellyfin sign-in to the end (the TV used an API key), Plex playback with the new player code, the stream-failure fallback. Commit: 39307ba.

## [1.6.3] - 2026-12-21

### Fixed
- Seeks in the direct stream could end in an endless spinner: Plex refused a new session's `start.mkv` with HTTP 400 about every other time when its decision was reused from the session before (1.6.0's "not asked again"), and the HLS fallback was refused too and retried forever. Since 1.6.2 a saved TrueHD pick starts in the direct stream, so this got common. Now every session asks its own decision (30-80 ms), the replaced session is stopped and awaited (≤1 s) before the next starts (`direct stream stop session=… key=…: replaced`), a refused start tries once more with a new session and then plays the best directly playable track of the same language (`…: refused twice, direct play with audio stream=…`), and a 4xx is never retried in a loop: the player shows "The server refused the request (HTTP n). Press OK to try again." (`playback refused http=… : not retried`; 5xx and timeouts retry as before). The end of a session being replaced no longer counts as the end of the title. TV, Dune Part Two: before, 3 of 6 seeks 400; after, 5 seeks 1-6 s apart, each with its own decision, 0 refused.
- Crash after a track pick when the player did not report new tracks within 3 s (1.6.1 on the TV, 2026-12-21 18:16, "Player is accessed on the wrong thread" from `invokeOnCancellation` on kotlinx's DefaultExecutor): the wait's listener is removed in `finally` on the main thread.

### Added
- `scrub thumbnails key=… indexes=… count=…` at each start: `indexes=-` means Plex made no preview thumbnails for the file (Settings → Library → Generate video preview thumbnails), so the scrubber shows none. Dune Part Two had none.

### Changed
- `versionName 1.6.3` / `versionCode 29`.

Verification: built, lint clean (0 errors), unit tests pass, installed; seeks checked on the TV over adb as above and eyeballed. The refused-twice fallback and the 4xx error screen were not provoked on the TV (no 400 left to provoke them with). Commit: cfdda89.

## [1.6.2] - 2026-12-21

### Fixed
- Dolby Vision was lost on every start that used the preload: the TV stayed out of Dolby Vision (picture modes only Custom etc., dark picture) and a track switch kept it so. The preloaded source let the video decoder start before PlayerView's surface existed, so it was configured with Media3's placeholder and moved to the real surface ~0.2 s later; this TV's Dolby Vision path only engages for the surface the decoder starts with. The first start now waits for the surface (at most 1 s, normally tens of ms) before `prepare()`. TV, Dune Part Two (`dvhe.07.06`): before, every `preload=hit` start logged two surface sets and no `onReceiveHdrSignal`; after, 3 preloaded and 1 non-preloaded starts, direct play and direct stream, each logged one surface set and `onReceiveHdrSignal signalType=3` (picture modes DV Vivid/Bright/Dark). `starttrace` ends with `surfaceSets=<n>`.
- The audio track picked in the player was kept only as its language, so a title with TrueHD and AC3 in one language always started on the AC3 track. The exact pick is now saved per title (`audio_pick_<owner>`: the stream, else the same language, codec and channels for a show's next episode); a track the TV cannot play starts in the direct stream (`start audio stream=<id> saved pick not playable here key=<k>: direct stream`), a playable one is selected (`… saved pick selected here …: override`). TV: a TrueHD pick restarted as `mode=directstream` E-AC3 7.1.
- Corrected: the direct stream keeps Dolby Vision (`video=copy`, the server's MKV still signals `dvhe.07.06`, the TV's DV decoder plays it). The note that the server drops DV was wrong.

### Changed
- `versionName 1.6.2` / `versionCode 28`.

### Open
- A HOME press and return during playback recreates the surface; the decoder moves to the new one (`surfaceSets` grows). Not checked whether Dolby Vision survives that.
- Shelf 1.6.1 crashed once on the TV (2026-12-21 18:16, `kotlinx.coroutines.DefaultExecutor`, "Exception in invokeOnCancellation handler"). Not investigated.

Verification: built, lint clean (0 errors), unit tests pass (10 new for the saved pick), installed; checked on the TV over adb as above, and eyeballed (playback tried several ways, Dolby Vision each time). Commit: 002719f.

## [1.6.1] - 2026-12-13

### Fixed
- Sound came 1-4 s after a seek (the ± keys, scrubbing) while the picture ran on silently. Not the sound system: an exact seek in tunneled playback starts the picture at the keyframe before the target and the sound waits for the picture to reach it, and a rewind loaded its data again. Scrubbing and the ± keys now seek to the nearest keyframe (`SeekParameters.CLOSEST_SYNC`, `EXACT` again at once), and the last 10 s stay in memory from their keyframe (`setBackBuffer(10_000, true)`). TV, 10 seeks: picture ~0.2 s and sound 1.0-1.1 s after the seek, every time (before: 1.0-4.3 s). A seek lands on a keyframe, within ~0.7 s of the 10 s step in the title tested.

### Changed
- The scrub step commits 0.4 s after the last key (was 0.7 s).
- Play after a pause starts 3 s earlier only after 60 s or more (was 30 s): shorter pauses keep the sound system awake, and the jump back only looked like a skip.
- `versionName 1.6.1` / `versionCode 27`.

### Not done (measured, 2026-12-13)
- Keeping the passthrough AudioTrack across a seek (paused and flushed instead of Media3's release on every flush) keeps the HAL stream open, but this TV's audio HAL then stays paused after the flush: 7 of 10 seeks lost sound for 0.5-4 s. Media3's release stays. A plain pause and resume never closes the stream (sound back at once).

Verification: built, lint clean (0 errors), unit tests pass, installed; eyeballed on the TV (rewinds and skips feel instantaneous). The timing above was measured on a build with a 20 s back buffer and a 0.7 s scrub wait; the released 10 s / 0.4 s values were eyeballed, not timed. Commit: b25b488.

## [1.6.0] - 2026-12-11

### Added
- Direct stream: the file's embedded subtitle streams are selectable. A pick starts a new session at the current position that the server muxes the subtitle into (`subtitles=embedded`, `subtitleStreamID`, `advancedSubtitles=text`, subtitle codecs in the profile); the track panel lists them named as in direct play. If the decision comes back with the video converted (a burn-in), the session is asked again without the subtitle and the stream is not asked for again until picked again (`direct stream subtitle stream=… refused`). The saved subtitle choice keeps working.
- Settings → Playback → Conversion Quality: "Up to 4K" (default) or "1080p". The HLS transcode, the last resort, now asks for up to 2160p at 80 Mbps with HEVC accepted next to H.264 when the source is above 1080p; a source at or below 1080p, or the "1080p" setting, sends the old request byte for byte.
- JVM unit tests (58, `app/src/test`) for the pure logic: the direct stream request and its `debug.shelf.ds` hook, the decision parser, the HLS request, the stereo downmix, track names, the stream offset arithmetic. `.github/workflows/ci.yml` runs the tests, lint and the release build on every push and pull request.
- Logs: `transcode request … quality=…`; `start kind=…` ends with `startAt=<saved position>ms actualStart=<ms>ms`; `keyframe start …`; `recently added: … by the show's own date` when the server does not take the newest-episode sort.

### Changed
- Direct stream seeks: the server's decision is not asked again when nothing about the stream choice changed (only a seek's offset and session did); while the new session loads the last frame stays with the spinner and playback is held, instead of the old stream playing on and then jumping. (Repeated seek presses already became one session: the scrub step waits 0.7 s for the last key. Stopping the old server session was already fire and forget.)
- AAC 5.1/7.1 (any multichannel PCM the TV refuses) plays as real surround: the audio fallback goes to the direct stream first (the server converts it to E-AC3, video copied) and falls back to the stereo downmix only when the direct stream is refused, fails or cannot be reached. The downmix is now per title (it was sticky for the whole run), so every title tries surround; once the TV has refused such PCM a later title goes to the direct stream at once, without a refused start first.
- Resume and episode switch start at the keyframe before the saved position (one `SeekParameters.PREVIOUS_SYNC` seek once the stream's tracks are known, `EXACT` again at once), up to a few seconds before it; the preload still hands over. Self-contained commit 88607cb: revert it if the TV says otherwise.
- TV Recently Added is ordered by each show's newest episode (`type=2&sort=episode.addedAt:desc`), movies unchanged.
- `versionName 1.6.0` / `versionCode 26`.

### Fixed (audit 2026-12-10, all four read as real)
- Mark as Watched/Unwatched on a title outside the Home rows left its page and tile unchanged: the data version only moved when Home's own rows did; it now moves after every menu action.
- Settings → Sign Out left no focused row; Connect Plex takes the focus now.
- `animateItem` on the inner card of Up Next and app tiles was inert (the modifier sat on the card, not on the item's root); reordering glides now.
- Kotlin 2.5 `RETURN_VALUE_NOT_USED` warnings (16 `runCatching`/`getOrPut` statements).

Verification: built, lint clean (0 errors), unit tests (58 pass); not yet run on the TV (see the 1.6.0 list under Open items for what to check and the log lines). Commits: 0b03647 (embedded subtitles), 9fca7cc (seeks), 2252dcb (surround), 3c4f708 (HLS 4K), 88607cb (keyframe start), 9cfc07e (audit fixes), 4874c78 (tests and CI), af9dab8 (logs).

## [1.5.16] - 2026-12-11

### Changed
- Play after a pause of 30 s or more starts 3 s earlier. While paused the TV sends the sound system nothing; the Sonos Arc Ultra then goes idle and brings the sound back about 2.5 s after the picture (TV log: on resume it reports volume 0, then ramps up; seen after pauses of a minute and more, not after 29 s), so the first words were lost.
- `versionName 1.5.16` / `versionCode 25`.

Verification: built, lint clean. Not yet seen on the TV: `resume after pause=…s: 3s earlier` in `adb logcat -s ShelfPlayer`, in direct play and in direct stream (there the rewind is a new server session).

## [1.5.15] - 2026-12-11

### Fixed
- Crash "Preload manager is accessed on the wrong thread" after changing Tunneled Playback or TrueHD Passthrough: the next preload rebuilt the play engine on its worker thread and released the old one there (TV, 2026-12-11 19:35, recorded by the crash log). The old engine is now released on the main thread.

### Changed
- `versionName 1.5.15` / `versionCode 24`.

Verification: built, lint clean. The cause is read from the crash trace (retraced with the build's mapping); the fix is not yet exercised on the TV (toggle a Playback setting, rest on a Home tile).

## [1.5.14] - 2026-12-11

### Added
- Direct stream: audio the TV cannot output (Dolby TrueHD, …) is converted by the Plex server to E-AC3 (up to 7.1) while the video is copied as it is, as the official Plex app does. One progressive MKV (`start.mkv`, Generic profile with an HEVC/H.264 + E-AC3/AC3 target); the server's decision is asked and logged first, and anything but a copied video falls back to the 1080p HLS transcode.
  - The track panel lists such tracks as "… · converted"; a pick switches to the direct stream at the same position, a pick of a playable track returns to direct play.
  - A title whose start language exists only as such a track starts in direct stream instead of another language.
  - "No playable audio track" and the last step of the audio fallback try the direct stream before the HLS transcode.
  - Seeks, wake and retries start a new server session at the target; a paused session is pinged every 60 s; leaving stops it.
  - Badges: what plays plus "Audio converted by server".
- `adb shell "setprop debug.shelf.ds '<k=v&k=v>'"` overrides the direct stream's request parameters without a rebuild.

### Changed
- `versionName 1.5.14` / `versionCode 23`.

Verification: built, lint clean, installed. On the TV the server copied the video and converted TrueHD 7.1 to E-AC3 7.1 on the first request, and it played tunneled at 3840x2160 (see Open items for the rest). Commit: 86c46ed.

## [1.5.13] - 2026-12-11

### Fixed
- TrueHD Passthrough: when the TV refused TrueHD, the transcode fallback ended in "Can't play this file (ERROR_CODE_FAILED_RUNTIME_CHECK)". The audio sink still held the refused stream as its configuration and rebuilt it when tunneling came back for the transcode (`DefaultAudioSink.enableTunnelingV21` → `reconfigureAndFlush`), which Shelf by then answered with an error.

### Changed
- `versionName 1.5.13` / `versionCode 22`.

Verification: built, lint clean. The cause is read from the TV's log and Media3's bytecode; the fix is not yet seen on the TV.

## [1.5.12] - 2026-12-11

### Added
- Settings → Playback → TrueHD Passthrough (experimental, off by default). The TV lists no Dolby TrueHD output, so a TrueHD track is hidden; with the setting on Shelf offers the track and sends TrueHD to the sound system anyway. If the TV refuses it, the audio fallback runs (untunneled, then the transcode) and TrueHD is off again until Shelf restarts or the setting changes.

### Changed
- The start log line ends in `truehd=on` while the setting is active.
- `versionName 1.5.12` / `versionCode 21`.

Verification: built, lint clean, installed. Not tried on the TV: see Open items. Commit: 78ccd1f.

## [1.5.11] - 2026-12-11

### Fixed
- Track panel: a track with a title of its own shows its language too ("English (Full)", "Lithuanian (SDI Media)"). The title alone was shown, so two subtitle tracks both titled "Full" looked the same.

### Changed
- `versionName 1.5.11` / `versionCode 20`.

Verification: built, lint clean, installed. 1.5.10's stereo downmix is confirmed on the TV with the film that failed (key 2979): `audio fallback step=downmix ok … ch=2 … tunneling=yes`, `mode=direct`, HEVC 3840x2160 instead of the 1080p transcode, picture after 1.7 s instead of 4.9 s. The panel names are not eyeballed.

## [1.5.10] - 2026-12-11

### Fixed
- Player: the TV refusing a title's sound no longer downgrades the picture. Seen on a 4K film with an HE-AAC 5.1 track: the TV would not open a tunneled 5.1 PCM AudioTrack, and Shelf went straight to a 1080p server transcode with one audio language. Now the same stream starts again where it was, first with 5.1/7.1 PCM mixed to stereo (kept for the rest of the run), then without tunneling for that title, and only then the transcode.
- Player: a file whose audio the TV can neither decode nor pass through falls back to the transcode instead of playing silent.
- Player, while converting: the badges show what really plays (resolution and HDR of the video on screen) instead of the file's "4K"; the track panel lists all the file's audio languages, and a pick restarts the conversion with it at the same position.
- The server is told to stop a transcode when the player leaves it or restarts it with another language.

### Changed
- `starttrace` logs the audio output's channel count (`ch=`).
- `versionName 1.5.10` / `versionCode 19`.

Verification: built, lint clean, the downmix checked in a JVM harness (levels, no overflow, other layouts untouched). Nothing checked on the TV at the time of writing: see Open items. Commit: b5cbbce.

## [1.5.9] - 2026-12-10

### Added
- Crash log: an uncaught exception's stack trace is written to app-private storage (last 3 kept), logged under `Shelf` at the next start and shown in Settings → Last Crash. A crash within 15 s of process start makes the next start skip (and clear) the cached Home once.

### Fixed
- Plex connection: a failed connect retries by itself (4 s doubling to 60 s, only while the TV is in use) and when the network comes up; Wi-Fi late at boot no longer leaves Home stale with live updates dead.
- A stand-in server (the saved one unreachable) no longer replaces the saved choice; Shelf returns to the saved server when it answers. Only a pick in Settings changes it.
- Player: a network error never falls back to a server transcode (more than ~15 s without network downgraded a remux). When the retries run out the error says so and OK tries again at the same position.
- Search: a failed request says "Search failed" instead of "No results".
- Home hero: "x min left" and progress update at once after playback or a refresh (they stayed stale until focus moved away and back).
- Library: the chosen sort is saved per library (it reset to Recently Added on a tab switch while the old scroll position was restored).
- Fades without an offscreen buffer (ModulateAlpha): Home rows rising at power-on/wake, the title page's rise, the hero's cross-fade.

### Changed
- `./gradlew :app:lintRelease` passes (was 168 errors: Media3 opt-ins, one `remember` returning Unit).
- `versionName 1.5.9` / `versionCode 18`.

Verification: built, lint clean, installed on the TV, Home renders (screenshot). Crash log checked with `am crash`: trace logged at the next start, Home back. Everything else is not eyeballed: see Open items. Commits: 514a174..23fc04a.

## [1.5.8] - 2026-12-04

### Changed
- The hold-OK menu never repeats what a plain OK does on that tile, and leads with the likeliest other step:
  - Up Next (OK plays): Go to Show / Details, Play from Beginning, Mark as Watched, Remove from Up Next. "Resume" is gone.
  - A show page's episode (OK plays): Play from Beginning first, then Mark as Watched.
  - A poster whose OK opens its page (Recently Added, the library grids, Search): Play / Resume first; "Details" is gone.
- `versionName 1.5.8` / `versionCode 17`.

Verification: built, installed on the TV, no crash-log entries; screenshots of the menu on an Up Next episode, a show page episode and a Recently Added movie.

## [1.5.7] - 2026-12-04

### Changed
- The IMDb mark is quiet everywhere: a small grey wordmark and the score in the line's own colour and weight, no gold and no bold white. It drew the eye, most of all on the player's episode cards.
- Show page: the episode cards carry the IMDb score beside their time ("IMDb 7.0 · 22 min"), the same card as the player's strip. The focused episode's info line above the summary is gone: its score and time are on the card, and the air date was not worth a row. The summary sits right under the cards.
- `versionName 1.5.7` / `versionCode 16`.

Verification: built, installed on the TV, no crash-log entries; screenshots of the Home hero, the show page's cards and the player's strip. Commits: 9cd709b, b419479 and the air-date removal.

## [1.5.6] - 2026-12-04

### Fixed
- Player episode strip: the IMDb score was larger than the runtime beside it (15 sp against 13 sp). The mark now takes the size of the line it sits in, the wordmark at 80%; the hero and the show page keep their 15 sp.

### Changed
- `versionName 1.5.6` / `versionCode 15`.

Verification: built, installed on the TV, no crash-log entries; strip screenshot: "IMDb 7.0 · 22 min" at one size. Hero and show page unchanged (default 15 sp).

## [1.5.5] - 2026-12-04

### Added
- Player: an episode strip replaces 1.5.4's Previous/Next buttons. Down from the controls slides up the season's episodes under the progress bar (thumbnail, progress, watched mark, "Now Playing"), focused on the next one; ←/→ browse without scrubbing, OK plays. At a season's first/last episode the other season's neighbour is included (never Specials), like Previous/Next.
- The strip's cards show each episode's IMDb score next to its runtime (quiet style; the season's scores load with the strip).

### Changed
- Player layers: Up from the controls or the strip hides them; Up from the clean picture opens Audio & Subtitles (it used to show the controls). Down shows the controls, a second Down the strip; Back closes the strip; with the controls up (paused too) Back hides them, and only Back on the clean picture leaves the episode. Up hides them while paused too. The status line hints "↓ Episodes".
- The Audio & Subtitles panel opens on the playing audio track: an OK straight after Up no longer switches the show to its first track (it picked a Russian dub).
- Subtitles move above the controls and the strip while those show (they sat on the progress bar).
- Home: every row, Up Next included, returns to its last tile after scrolling away and back. The row's memory is saveable and pins nothing (the `focusRestorer` it replaces restored a stale tile, and was off for Up Next because its pinned item broke focus once a title left the row).
- Home hero: an episode's summary is capped at 2 lines (3 crowded the Up Next label).
- `versionName 1.5.5` / `versionCode 14`.

### Fixed
- Sound started 0.7-2.2 s after the picture on a resume or an episode switch (TV log, `starttrace` audioPlayout vs firstFrame). Two causes:
  - Media3 sizes a passthrough buffer as 250 ms at the stream's bitrate, but Plex's MKVs carry none, so E-AC3 got 250 ms at the codec's 6 Mbit/s maximum: 192000 bytes, ~2 s of a real track, and an AudioTrack only starts once its start threshold (by default the whole buffer) is written. Passthrough tracks now start after 24 kB (`setStartThresholdInFrames`, API 31+); the big buffer stays as the cushion.
  - The tunneled video shows its first frame as soon as it is decoded, before the audio plays. The picture (black for Cut to Black, the artwork for Artwork Dissolve) now waits for the audio to start, with a 3 s fallback; `starttrace` logs when and why (`picture=<ms>:sound`).

Verification: built, installed on the TV, no crash-log entries. Measured over adb: picture and sound start within 1 ms of each other on Play, resume and switch (were 0.74-2.2 s apart), 0 AudioFlinger underruns; focus restore on Recently Added and Up Next (stale tile reproduced on 1.5.4, gone on 1.5.5); strip opens on the next episode with IMDb scores, ←/→ walk it without scrubbing, Up hides all, a second Up opens the panel (on the playing track), keys respond after; Back hides the controls playing and paused, a second Back leaves; English → Russian → English audio plays both ways; hero summary 2 lines. Not yet eyeballed: see Open items. Commits: ff19173..6615b25.

## [1.5.4] - 2026-12-04

### Added
- Player: Previous / Next Episode buttons under the progress bar during episodes (the Sony remote has no media next/prev keys). Down with the controls up focuses them, ←/→ moves between them without scrubbing, OK plays, Up/Back returns to scrubbing. Neighbours prefetch while the controls show. `MediaPrevious` plays the previous episode.
- Show page: the focused episode gets an info line above its summary: its own IMDb score, runtime and air date (batched `/library/metadata/{k1,k2,…}`, 10 per request, visible season only).
- Home hero: an episode in a row shows its own IMDb score (prefetched with the row), falling back to the series score.

### Changed
- IMDb mark is quieter everywhere: muted gold wordmark, no filled chip.
- `versionName 1.5.4` / `versionCode 13`.

### Fixed
- Show page: focusing an episode now scrolls its title and the summary into view (they sat below the screen).
- Show page: the episode row returns fully to its start after scrolling right (it stopped 48 px short).
- `scripts/install.sh` keeps Settings on top while installing, so Sony's TV app no longer surfaces and switches to HDMI 3.

Verification: built, installed on the TV, no crash-log entries. Eyeballed: Previous/Next Episode in the player (user), episode info line and row return (screenshots), Home hero episode score (South Park S29E1 7.6 vs series 8.7), install without HDMI switch (TV log). Commits: 281fd2d..fa1b189.

## [1.5.3] - 2026-12-03

### Fixed
- Context menu on a show page still did not take focus (1.5.2's re-request was not enough): the Detail layer's `onExit` focus trap cancelled the menu's focus request. The trap now lets go while the menu is open.

### Changed
- Context menu on a title page no longer offers "Go to Show" / "Details" (you are already there).
- `versionName 1.5.3` / `versionCode 12`.

Verification: built, installed on the TV, no new crash-log entries. Not eyeballed. Commit: 2922b0e.

## [1.5.2] - 2026-12-03

### Fixed
- Player: Back in the track panel left no focused node, so every key was dead until a second Back left the player. Focus is now re-requested on the player root until it holds it.
- Context menu (Home, Search, Detail): the release of the hold-OK that opened the menu clicked its first item (Play/Resume). OK repeats and the release are now ignored until a fresh OK press.
- Context menu on a show page did not take focus, so D-pad moved the page behind it. The menu now keeps requesting focus while open.

### Changed
- `versionName 1.5.2` / `versionCode 11`.

Verification: built, installed on the TV. Root causes of the player and show-page bugs are inferred from code, not reproduced. Commit: 80ee2b6.

## [1.5.1] - 2026-12-02

The first public release, on GitHub (https://github.com/slushnys/shelf-tv). The app is unchanged since 1.5.0.

### Added
- MIT `LICENSE`.
- README.md: a light-hearted intro for regular people, then a technical part.
- INSTALL_WITH_AI.md: an install prompt for an AI agent that knows nothing about Shelf.
- docs/screenshots/: nine TV captures.
- Not tested: the INSTALL_WITH_AI.md steps for Linux, Windows and Wireless debugging, and the README's claims about TVs other than the A80J.
- A GitHub release with the APK attached as `shelf.apk`, so `releases/latest/download/shelf.apk` always serves the newest build. The README and INSTALL_WITH_AI.md link to it, and AGENTS.md's release steps gain a publish step (step 6).

### Changed
- `versionName 1.5.1` / `versionCode 10`.

Verification: built, installed on the TV (1.5.1 running, no crash). SHA-256 of the released `shelf.apk`: 2f2b52ffa9341c1ec8731058af018f1415e3e4c59972bdae0d533b343fe444c5. Tag: v1.5.1.

## [1.5.0] - 2026-12-02

### Added
- **Preload from Home tiles.** Focus resting ~1 s on a movie or episode tile (Up Next, Recently Added, library grids) preloads what Play would start for it: same item, start position and `MediaItem` as the player and the title-page preload (`PlayEngine`). Built on the VM's existing spotlight prefetch.
  - The dwell restarts on every focus move, so key repeat across a row starts nothing. Shows and seasons start nothing. Direct play only, one preload at a time, 3 s past the start, no decoder/audio sink/audio focus.
  - Up Next cards play on OK: Play takes the tile's preload (`take`). Tiles that open a title page: if that page's Play target is the same item at the same start, the page adopts the preload (it changes owner, nothing restarts, no 700 ms wait); the page has 4 s to decide, else the Home preload is dropped.
  - Dropped when Home stops being the top screen for anything other than the player or an adopting page, and on Activity stop. A refresh (`dataVersion`) restarts it.
- **Start trace**, one extra `Log.i` line per start, tag `ShelfPlayer`, 3 s after the first `playing` (an `AnalyticsListener`, `EventTime.realtimeMs`, same t0 as the start line, no per-frame work), to find what fills the gap between `ready` and `firstFrame`:
  `starttrace kind=play|switch key=<ratingKey> vdec=<codec name>+<init ms>@<at ms> adec=<name>+<init ms>@<at ms> audioTrack=<rate>Hz enc=<C.ENCODING_*> passthrough=yes|no tunneling=yes|no@<at ms> audioPlayout=<ms> firstFrame=<ms> video=<mime> codecs=<codecs> <w>x<h> hdr=pq|hlg|sdr|- audio=<mime>`
  (all times in ms from t0; `-` = the start did not produce it, e.g. no audio decoder with passthrough).

### Changed
- **Cut to Black is the default Play Transition.** With Artwork Dissolve the user saw the artwork, a black frame, the artwork, then the film. Artwork Dissolve stays selectable and unchanged. `Prefs.playDissolve` reads a new key (`play_transition_dissolve`, default off); the 1.3-1.4 key `play_dissolve` is ignored, so a stored "dissolve" does not survive the upgrade (one-time reset: anyone who chose Dissolve picks it again).
- **"Preload on Title Page" is now "Preload Playback"** and covers both preloads. Same pref key (`preload_title_page`), so the stored value stays.
- Start timing log: `preload=hit:home|hit:title|miss|off` (was `hit`); `hit:home` = a Home tile's preload was played directly, `hit:title` = a title page's (adopted ones included). `preloadReady=yes|no` follows any hit.
- App version `versionName 1.5.0` / `versionCode 9`.

Verification: built, installed, checked on the TV over adb. Resting on the Up Next card started `preload start key=2617`, ready 1.6 s later. OK then logged `preload=hit:home preloadReady=yes ready=287 firstFrame=1637`. The starttrace: Dolby Vision decoder (dvhe.08.06, 4K, PQ) initialised in 57 ms, at 349 ms; DTS-HD passthrough plus tunneled audio track at 285 ms; first frame 1637 ms; audio playout 1759 ms. So about 1.3 s of the start is the TV between decoder init and first frame (Dolby Vision mode switch, tunneled pipeline), not the app. Commits: c56fea5 (Cut to Black default), 39655fe (Home preload, start trace).

## [1.4.1] - 2026-12-02

### Fixed
- **Every show page was empty**: only Mark Watched, with no Play, seasons or episodes. Plex's JSON sends `OnDeck.Metadata` (from `includeOnDeck=1`) as one object, not an array, so the show's full metadata failed to decode and the page stayed on its seed. `PlexOnDeck.metadata` now takes either shape (`OneOrManyItems` in PlexModels.kt). A show's seasons also load from the seed if the full metadata ever fails.
- **Focus stayed on the Home tile under a title page that had no Play button**: Left/Right moved through the hidden Home row, so the background changed while the header didn't. Once loading has settled with nothing to play, Mark Watched takes the page's focus.
- `loadOrNull` now logs failures (`adb logcat -s Shelf`), so a screen that comes up empty says why.

Verification: built, installed, checked on the TV over adb (screenshots). South Park's page showed the full metadata, Play S29 · E1 focused, season pills and episodes; Right stopped at Mark Watched. Commit: 1ca6cd6.

## [1.4.0] - 2026-12-02

### Added
- **Preload on Title Page** (Settings → Playback, default on; `Prefs.preloadOnTitlePage`). On a title page (a movie, or the episode a show's Play picks) the first ~3 s of the stream Play would start are loaded in the background, so Play skips the connect + container parse + first buffer wait (the 4-5 s of a 4K remux).
  - Same item, start position (resume offset or 0) and URL as the player uses: both build the `MediaItem` in `PlayEngine.kt`. Direct play only; a title with no file part is never preloaded (no transcode session is started).
  - Built on Media3's `DefaultPreloadManager`, with the player created from the same builder (shared renderer capabilities, load control, bandwidth meter, media source factory, playback thread). The preload is network, container parse and sample buffer only: no decoder, no audio sink, no audio focus, so the page's trailer player and the tunneled movie player are untouched.
  - One preload at a time, bounded to 3 s past the start; the parallel reader's own read-ahead stops with it (at most its 4 in-flight 4 MB chunks finish). It is dropped (network cancelled, buffer freed) on Back, another page, HOME, Activity stop (screensaver, standby) and when Play picks anything else. It restarts when the page is back on top, and when a refresh changes the resume offset.
  - Play hands the preloaded source to the player (`setMediaSource`); a mismatch (other episode, Start Over, another position), a failed preload or a transcode start the normal way, silently. A preload still loading at Play is handed over as it is (the player carries it on) rather than discarded.
  - The playback engine (`PlayEngine`) is built once, off the main thread, and rebuilt when Tunneled Playback changes.
- Start timing log gains `preload=hit|miss|off`, and `preloadReady=yes|no` on a hit (whether the 3 s target was loaded by Play): `start kind=… prefetch=hit|miss preload=hit|miss|off [preloadReady=yes|no]`. `off` is the setting off, or a next-episode switch. Preload events log under the same tag (`preload start|ready|dropped|failed`).

### Changed
- `createPlayer`, `RateMeter` and the data source factories moved from `PlayerScreen.kt` to `PlayEngine.kt`; one load control and one `RateMeter` now serve every player. App version `versionName 1.4.0` / `versionCode 7`.

Verification: built, installed. Measured on the TV from its log, 2 plays from movie pages (4K direct play, 69-80 Mbps), both `preload=hit preloadReady=yes`: ready at 413 and 332 ms, first frame at 1940 and 1522 ms, against 4-5 s before. `preload dropped` was logged on leaving the page. Commit: 8bd9e39.

## [1.3.1] - 2026-12-02

### Fixed
- **Keys dead after a screensaver, standby or another app.** Cause: focus was requested once, at first composition; when the window regained focus Compose's own pick landed nowhere (Home underneath refuses entry), so no key reached the player.
  - Fix: on window-focus regain the player asks for the track panel (if open) or its root, and `Root` restores the remembered tile (`vm.focus.restore()`) on other screens. Only while nothing there is focused, once per regain. The background stop/re-prepare is unchanged.

### Changed
- **Down toggles the player's bottom controls**: shows them, or hides them while they are up (not while paused/buffering, scrubbing, the track panel is open, or exiting/switching). A held Down does not flicker them.
- **Faster start.**
  - Cause of the 4-5 s: the player waited for `bufferForPlaybackMs = 2500` (20-25 MB of a 60-80 Mbps remux) before the first picture; the decoder itself is ready in 0.4-1.2 s. Now 1000 (Media3's default); the 5000 after a rebuffer stays.
  - The Detail page prefetches its Play target's metadata (the `next` episode, or the movie): before, only a resting spotlight did, and on Detail that is the show.
  - Artwork Dissolve: steady-frame wait capped at 500 ms (was 900) and satisfied by two steady frames (was three); fade 450 ms (was 700), same `Glide` easing. The 1.5 s no-first-frame safety net is unchanged.
- **Start timing log**, one `Log.i` line per playback start, tag `ShelfPlayer` (next-episode switches count from the switch):
  `start kind=play|switch key=<ratingKey> meta=<ms> prepare=<ms> ready=<ms> firstFrame=<ms> playing=<ms> mode=direct|transcode bitrate=<kbps>kbps prefetch=hit|miss`
  (`-` = not reported; logged 3 s after playing at the latest.)
- App version `versionName 1.3.1` / `versionCode 6`.

Verification: built, installed (launch, no crash; fixes awaiting eyeball). Commit: a6bcc6a.

## [1.3.0] - 2026-12-02

### Added
- **Play transition "Artwork Dissolve"** (default), with a "Play Transition" setting in Settings → Playback ("Artwork Dissolve" / "Cut to Black"; `Prefs.playDissolve`).
  - From the Play press until the first frame, the title's artwork (its backdrop, an episode's show backdrop) and scrim fill the screen, with the title logo or name and, after 0.5 s, a calm spinner. No black frame in between.
  - At the first rendered frame, once frames are steady (the TV's HDR switch stalls them), the artwork dissolves into the video: a 700 ms `Glide` fade of a layer drawn above the PlayerView. The video layer never moves or fades. After that the cover is not composed.
  - The controls (title, scrubber) wait for the dissolve and then show for their usual moment.
  - Next episode (auto-advance, the pill, Media Next) gets the same: the artwork fades in over the last frame, then dissolves at the new episode's first frame.
  - "Cut to Black" is the old behaviour unchanged (instant cut, black, fade up).
  - Safety net: if the decoder never reports a first frame (possible with tunneling), the dissolve starts once playback has run for 1.5 s, so the artwork can't cover a playing movie.

### Changed
- **Small fades no longer render into offscreen buffers** (ModulateAlpha, same timings and curves): the player's buffering spinner, Skip Intro/Credits/Next Episode pill and track panel (new `FadeVisibility`), and the fade-in of Up Next, Apps, library-grid and search-result items (new `rememberAddedKeys` + `fadeInIfAdded`; `animateItem` keeps placement and fade-out). Mid-fade, overlapping content shows through itself (e.g. the pill's text over its white plate looks slightly lighter) instead of fading as one picture.
- `fadeWithoutBuffer` moved from MainActivity.kt to ui/Motion.kt; AGENTS.md rules updated.
- App version `versionName 1.3.0` / `versionCode 5`.

Verification: built, installed (launch, no crash; TV in standby, not eyeballed). Commits: 429926b (features), 7493e18 (dissolve fallback).

## [1.2.1] - 2026-12-02

### Fixed
- **D-pad Down from the top tabs landed on an invisible row container.**
  - Cause: the tab content container set `focusProperties { canFocus = true }`. The outermost focus property wins, so the Apps/Recently Added rows' `focusRestorer` groups became focus targets themselves.
  - Fix: the container now only ever sets `false` (MainActivity.kt).

### Added
- `CHANGELOG.md` (this file), and `AGENTS.md` (guide for people and AI agents working on the repo).

### Changed
- App version `versionName 1.2.1` / `versionCode 4`. Settings shows `BuildConfig.VERSION_NAME` instead of a hard-coded "Shelf 1.0".

Verification: built, installed (fix awaiting eyeball).

## [1.2.0] - 2026-12-02

### Fixed
- **Tab switch focus gap.** During the 120 ms fade-out of a tab, its tiles could take focus.
  - Every tile now checks `LocalTilesFocusable` via `remembersFocus` (FocusMemory.kt).
  - Down pressed right after a switch retries `moveFocus` for up to 8 frames.

### Added
- App and HDMI-input tiles launch with a scale-up from the tile (`ActivityOptions.makeScaleUpAnimation`). The rect is computed on click only, with no per-frame work.

### Changed
- One shared `plexImageUrl()` (PlexClient.kt) used by `PlexClient.imageUrl` and the screensaver.
- **Dependencies to newest stable:**

  | Dependency | New version |
  |---|---|
  | AGP | 9.5.3 (built-in Kotlin; the `org.jetbrains.kotlin.android` plugin is removed) |
  | Gradle | 9.9.3 |
  | Kotlin + compose/serialization plugins | 2.5.0 |
  | Compose BOM | 2026.11.01 (Compose 1.13.0) |
  | tv-material | 1.1.0 |
  | activity-compose | 1.13.0 |
  | lifecycle | 2.11.1 |
  | Media3 | 1.11.1 |
  | kotlinx-serialization | 1.13.0 |
  | coroutines | 1.11.0 |
  | palette | 1.1.0 |
  | OkHttp | 4.12.1 |

  - compileSdk 37.1. targetSdk 35 and minSdk 26 are unchanged.
  - Coil stays 2.7.0.
  - `kotlinOptions` → `kotlin { compilerOptions }`; `FocusProperties.enter/exit` → `onEnter/onExit`.

Verification: built, installed. Commits `2291d51` (fixes), `f516188` (upgrade, revertable on its own).

## [1.1.0] - 2026-12-02

Fluency and performance pass, delivered as five packages, each merged separately. A pre-step commit `73fc222` added the shared contracts: `net/Http.kt` and `Backdrop(tintUrl)`.

### Playback (`cbf8058`)
- `ParallelHttpDataSource` streams chunks as they arrive into pooled buffers.
  - Chunk sizes ramp 256 KB → 4 MB after every open.
  - The file length comes from the first chunk's `Content-Range`, so no probe request.
  - Effect: start and seeks no longer wait for a whole 4 MB chunk.
- Next episode plays on the same ExoPlayer, PlayerView and screen: no layer cross-fade, no decoder or display-mode teardown. Display-mode matching compares the window attribute.
- End of movie and HOME during playback leave through the same dip-to-black exit as Back.
- Position ticks no longer recompose the player.
- Scrub thumbnails: decoded off the main thread, LRU cache with prefetch, and the bar and thumbnail glide.
- Decoder extension renderers off. Player HTTP uses the shared OkHttp client (OkHttpDataSource for HLS/subtitles).
- The controls fade uses ModulateAlpha.
- `playable()` metadata is prefetched while focus rests on a title (60 s TTL; never a stale resume position).

### Shell / transitions (`215490f`)
- Every full-screen layer fade uses ModulateAlpha (no offscreen buffers).
- Per-screen dimming is baked into the backdrop scrim; the overlays' black fills are removed.
- The context menu animates in and out.
- Tab content follows the focused pill after 200 ms, with a cross-fade.
- Home ↔ Detail: the title stays opaque and still.
- Spotlight reads are isolated, so Root no longer recomposes per D-pad move.
- Held D-pad repeats are throttled (90 ms, off in the player).
- Search: the speech check runs off the main thread, and results animate.

### Browse (`ce52caf`)
- Focus memory no longer pulls focus back after the user has moved it.
- Rows prefetch more items, and Coil is warmed for upcoming rows and grid rows.
- Hero:
  - no size animation or clipping, and no overlapping titles
  - text → logo cross-fade only once the logo has decoded
  - owner metadata and logos are prefetched
- `animateItem` on Up Next, the apps row and the library grid.
- Scroll motion uses critically damped springs.
- Library:
  - paged load
  - reloads only when a section's `updatedAt`/`contentChangedAt` changes
  - keeps the old grid during a sort change
  - watched marks are patched after playback
- Detail:
  - season pills settle before fetching, with a per-season cache and no row collapse
  - detail pages are always seeded (shows and episodes)
- HOME glides back to the top.

### Visuals (`75470ec`)
- Trailer: released off the main thread, and it cross-fades from the still, which is drawn above the SurfaceView.
- Backdrop:
  - art is decoded before the fade
  - tint comes from a 64×36 transcode
  - art and scrim fade together without offscreen buffers
- Coil `ImageLoader` (`ShelfApp`): shared OkHttp, `respectCacheHeaders(false)`, 512 MB disk cache, 150 ms crossfade.
- App banners/icons are rasterized off the main thread, and the app list rescans only after package changes.
- Cards:
  - no per-frame `onGloballyPositioned`
  - the sheen allocates nothing per frame
  - the move-mode wiggle runs in the layer
  - shapes are drawn without clip layers
  - a poster's fallback title shows only when there is no art
- The clock ticks on minute boundaries and follows the 12/24 h setting.
- Screensaver: loads off the main thread, and the Ken Burns drift is linear.

### Data / startup (`c1e1b9f`)
- `home.json` is decoded off the main thread, and the first frame is held up to 400 ms so cached Home paints at once.
- App Baseline Profile (`app/src/main/baseline-prof.txt`), and `install.sh` AOT-compiles after install (`cmd package compile -m speed`).
- `dataVersion` bumps only on a real content change, and `home.json` is rewritten only when it changed.
- `PlexClient` uses the shared OkHttp client.
- Calls cancel together with their coroutine.
- Server discovery returns as soon as the best-ranked connection answers.

### Integration (`66bb6b7`)
- Spotlight-dwell `playable()` prefetch wired in the VM init, and the no-op `Modifier.tilt` removed.

Verification: built, installed (Home renders, backdrop and scrim draw, focus moves, no crashes).

## [1.0.0] - baseline

The original code, as a snapshot of the previously untracked working tree. The app showed "Shelf 1.0".
