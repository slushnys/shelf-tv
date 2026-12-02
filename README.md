# Shelf

Shelf turns your Plex library into your TV's home screen.

Turn the TV on and you land on your own movies and shows: what you were watching, what was added lately, and your apps and HDMI inputs. You do not need the Plex app. Shelf signs in to Plex, browses your library, and plays it with its own player.

![Home: hero, Up Next and Apps](docs/screenshots/home.jpg)

Shelf is an Android TV / Google TV launcher. Installing it replaces the TV's stock home screen with Shelf, and the change can be undone.

> **Supported TV: Sony BRAVIA XR A80J, and only that one so far.** It is the one TV Shelf has been built, installed and checked on. Other TVs may work, and [Supported TVs](#supported-tvs) says which and why, but none of them has been tried.

## What you get

- **Home.** A hero for the title you are on, an Up Next row (press OK and it plays at once), your Apps and HDMI inputs, and Recently Added rows for Movies and TV.
- **Movies and TV Shows tabs.** Full library grids, sorted by Recently Added, A-Z or Release Date.
- **Title pages.** Cast, ratings, Play / Resume / Start Over, Mark Watched, season pills and an episode row. A muted trailer plays behind the page.
- **A player made for the TV.** Direct play of your files, Skip Intro and Skip Credits, scrubbing thumbnails, audio and subtitle tracks, next episode.
- **Quick starts.** Resting on a title loads its first seconds in the background. On a 4K Dolby Vision title, playback starts in about 1.6 s, against 4-5 s before preloading existed.
- **Screensaver.** Your library's artwork, with the title and the clock.
- **Search**, a **context menu** (hold OK on a card), and **settings** for the player, the play transition, preloading, tunneled playback and subtitle size.

## Screenshots

| | |
|---|---|
| ![Home, Recently Added rows](docs/screenshots/home-recently-added.jpg) Home, the Recently Added rows | ![A movie page](docs/screenshots/movie-page.jpg) A movie page |
| ![A show page with seasons and episodes](docs/screenshots/show-page.jpg) A show page: seasons and episodes | ![Context menu](docs/screenshots/context-menu.jpg) Hold OK on a card for the context menu |
| ![Movies tab](docs/screenshots/movies-tab.jpg) The Movies tab | ![TV Shows tab](docs/screenshots/tv-shows-tab.jpg) The TV Shows tab |
| ![Screensaver](docs/screenshots/screensaver.jpg) The screensaver | ![Settings, playback](docs/screenshots/settings.jpg) Settings, playback options |

Captured from a Sony BRAVIA XR A80J over adb. Video planes show as black in a screen capture, so there are no player shots.

## What you need

- A **Plex Media Server** with at least one Movies or TV Shows library. Shelf shows those two library types. Music, photos and live TV are not shown.
- A **Plex account**. First launch shows a short code to enter at [plex.tv/link](https://plex.tv/link) from a phone or computer. There is no password to type on the remote.
- A **supported TV** (see below), on the same network as your computer while you install.
- A **computer** with `adb` (Android platform-tools) to install. The [AI install prompt](INSTALL_WITH_AI.md) can set that up for you.

## Supported TVs

**Tested: Sony BRAVIA XR A80J.** Google TV on Android 12. It reports its model as `BRAVIA 4K VH2`, the platform Sony's 2021 Google TV models share. It has a 4K panel, Dolby Vision and DTS passthrough, and Shelf is tuned for its speed and its single 3840x2160 @ 60 Hz display mode.

Everything below is **untested**. It is a judgement from the app's `minSdk` and from what `scripts/install.sh` assumes, not a result.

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

If you try Shelf on another TV, please say what happened, good or bad.

## Install

### Easiest: let an AI agent do it

Use an AI agent that can run shell commands on your computer (Claude Code, Codex CLI, Gemini CLI or similar). Open this repository's folder in it and say:

> Use INSTALL_WITH_AI.md to install Shelf on my TV.

[`INSTALL_WITH_AI.md`](INSTALL_WITH_AI.md) is written for an agent that knows nothing about Shelf. It explains what Shelf is, asks you for the TV's IP address, walks you through the few steps only you can do on the TV, then installs, checks and troubleshoots. It asks before it changes anything on the TV.

### By hand

1. **Get the APK.** Check the repository's Releases page, if the project has one. Otherwise build it (see [Building](#building)): `./gradlew :app:assembleRelease` writes `app/build/outputs/apk/release/app-release.apk`. It is signed with the debug key, which is fine for installing it yourself.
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
5. **Sign in.** Shelf shows a code. Enter it at [plex.tv/link](https://plex.tv/link), pick your server, and your library appears.

On Windows, run the script in WSL or Git Bash, or run the same `adb` commands by hand. [`INSTALL_WITH_AI.md`](INSTALL_WITH_AI.md) lists them.

### Undo

```sh
./scripts/install.sh <tv-ip> --undo
```

This re-enables the stock home screen, restores the previous screensaver and presses HOME. Shelf stays installed as an ordinary app. To remove it as well: `adb -s <tv-ip>:5555 uninstall dev.shelf.tv`. Nothing about this is irreversible, and you never need a factory reset.

## For developers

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
                         SearchScreen, SettingsScreens, Components, Overlays,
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

## Disclaimer

Shelf is an independent project. It is not affiliated with, endorsed by or sponsored by Plex or Sony. Plex is a trademark of Plex, Inc. Sony and BRAVIA are trademarks of Sony Group Corporation. Other names are the property of their owners. Movie and show artwork in the screenshots belongs to its rights holders and comes from the author's own library.

Installing Shelf changes your TV's home screen and uses developer features of the TV. You do it at your own risk, although every step is reversible.
