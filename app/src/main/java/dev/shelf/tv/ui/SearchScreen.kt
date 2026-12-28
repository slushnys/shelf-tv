package dev.shelf.tv.ui

import dev.shelf.tv.server.isJellyfin
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.isCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** How Speak listens here, and the activities that take speech input, as (package, class). */
private class Speech(val way: SpeakWay, val screens: List<Pair<String, String>>)

/** Neither changes while the app runs. */
private var speechHere: Speech? = null

private val ARROWS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

private const val TV_VOICE_PACKAGE = "com.google.android.katniss"
/** Text to speech: it answers the speech intent too, and is never the one wanted while there is another. */
private const val TTS_PACKAGE = "com.google.android.tts"

/**
 * The handler Speak starts directly (with two and no default, the plain intent only shows Android's chooser): the TV's
 * voice input, else the first that is not text to speech, else the only one.
 */
internal fun voiceInput(handlers: List<Pair<String, String>>): Pair<String, String>? =
    handlers.firstOrNull { it.first == TV_VOICE_PACKAGE } ?: handlers.firstOrNull { it.first != TTS_PACKAGE } ?: handlers.firstOrNull()

/** What stands over the results: [first] over the library's (or alone), [online] over the ones only Plex online has (null: no line). */
internal data class SearchLines(val first: String, val online: String?)

/**
 * [server]: the media server in use ("Plex", "Jellyfin"), null = none connected. [library] and [online]: how many results each
 * gave, null = still asked. An unanswered search is never "nothing found", and without a library nothing is "not in" it.
 */
internal fun searchLines(
    query: String, signedIn: Boolean, server: String?, library: Int?, libraryFailed: Boolean, online: Int?, onlineFailed: Boolean,
): SearchLines {
    if (server == null && !signedIn) return SearchLines("Connect a media server to search your library.", null)
    if (query.isBlank()) return SearchLines(
        when {
            !signedIn -> "Search everything on your $server server."
            server == null -> "Search every movie and show Plex knows."
            else -> "Search your $server library, and every movie and show Plex knows."
        },
        null,
    )
    val found = online ?: 0
    val beyond = if (libraryFailed || server == null) "On Plex" else "Not in Your Library"
    val silent = "Plex's online search did not answer."
    return when {
        library == null -> SearchLines("Searching…", null)
        library > 0 -> SearchLines(if (signedIn) "In Your Library" else "Results", if (onlineFailed) silent else beyond.takeIf { found > 0 })
        online == null -> SearchLines("Searching…", null)
        libraryFailed && found > 0 -> SearchLines("Your library could not be searched.", beyond)
        found > 0 -> SearchLines(beyond, null)
        libraryFailed && signedIn && !onlineFailed -> SearchLines("Your library could not be searched. Plex has nothing for \"$query\".", null)
        libraryFailed || (onlineFailed && server == null) ->
            SearchLines("Search failed. Check the connection, then press Search on the keyboard to try again.", null)
        onlineFailed -> SearchLines("Nothing in your library.", silent)
        else -> SearchLines("No results for \"$query\".", null)
    }
}

/**
 * What a search for [asked] leaves on screen. [library], [online]: what each gave, null = it did not answer; [held]: which of
 * the online titles the library has, null = it could not say. The same words again with something unanswered keep what they
 * gave before ([before]), unless that was itself without the library and the library answers now.
 */
internal fun searchAnswer(before: SearchResults?, asked: String, library: List<PlexItem>?, online: List<PlexItem>?, held: Map<String, PlexItem>?): SearchResults {
    val earlier = before?.takeIf { it.query == asked && it.library.size + it.online.size > 0 }
    val whole = library != null && online != null && held != null
    if (!whole && earlier != null && (earlier.whole || library == null)) return earlier
    val (own, beyond) = splitResults(library.orEmpty(), online ?: earlier?.online.orEmpty(), held.orEmpty())
    return SearchResults(asked, own, beyond, whole)
}

/** What tells a result from another of the same name: the year, that it is a show, or which episode. */
internal fun resultDetail(item: PlexItem): String = when {
    item.isEpisode -> listOfNotNull(item.episodeLabel, item.title).joinToString(" · ")
    item.isShow -> listOfNotNull("Show", item.year?.toString()).joinToString(" · ")
    else -> item.year?.toString().orEmpty()
}

