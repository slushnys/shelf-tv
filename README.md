# Shelf

**Your TV's home screen, now with 100% fewer ads and 100% more of the movies you actually own.**

Look, your TV came with a home screen. It is very excited to show you things. Things you did not ask for. Things that cost $9.99 a month. Meanwhile your own Plex library, the one you spent years lovingly curating, sits three menus deep inside an app that takes its sweet time to open.

Shelf fixes that. Turn the TV on and you land on *your* stuff: what you were halfway through, what just got added, your apps and your HDMI inputs. No Plex app required. Shelf signs in to Plex, browses your library and plays it with its own player, and a 4K Dolby Vision movie starts in about 1.6 seconds. We timed it. With logs. Like adults. (It used to take 4-5 seconds, which is long enough to question your life choices.)

Built by one human and a suspicious number of AI agents. Undo included, because trust issues.

![Home: hero, Up Next and Apps](docs/screenshots/home.jpg)

Technically, Shelf is an Android TV / Google TV launcher: installing it replaces your TV's stock home screen. And yes, you can put the old one back.

> **Supported TV: Sony BRAVIA XR A80J. That's the whole list.** It is the one TV Shelf has been built, installed and poked at. Other TVs might work, and [Supported TVs](#supported-tvs) has some educated guesses, but nobody has tried them yet. Be the first. Report back.

## What you get

