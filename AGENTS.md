# Shelf: guide for agents

Shelf is an Android TV home-screen launcher written in Kotlin with Jetpack Compose for TV. It:
- shows a Plex or Jellyfin library (hero, Up Next, apps row, Recently Added, Movies/TV grids, detail pages)
- shows the account's Plex Watchlist on Home, with trailers and Download through Seerr for what the library lacks
- plays titles with Media3
- launches TV apps and HDMI inputs
- provides a screensaver (`ShelfDream`)

**Where things stand:** read `CHANGELOG.md` first. Its `[Unreleased]` section lists the open items, unverified behaviour and deliberate trade-offs.

## Build, install, verify
- Build: `./gradlew :app:assembleRelease`. R8 is on, and the APK is signed with the debug key.
- Install on the TV: `./scripts/install.sh <tv-ip>`. It installs over adb, AOT-compiles, makes Shelf the home app and sets the screensaver. Undo with `./scripts/install.sh <tv-ip> --undo`.
- Unit tests: `./gradlew :app:testDebugUnitTest` (JVM, JUnit 4, `app/src/test`) cover the pure logic (request building and the `debug.shelf.ds` hook, the decision parser, the player's rules, the stereo downmix, track names, stream offsets). Lint: `./gradlew :app:lintRelease` (no `"level": "error"` in `app/build/reports/lint-results-release.sarif`). `.github/workflows/ci.yml` runs both and the release build. Everything else, the player and the UI, is verified by building plus checking on the TV. To check whether the TV has crashed:
  - crash log: `adb -s <ip>:5555 logcat -b crash -d`
  - screen: `adb exec-out screencap -p`. Video planes show as black, and so does a TV in standby (`dumpsys power | grep mWakefulness`).
- Test hooks, set over adb as system properties and read through getprop (`data/DebugProps.kt`); unset, they change nothing:
  - `adb shell "setprop debug.shelf.ds 'k=v&k=v'"`: replaces, adds or (empty value) removes direct stream parameters; read at each new session.
  - `adb shell setprop debug.shelf.noaudio 1`: **silent testing.** Every player Shelf builds (the film's, a background trailer's) has its audio track type off, so no audio output is opened at all (a muted TV still passes a bitstream to the sound system). Read at the app's start and whenever Shelf comes to the foreground from another app or standby: HOME does nothing for it while Shelf is in front already. Set it, restart Shelf (`am force-stop dev.shelf.tv`, then start it) or come back from another app, and check `adb logcat -s Shelf` for `debug.shelf.noaudio=1: every player is built without audio` before the first play (each player then logs `player without audio`). A YouTube trailer is another matter: YouTube's player keeps its audio track and is only told to be muted (`mute`), read when it opens. On the emulator (WebView 113) that opened no audio output either and asked for no audio focus; on the TV check `adb shell dumpsys audio` once before relying on it. Without an audio track Media3 does not tunnel the video, and the `audioTrack`/passthrough lines stay empty. Clear with `setprop debug.shelf.noaudio ''`.
- Debug builds only: `adb shell am start -n dev.shelf.tv/.MainActivity --es debug_server <url> --es debug_token <token>` (or `debug_jellyfin`) points Shelf at a server without plex.tv; `--es debug_cloud http://<host>:<port>`, alone or in the same intent, replaces both plex.tv online services (Watchlist, search, item, trailers) for that process, so a pretend account token never leaves the network.
- Tests on the TV change the server's user data (a title's saved position, play count, last played). Note the title's `UserData` before and put it back after (`POST /UserItems/<id>/UserData?userId=<user>` on Jellyfin).

## Code map (`app/src/main/java/dev/shelf/tv/`)