/** [onStoppedByBack]: Back ended a listening, which the root has to know ([Arrival.left]). */
@Composable
fun SearchScreen(vm: ShelfViewModel, onStoppedByBack: () -> Unit = {}) {
    val ctx = LocalContext.current
    /** The field: its words and what of them is selected. */
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val query = field.text
    /** The person has moved the cursor since entering the field. */
    val placed = remember { booleanArrayOf(false) }
    /** When the field was entered or OK'd, which brings the keyboard up; the field as it was before that took its selection. */
    val asked = remember { longArrayOf(0L) }
    var taken by remember { mutableStateOf<TextFieldValue?>(null) }
    val kept = remember { vm.lastSearch?.takeIf { it.query == query.trim() } }
    /** What is on screen for its words (its server's: another server's titles are not this one's). */
    val serverId = vm.server?.id
    val shown = remember(serverId) { arrayOf(vm.lastSearch) }
    var results by remember { mutableStateOf(kept?.library) }
    /** The last request itself failed (not "nothing found"). */
    var failed by remember { mutableStateOf(false) }
    /** Titles Plex knows online that the library's results do not have (null while asked); whether that request failed. */
    var online by remember { mutableStateOf(kept?.online) }
    var onlineFailed by remember { mutableStateOf(false) }
    /** The library could not be asked which of the online titles it has: they are not called missing from it. */
    var unsure by remember { mutableStateOf(false) }
    val signedIn = vm.watchlist.signedIn
    val resultsAdded = rememberAddedKeys(results ?: emptyList()) { "q" + it.ratingKey }
    var fieldFocused by remember { mutableStateOf(false) }
    val mem = vm.focus
    // A frame later, as a change of its own: the keyboard is told of it.
    LaunchedEffect(taken) {
        val before = taken ?: return@LaunchedEffect
        withFrameNanos { }
        if (fieldFocused && field.text == before.text && field.selection == TextRange(field.text.length)) field = field.copy(selection = before.selection)
        taken = null
    }

    // Resolved off the main thread (it can take tens of ms). Until known, neither the field nor
    // the mic claims default focus, so focus doesn't jump between them when the answer arrives.
    var speech by remember { mutableStateOf(speechHere) }
    LaunchedEffect(Unit) {
        if (speech != null) return@LaunchedEffect
        speech = withContext(Dispatchers.IO) {
            val service = runCatching { SpeechRecognizer.isRecognitionAvailable(ctx) }.getOrDefault(false)
            val screens = runCatching {
                ctx.packageManager.queryIntentActivities(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0)
                    .map { it.activityInfo.packageName to it.activityInfo.name }
            }.getOrDefault(emptyList())
            Speech(speakWay(service, screens.size), screens)
        }.also { speechHere = it }
    }
    val canSpeak = speech?.let { it.way != SpeakWay.NONE }
    /** The query was just finished on this tile (spoken on Speak, or the keyboard's Search in the field): its first result takes the focus from there. */
    var finishedOn by remember { mutableStateOf<String?>(null) }
    /** The query the results on screen are the whole answer to; the one the last try left something unanswered of. */
    var answered by remember { mutableStateOf(kept?.takeIf { it.whole }?.query) }
    var missed by remember { mutableStateOf<String?>(null) }
    /** Counts the tries of the same words: the server is back, or the keyboard's Search was pressed on them. */
    var tries by remember { mutableIntStateOf(0) }
    LaunchedEffect(vm.serverBack) { if (missed != null) tries++ }
    fun landOnFirst(found: List<PlexItem>?) {
        val first = found?.firstOrNull() ?: return
        val from = finishedOn ?: return
        finishedOn = null
        if (mem.place() == from) mem.pending = "q" + first.ratingKey
    }
    /** Lands at once when the answer is there (the same words again: nothing is searched anew), else as soon as it comes: a search that failed is made again. */
    fun finish(from: String) {
        finishedOn = from
        val words = field.text.trim() // [query] is of the last composition
        if (missed == words) tries++
        if (answered == words) { landOnFirst(results.orEmpty() + online.orEmpty()); finishedOn = null }
    }
    /** Words that came whole, not letter by letter: searched without the typing pause. */
    val spoken = remember { arrayOfNulls<String>(1) }
    val heard by rememberUpdatedState { words: String ->
        field = cursorAtEnd(words) // selected when the field is entered: without the focus it shows none
        spoken[0] = words
        finish("search-mic")
    }
    val voice = remember { VoiceListener(ctx) { heard(it) } }
    val listening = voice.listening
    /** Listens for new words. An earlier search may still be on its way: its answer no longer takes the focus, which is on Stop now. */
    fun listen() { finishedOn = null; voice.start() }
    val voiceScreen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { heard(it) }
    }
    /** The microphone was just allowed: listens as soon as Shelf is in front again. */
    var allowed by remember { mutableStateOf(false) }
    val askForMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        if (yes) allowed = true else voice.line = MIC_NOT_ALLOWED
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    LaunchedEffect(allowed, lifecycle) {
        if (allowed && lifecycle.isAtLeast(Lifecycle.State.RESUMED)) { allowed = false; listen() }
    }
    // Nothing listens while the person is elsewhere: HOME, standby, another app or screen. Nothing starts by itself after.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { voice.stop() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { allowed = false }
    val onTop = vm.screen == Screen.Search
    LaunchedEffect(onTop) { if (!onTop) { allowed = false; voice.stop() } }
    DisposableEffect(voice) { onDispose { voice.stop() } }
    LaunchedEffect(voice.session, listening) {
        if (listening == null) return@LaunchedEffect
        delay(if (listening.ready) VOICE_QUIET_MS else VOICE_START_MS)
        voice.take(SpeechEvent.Silent)
    }
    BackHandler(enabled = listening != null) { voice.stop(); onStoppedByBack() }
    val settled = rememberSettled(voice.session)

    LaunchedEffect(query, vm.server, signedIn, tries) {
        missed = null
        if (query.isBlank()) { answered = null; results = null; online = null; failed = false; onlineFailed = false; unsure = false; return@LaunchedEffect }
        if (spoken[0] != query) delay(350)
        spoken[0] = null
        val asked = query.trim()
        // The same words again (come back to, asked anew): what they gave stays until the whole answer is there.
        val before = shown[0]?.takeIf { it.query == asked && it.library.size + it.online.size > 0 }
        // Both at once; either may fail without hiding the other.
        coroutineScope {
            val library = async { loadOrNull { vm.search(asked) } }
            val plex = async { loadOrNull { vm.searchCatalog(asked) } }
            val found = library.await()
            if (before == null) {
                failed = found == null && vm.server != null
                results = found ?: emptyList()
                landOnFirst(found)
            }
            val more = plex.await()
            // The library is asked about these too: its own search misses other spellings and languages.
            val held = if (more.isNullOrEmpty() || vm.server == null) emptyMap() else vm.heldAmong(more)
            val answer = searchAnswer(before, asked, found, more, held)
            // The whole of an earlier answer needs no excuse: it is what these words gave.
            val stands = answer === before && answer.whole
            failed = !stands && found == null && vm.server != null
            onlineFailed = !stands && more == null
            unsure = !stands && held == null
            results = answer.library
            online = answer.online
            shown[0] = answer
            vm.lastSearch = answer
            val all = found != null && more != null && held != null
            answered = asked.takeIf { all }
            missed = asked.takeIf { !all }
            if (found == null) vm.loadFailed() // its answer brings serverBack, and the search with it
            landOnFirst(answer.library + answer.online)
            finishedOn = null
        }
    }

    // A film deleted from its menu here is gone at once.
    LaunchedEffect(vm.deletedFilms.films) {
        val left = results?.filterNot(vm::isDeleted) ?: return@LaunchedEffect
        if (left.size == results?.size) return@LaunchedEffect
        results = left
        shown[0] = vm.lastSearch
    }

    KeepFocus(vm, remember(results, online) { listOf(FocusRow("field", listOf("search-field")), FocusRow("results", (results.orEmpty() + online.orEmpty()).map { "q" + it.ratingKey })) })
    // The field and Speak stand in the grid's first row: opened anew, it starts there, wherever it was left.
    val grid = rememberLazyGridState()
    DefaultTileInView(vm) { glide -> if (glide) grid.animateScrollToItem(0) else grid.scrollToItem(0) }
    val keyboard = LocalSoftwareKeyboardController.current
    val firstTile = remember { FocusRequester() }
    val firstKey = (results?.firstOrNull() ?: online?.firstOrNull())?.ratingKey
    val lines = searchLines(
        query, signedIn, vm.server?.let { if (it.isJellyfin) "Jellyfin" else "Plex" },
        results?.size, failed || unsure, online?.size, onlineFailed,
    )
    Box(
        Modifier.fillMaxSize().onPreviewKeyEvent { e ->
            // An arrow is the person moving on: the listening ends, and what was said about the last one goes.
            if (e.type == KeyEventType.KeyDown && e.key in ARROWS) { voice.stop(); voice.line = null }
            false
        },
    ) {
        LazyVerticalGrid(
            state = grid,
            columns = GridCells.Fixed(6),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Tok.Edge, end = Tok.Edge, top = 48.dp, bottom = 60.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(
                    // Down lands on the first result: the search by position took the one under the field's middle, and from
                    // Speak the last of the row.
                    Modifier
                        .focusProperties {
                            onExit = {
                                if (requestedFocusDirection == FocusDirection.Down) { val _ = runCatching { firstTile.requestFocus() } }
                            }
                        }
                        .focusGroup(),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (fieldFocused) Color.White else Tok.Pill)
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (listening == null) {
                            Icon(Icons.Filled.Search, null, tint = if (fieldFocused) Color.Black else Tok.Text2, modifier = Modifier.size(24.dp))
                        } else {
                            ListeningDot(listening.ready) { voice.level }
                        }
                        Spacer(Modifier.width(12.dp))
                        // What is heard stands in place of the old words, which are kept until the listening has new ones.
                        val onScreen = listening?.let { cursorAtEnd(it.heard) } ?: field
                        Box {
                            if (onScreen.text.isEmpty()) Text(
                                when {
                                    listening == null -> "Movies, shows, actors…"
                                    listening.ready -> "Listening…"
                                    else -> "One moment…"
                                },
                                color = if (fieldFocused) Color.Gray else Tok.Text3, fontSize = 20.sp,
                            )
                            @Suppress("DEPRECATION") // TextFieldState overload: different IME/focus handling, not verified on the TV
                            BasicTextField(
                                value = onScreen,
                                onValueChange = {
                                    if (voice.listening == null) {
                                        if (it.text != field.text) { finishedOn = null; voice.line = null }
                                        if (keyboardTookSelection(field, it, SystemClock.uptimeMillis() - asked[0])) taken = field
                                        field = it
                                    }
                                },
                                singleLine = true,
                                textStyle = TextStyle(color = if (fieldFocused) Color.Black else Tok.Text, fontSize = 20.sp, fontWeight = FontWeight.Medium),
                                cursorBrush = SolidColor(if (fieldFocused) Color.Black else Color.White),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = {
                                    keyboard?.hide() // it lies over the results
                                    if (field.text.isNotBlank()) finish("search-field")
                                    placed[0] = false
                                    field = fieldAfter(field, FieldAct.ENTER, placed[0])
                                }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .remembersFocus("search-field", mem, isDefault = canSpeak == false)
                                    .onFocusChanged {
                                        if (it.isFocused && !fieldFocused) {
                                            placed[0] = false
                                            asked[0] = SystemClock.uptimeMillis()
                                            field = fieldAfter(field, FieldAct.ENTER, placed[0])
                                        }
                                        fieldFocused = it.isFocused
                                    }
                                    // Before the field's own handling: with a real remote it takes Left and Right for the focus.
                                    .onPreviewKeyEvent { e ->
                                        val step = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> 0 }
                                        when {
                                            e.type != KeyEventType.KeyDown -> false
                                            step != 0 -> cursorMoved(field, step)?.also { field = it; placed[0] = true } != null
                                            e.key == Key.DirectionCenter -> {
                                                asked[0] = SystemClock.uptimeMillis()
                                                field = fieldAfter(field, FieldAct.OK, placed[0])
                                                false
                                            }
                                            else -> false
                                        }
                                    }
                                    .leavesFieldOnUpDown(),
                            )
                        }
                    }
                    if (canSpeak == true) {
                        fun otherScreen() {
                            val plain = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a movie or a show")
                            val pick = voiceInput(speech?.screens.orEmpty())
                            val direct = pick?.let { (pkg, name) -> Intent(plain).setClassName(pkg, name) } ?: plain
                            // A handler that will not start: the plain intent once, then the field is still there to type in.
                            if (!started { voiceScreen.launch(direct) }) started { voiceScreen.launch(plain) }
                        }
                        // The next press does the opposite: a double OK counts once, and it cannot stop what it started.
                        ActionButton(
                            if (listening == null) "Speak" else "Stop",
                            Modifier.remembersFocus("search-mic", mem, isDefault = true), primary = true, toggles = true,
                        ) {
                            when {
                                speech?.way != SpeakWay.SERVICE -> otherScreen()
                                voice.listening != null -> if (settled()) voice.stop()
                                !voice.permitted() -> { voice.line = null; askForMic.launch(Manifest.permission.RECORD_AUDIO) }
                                else -> { keyboard?.hide(); listen() }
                            }
                        }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    if (listening != null) "Say a movie or a show. Back stops." else voice.line ?: lines.first,
                    color = Tok.Text2, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            fun tiles(found: List<PlexItem>) = items(found, key = { "q" + it.ratingKey }) { item ->
                // animateItem's placement and fade-out as before; its fade-in has no compositing control, so it is ours.
                Column(Modifier.animateItem(fadeInSpec = null).fadeInIfAdded(resultsAdded, "q" + item.ratingKey, spring(stiffness = Spring.StiffnessMediumLow))) {
                    PosterCard(
                        item = item,
                        imageUrl = vm.image(item.poster, 300, 450),
                        width = null,
                        modifier = Modifier.remembersFocus("q" + item.ratingKey, mem).onPlayKey(vm) { vm.open(item) }
                            .then(if (item.ratingKey == firstKey) Modifier.focusRequester(firstTile) else Modifier),
                        onFocus = { vm.spotlight = item },
                        onClick = { if (item.isEpisode) vm.play(item) else vm.details(item) },
                        onLongClick = { vm.openMenu(item, okPlays = item.isEpisode) },
                        badge = if (item.isCatalog) resultBadge(vm.watchlist, item) else deletingBadge(vm, item),
                        watched = item.watched || vm.watchlist.watchedOnline(item),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(item.headline, color = Tok.Text2, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(resultDetail(item), color = Tok.Text3, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            tiles(results ?: emptyList())
            lines.online?.let { line ->
                item(key = "online", span = { GridItemSpan(maxLineSpan) }) {
                    Text(line, color = Tok.Text2, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            tiles(online.orEmpty())
        }
    }
}

/** In the field's icon's place: grey until the microphone is open, then red and as large as what it hears. */
@Composable
private fun ListeningDot(open: Boolean, level: () -> Float) {
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(12.dp)
                .graphicsLayer { val s = 1f + level() * 0.9f; scaleX = s; scaleY = s }
                .clip(CircleShape)
                .background(if (open) Color(0xFFE5484D) else Tok.Text3),
        )
    }
}

/** An online result's mark: on its way, else the watched tick (none here), else that it is on the list already (OK then leads to Remove, not to Add). */
private fun resultBadge(list: WatchlistStore, item: PlexItem): String? =
    tileBadge(null, list.downloadState(item.ratingKey)) ?: if (list.onList(item.ratingKey) && !list.watchedOnline(item)) "On Watchlist" else null

/** Runs [launch]; false when the activity is missing or may not be started. */
private fun started(launch: () -> Unit): Boolean = try {
    launch()
    true
} catch (e: ActivityNotFoundException) {
    Log.w("Shelf", "speech input: ${e.javaClass.simpleName}")
    false
} catch (e: SecurityException) {
    Log.w("Shelf", "speech input: ${e.javaClass.simpleName}")
    false
}
