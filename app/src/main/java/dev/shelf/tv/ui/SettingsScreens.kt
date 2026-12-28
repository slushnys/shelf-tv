package dev.shelf.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import dev.shelf.tv.server.ServerKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---------------------------------------------------------------- login

@Composable
fun LoginScreen(vm: ShelfViewModel) {
    DisposableEffect(Unit) {
        if (vm.linkState !is PlexState.Linking) vm.startLinking()
        onDispose { vm.stopLinking() }
    }
    val state = vm.linkState
    // Try Again goes with its press and Skip for Now has the focus then: a quick second OK must not press it.
    var tries by remember { mutableIntStateOf(0) }
    val settled = rememberSettled(tries)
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
                        if (settled()) { tries++; vm.focus.pending = FocusMemory.DEFAULT; vm.startLinking() }
                    }
                }
                ActionButton("Skip for Now", Modifier.remembersFocus("skip", vm.focus, isDefault = state !is PlexState.Error)) {
                    if (settled()) vm.skipPlex()
                }
            }
        }
    }
}

// ---------------------------------------------------------------- server choice

/** The Plex and Jellyfin servers on the LAN (first run, Settings → Media Server), and the ways to one that was not found. */
@Composable
fun ServerPickScreen(vm: ShelfViewModel) {
    val mem = vm.focus
    val firstRun = remember { vm.firstRun }
    LaunchedEffect(Unit) { vm.scanServers(firstRun) }
    val found = vm.discovered
    val active = vm.server
    // The scan ended with servers and no key was pressed meanwhile: focus goes from the address row (the only one there was)
    // to the first server found, the likely pick.
    val firstFound = found?.firstOrNull()?.let { f -> "found" + f.kind + f.id }
    LaunchedEffect(firstFound) { if (firstFound != null && !mem.userMoved()) mem.pending = firstFound }
    // The rows under the focus change as a scan starts and ends: a press meant for the one before picks no server.
    val settled = rememberSettled(found)
    KeepFocus(
        vm,
        listOf(FocusRow("servers", found.orEmpty().map { f -> "found" + f.kind + f.id } + listOfNotNull("jfaddr", "plexacct", "rescan".takeIf { found != null }, "skipsrv".takeIf { firstRun }), "jfaddr")),
    )
    val page = rememberLazyListState()
    DefaultTileInView(vm) { glide -> if (glide) page.animateScrollToItem(0) else page.scrollToItem(0) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = page,
            modifier = Modifier.fillMaxSize().padding(horizontal = 220.dp),
            contentPadding = PaddingValues(top = 70.dp, bottom = 60.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "title") { Text("Media Server", color = Tok.Text, fontSize = 36.sp, fontWeight = FontWeight.Bold) }
            item(key = "intro") {
                Text(
                    when {
                        found == null -> "Looking for Plex and Jellyfin servers on your network…"
                        found.isEmpty() -> "No server answered on this network. Enter a Jellyfin address, or sign in to your Plex account."
                        else -> "Choose the server Shelf shows. You can switch at any time in Settings."
                    },
                    color = Tok.Text2, fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp, bottom = 18.dp),
                )
            }
            // Stable keys: the rows found arrive above the focused one (scanning), which must keep its focus.
            found?.let { list ->
                item(key = "foundlabel") { SectionLabel("On this network") }
                items(list.size, key = { i -> "found" + list[i].kind + list[i].id }) { i ->
                    val f = list[i]
                    val kind = if (f.kind == ServerKind.JELLYFIN) "Jellyfin" else "Plex"
                    val current = active != null && active.kind == f.kind &&
                        (if (f.kind == ServerKind.JELLYFIN) active.id == dev.shelf.tv.jellyfin.jfKey(f.id) else active.id == f.id)
                    SettingRow(
                        f.name,
                        "$kind - ${f.address.substringAfter("://")}",
                        Modifier.remembersFocus("found" + f.kind + f.id, mem, isDefault = i == 0),
                        checked = current,
                    ) { if (settled()) vm.pickFound(f) }
                }
            }
            item(key = "otherlabel") { SectionLabel("Other") }
            item(key = "jfaddr") {
                SettingRow("Jellyfin", "Enter the server's address", Modifier.remembersFocus("jfaddr", mem, isDefault = found.isNullOrEmpty())) {
                    if (settled()) vm.typeJellyfinAddress()
                }
            }
            item(key = "plexacct") {
                SettingRow("Plex", "Sign in with your Plex account (plex.tv/link)", Modifier.remembersFocus("plexacct", mem)) { if (settled()) vm.usePlexAccount() }
            }
            if (found != null) item(key = "rescan") { SettingRow("Search Again", null, Modifier.remembersFocus("rescan", mem)) { if (settled()) vm.scanServers(false) } }
            if (firstRun) item(key = "skipsrv") { SettingRow("Skip for Now", null, Modifier.remembersFocus("skipsrv", mem)) { if (settled()) vm.skipPlex() } }
        }
    }
}

