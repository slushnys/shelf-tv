package dev.shelf.tv.apps

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.Settings
import android.util.Log
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer

data class TvApp(
    val packageName: String,
    val label: String,
    val banner: Drawable?,
    val icon: Drawable?,
    val launchIntent: Intent,
    val isInput: Boolean = false,
)

class AppsRepo(private val context: Context) {
    private val pm: PackageManager = context.packageManager

    fun installedApps(): List<TvApp> {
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
                banner = runCatching { ai.loadBanner(pm) ?: ai.applicationInfo.loadBanner(pm) }.getOrNull(),
                icon = runCatching { ri.loadIcon(pm) }.getOrNull(),
                launchIntent = intent,
            )
        }.sortedBy { it.label.lowercase() } + hdmiInputs()
    }

    private fun query(category: String): List<ResolveInfo> =
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)

    fun launch(app: TvApp) = start(app.launchIntent)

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
                    icon = runCatching { info.loadIcon(context) }.getOrNull(),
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

    private fun start(intent: Intent): Boolean = try {
        context.startActivity(intent); true
    } catch (e: ActivityNotFoundException) {
        Log.w("Shelf", "launch failed: $intent", e); false
    } catch (e: SecurityException) {
        Log.w("Shelf", "launch denied: $intent", e); false
    }

    companion object {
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