| File | What it holds |
|---|---|
| `MainActivity.kt` | `Root`: layered screens; Home always composed underneath; per-tab content; key-repeat throttle; `SpotlightBackdrop` |
| `ui/ShelfViewModel.kt` | navigation stack, Plex state, refresh, app pins, playable prefetch, logos/IMDb cache. New members go in the region they belong to. The `init {}` block must stay last. |
| `ui/HomeScreen.kt` | hero, Home rows, library grids |
| `ui/HomeRules.kt` | how Home is read and what a failure changes, as pure functions (a failed part keeps what was shown, what is saved, retries, the "not answering" line, a grid's note); unit tested |
| `ui/WatchlistRow.kt` | Home's Watchlist row |
| `ui/WatchlistStore.kt` | the Plex Watchlist's state, held by the ViewModel as `watchlist`: list and details, changes made on the TV, which titles the library has, the Seerr sign-in and requests |
| `ui/WatchlistRules.kt` | the Watchlist's decisions as pure functions (what Download says and does, pending changes, seasons); unit tested |
| `ui/FilmDeletion.kt` | deleting a film: what is asked before the question (`ask`), what is asked again and done after it (`delete`), `DeletedFilms`, the films that stay hidden until the library has noticed, and `OpenDeletes`, the deletes whose end is not known yet (both in Prefs); tested against a pretend server |
| `ui/DeleteRules.kt` | its decisions and every text of it as pure functions (which film may go, which Seerr row is that film, what an answer means, when a film is shown again); unit tested |
| `ui/SearchScreen.kt` | Search: the field, Speak, the results |
| `ui/SearchRules.kt` | what Speak and the field decide, as pure functions (how Speak listens here, what each event of the recogniser does to the words and the line, when the words are selected, what Left and Right do); unit tested |
| `ui/VoiceListener.kt` | Speak's listening inside Shelf (`SpeechRecognizer`, the TV's default speech service), its state and release |
| `ui/CatalogPage.kt` | the title page of a title that is not in the library (trailer, Download, Add/Remove) |
| `ui/TrailerScreen.kt` | keys and overlay over Plex's trailer watched with sound (the backdrop's own player plays it) |
| `ui/YoutubeTrailer.kt` | a YouTube trailer watched with sound: its screen and keys, and `YoutubePlayer`, the WebView with YouTube's embedded player |
| `ui/TrailerRules.kt` | that trailer's decisions as pure functions (the video id of an address, what the player's page tells, which error the YouTube app gets, when it is given up); unit tested |
| `ui/DetailScreen.kt` | title page |
| `ui/PlayerScreen.kt` | player UI and logic |
| `ui/PlayerRules.kt` | the player's decisions as pure functions (where a skip may land, what credits offer, the countdown, the end of the file, hold-to-seek, `finished`, error texts (what happened and what to do, never a code or an exception's name: `playbackFailureText`, `loadFailureText`, `connectFailureText`; Seerr's is `seerrFailure` in WatchlistRules), and `requestFailure`: the one place that tells a server that did not answer from one that refused); unit tested |
| `ui/PlaybackReports.kt` | playback reports to the server: the newest of each title it did not answer to is kept (`reports.json`, also over a restart) and sent when it answers again, and `OwedClient` puts it on top of every answer until then; tested against a pretend server |
| `ui/DirectStream.kt` | pure helpers of the direct stream (embedded subtitle choice, which subtitle stream a player track is, stream offsets, decision key, multichannel-PCM test); unit tested |
| `ui/PlayEngine.kt` | builds every player and preloads the stream a title page's Play would start (one `DefaultPreloadManager` shared with the player); direct-play MediaItem and track-choice helpers; the data source factories |
| `ui/Components.kt` | Backdrop, TrailerVideo, cards, AppTile, TopBar, Clock |
| `ui/FocusMemory.kt` | per-screen focus memory (`remembersFocus`, used by every tile). Which tile the user is on: `place()`, not `lastKey()` (focus passes through the tab bar while a menu closes). `KeepFocus`: a list that can change under the focus hands it on. `keepsColumn` (a held Up or Down in a grid) and `onPlayKey` (the remote's Play on a tile or a page) |
| `ui/FocusRules.kt` | the focus and key decisions as pure functions (who takes over from a tile that left, when the focus is lost, when a row goes to its start, when a pill opens its tab, what Back does first, which OK counts for nothing, when a held key waits in a grid); unit tested |
| `ui/Scrolling.kt` | BringIntoView springs, `Glide` easing |
| `ui/Motion.kt` | sheen effect, `fadeWithoutBuffer`, `FadeVisibility`, list-item fade-in (`rememberAddedKeys`, `fadeInIfAdded`) |
| `seerr/` | SeerrClient (Seerr's API, sign-in with the Plex account) and its models |
| `plex/` | PlexClient (API, URLs), models, `PlexCatalog` (titles known to Plex online, keys prefixed `pd:`; image resizer), `ParallelHttpDataSource` (multi-connection direct play), BIF scrub thumbnails |
| `server/` | `MediaClient` (what the app asks of either server; PlexClient and JellyfinClient implement it), `HidingClient` (either client without the films just deleted; `clientFor` returns it inside `OwedClient`, see `ui/PlaybackReports.kt`), LAN discovery, `CrossServer` (a Jellyfin title's copy on Plex) |
| `jellyfin/` | JellyfinClient (API, URLs, direct stream, trickplay) and the mapping of its items into the app's models (every id prefixed `jf:`) |
| `net/Http.kt` | the single shared OkHttpClient. Derive variants with `newBuilder()`. |
| `ShelfApp.kt` | Application: Coil ImageLoader and the package watcher |
| `apps/` | `AppsRepo` (installed apps and HDMI inputs, the pinned ones first), `AppPins` (the pin order as pure functions: a pin that cannot be resolved now keeps its place) |
| `data/` | Prefs, `HomeCache` (the `home.json` snapshot of Home; Jellyfin's is `home-jellyfin.json`), `WatchlistCache` (`watchlist.json`), `ListFile` (a short list in a file of its own), and `DebugProps` (the adb test hooks) |

## Target device (verified over adb)
- Sony BRAVIA XR A80J (Google TV), Android 12. It reports the model "BRAVIA 4K VH2". It is the only TV Shelf is tested on.
- The UI surface is 1920×1080, upscaled; only video is 4K. Art sizes are therefore 1080p-based on purpose.
- One display mode, 3840×2160 @ 60 Hz, so frame-rate switching is a no-op. With tunneling, the TV paces 24p itself.
- The GPU is fill-rate bound. The slow SoC also makes main-thread work show up as dropped frames.

## Rules that keep it fluent
- Fade big layers with `CompositingStrategy.ModulateAlpha`. Default compositing allocates a full-screen offscreen buffer while 0 < alpha < 1.
- No per-frame allocations or `onGloballyPositioned` in hot paths such as cards and rows. Read fast-changing state in the draw or layout phase, not in composition.
- A SurfaceView (player, trailer) ignores Compose alpha. To fade video, draw something above it and fade that instead.
- The title-page preload (`PlayEngine`) touches no decoder and no audio output: network, container parse and sample buffer only, a few seconds past the start. Only the one player may hold hardware (a trailer may be playing, and the movie player uses tunneling and passthrough audio).
- Never call `ExoPlayer.release()` on an interaction path: it blocks the main thread for up to 500 ms. Call `stop()` now and release later.
- Never set `canFocus = true` from an outer `focusProperties`. The outermost value wins and turns focus groups (rows) into targets. Only ever set `false`.
- Image decode, JSON decode and PackageManager queries stay off the main thread.
- Never use `AnimatedVisibility(fadeIn/fadeOut)` or default `animateItem` fades: use `FadeVisibility` and `fadeInIfAdded` (ui/Motion.kt), which fade with ModulateAlpha. animateItem's fade-out is the one default fade left (nothing else keeps a removed item on screen).
- The screen is kept on by a view only (`keepScreenOn`, while something plays), never by the window. Android makes the flag of the moment permanent whenever the activity comes back; `MainActivity.onPostResume` takes it off again. Check: `dumpsys power` has no `SCREEN_BRIGHT_WAKE_LOCK 'WindowManager'` with a film paused, or on Home.
- Play transition: the default is "Cut to Black" (the user prefers it: with the dissolve they saw art, a black frame, art again, then the film). "Artwork Dissolve" (Settings → Playback; the title's art covers the video from Play, then dissolves into it at the first steady frame) stays selectable and must keep behaving as it did. `Prefs.playDissolve` uses the key `play_transition_dissolve`, not the 1.3-1.4 `play_dissolve`, so a stored old default is ignored.
- Motion: calm, Apple-TV-like. Use the `Glide` easing and critically damped springs for scrolling. Keep current timings unless asked.

## Rules of the Watchlist
- Nothing downloads unless Download was pressed on the TV; adding to the list never does. The Plex token goes to Seerr only after a press while the screen named that host.
- A library that could not be asked is never "not in the library": no Download then (`downloadState`, the one place that decides).
- A failed read never empties the list. Everything of the Watchlist belongs to the Plex account: every sign-out path calls `watchlist.reset()`.
- A `pd:` key is never sent to a media server.
- The page and the hold-OK menu of a title that is not in the library always lead with its trailer (`trailerWay`), never with Download or Remove: a second quick OK must do no harm.
- Where a trailer comes from is decided in `trailerWay` alone: Plex's own, else the YouTube video Seerr names, else YouTube's search. "Not heard yet" is not "none": a press waits for the answer (`playTrailer`).
- A quick double OK counts once (`DOUBLE_PRESS_MS`): `ActionButton(toggles = true)` for a button whose next press does the opposite, `rememberSettled` for a screen or question whose first button does something, `enterNew` (ShelfViewModel) for a screen that must not open on the button it was left on, `runFromMenu` for a menu's entry. An OK that opened or closed a screen is guarded for every screen by the root (`strayOk`, `Arrival.sinceChange`); a step inside a screen that puts another button under the focus needs its own `rememberSettled`. A quick second Back after one that closed something (`strayBack`): with a further screen to close it is dropped only as a bounce (`BACK_BOUNCE_MS`, two Backs to leave two screens are meant); on the place come back to it does nothing for `DOUBLE_PRESS_MS` (it would go to the top of the list or to the Home tab). Whatever closes by Back outside the root's handler tells it (`Arrival.left`). Test both with presses 100 to 450 ms apart, as a thumb makes them.
- What holds focus gives it back before it leaves the screen (`ContextMenu` as it starts to fade, `TrailerScreen` by keeping its last show): once it has gone, the framework picks a tile of its own first and Home scrolls there.
- Focus enters the tab bar on the open tab (`TopBar`): a pill opens its tab by keeping focus for `TAB_REST_MS` (or by OK or Down), so focus passing through (a tile that leaves the screen) must not land on another one. `vm.tab` is the open tab, never the one passed over.

## Rules of deleting
- One route: Seerr's `DELETE /media/{id}/file`. Never Plex's or Jellyfin's own delete, never Radarr or a torrent client. Films only (`mayDelete`).
- The film is its TMDB number from the library's own item, and Seerr's row must be a movie with that number and a Radarr entry (`deleteTarget`). Never the title, never a number from a search. When the row names its title in the library (`ratingKey`, `jellyfinMediaId`), that has to be the one on screen.
- A row number means something at one Seerr and account only (`DeletePlan.at`): every call about it goes through `at`, which looks at the session it is given, a new sign-in's too, before anything is sent.
- Only a library of the user's own (`PlexServer.owned`): the Plex account owns it, or the Jellyfin user is an administrator there. Not known is no.
- Nothing is sent without the question that names the film: one card, with Cancel first and focused, then Delete. What was true before the question is read again after it, and what the question said of the marks (`watchedWords`) must still hold.
- After the yes there is no card any more, and nothing stops it: not leaving the page, HOME or standby. The film's page and tiles say that it is under way (`isDeleting`). Every end, and every "no" before the question, is told by `tellDelete`: in the line of the film's page, which has room of its own, until the next press on Delete or until the page is left; anywhere else in a notice.
- First the record, then the delete: a watched film goes only after the Plex account confirmed "watched" (`markSeenOnline`). A film that is not watched is never marked.
- "Deleted" is said only after Seerr's 204, or when Seerr's row or the library says the file is gone. A row that said "deleted" before proves nothing (Seerr keeps that status while Radarr fetches the film again).
- After no answer or a 5xx (`mayBeTaken`) a file that is still there proves nothing either: Radarr may be at it. The film stays on screen, Shelf says that it does not know yet, and `settle` finds out after `DELETE_GRACE_MS`.
- A delete is on disk (`OpenDeletes`) before Seerr is asked and leaves it when its end is known. After a restart `lookAt` goes on with it. It is only looked at again, never sent again: a second DELETE needs a new yes on the TV. While it is open nothing says "deleted", "not deleted" or "Downloaded" of that film (`busyLine`, `DownloadState.DeleteOpen`).
- Seerr's row of a deleted film can stay "available" with the number of the film that went (`isOldRow`, by `DeletedFilm.radarr`): it is read as "deleted". Another number is a new download: believed, never touched. The row is set to "unknown" (`SeerrClient.forgetRow`) only in `WatchlistStore.freeRow`, in the path of a press on Download, after a fresh look at it. When that fails, no request is sent.
- Everything the app reads from a library goes through `clientFor`, so a deleted film is hidden in one place (`HidingClient`). Do not use the raw clients for lists. Paging counts what the server sent (`LibraryPage.rows`), not what is left of it.
- A film that exists must never stay hidden: after `DELETE_GRACE_MS` its file is asked for until the server answers (`look`), for every record at the start and when a server is back (`lookAt`), and a film that has one is shown again. What comes too early is postponed, never skipped. A copy with another key does not bring the deleted title back (`DeletedFilm.only`).
- Texts on screen are true for every set-up: Radarr deletes the film's file. Nothing about torrents or free space.
- A menu entry that changes the card in place is followed by the same card under a new `menuSeq`: a press that still reaches an old entry counts for nothing (`ContextMenu`). Without that a double OK on Delete closed the question or played the film. A card that closes by itself (a "no", or its film has gone) drops the OK meant for it, one that is down already too (`closeMenuUnasked`, `pressedBeforeClose`).
- A title's page that the server answers with "no such title" (404) is not asked for again: Radarr tells Plex of a deleted film before Seerr has answered Shelf.
- The account's marks (`loadSeen`) are asked for once a day for each title, a few at a time, never for each tile.

## Rules of the YouTube trailer
- Only YouTube's own embedded player, as it is: no streams taken out of it, no advertisement blocked, and nothing of Shelf's drawn over it once it plays (notices wait: `youtubeOnScreen`). Its cover is the title's art, gone the moment there is something to see.
- The page's address is `https://<application id>`: YouTube asks an app's WebView to say who it is that way (its error 153 is a page that does not).
- The video id comes from another server. Only `youtubeId` makes one, and nothing else goes into the page. The page gets no Shelf data, and talks to Shelf over a message port that YouTube's frame does not get (no `addJavascriptInterface`, so nothing for R8 to keep).
- The WebView lives as long as the trailer is open: not made ahead, not kept. `YoutubePlayer.close()` runs from the lifecycle's stop too, as nothing is recomposed then. `onRenderProcessGone` has to be handled: without it Shelf, the home screen, dies with the page.
- The keys are Shelf's; the WebView can take no focus.
- Whatever goes wrong ends where the trailer was opened: a forbidden embed (101, 150) in the YouTube app, all else with a short notice, a picture that stands still after `TRAILER_STUCK_MS`.
- Loading the WebView's code is the slow part of the first one and happens off the main thread (`warmUp`).

## Rules of Search
- Speak listens inside Shelf (`RECORD_AUDIO`, asked at the first press). Another app's voice screen is only for a device without a speech service: the TV's own stays open with the words in it and returns nothing.
- The microphone is never left open: every way out (result, error, Stop, Back, an arrow, HOME, standby, another screen) ends in `VoiceListener.stop()`, and nothing starts by itself afterwards. A new way out calls it too. A service that goes quiet is given up on (`VOICE_START_MS`, `VOICE_QUIET_MS`).
- Entering the field (focus, or OK for the keyboard) selects all the words; Left and Right put the cursor, and OK then leaves it there. A keyboard coming up moves the cursor to the end by itself: `keyboardTookSelection` gives the selection back.
- With a real remote Compose's text field takes Left, Right and OK for itself; adb's keys are a virtual device and do not show that. Test the field with a `uinput` D-pad; on the TV (Android 12) with `hid` and a consumer-page descriptor (Menu Up, Down, Left, Right, Pick). A HID keyboard would hide the on-screen one.

## Rules of the focus
- Something on screen always has the focus. A list, row or line of buttons that can change under it gets a `KeepFocus` (one per screen or tab, outside the lazy item that may leave). The root's safety net (`focusLost`) also takes it off Home's tile when the screen on top has not: the root swallows the arrows and OK meanwhile.
- The focus moves only when the person moves it, or when its tile has left: then to a neighbour (`focusAfterChange`), never to the screen's first tile.
- After the player the focus is on the show's card in Up Next, however many episodes ran: `leftInUpNext` (ShelfViewModel) shows at once what the server will send (`upNextAfterPlaying`) and holds an older answer to it until the final report is in; a refresh that comes while the player is still up follows the show (`watching` in `focusAfterChange`). A title marked from the menu is not followed: the person stays where they are.
- A tile that left while a page lay over it and is back when the page closes has the focus again (`FocusMemory.returned`).
- Home's hero shows a title of Home whenever Home is in front (`homeHero`, `HomeHeroStays`): a tile of Home with a title tells its focus with `onHomeTile`, never by setting `spotlight` alone.
- Asking for the default tile (`pending = DEFAULT`) brings its screen to the top (`DefaultTileInView`). A lazy list or grid whose default tile can be scrolled out of view needs one: it comes back at the scroll it was left at (`SaveableStateProvider`), a tile out of view is not composed, and nobody answers (1.10.1: Search left scrolled down opened dead, every time).
- A title page opened anew starts on Play at its top; one come back to is as it was left (`HeroHandoff.anew`, from `Arrival`).
- Home lands on `homeLanding`: Up Next, else the button of the line in its place, else the first app. While that line is there Home stays at its very top for Apps (`homeScroll`), so it can be read. A focus nobody moved follows when the landing changes (`followsLanding`).
- A held Up or Down in a grid waits while the row it goes to is not laid out (`keepsColumn`): the lazy grid builds such a row one tile at a time, the last one first, and the focus took that one. Only a held key's repeats wait, never a single press.
- The remote's Play or Play/Pause plays what has the focus (`onPlayKey`: a film or an episode starts, a show or a title that is not in the library opens its page). While another app plays sound (`musicElsewhere`) the key is left to that app. A new tile that stands for a title gets `onPlayKey` too.
- A held Back is one Back in the player.
- Marking a show or a season as a whole asks first (`markAllQuestion`), and so does Sign Out (`askSignOut`). A question asked from an open menu changes the card's entries in place, so the focus never leaves the card.

## Releasing (version every delivered change)
1. Bump `versionName` (SemVer) and `versionCode` (+1) in `app/build.gradle.kts`.
2. In `CHANGELOG.md`, add a dated version section. Say what was delivered, its verification level, and the commit refs. Move resolved items out of `[Unreleased]` and add new open items there.
3. Commit, with a subject line and at most 1-2 body lines.
4. Create an annotated tag: `git tag -a vX.Y.Z -m "Shelf X.Y.Z: <summary>"`.
5. Build the release APK, install it, check the crash log, and record the verification level.
6. Publish: `git push origin main --tags`. Then create a GitHub release for the new version (`gh release create vX.Y.Z shelf.apk --title "Shelf X.Y.Z" --notes-file <notes>`), with the APK attached under the exact name `shelf.apk` (copy `app-release.apk` to that name). The README and INSTALL_WITH_AI.md link to `releases/latest/download/shelf.apk`. Versions before 1.5.1 were never public: they have tags but no releases.
