package dev.shelf.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------- login

@Composable
fun LoginScreen(vm: ShelfViewModel) {
    DisposableEffect(Unit) {
        if (vm.plexState !is PlexState.Linking) vm.startLinking()
        onDispose { vm.stopLinking() }
    }
    val state = vm.plexState
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Connect Plex", color = Tok.Text, fontSize = 40.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            Text("On your phone or computer, go to", color = Tok.Text2, fontSize = 19.sp)
            Spacer(Modifier.height(6.dp))
            Text("plex.tv/link", color = Tok.Text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(28.dp))
            when (state) {
                is PlexState.Linking -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    state.code.forEach { ch ->
                        Box(
                            Modifier.size(width = 64.dp, height = 84.dp).clip(RoundedCornerShape(12.dp)).background(Tok.Pill),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(ch.toString(), color = Tok.Text, fontSize = 42.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                is PlexState.Error -> Text(state.message, color = Tok.Text2, fontSize = 18.sp)
                else -> Text("Getting a code…", color = Tok.Text3, fontSize = 18.sp)
            }
            Spacer(Modifier.height(18.dp))
            Text(
                if (state is PlexState.Linking) "Enter the code and this screen continues automatically." else "",
                color = Tok.Text3,
                fontSize = 15.sp,
            )
            Spacer(Modifier.height(36.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (state is PlexState.Error) {
                    ActionButton("Try Again", Modifier.remembersFocus("retry", vm.focus, isDefault = true), primary = true) {
                        vm.startLinking()
                    }
                }
                ActionButton("Skip for Now", Modifier.remembersFocus("skip", vm.focus, isDefault = state !is PlexState.Error)) {
                    vm.skipPlex()
                }
            }
        }
    }
}

// ---------------------------------------------------------------- settings

@Composable
fun SettingsScreen(vm: ShelfViewModel) {
    val mem = vm.focus
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val crash by produceState<dev.shelf.tv.data.CrashLog.Report?>(null) {
        value = withContext(Dispatchers.IO) { dev.shelf.tv.data.CrashLog.last(ctx) }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 220.dp),
            contentPadding = PaddingValues(top = 70.dp, bottom = 60.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { Text("Settings", color = Tok.Text, fontSize = 36.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 18.dp)) }

            item { SectionLabel("Plex") }
            val state = vm.plexState
            when (state) {
                is PlexState.Ready, is PlexState.Connecting, is PlexState.Error -> {
                    item {
                        SettingRow(
                            "Account",
                            when (state) {
                                is PlexState.Ready -> "Connected"
                                is PlexState.Error -> state.message
                                else -> "Connecting…"
                            },
                            Modifier.remembersFocus("acct", mem, isDefault = true),
                        ) { vm.retry() }
                    }
                    items(vm.servers.size) { i ->
                        val s = vm.servers[i]
                        SettingRow(
                            s.name,
                            s.baseUrl.substringAfter("://").substringBefore(':').let { h -> if (h.endsWith("plex.direct")) "Secure connection" else h },
                            Modifier.remembersFocus("srv" + s.id, mem),
                            checked = vm.server?.id == s.id,
                        ) { vm.selectServer(s); vm.back() }
                    }
                    item {
                        // The rows above go away with the account: the screen's default row (Connect Plex) takes the focus they leave.
                        SettingRow("Sign Out", null, Modifier.remembersFocus("signout", mem)) { mem.pending = FocusMemory.DEFAULT; vm.signOut() }
                    }
                }
                else -> item {
                    SettingRow("Connect Plex", "Show what you're watching on the home screen", Modifier.remembersFocus("connect", mem, isDefault = true)) {
                        vm.push(Screen.Login)
                    }
                }
            }

            item { SectionLabel("Playback") }
            item {
                var plexApp by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(vm.prefs.playWithPlexApp) }
                SettingRow(
                    "Player",
                    if (plexApp) "Plex app" else "Shelf (built-in, with Skip Intro)",
                    Modifier.remembersFocus("player", mem),
                ) { plexApp = !plexApp; vm.prefs.playWithPlexApp = plexApp }
            }
            item {
                var dissolve by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(vm.prefs.playDissolve) }
                SettingRow(
                    "Play Transition",
                    if (dissolve) "Artwork Dissolve" else "Cut to Black",
                    Modifier.remembersFocus("playfx", mem),
                ) { dissolve = !dissolve; vm.prefs.playDissolve = dissolve }
            }
            item {
                var preload by remember { mutableStateOf(vm.prefs.preload) }
                SettingRow(
                    "Preload Playback",
                    if (preload) "On - Play starts faster: the film's first seconds load while you rest on a title or read its page" else "Off",
                    Modifier.remembersFocus("preload", mem),
                    checked = preload,
                ) { preload = !preload; vm.prefs.preload = preload }
            }
            item {
                var up4k by remember { mutableStateOf(vm.prefs.conversionUpTo4k) }
                SettingRow(
                    "Conversion Quality",
                    if (up4k) "Up to 4K - when the server must convert a 4K film, it keeps up to 4K (80 Mbps, H.264 or HEVC)" else "1080p - the server converts to 1080p H.264 at 40 Mbps",
                    Modifier.remembersFocus("convq", mem),
                ) { up4k = !up4k; vm.prefs.conversionUpTo4k = up4k }
            }
            item {
                var trailers by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(vm.prefs.backgroundTrailers) }
                SettingRow(
                    "Background Trailers",
                    if (trailers) "On - muted trailer plays behind a title after a few seconds" else "Off",
                    Modifier.remembersFocus("trailers", mem),
                    checked = trailers,
                ) { trailers = !trailers; vm.prefs.backgroundTrailers = trailers; if (!trailers) vm.ambientTrailer = null }
            }

            item {
                var fps by remember { mutableStateOf(vm.prefs.matchFrameRate) }
                SettingRow(
                    "Match Frame Rate",
                    if (fps) "On - the TV switches to 24 Hz for films, no stutter in pans" else "Off",
                    Modifier.remembersFocus("fps", mem),
                    checked = fps,
                ) { fps = !fps; vm.prefs.matchFrameRate = fps }
            }
            item {
                var tun by remember { mutableStateOf(vm.prefs.tunneling) }
                SettingRow(
                    "Tunneled Playback",
                    if (tun) "On - smoother film motion, video handled by the TV's video chip" else "Off",
                    Modifier.remembersFocus("tunnel", mem),
                    checked = tun,
                ) { tun = !tun; vm.prefs.tunneling = tun }
            }
            item {
                var trueHd by remember { mutableStateOf(vm.prefs.trueHdPassthrough) }
                SettingRow(
                    "TrueHD Passthrough (experimental)",
                    if (trueHd) "On - sends Dolby TrueHD to the sound system even though the TV doesn't list it. Turn off if a TrueHD track is silent" else "Off",
                    Modifier.remembersFocus("truehd", mem),
                    checked = trueHd,
                ) { trueHd = !trueHd; vm.prefs.trueHdPassthrough = trueHd }
            }
            item {
                var st by remember { mutableStateOf(vm.prefs.playbackStats) }
                SettingRow(
                    "Playback Info",
                    if (st) "Shows buffer and network speed in the player" else "Off",
                    Modifier.remembersFocus("stats", mem),
                    checked = st,
                ) { st = !st; vm.prefs.playbackStats = st }
            }
            item {
                var size by remember { mutableStateOf(vm.prefs.subtitleSize) }
                SettingRow(
                    "Subtitle Size",
                    listOf("Small", "Medium", "Large")[size],
                    Modifier.remembersFocus("subsize", mem),
                ) { size = (size + 1) % 3; vm.prefs.subtitleSize = size }
            }

            item { SectionLabel("Home Screen") }
            item {
                SettingRow("Choose Apps", "${vm.pinned.size} apps on the home screen", Modifier.remembersFocus("choose", mem)) {
                    vm.push(Screen.ManageApps)
                }
            }
            item {
                SettingRow("Reorder Apps", "On the home screen, hold OK on an app, then use ← →", Modifier.remembersFocus("reorder", mem)) {
                    vm.goHome()
                }
            }

            item { SectionLabel("System") }
            item {
                SettingRow("Screensaver", "Choose “Shelf” to see your library's artwork when idle", Modifier.remembersFocus("dream", mem)) {
                    vm.apps.openScreensaverSettings()
                }
            }
            item { SettingRow("Android TV Settings", "Network, display, sound, inputs", Modifier.remembersFocus("sys", mem)) { vm.apps.openSettings() } }
            crash?.let { c ->
                item {
                    val time = remember(c.time) { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(c.time)) }
                    // OK writes the whole stack trace to logcat (adb logcat -s Shelf).
                    SettingRow("Last Crash", "$time (Shelf ${c.version}) - ${c.firstLine.take(120)}", Modifier.remembersFocus("crash", mem)) {
                        dev.shelf.tv.data.CrashLog.log(c)
                    }
                }
            }
            item { Text("Shelf ${dev.shelf.tv.BuildConfig.VERSION_NAME}", color = Tok.Text3, fontSize = 14.sp, modifier = Modifier.padding(top = 20.dp)) }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        color = Tok.Text3,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.5.sp,
        modifier = Modifier.padding(top = 18.dp, bottom = 2.dp, start = 4.dp),
    )
}

