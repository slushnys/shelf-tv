package dev.shelf.tv.ui

import dev.shelf.tv.server.isJellyfin
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Log
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import dev.shelf.tv.plex.PlexItem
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

@Composable
fun SearchScreen(vm: ShelfViewModel) {
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    val kept = remember { vm.lastSearch?.takeIf { it.query == query.trim() } }
    var results by remember { mutableStateOf(kept?.library) }
    /** The last request itself failed (not "nothing found"). */
    var failed by remember { mutableStateOf(false) }
    /** Titles Plex knows online that the library's results do not have (null while asked); whether that request failed. */
    var online by remember { mutableStateOf(kept?.online) }
    var onlineFailed by remember { mutableStateOf(false) }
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
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { query = it }
    }

    LaunchedEffect(query, vm.server, signedIn) {
        if (query.isBlank()) { results = null; online = null; failed = false; onlineFailed = false; return@LaunchedEffect }
        delay(350)
        val asked = query.trim()
        // Both at once; either may fail without hiding the other.
        coroutineScope {
            val library = async { loadOrNull { vm.search(asked) } }
            val plex = async { loadOrNull { vm.searchCatalog(asked) } }
            val found = library.await()
            failed = found == null && vm.server != null
            results = found ?: emptyList()
            val more = plex.await()
            onlineFailed = more == null
            val beyond = catalogNotInLibrary(results ?: emptyList(), more ?: emptyList())
            online = beyond
            vm.lastSearch = SearchResults(asked, results ?: emptyList(), beyond)
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(6),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Tok.Edge, end = Tok.Edge, top = 48.dp, bottom = 60.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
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
                                onValueChange = { query = it },
                                singleLine = true,
                                textStyle = TextStyle(color = if (fieldFocused) Color.Black else Tok.Text, fontSize = 20.sp, fontWeight = FontWeight.Medium),
                                cursorBrush = SolidColor(if (fieldFocused) Color.Black else Color.White),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { }),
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
                val r = results
                Text(
                    when {
                        vm.server == null && !signedIn -> "Connect a media server to search your library."
                        query.isBlank() && vm.server == null -> "Search for a movie or a show."
                        query.isBlank() -> "Search everything on your ${if (vm.server?.isJellyfin == true) "Jellyfin" else "Plex"} server."
                        r == null -> "Searching…"
                        failed && online.isNullOrEmpty() -> "Search failed. Check the connection, then edit the search to try again."
                        failed -> "Your library could not be searched."
                        r.isEmpty() && online?.isEmpty() == true -> "No results for \"$query\"."
                        r.isEmpty() -> if (vm.server == null) "" else "Nothing in your library."
                        else -> "Results"
                    },
                    color = Tok.Text2, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            fun tiles(found: List<PlexItem>) = items(found, key = { "q" + it.ratingKey }) { item ->
                // animateItem's placement and fade-out as before; its fade-in has no compositing control, so it is ours.
                Box(Modifier.animateItem(fadeInSpec = null).fadeInIfAdded(resultsAdded, "q" + item.ratingKey, spring(stiffness = Spring.StiffnessMediumLow))) {
                    PosterCard(
                        item = item,
                        imageUrl = vm.image(item.poster, 300, 450),
                        width = null,
                        modifier = Modifier.remembersFocus("q" + item.ratingKey, mem),
                        onFocus = { vm.spotlight = item },
                        onClick = { if (item.isEpisode) vm.play(item) else vm.details(item) },
                        onLongClick = { vm.openMenu(item, okPlays = item.isEpisode) },
                    )
                }
            }
            tiles(results ?: emptyList())
            val more = online.orEmpty()
            if (signedIn && query.isNotBlank() && (more.isNotEmpty() || onlineFailed)) {
                item(key = "online", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        // With the library unsearched nothing can be said to be missing from it.
                        if (onlineFailed) "Plex's online search did not answer." else if (failed) "On Plex" else "Not in Your Library",
                        color = Tok.Text2, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
                tiles(more)
            }
        }
    }
}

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
