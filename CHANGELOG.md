# Changelog

All notable changes to Shelf. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), versions follow [SemVer](https://semver.org/).
Every release is an annotated git tag `vX.Y.Z`; the app's `versionName`/`versionCode` live in `app/build.gradle.kts`.

Verification levels used below:
- **built**: `./gradlew :app:assembleRelease` (R8) passes.
- **installed**: installed on the target TV with `scripts/install.sh`, launched, no entries in the crash log.
- **eyeballed**: the behaviour was checked by a person on the TV.

## [Unreleased]

### Open items
- **Eyeball 1.1–1.2 on the TV.** Nothing below has been eyeballed yet. Checklist:
  - hold the D-pad on a row; switch tabs and press Down right away; go Home → Detail → Back (the title must not dim or move)
  - background trailer fade-in; context menu (hold OK)
  - playback: start, seek far into a 4K remux, next-episode auto-advance, HOME during a movie, end of a movie, scrubbing thumbnails
  - Detail: season pills; Movies tab: sort switch
  - launching an app (zoom from the tile); screensaver
- **Upstream behaviour changes from the 1.2.0 upgrade to check:**
  - Compose 1.13 click sounds on `clickable` (follows the TV's system sound setting; opt out with `SoundEffectOnInteraction(enabled = false)`)
  - Media3 stuck-player detection: an error after 10 s in READY with no progress
  - tv-material 1.1 card rendering (edges, text sharpness on focus)
  - the Search keyboard
- **Deprecated APIs kept with suppressed warnings.** The replacements change behaviour, so migrate only with on-device checks:
  - `BringIntoViewSpec.scrollAnimationSpec` (ui/Scrolling.kt): still honoured by Compose 1.13
  - `LazyListPrefetchStrategy(nestedPrefetchItemCount)` (HomeScreen `rememberRow`)
  - `focusRestorer { … }` lambda (DetailScreen `focusRestorerLazy`)
  - `BasicTextField(value, onValueChange)` (SearchScreen)
- **Held back on purpose:** Coil 3 (new package and API, little gain here) and OkHttp 5 (Coil 2 is built against OkHttp 4).
- **Known small gaps:**
  - The player's spinner, Skip/Next pill and track panel, and `animateItem` card fades still use default compositing. These are small areas.
  - Library-grid watched marks refresh lazily: the visible window is patched after a data change.
  - `restoreDisplayMode` runs when the player is disposed, not during the exit's black dip. This is a no-op on the target TV, which has a single display mode.
  - 11 Kotlin 2.5 `RETURN_VALUE_NOT_USED` warnings (`runCatching`/`getOrPut` used as statements).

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

Verification: built, installed. Commits `cc8c214` (fixes), `723f17f` (upgrade, revertable on its own).

## [1.1.0] - 2026-12-02

Fluency and performance pass, delivered as five packages, each merged separately. A pre-step commit `859c5e1` added the shared contracts: `net/Http.kt` and `Backdrop(tintUrl)`.

### Playback (`5e76d57`)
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

### Shell / transitions (`fb86013`)
- Every full-screen layer fade uses ModulateAlpha (no offscreen buffers).
- Per-screen dimming is baked into the backdrop scrim; the overlays' black fills are removed.
- The context menu animates in and out.
- Tab content follows the focused pill after 200 ms, with a cross-fade.
- Home ↔ Detail: the title stays opaque and still.
- Spotlight reads are isolated, so Root no longer recomposes per D-pad move.
- Held D-pad repeats are throttled (90 ms, off in the player).
- Search: the speech check runs off the main thread, and results animate.

### Browse (`e13b6dc`)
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

### Visuals (`e34d85f`)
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

### Data / startup (`4471fdb`)
- `home.json` is decoded off the main thread, and the first frame is held up to 400 ms so cached Home paints at once.
- App Baseline Profile (`app/src/main/baseline-prof.txt`), and `install.sh` AOT-compiles after install (`cmd package compile -m speed`).
- `dataVersion` bumps only on a real content change, and `home.json` is rewritten only when it changed.
- `PlexClient` uses the shared OkHttp client.
- Calls cancel together with their coroutine.
- Server discovery returns as soon as the best-ranked connection answers.

### Integration (`97b043b`)
- Spotlight-dwell `playable()` prefetch wired in the VM init, and the no-op `Modifier.tilt` removed.

Verification: built, installed (Home renders, backdrop and scrim draw, focus moves, no crashes).

## [1.0.0] - baseline

The original code, as a snapshot of the previously untracked working tree. The app showed "Shelf 1.0".