- **A home screen that is actually yours.** A big hero for whatever you are hovering over, an Up Next row (press OK and it just plays, no questions asked), your apps and HDMI inputs, and Recently Added rows for Movies and TV.
- **Movies and TV Shows tabs.** Your whole library in grids, sorted by Recently Added, A-Z or Release Date. Alphabetical order: still undefeated.
- **Your Watchlist, on the big screen.** Saw a film on your phone? Add it to your Plex Watchlist there and it shows up on the TV by itself. Watch the trailers from the couch with sound (in one of Plex's own, Right goes on to the next title), including the ones only YouTube has if you run Seerr (Right jumps ahead 10 seconds there), and Back brings you right back. Keep what looks good, remove the rest. No typing: press **Speak** and say a title.
- **Download, if you run Seerr.** A title you do not have gets a Download button, which asks your [Seerr](https://seerr.dev) for it (and Radarr or Sonarr take it from there). Nothing downloads unless you press it, and you get 5 seconds to change your mind.
- **Delete, for when you are done with it.** Hold OK on a film (or open its page) and pick Delete. Shelf asks first, by name, with the safe answer in front, and then has Seerr and Radarr delete the film's file. There is no undo for this one. If you watched it, your Plex account keeps that, so its page still says "Watched" years later. Films only: shows are safe, however bad the last season was.
- **Title pages.** Cast, ratings, Play / Resume / Start Over, Mark Watched, Trailer, seasons and episodes, and that same trailer playing muted behind it all like a very polite fireplace.
- **A player built for the couch.** Direct play of your files, Skip Intro and Skip Credits (you're welcome), scrubbing thumbnails, audio and subtitle tracks, and the next episode lined up before you can reach for the remote.
- **Suspiciously fast starts.** Rest on a title for a second and Shelf quietly loads its first few seconds. By the time you press OK it is basically already playing: about 1.6 s for 4K Dolby Vision, and most of that is your TV putting on its HDR sunglasses.
- **A screensaver.** Your library's artwork, the title and the clock. Like an art gallery, but every painting is a movie you swore you would finish.
- **Search** (your library, and with a Plex account also everything Plex has heard of). **Speak** listens right there, through the TV's own speech service; the first press asks for the microphone permission. There is also a **context menu** (hold OK on a card), and **settings** for people who like settings: the player, the play transition, preloading, tunneled playback and subtitle size.

## Screenshots

| | |
|---|---|
| ![Home, Recently Added rows](docs/screenshots/home-recently-added.jpg) Home, the Recently Added rows | ![A movie page](docs/screenshots/movie-page.jpg) A movie page |
| ![A show page with seasons and episodes](docs/screenshots/show-page.jpg) A show page: seasons and episodes | ![Context menu](docs/screenshots/context-menu.jpg) Hold OK on a card for the context menu |
| ![Movies tab](docs/screenshots/movies-tab.jpg) The Movies tab | ![TV Shows tab](docs/screenshots/tv-shows-tab.jpg) The TV Shows tab |
| ![Screensaver](docs/screenshots/screensaver.jpg) The screensaver | ![Settings, playback](docs/screenshots/settings.jpg) Settings, playback options |

Captured from a Sony BRAVIA XR A80J over adb. No player shots: video shows up black in a screen capture. It is not broken, it is just camera shy.

## What you need

- A **Plex Media Server** or a **Jellyfin server** with at least one Movies or TV Shows library. Music, photos and live TV are not shown. Shelf has a type.
- A **Plex account** or a **Jellyfin user**. First launch looks for servers on your network, then shows a short code: type it in at [plex.tv/link](https://plex.tv/link) for Plex, or under Settings → Quick Connect in another Jellyfin app. Nobody types a password with a TV remote, we are not monsters.
- A **supported TV** (see below), on the same network as your computer while you install.
- For the Watchlist: a Plex account (also when the library is Jellyfin's). It is read from plex.tv, so it needs the internet.
- Optional, for Download: **Seerr** set up with Plex sign-in. Shelf looks for it on your media server's machine (port 5055); if it lives elsewhere, type its address once under Settings. Turn Seerr's Auto-Request off unless you want everything on the Watchlist downloaded by itself (Shelf tells you when it is on).
- Optional, for Delete: the same **Seerr**, with **Default Server** turned on for your Radarr (Seerr: Settings, Services, Radarr) and an account that may manage requests. The film has to be in Radarr, and the library has to be yours: a Plex server your account owns, or a Jellyfin server you administer. Shelf does not talk to your torrent client: if a torrent still holds the same file, removing it (and getting the space back) is up to your own set-up. A film you delete but leave on the Watchlist comes back if Auto-Request is on.
- A **computer** with `adb` (Android platform-tools) to install. Never heard of it? That is fine, the [AI install prompt](INSTALL_WITH_AI.md) sets it up for you.

## Supported TVs

**Tested: Sony BRAVIA XR A80J.** Google TV on Android 12. It reports its model as `BRAVIA 4K VH2`, the platform Sony's 2021 Google TV models share. It has a 4K panel, Dolby Vision and DTS passthrough, and Shelf is tuned for its speed and its single 3840x2160 @ 60 Hz display mode.

Everything below is **untested**. These are educated guesses from the app's `minSdk` and from what `scripts/install.sh` assumes. Think weather forecast, not warranty.

| Device | Likelihood | Why |
|---|---|---|
| Other Sony Google TV models | Likely | The same software platform as the A80J, and the install script was written against Sony's launcher packages. |
| Other Google TV devices (Chromecast with Google TV, TCL, Hisense, Philips, onn. and others) | Plausible | Shelf is a normal leanback home app (`minSdk` 26, Android 8.0 and up). The script disables Google TV's `launcherx` and `tungsten.setupwraith` packages. A maker may block disabling them, or ship a different one. |
| Classic Android TV (non-Google-TV) | Plausible | The script also lists the Android TV home packages (`tvlauncher`, `tvrecommendations`). Those were not exercised on a real TV. |
| Fire TV, Roku, Apple TV, Samsung (Tizen), LG (webOS), phones and tablets | No | Different operating systems, or no Android TV home-screen role to take over. |

Playback depends on the TV, not only on Shelf:

- **Tunneled playback, Dolby Vision, HDR and DTS / Dolby audio passthrough** work only where the TV's decoders and audio path support them. If a title shows no picture or no sound, turn **Settings > Playback > Tunneled Playback** off.
- **Frame-rate matching** needs a TV with more than one display mode. The A80J has one, so the TV paces 24p itself there.
- The UI is drawn at 1920x1080 and upscaled, and was tuned on a slow chip. A faster TV should do at least as well.

If you try Shelf on another TV, tell us what happened. Good, bad or weird, all reports welcome.

## Install

### Easiest: let an AI agent do it

You are probably on speaking terms with an AI already. Put it to work. Open this repository's folder in an agent that can run shell commands on your computer (Claude Code, Codex CLI, Gemini CLI or similar) and say:

> Use INSTALL_WITH_AI.md to install Shelf on my TV.

[`INSTALL_WITH_AI.md`](INSTALL_WITH_AI.md) is written for an agent that has never heard of Shelf. It explains what Shelf is, asks for your TV's IP address, walks you through the few steps only a human holding a remote can do, then installs, checks and troubleshoots. It asks before it changes anything on your TV. Manners.

### By hand

For people who read the manual before assembling the furniture:

1. **Get the APK.** Download [`shelf.apk`](https://github.com/slushnys/shelf-tv/releases/latest/download/shelf.apk) from the [latest release](https://github.com/slushnys/shelf-tv/releases/latest) and save it as `app/build/outputs/apk/release/app-release.apk`, which is where the script looks (create the folders). Or build it yourself (see [Building](#building)): `./gradlew :app:assembleRelease` puts it there for you. Both are signed with a debug key, which is fine for installing it yourself. Switching between the released APK and your own build means uninstalling Shelf first, because the keys differ.
2. **Prepare the TV.**
   1. Settings > System > About: click **Android TV OS build** (or **Build**, the name varies) seven times to unlock Developer options.
   2. Settings > System > Developer options: turn on **USB debugging**, and **Network debugging** if the TV lists it. The names differ a little between TVs and software versions.
   3. Note the TV's IP address (Settings > Network).
3. **Get `adb`.** Download Google's [platform-tools](https://developer.android.com/tools/releases/platform-tools) and unzip them. `install.sh` looks for `$ANDROID_HOME/platform-tools/adb`, so point `ANDROID_HOME` at the folder that contains `platform-tools/`. It defaults to `~/Library/Android/sdk`, the macOS Android Studio location.
4. **Run the script** from the repository root, with the TV on:
   ```sh
   ./scripts/install.sh <tv-ip>
   ```
   The TV asks "Allow USB debugging?". Tick **Always allow** and press OK. The script then:
   - installs the APK and compiles it ahead of time, so the first start is quick
   - **disables the stock home-screen packages** it finds (Google TV's launcher, or the Android TV home and its recommendations), so that Shelf becomes the home app
   - makes the Shelf screensaver the TV's screensaver, and saves the old one for undo
   - presses HOME
5. **Sign in.** Pick the Plex or Jellyfin server Shelf finds, and it shows a code. Enter it at [plex.tv/link](https://plex.tv/link) (Plex) or in another Jellyfin app under Settings → Quick Connect (Jellyfin; user name and password work too), and your library appears. Settings → Media Server switches between the two later.

On Windows, run the script in WSL or Git Bash, or run the same `adb` commands by hand. [`INSTALL_WITH_AI.md`](INSTALL_WITH_AI.md) lists them.

### Undo

Changed your mind? No hard feelings. Mostly.

```sh
./scripts/install.sh <tv-ip> --undo
```

This re-enables the stock home screen, restores the previous screensaver and presses HOME. Shelf stays installed as an ordinary app. To remove it as well: `adb -s <tv-ip>:5555 uninstall dev.shelf.tv`. Nothing about this is irreversible, and you never need a factory reset.

## For developers

Still here? Excellent. This is the part with fewer jokes and more `CompositingStrategy`.

### Stack

- **Kotlin 2.5** and **Jetpack Compose for TV** (`androidx.tv:tv-material`, Compose BOM 2026.11.01), one Activity.
- **Media3 / ExoPlayer 1.11** for playback, with HLS as the transcode fallback.
- **OkHttp 4** (one shared client in `net/Http.kt`), **Coil 2** for images, **kotlinx.serialization** for JSON, **Palette** for artwork colour.
- No dependency injection and no Plex SDK: `PlexClient` talks to the Plex HTTP API directly.
- Android Gradle Plugin 9.5, Gradle 9.9, `minSdk` 26, `targetSdk` 35, `compileSdk` 37.1. R8 and resource shrinking are on for release.

### How it fits together

- `MainActivity.Root` layers screens. Home is always composed underneath, so going back to it costs nothing. A key-repeat throttle keeps a held D-pad from outrunning a slow chip.
- `ShelfViewModel` owns the navigation stack, Plex state, refresh, app pins, playable prefetch, and the logo and IMDb caches.
- `HomeCache` keeps a `home.json` snapshot of Home, so the screen has content before the network answers.
- `PlexClient` signs in with a plex.tv PIN, finds your servers (preferring local connections, falling back to HTTPS and relay), and builds direct-play and transcode URLs. Direct play is the default. A server-side HLS remux or transcode is used only for files the TV cannot play.
- `ShelfDream` is the screensaver (a `DreamService`) and draws library artwork with the title and the clock.

### Performance

The target TV is fill-rate bound with a slow chip, so the app is built around not doing work.

- **Preload.** Resting about a second on a movie or episode tile, or opening its page, loads that title's first seconds (network, container parse and buffer only, no decoder). Play adopts it. Built on Media3's `DefaultPreloadManager`, one preload at a time, dropped when you leave. Measured on a 4K Dolby Vision title: first frame at about 1.6 s, against 4-5 s before.
- **Parallel direct-play reads.** `ParallelHttpDataSource` reads file parts over several connections with read-ahead, so one slow TCP stream does not cap a high-bitrate remux.
- **Tunneling.** With tunneled playback the TV's video chip paces frames itself, which keeps 24p film motion smooth. It is a setting, and off is the safe fallback.
- **`CompositingStrategy.ModulateAlpha`** for every big fade. The default allocates a full-screen offscreen buffer while 0 < alpha < 1. `FadeVisibility` and `fadeInIfAdded` in `ui/Motion.kt` wrap it.
- **Baseline Profile plus AOT.** `baseline-prof.txt` is compiled into the APK, and `install.sh` runs `cmd package compile -m speed`, because sideloaded apps are otherwise only optimised lazily, up to a day later.
- **Off the main thread**: image decode, JSON decode and PackageManager queries. No per-frame allocations or `onGloballyPositioned` in cards and rows. Fast-changing state is read in the draw or layout phase.
- **Never `ExoPlayer.release()` on an interaction path.** It can block the main thread for up to 500 ms, so the player is stopped now and released later.

### Project layout

```
app/src/main/java/dev/shelf/tv/
  MainActivity.kt        Root: layered screens, per-tab content, key-repeat throttle
  ShelfApp.kt            Application: Coil ImageLoader, package watcher
  ShelfDream.kt          screensaver (DreamService)
  ui/                    ShelfViewModel, HomeScreen, DetailScreen, PlayerScreen, PlayEngine,
                         SearchScreen, VoiceListener, SettingsScreens, Components, Overlays,
                         FocusMemory, Scrolling, Motion
  plex/                  PlexClient, models, ParallelHttpDataSource, BIF scrub thumbnails
  apps/                  AppsRepo: launchable apps and HDMI inputs
  data/                  Prefs, HomeCache
  net/Http.kt            the one shared OkHttpClient
app/src/main/baseline-prof.txt
scripts/install.sh       install, make Shelf the home app, --undo
docs/screenshots/        images used by this README
AGENTS.md                guide and rules for contributors and coding agents
CHANGELOG.md             versions, open items, verification levels
INSTALL_WITH_AI.md       install prompt for an AI agent
```

### Building

You need **JDK 17 or newer** and the **Android SDK**. Platform 37.1 and a build-tools version are fetched by Gradle if the SDK licences are accepted (`sdkmanager --licenses`). Set `sdk.dir` in `local.properties`, or `ANDROID_HOME`. Android Studio does all of this for you.

```sh
./gradlew :app:assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

Then `./scripts/install.sh <tv-ip>` installs it.

### Tests and verification

There are no automated tests. A change is verified by building it, installing it on the TV, checking the crash log (`adb -s <ip>:5555 logcat -b crash -d`) and looking at the screen. `CHANGELOG.md` records, for every release, whether it was only **built**, **installed**, or **eyeballed** by a person, and keeps a list of what has not been eyeballed yet.

### Contributing, and coding agents

Read [`AGENTS.md`](AGENTS.md) first. It has the code map, the target device, and the rules that keep the UI fluent (fades, focus, threading, the player). Then read the `[Unreleased]` section of [`CHANGELOG.md`](CHANGELOG.md) for the open items and the deliberate trade-offs. Every delivered change bumps the version and adds a dated changelog entry.

## License

[MIT](LICENSE). Do what you like with it, just keep the copyright notice. Telling us what you built is optional, but it would make our day.

## Disclaimer

The serious bit, delivered with a straight face. Shelf is an independent project. It is not affiliated with, endorsed by or sponsored by Plex or Sony. Plex is a trademark of Plex, Inc. Sony and BRAVIA are trademarks of Sony Group Corporation. Other names are the property of their owners. Movie and show artwork in the screenshots belongs to its rights holders and comes from the author's own library.

Installing Shelf changes your TV's home screen and uses developer features of the TV. You do it at your own risk, although every step is reversible.