@Composable
private fun SettingRow(
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier,
    checked: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.08f),
            contentColor = Tok.Text,
            focusedContainerColor = Color.White,
            focusedContentColor = Color.Black,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f, pressedScale = 0.96f),
    ) {
        Row(Modifier.padding(horizontal = 22.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (subtitle != null) Text(subtitle, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp), color = androidx.tv.material3.LocalContentColor.current.copy(alpha = 0.6f))
            }
            if (checked) Icon(Icons.Filled.Check, contentDescription = "Selected", modifier = Modifier.size(22.dp))
        }
    }
}

// ---------------------------------------------------------------- manage apps

@Composable
fun ManageAppsScreen(vm: ShelfViewModel) {
    val mem = vm.focus
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Tok.Edge, end = Tok.Edge, top = 60.dp, bottom = 60.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(bottom = 18.dp)) {
                    Text("Choose Apps", color = Tok.Text, fontSize = 36.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Select apps to show on your home screen. Hold OK on an app at home to move it.",
                        color = Tok.Text2,
                        fontSize = 16.sp,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            items(vm.installed, key = { it.packageName }) { app ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    AppTile(
                        app = app,
                        modifier = Modifier.remembersFocus("m" + app.packageName, mem, isDefault = app == vm.installed.first()),
                        checked = vm.isPinned(app.packageName),
                        alwaysShowLabel = true,
                        onClick = { vm.togglePin(app) },
                    )
                }
            }
        }
    }
}
