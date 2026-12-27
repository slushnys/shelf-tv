package dev.shelf.tv.ui

import dev.shelf.tv.server.isJellyfin
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log
import android.speech.RecognizerIntent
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
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.isCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The activities that take speech input, as (package, class); they can't change while the app runs. */
private var speechHandlers: List<Pair<String, String>>? = null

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

@Composable
fun SearchScreen(vm: ShelfViewModel) {
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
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

    // Resolved off the main thread (it can take tens of ms). Until known, neither the field nor
    // the mic claims default focus, so focus doesn't jump between them when the answer arrives.
    var handlers by remember { mutableStateOf(speechHandlers) }
    LaunchedEffect(Unit) {
        if (handlers != null) return@LaunchedEffect
        handlers = withContext(Dispatchers.IO) {
            runCatching {
                ctx.packageManager.queryIntentActivities(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0)
                    .map { it.activityInfo.packageName to it.activityInfo.name }
            }.getOrDefault(emptyList())
        }.also { speechHandlers = it }
    }
    val canSpeak = handlers?.isNotEmpty()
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
        if (missed == query.trim()) tries++
        if (answered == query.trim()) { landOnFirst(results.orEmpty() + online.orEmpty()); finishedOn = null }
    }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
            query = it
            finish("search-mic")
        }
    }

    LaunchedEffect(query, vm.server, signedIn, tries) {
        missed = null
        if (query.isBlank()) { answered = null; results = null; online = null; failed = false; onlineFailed = false; unsure = false; return@LaunchedEffect }
        delay(350)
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

    KeepFocus(vm, remember(results, online) { listOf(FocusRow("field", listOf("search-field")), FocusRow("results", (results.orEmpty() + online.orEmpty()).map { "q" + it.ratingKey })) })
    val keyboard = LocalSoftwareKeyboardController.current
    val firstTile = remember { FocusRequester() }
    val firstKey = (results?.firstOrNull() ?: online?.firstOrNull())?.ratingKey
    val lines = searchLines(
        query, signedIn, vm.server?.let { if (it.isJellyfin) "Jellyfin" else "Plex" },
        results?.size, failed || unsure, online?.size, onlineFailed,
    )
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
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
                        Icon(Icons.Filled.Search, null, tint = if (fieldFocused) Color.Black else Tok.Text2, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(12.dp))
                        Box {
                            if (query.isEmpty()) Text("Movies, shows, actors…", color = if (fieldFocused) Color.Gray else Tok.Text3, fontSize = 20.sp)
                            @Suppress("DEPRECATION") // TextFieldState overload: different IME/focus handling, not verified on the TV
                            BasicTextField(
                                value = query,
                                onValueChange = { query = it; finishedOn = null },
                                singleLine = true,
                                textStyle = TextStyle(color = if (fieldFocused) Color.Black else Tok.Text, fontSize = 20.sp, fontWeight = FontWeight.Medium),
                                cursorBrush = SolidColor(if (fieldFocused) Color.Black else Color.White),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = {
                                    keyboard?.hide() // it lies over the results
                                    if (query.isNotBlank()) finish("search-field")
                                }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .remembersFocus("search-field", mem, isDefault = canSpeak == false)
                                    .onFocusChanged { fieldFocused = it.isFocused }
                                    .leavesFieldOnUpDown(),
                            )
                        }
                    }
                    if (canSpeak == true) {
                        ActionButton("Speak", Modifier.remembersFocus("search-mic", mem, isDefault = true), primary = true) {
                            val plain = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a movie or a show")
                            val pick = voiceInput(handlers.orEmpty())
                            val direct = pick?.let { (pkg, name) -> Intent(plain).setClassName(pkg, name) } ?: plain
                            // A handler that will not start: the plain intent once, then the field is still there to type in.
                            if (!started { voice.launch(direct) }) started { voice.launch(plain) }
                        }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    lines.first,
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
                        badge = if (item.isCatalog) resultBadge(vm.watchlist, item) else null,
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

/** An online result's mark: on its way, else that it is on the list already (OK then leads to Remove, not to Add). */
private fun resultBadge(list: WatchlistStore, item: PlexItem): String? =
    tileBadge(null, list.downloadState(item.ratingKey)) ?: if (list.onList(item.ratingKey)) "On Watchlist" else null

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
