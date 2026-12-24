package dev.shelf.tv.apps

import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import java.util.concurrent.atomic.AtomicInteger

/**
 * [banner] / [icon] are ready-to-draw bitmaps (rasterised off the main thread by [AppsRepo]).
 * Equality is by content, with bitmaps by identity (the repo hands out the same instances until a
 * package changes), so an unchanged reload does not recompose the tiles.
 */
data class TvApp(
    val packageName: String,
    val label: String,
    val banner: ImageBitmap?,
    val icon: ImageBitmap?,
    val launchIntent: Intent,
    val isInput: Boolean = false,
) {
    override fun equals(other: Any?): Boolean = other is TvApp &&
        packageName == other.packageName && label == other.label && isInput == other.isInput &&
        banner === other.banner && icon === other.icon && launchIntent.filterEquals(other.launchIntent)

    override fun hashCode(): Int = 31 * packageName.hashCode() + label.hashCode()
}

class AppsRepo(private val context: Context) {
    private val pm: PackageManager = context.packageManager

    private var cachedEpoch = -1
    private var cachedApps: List<TvApp> = emptyList()
    private val inputIcons = HashMap<String, ImageBitmap?>()

    /**
     * Blocking: call off the main thread. The package scan (labels, icons, banners, rasterising)
     * only reruns when a package was added/removed/changed since the last call; HDMI inputs are
     * cheap and re-read every time.
     */
    @Synchronized
    fun installedApps(): List<TvApp> {
        val epoch = packageEpoch.get()
        if (epoch != cachedEpoch || cachedApps.isEmpty()) {
            cachedApps = scanPackages()
            cachedEpoch = epoch
        }
        return cachedApps + hdmiInputs()
    }

    private fun scanPackages(): List<TvApp> {
        val tv = query(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val phone = query(Intent.CATEGORY_LAUNCHER)
        val byPkg = LinkedHashMap<String, Pair<ResolveInfo, String>>()
        for (ri in tv) byPkg.putIfAbsent(ri.activityInfo.packageName, ri to Intent.CATEGORY_LEANBACK_LAUNCHER)
        for (ri in phone) byPkg.putIfAbsent(ri.activityInfo.packageName, ri to Intent.CATEGORY_LAUNCHER)
        byPkg.remove(context.packageName)
        HIDDEN.forEach { byPkg.remove(it) }
        return byPkg.values.map { (ri, category) ->
            val ai = ri.activityInfo
            val intent = Intent(Intent.ACTION_MAIN)
                .addCategory(category)
                .setClassName(ai.packageName, ai.name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            TvApp(
                packageName = ai.packageName,
                label = ri.loadLabel(pm).toString(),
                banner = raster(runCatching { ai.loadBanner(pm) ?: ai.applicationInfo.loadBanner(pm) }.getOrNull(), 480, 270),
                icon = raster(runCatching { ri.loadIcon(pm) }.getOrNull(), 192, 192),
                launchIntent = intent,
            )
        }.sortedBy { it.label.lowercase() }
    }

    private fun raster(d: Drawable?, w: Int, h: Int): ImageBitmap? =
        runCatching { d?.toBitmap(w, h)?.asImageBitmap() }.getOrNull()

    private fun query(category: String): List<ResolveInfo> =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)

    /** [from] is the tile's rect in window coordinates: the app then scales up out of it. */
    fun launch(app: TvApp, window: View? = null, from: Rect? = null) {
        val options = if (window != null && from != null && !from.isEmpty) {
            ActivityOptions.makeScaleUpAnimation(
                window.rootView, from.left.toInt(), from.top.toInt(), from.width.toInt(), from.height.toInt(),
            ).toBundle()
        } else null
        start(app.launchIntent, options)
    }

    /** Opens a web address in [preferred] (the TV's YouTube app), else whatever takes it; false when nothing does. */
    fun openUrl(url: String, preferred: String): Boolean {
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return start(Intent(view).setPackage(preferred)) || start(view)
    }

    fun openSettings() = start(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun openScreensaverSettings() {
        if (!start(Intent(Settings.ACTION_DREAM_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) openSettings()
    }

    /** HDMI inputs as launchable tiles (console, cable box...). Package name is "input:<id>". */
    private fun hdmiInputs(): List<TvApp> = runCatching {
        val tim = context.getSystemService(Context.TV_INPUT_SERVICE) as? android.media.tv.TvInputManager
            ?: return emptyList()
        tim.tvInputList
            .filter { it.type == android.media.tv.TvInputInfo.TYPE_HDMI && !it.isHidden(context) && it.parentId == null }
            .map { info ->
                val label = (info.loadCustomLabel(context) ?: info.loadLabel(context)).toString()
                TvApp(
                    packageName = INPUT_PREFIX + info.id,
                    label = label,
                    banner = null,
                    icon = inputIcons.getOrPut(info.id + "|" + label) { raster(runCatching { info.loadIcon(context) }.getOrNull(), 192, 192) },
                    launchIntent = Intent(
                        Intent.ACTION_VIEW,
                        android.media.tv.TvContract.buildChannelUriForPassthroughInput(info.id),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    isInput = true,
                )
            }
    }.onFailure { Log.w("Shelf", "inputs", it) }.getOrDefault(emptyList())

    fun isInstalled(pkg: String) = runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess

    /** Opens the item in the official Plex app and starts playback. */
    fun playInPlex(server: PlexServer, item: PlexItem) {
        val uri = Uri.parse(
            "plex://server://${server.id}/com.plexapp.plugins.library/library/metadata/${item.ratingKey}"
        )
        val play = Intent(Intent.ACTION_VIEW, uri)
            .setPackage(PLEX_PKG)
            .putExtra("android.intent.extra.START_PLAYBACK", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!start(play)) openPlex()
    }

    fun openPlex(): Boolean {
        val i = pm.getLeanbackLaunchIntentForPackage(PLEX_PKG) ?: pm.getLaunchIntentForPackage(PLEX_PKG)
        return i != null && start(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun start(intent: Intent, options: Bundle? = null): Boolean = try {
        context.startActivity(intent, options); true
    } catch (e: ActivityNotFoundException) {
        Log.w("Shelf", "launch failed: $intent", e); false
    } catch (e: SecurityException) {
        Log.w("Shelf", "launch denied: $intent", e); false
    }

    companion object {
        /** Bumped by [watchPackages] on any package add/remove/change. */
        private val packageEpoch = AtomicInteger()

        /** Process-lifetime watcher (call once from the Application): marks the app list stale. */
        fun watchPackages(context: Context) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) { packageEpoch.incrementAndGet() }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        const val PLEX_PKG = "com.plexapp.android"
        const val INPUT_PREFIX = "input:"

        /** Stock launchers / setup stubs that should never appear as tiles. */
        private val HIDDEN = setOf(
            "com.google.android.tvlauncher",
            "com.google.android.apps.tv.launcherx",
            "com.google.android.tungsten.setupwraith",
            "com.android.tv.settings",
        )

        /** First-run dock order; anything else installed is appended. */
        val PREFERRED = listOf(
            PLEX_PKG,
            "com.google.android.youtube.tv",
            "com.netflix.ninja",
            "com.disney.disneyplus",
            "com.apple.atve.androidtv.appletv",
            "com.spotify.tv.android",
            "com.wbd.stream",
            "com.hbo.hbonow",
        )
    }
}
