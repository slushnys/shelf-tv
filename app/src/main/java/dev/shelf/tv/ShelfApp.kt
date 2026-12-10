package dev.shelf.tv

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import dev.shelf.tv.apps.AppsRepo
import dev.shelf.tv.data.CrashLog
import dev.shelf.tv.net.Http

/**
 * Process-wide setup, shared by the launcher UI and the screensaver (same process): the crash log, the image
 * loader and the package watcher that keeps the apps row from rescanning on every resume.
 */
class ShelfApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        Thread({ CrashLog.reportPrevious(this) }, "crash-report").start() // reads files: not on the main thread
        AppsRepo.watchPackages(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { Http.client }
        // Plex art paths are versioned by timestamp, so a cached image never goes stale; ignoring
        // the server's cache headers also keeps the screensaver working while the server sleeps.
        .respectCacheHeaders(false)
        .diskCache {
            // Same directory as Coil's default, so art cached by earlier versions stays valid.
            DiskCache.Builder()
                .directory(cacheDir.resolve("image_cache"))
                .maxSizeBytes(512L * 1024 * 1024)
                .build()
        }
        // Ordinary images (cards, posters) ease in; Backdrop / ShelfDream set their own behaviour.
        .crossfade(150)
        .build()
}
