# Changelog

All notable changes to Shelf. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), versions follow [SemVer](https://semver.org/).
Every release is an annotated git tag `vX.Y.Z`; the app's `versionName`/`versionCode` live in `app/build.gradle.kts`.

Verification levels used below:
- **built**: `./gradlew :app:assembleRelease` (R8) passes.
- **installed**: installed on the target TV with `scripts/install.sh`, launched, no entries in the crash log.
- **eyeballed**: the behaviour was checked by a person on the TV.

## [Unreleased]

### Open items
- **Direct stream (1.5.14): the request works with the default parameters** (TV, 2026-12-11, key 2979, PMS decision `code=1001 video=copy hevc 3840x2160 audio=transcode eac3 ch=8 container=mkv`; played as `mode=directstream`, E-AC3 `ch=8 enc=6 passthrough=yes tunneling=yes`, HEVC 3840x2160; reached from a pick and from the audio fallback; a pick of the AC3 track returned to direct play). Still to check, `adb logcat -s ShelfPlayer`:
  - a title whose start language is only an unplayable track starts in direct stream by itself; badges "4K HDR10 Audio converted by server"; the sound system names Dolby Digital Plus 7.1
  - if the decision is not `video=copy`: `adb shell "setprop debug.shelf.ds '<k=v&k=v>'"` (read at each new session, a seek is enough; max 91 chars; clear with `''`), in this order: `maxVideoBitrate=200000`, `X-Plex-Client-Profile-Name=Chrome`, both, `videoQuality=99&maxVideoBitrate=200000`
  - seek (new session at the target), pause over a minute (`direct stream ping ok`), Back (`direct stream stop`), standby and wake, next episode, resume position, Skip Credits (a session at the very end)
  - a pick back to a directly playable track returns to direct play at the same position
  - sidecar subtitles in sync after a start at an offset; subtitles embedded in the file are not offered in direct stream
  - Dolby Vision titles play as HDR10 in direct stream (the server drops DV); a DV file without an HDR10 base layer is untested
  - plain direct play and the 1080p HLS transcode unchanged
- **TrueHD (also as Dolby MAT or IEC61937) cannot leave this TV from an app**, on firmware S136 and S158, Digital audio out Auto 1 and Auto 2, eARC on, Sonos Arc Ultra: an AudioTrack for encodings 14, 19 and 13 is refused ("Cannot create AudioTrack"), E-AC3 5.1/7.1, E-AC3-JOC and DTS-HD are accepted, PCM is stereo (probe run with `app_process`, 2026-12-11). The official Plex app plays such a track as server-made E-AC3 (Sonos: "Dolby Digital Plus 7.1"). TrueHD reaches the sound system only from a device on an HDMI input. The TrueHD Passthrough setting stays for other TVs; with it on here a TrueHD pick costs two refused attempts first.
- **AAC 5.1 still plays as a stereo downmix** (1.5.10): the direct stream could carry it as E-AC3 5.1 instead.
- **Eyeball 1.5.10-1.5.11 on the TV** (`adb logcat -s ShelfPlayer`; the downmix step itself is confirmed, see 1.5.11):
  - track panel names: "English (Full)" style for titled tracks, sidecar subtitles unchanged
  - the downmix level: centre and surrounds at -3 dB, scaled so it cannot clip, so it is quieter than a passthrough track
  - a second 5.1 AAC title in the same run: no `audio fallback` line, `ch=2` in its starttrace
  - a title whose audio the TV can neither decode nor pass through: `no playable audio track … transcode`, not a silent film; a file with no audio stream still plays
  - any transcode: badges show the real resolution ("HD  Converted by server"); Up lists every audio language, a pick logs `transcode audio stream=…` and plays it from the same position; the Plex dashboard shows the old session ending at the pick and at Back
- **The HLS transcode is still 1080p H.264** (40 Mbps cap, the server's Android profile). It is now the last resort after the direct stream.
- **Eyeball 1.5.9 on the TV** (only the crash log and Home after a restart were checked):
  - fades: rows rising at power-on/wake, the title page's rise, the hero when focus moves across tiles (ModulateAlpha now: look for a progress bar or badge showing through its poster mid-fade, a hero line popping)
  - hero "x min left" right after leaving playback
  - Movies: pick A-Z, switch tabs and back, restart Shelf: still A-Z, grid position matches
  - Wi-Fi off for more than 15 s mid-film: "Can't reach the server… Press OK", OK resumes in Original quality (no transcode)
  - boot or wake with Wi-Fi late: Home refreshes by itself; two servers: the saved one unreachable, then back
  - Search with the server off: "Search failed", not "No results"
- **The 2026-12-05 22:43 crash of 1.5.8** (TV exit-info: APP CRASH during playback, 421 MB PSS) has no stack trace: cause unknown. 1.5.9 records the next one (Settings → Last Crash, `adb logcat -s Shelf`).
- **Audit 2026-12-10, likely but not reproduced:** TV Recently Added sorts by the show's `addedAt` (new episodes of an old show may never surface); Mark as Watched on a title outside the Home rows may not update its tile/page; Settings → Sign Out may leave no focused row; `animateItem` on the inner card (app reorder, Up Next) may be inert.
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
  - A resume or an episode switch takes ~2 s to picture and sound: the TV's passthrough audio starts with the tunneled video's first in-time frame, and the picture now waits for it. Resuming at the keyframe before the saved position could save ~1 s, but the title-page/Home preload would have to start at that keyframe too.
  - `animateItem`'s fade-*out* (removed tiles, replaced search results) still renders into an offscreen buffer: Compose 1.13 gives no compositing control for it, and nothing else keeps a removed item on screen. Fade-ins are buffer-free.
  - The artwork cover is drawn as two plain draws (art, scrim), so mid-dissolve the scrim fades with the art instead of staying under it. Visible only for the 0.45 s of the dissolve.
  - The artwork is instant only when Backdrop already showed it (the cover reuses its decoded bitmap, last 3 kept). Otherwise it is loaded from Coil, and the screen is black until then.
  - Library-grid watched marks refresh lazily: the visible window is patched after a data change.
  - `restoreDisplayMode` runs when the player is disposed, not during the exit's black dip. This is a no-op on the target TV, which has a single display mode.
  - Kotlin 2.5 `RETURN_VALUE_NOT_USED` warnings (`runCatching`/`getOrPut` used as statements).

### Decided, not doing (2026-12-04)
- Coil 3 (new package and API, little gain here) and OkHttp 5 (Coil 2 is built against OkHttp 4).
- Migrating the deprecated APIs kept with suppressed warnings: `BringIntoViewSpec.scrollAnimationSpec` (ui/Scrolling.kt, still honoured by Compose 1.13), `LazyListPrefetchStrategy(nestedPrefetchItemCount)` (HomeScreen `rememberRow`), the `focusRestorer { … }` lambda (DetailScreen `focusRestorerLazy`), `BasicTextField(value, onValueChange)` (SearchScreen). Each replacement changes behaviour for no visible gain; revisit only if a Compose upgrade drops them.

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
