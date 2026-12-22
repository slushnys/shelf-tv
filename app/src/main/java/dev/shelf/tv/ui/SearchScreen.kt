package dev.shelf.tv.ui

import dev.shelf.tv.server.isJellyfin
import android.content.Intent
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Whether a speech recogniser exists; it can't change while the app runs. */
private var speechAvailable: Boolean? = null

@Composable
fun SearchScreen(vm: ShelfViewModel) {
    val ctx = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<PlexItem>?>(null) }
    /** The last request itself failed (not "nothing found"). */
    var failed by remember { mutableStateOf(false) }
    val resultsAdded = rememberAddedKeys(results ?: emptyList()) { "q" + it.ratingKey }
    var fieldFocused by remember { mutableStateOf(false) }
    val mem = vm.focus

    // Resolved off the main thread (it can take tens of ms). Until known, neither the field nor
    // the mic claims default focus, so focus doesn't jump between them when the answer arrives.
    var canSpeak by remember { mutableStateOf(speechAvailable) }
    LaunchedEffect(Unit) {
        if (canSpeak != null) return@LaunchedEffect
        canSpeak = withContext(Dispatchers.IO) {
            runCatching {
                ctx.packageManager.queryIntentActivities(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0).isNotEmpty()
            }.getOrDefault(false)
        }.also { speechAvailable = it }
    }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { query = it }
    }

    LaunchedEffect(query, vm.server) {
        if (query.isBlank()) { results = null; failed = false; return@LaunchedEffect }
        delay(350)
        val found = loadOrNull { vm.search(query.trim()) }
        failed = found == null
        results = found ?: emptyList()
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
                            voice.launch(
                                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "Search your library")
                            )
                        }
                    }
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                val r = results
                Text(
                    when {
                        vm.server == null -> "Connect a media server to search your library."
                        query.isBlank() -> "Search everything on your ${if (vm.server?.isJellyfin == true) "Jellyfin" else "Plex"} server."
                        r == null -> "Searching…"
                        failed -> "Search failed. Check the connection, then edit the search to try again."
                        r.isEmpty() -> "No results for “$query”."
                        else -> "Results"
                    },
                    color = Tok.Text2, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            items(results ?: emptyList(), key = { "q" + it.ratingKey }) { item ->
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
        }
    }
}