// ---------------------------------------------------------------- jellyfin sign-in

/** What the Jellyfin sign-in screen shows: each step has its own default focus. */
internal enum class JellyfinStep { ADDRESS, CHECKING, CODE, PASSWORD, SIGNING_IN }

/**
 * The step for [state]. With Quick Connect on, the code stands alone and user name and password come only when asked for
 * ([byPassword]): a focused text field brings up the TV's keyboard, which would cover the code.
 */
internal fun jellyfinStep(state: JellyfinSignIn, byPassword: Boolean): JellyfinStep = when (state) {
    is JellyfinSignIn.Address -> JellyfinStep.ADDRESS
    JellyfinSignIn.Checking -> JellyfinStep.CHECKING
    is JellyfinSignIn.Server -> if (state.quickConnect && !byPassword) JellyfinStep.CODE else JellyfinStep.PASSWORD
    JellyfinSignIn.SigningIn -> JellyfinStep.SIGNING_IN
}

@Composable
fun JellyfinLoginScreen(vm: ShelfViewModel) {
    DisposableEffect(Unit) { onDispose { vm.stopJellyfinSignIn() } }
    val mem = vm.focus
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val state = vm.jfSignIn
    var address by remember { mutableStateOf(vm.prefs.jellyfinAddress ?: "") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var byPassword by remember { mutableStateOf(false) }
    val step = jellyfinStep(state, byPassword)
    // What had focus goes with its step: the next step's default tile takes it (else no key would land anywhere).
    LaunchedEffect(step) { mem.pending = FocusMemory.DEFAULT }
    // And a quick second OK must not press it: Connect would be cancelled again, the code be left for the password.
    val settled = rememberSettled(step)
    // At the top of the screen, as Search's field is: the TV's keyboard takes the lower half.
    Box(Modifier.fillMaxSize().padding(top = 44.dp), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.width(720.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Connect Jellyfin", color = Tok.Text, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            when (step) {
                JellyfinStep.ADDRESS -> {
                    Text("Your Jellyfin server's address", color = Tok.Text2, fontSize = 18.sp)
                    Spacer(Modifier.height(14.dp))
                    InputField(address, { address = it }, "192.168.1.20:8096", Modifier.remembersFocus("jfaddress", mem, isDefault = true), ImeAction.Go) {
                        vm.jellyfinConnectTo(address)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text((state as? JellyfinSignIn.Address)?.error ?: "", color = Tok.Text2, fontSize = 16.sp)
                    Spacer(Modifier.height(16.dp))
                    ActionButton("Connect", Modifier.remembersFocus("jfgo", mem), primary = true) { vm.jellyfinConnectTo(address) }
                }
                JellyfinStep.CHECKING -> {
                    Text("Connecting…", color = Tok.Text3, fontSize = 18.sp)
                    Spacer(Modifier.height(28.dp))
                    ActionButton("Cancel", Modifier.remembersFocus("jfcancel", mem, isDefault = true)) { if (settled()) vm.stopJellyfinSignIn() }
                }
                JellyfinStep.CODE -> {
                    val at = state as JellyfinSignIn.Server
                    Text(at.name, color = Tok.Text2, fontSize = 18.sp)
                    Spacer(Modifier.height(22.dp))
                    Text("In the Jellyfin app on your phone or computer, open", color = Tok.Text2, fontSize = 17.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("Settings → Quick Connect", color = Tok.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text("and enter", color = Tok.Text2, fontSize = 17.sp)
                    Spacer(Modifier.height(18.dp))
                    val code = at.code
                    if (code == null) Text("Getting a code…", color = Tok.Text3, fontSize = 18.sp) else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        code.forEach { ch ->
                            Box(
                                Modifier.size(width = 64.dp, height = 84.dp).clip(RoundedCornerShape(12.dp)).background(Tok.Pill),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(ch.toString(), color = Tok.Text, fontSize = 42.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(at.error ?: "This screen continues by itself.", color = Tok.Text3, fontSize = 15.sp)
                    Spacer(Modifier.height(28.dp))
                    ActionButton("Sign In with a Password", Modifier.remembersFocus("jfbypass", mem, isDefault = true)) { if (settled()) byPassword = true }
                }
                JellyfinStep.PASSWORD -> {
                    val at = state as JellyfinSignIn.Server
                    Text(at.name, color = Tok.Text2, fontSize = 18.sp)
                    Spacer(Modifier.height(14.dp))
                    // Next on the keyboard goes on to the password (given an action of its own, the field no longer moves by itself).
                    InputField(user, { user = it }, "User name", Modifier.remembersFocus("jfuser", mem, isDefault = true), ImeAction.Next) {
                        focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down)
                    }
                    Spacer(Modifier.height(10.dp))
                    InputField(password, { password = it }, "Password", Modifier.remembersFocus("jfpass", mem), ImeAction.Done, password = true) {
                        vm.jellyfinPassword(user, password)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(at.error ?: "", color = Tok.Text2, fontSize = 16.sp)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        ActionButton("Sign In", Modifier.remembersFocus("jfsignin", mem), primary = true) { vm.jellyfinPassword(user, password) }
                        if (at.quickConnect) ActionButton("Use Quick Connect", Modifier.remembersFocus("jfbycode", mem)) { byPassword = false }
                    }
                }
                JellyfinStep.SIGNING_IN -> Text("Signing in…", color = Tok.Text3, fontSize = 18.sp)
            }
        }
    }
}

/**
 * Up and Down leave a one-line text field for the tile above or below. Compose does this itself for a D-pad, but not for
 * keys from a virtual device (adb's `input keyevent`), which then moved nothing once a field had focus.
 */
@Composable
internal fun Modifier.leavesFieldOnUpDown(): Modifier {
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    return onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) false
        else when (e.key) {
            Key.DirectionDown -> focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down)
            Key.DirectionUp -> focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Up)
            else -> false
        }
    }
}

/** A one-line text field styled as Search's: white while focused (focus, or OK, brings up the TV's keyboard). */
@Composable
private fun InputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier,
    ime: ImeAction,
    password: Boolean = false,
    onDone: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (focused) Color.White else Tok.Pill)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        if (value.isEmpty()) Text(placeholder, color = if (focused) Color.Gray else Tok.Text3, fontSize = 20.sp)
        @Suppress("DEPRECATION") // as SearchScreen's: the TextFieldState overload is not verified on the TV
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = if (focused) Color.Black else Tok.Text, fontSize = 20.sp, fontWeight = FontWeight.Medium),
            cursorBrush = SolidColor(if (focused) Color.Black else Color.White),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                imeAction = ime,
                keyboardType = if (password) KeyboardType.Password else KeyboardType.Uri,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(onAny = { onDone() }),
            modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.leavesFieldOnUpDown(),
        )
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
    val list = vm.watchlist
    // Where Seerr stands, as the rows below say it: asked when Settings opens.
    LaunchedEffect(Unit) { list.probe(); list.loadInfo(force = true) }
    val page = rememberLazyListState()
    DefaultTileInView(vm) { glide -> if (glide) page.animateScrollToItem(0) else page.scrollToItem(0) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = page,
            modifier = Modifier.fillMaxSize().padding(horizontal = 220.dp),
            contentPadding = PaddingValues(top = 70.dp, bottom = 60.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { Text("Settings", color = Tok.Text, fontSize = 36.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 18.dp)) }

            val jf = vm.prefs.activeBackend == ServerKind.JELLYFIN
            item { SectionLabel(if (jf) "Jellyfin" else "Plex") }
            item {
                SettingRow(
                    "Media Server",
                    (if (jf) "Jellyfin" else "Plex") + " - find the servers on your network, or switch to another",
                    Modifier.remembersFocus("media", mem),
                ) { vm.push(Screen.ServerPick) }
            }
            val state = vm.plexState
            // What Home says of the server that does not answer, the Account row says too.
            val account = { name: String, connected: String -> accountLine(vm.health, name, connected, System.currentTimeMillis(), momentsOf(ctx)) }
            if (jf) {
                val login = vm.prefs.jellyfin
                when (state) {
                    is PlexState.Ready, is PlexState.Connecting, is PlexState.Error -> {
                        item {
                            SettingRow(
                                "Account",
                                when (state) {
                                    is PlexState.Ready -> account("Jellyfin", listOfNotNull(login?.userName, login?.name).joinToString(" on ").ifEmpty { "Connected" })
                                    is PlexState.Error -> state.message
                                    else -> "Connecting…"
                                },
                                Modifier.remembersFocus("jfacct", mem, isDefault = true),
                            ) { vm.retry() }
                        }
                        item {
                            SettingRow("Sign Out", login?.url?.substringAfter("://"), Modifier.remembersFocus("jfsignout", mem)) { vm.askSignOut("jfsignout", "jfconnect") }
                        }
                    }
                    else -> item {
                        SettingRow("Connect Jellyfin", "Show your Jellyfin library on the home screen", Modifier.remembersFocus("jfconnect", mem, isDefault = true)) {
                            vm.typeJellyfinAddress()
                        }
                    }
                }
            } else when (state) {
                is PlexState.Ready, is PlexState.Connecting, is PlexState.Error -> {
                    item {
                        SettingRow(
                            "Account",
                            when (state) {
                                is PlexState.Ready -> account("Plex", "Connected")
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
                        // The rows above go away with the account: Connect Plex takes the focus they leave.
                        SettingRow("Sign Out", null, Modifier.remembersFocus("signout", mem)) { vm.askSignOut("signout", "connect") }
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
                val noPlexApp = vm.installed.isNotEmpty() && vm.installed.none { it.packageName == dev.shelf.tv.apps.AppsRepo.PLEX_PKG }
                SettingRow(
                    "Player",
                    if (!plexApp) "Shelf (built-in, with Skip Intro)" else if (noPlexApp) "Plex app - not installed on this TV, so Shelf plays" else "Plex app",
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
            // Jellyfin's conversion of a 7.1 track is 5.1; Plex's copy of the same title gives 7.1 (only with both signed in).
            if (vm.prefs.jellyfin != null && vm.prefs.plexToken != null) item {
                var fromPlex by remember { mutableStateOf(vm.prefs.surroundFromPlex) }
                SettingRow(
                    "7.1 from Plex",
                    if (fromPlex) "On - a Jellyfin title's TrueHD or 7.1 track plays from Plex's copy of it in 7.1 (Jellyfin converts to 5.1)" else "Off - Jellyfin titles play only from Jellyfin (a 7.1 track it converts is 5.1)",
                    Modifier.remembersFocus("surroundplex", mem),
                    checked = fromPlex,
                ) { fromPlex = !fromPlex; vm.prefs.surroundFromPlex = fromPlex }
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
                SettingRow("Choose Apps", "${counted(vm.pinned.size, "app")} on the home screen", Modifier.remembersFocus("choose", mem)) {
                    vm.push(Screen.ManageApps)
                }
            }
            item {
                SettingRow("Reorder Apps", "On the home screen, hold OK on an app, then use ← →", Modifier.remembersFocus("reorder", mem)) {
                    vm.goHome()
                }
            }

            item { SectionLabel("Watchlist") }
            item {
                SettingRow(
                    "Watchlist on Home",
                    when {
                        !list.signedIn -> "Needs a Plex sign-in, under Media Server"
                        list.onHome -> "On - your Plex Watchlist is a row on the home screen"
                        else -> "Off"
                    },
                    Modifier.remembersFocus("wlhome", mem),
                    checked = list.onHome,
                ) { list.showOnHome(!list.onHome) }
            }
            item {
                SettingRow("Downloads", seerrLine(list), Modifier.remembersFocus("seerr", mem)) { vm.push(Screen.Seerr) }
            }
            val auto = list.autoRequest
            if (list.session != null && auto?.on == true) item {
                val what = if (auto.movies && auto.shows) "movie and show" else if (auto.movies) "movie" else "show"
                SettingRow(
                    "Seerr Auto-Request",
                    "On - Seerr downloads every $what on your Watchlist by itself. Press OK to turn it off",
                    Modifier.remembersFocus("autorequest", mem),
                    checked = true,
                ) { mem.pending = "seerr"; list.turnOffAutoRequest() }
            }
            if (list.signInAgain) item {
                SettingRow("Sign In to Plex Again", "plex.tv refused the sign-in, so the Watchlist is not updating", Modifier.remembersFocus("relink", mem)) {
                    vm.push(Screen.Login)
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
                    SettingRow("Last Crash", "Shelf ${c.version} stopped by itself on $time. OK writes the details to the log.", Modifier.remembersFocus("crash", mem)) {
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

// ---------------------------------------------------------------- seerr

private fun seerrLine(list: WatchlistStore): String {
    val found = list.found
    return when {
        !list.signedIn -> "Needs a Plex sign-in, under Media Server"
        list.session != null -> "Connected to Seerr at ${list.host}"
        found == null -> "Not connected - set up Seerr to download from the TV"
        found.jellyfinSignIn -> "Seerr at ${dev.shelf.tv.seerr.hostOf(found.base)} signs in with Jellyfin, which Shelf does not do"
        else -> "Seerr found at ${dev.shelf.tv.seerr.hostOf(found.base)} - not connected yet"
    }
}

/** The connection to Seerr: the one found on the media server, or a typed address. Signing in uses the Plex account. */
@Composable
fun SeerrScreen(vm: ShelfViewModel) {
    val mem = vm.focus
    val list = vm.watchlist
    val session = list.session
    val found = list.found
    var address by remember { mutableStateOf(vm.prefs.seerrAddress ?: "") }
    LaunchedEffect(vm.server) { list.probe() }
    // Connecting and disconnecting change which tiles there are: the new step's default takes the focus.
    LaunchedEffect(session != null) { mem.pending = FocusMemory.DEFAULT }
    LaunchedEffect(found != null) { if (found != null && !mem.userMoved()) mem.pending = FocusMemory.DEFAULT }
    val offer = found?.takeIf { !it.jellyfinSignIn }
    // Connect gives Seerr the Plex sign-in, Disconnect drops it: neither to a quick second OK.
    val settled = rememberSettled(session != null)
    // At the top of the screen: the TV's keyboard takes the lower half.
    Box(Modifier.fillMaxSize().padding(top = 44.dp), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.width(720.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Downloads", color = Tok.Text, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            when {
                !list.signedIn -> {
                    Text("Downloads need a Plex sign-in, under Media Server.", color = Tok.Text2, fontSize = 18.sp)
                    Spacer(Modifier.height(24.dp))
                    ActionButton("Back", Modifier.remembersFocus("seerrback", mem, isDefault = true)) { vm.back() }
                }
                session != null -> {
                    Text(
                        "Connected to Seerr at ${list.host}" + if (session.userName.isBlank()) "" else " as ${session.userName}",
                        color = Tok.Text2, fontSize = 18.sp,
                    )
                    Spacer(Modifier.height(24.dp))
                    ActionButton("Disconnect", Modifier.remembersFocus("seerroff", mem, isDefault = true)) { if (settled()) list.disconnect() }
                }
                else -> {
                    Text(
                        when {
                            offer != null -> "Seerr ${offer.version} is at ${dev.shelf.tv.seerr.hostOf(offer.base)}. Connecting signs in there with your Plex account."
                            found != null -> "Seerr at ${dev.shelf.tv.seerr.hostOf(found.base)} signs in with Jellyfin, which Shelf does not do."
                            else -> "No Seerr found on your media server. Enter its address. Connecting signs in there with your Plex account."
                        },
                        color = Tok.Text2, fontSize = 17.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Spacer(Modifier.height(18.dp))
                    if (offer != null) {
                        ActionButton(
                            "Connect to ${dev.shelf.tv.seerr.hostOf(offer.base)}",
                            Modifier.remembersFocus("seerrfound", mem, isDefault = true),
                            primary = true,
                        ) { if (settled()) list.connectFound() }
                        Spacer(Modifier.height(18.dp))
                    }
                    InputField(address, { address = it }, "192.168.1.20:5055", Modifier.remembersFocus("seerraddress", mem, isDefault = offer == null), ImeAction.Go) {
                        list.connectTo(address)
                    }
                    Spacer(Modifier.height(16.dp))
                    ActionButton("Connect", Modifier.remembersFocus("seerrgo", mem)) { if (settled()) list.connectTo(address) }
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                if (list.connecting) "Connecting." else if (session == null) list.seerrError.orEmpty() else "",
                color = Tok.Text2, fontSize = 16.sp,
            )
        }
    }
}

// ---------------------------------------------------------------- manage apps

@Composable
fun ManageAppsScreen(vm: ShelfViewModel) {
    val mem = vm.focus
    val grid = rememberLazyGridState()
    DefaultTileInView(vm) { glide -> if (glide) grid.animateScrollToItem(0) else grid.scrollToItem(0) }
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            state = grid,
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
