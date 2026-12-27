package dev.shelf.tv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.shelf.tv.BuildConfig
import dev.shelf.tv.data.DebugProps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val TAG = "Shelf"
private const val SKIP_S = 10

/**
 * A YouTube trailer, full screen with sound, in YouTube's own embedded player: Shelf has its keys, YouTube its picture. The
 * title's art with a spinner covers it until it plays; from then on nothing of Shelf's is drawn over it (YouTube's condition).
 */
@Composable
fun YoutubeTrailer(vm: ShelfViewModel, show: TrailerShow, id: String) {
    val ctx = LocalContext.current
    // The second half of the double OK that opened it does not pause it.
    val settled = rememberSettled(Unit)
    val open = vm.trailer === show
    var player by remember { mutableStateOf<YoutubePlayer?>(null) }
    /** There is something to see: the cover is gone, the keys work. */
    var plays by remember { mutableStateOf(false) }
    /** When the picture last moved, or could not be expected to. */
    val moved = remember { longArrayOf(SystemClock.uptimeMillis()) }
    /** Something else is in front (another app opening, the assistant). */
    val covered = remember { booleanArrayOf(false) }

    fun toggle(pause: Boolean) {
        if (!plays) return // still loading: it would never start
        show.paused = pause
        player?.send(if (pause) "pause" else "play")
    }

    LaunchedEffect(show) {
        // The spinner is on screen first: the process's first WebView keeps the main thread busy for a while.
        repeat(2) { withFrameNanos { } }
        val there = withContext(Dispatchers.IO) { YoutubePlayer.warmUp(ctx) }
        if (vm.trailer !== show) return@LaunchedEffect // left, or the TV went to sleep, meanwhile
        // An advertisement is only heard, the page tells nothing of it: a sound is taken for one once there was a moment without any.
        var quiet = !vm.soundPlays()
        var began = false
        val made = if (there) YoutubePlayer.create(ctx, id, silent = DebugProps.noAudio) { event ->
            if (vm.trailer !== show) return@create
            if (event == YoutubeEvent.Ready || event == YoutubeEvent.Playing || event == YoutubeEvent.Moved) moved[0] = SystemClock.uptimeMillis()
            when (event) {
                YoutubeEvent.Playing -> { began = true; plays = true; if (covered[0]) toggle(true) else show.paused = false }
                YoutubeEvent.Paused -> if (plays) show.paused = true // by OK, or something else took the sound
                YoutubeEvent.Ended -> vm.closeTrailer() // before YouTube's suggestions
                is YoutubeEvent.Failed -> vm.youtubeFailed(show, toApp = youtubeAppHasIt(event.code) && !covered[0]) // not over what is in front
                YoutubeEvent.Ready, YoutubeEvent.Moved -> Unit
            }
        } else null
        if (made == null) return@LaunchedEffect vm.youtubeFailed(show, toApp = true)
        player = made
        val since = SystemClock.uptimeMillis()
        moved[0] = since // loading the WebView, slow the first time, is not YouTube's
        while (vm.trailer === show) {
            delay(500)
            val sound = !began && vm.soundPlays()
            if (!sound) quiet = true
            val advert = sound && quiet && SystemClock.uptimeMillis() - since < ADVERT_MAX_MS
            if (advert) plays = true
            if (show.paused || advert) moved[0] = SystemClock.uptimeMillis()
            if (trailerStuck(SystemClock.uptimeMillis() - moved[0], show.paused, advert)) {
                Log.w(TAG, "youtube: stuck")
                return@LaunchedEffect vm.youtubeFailed(show, toApp = false)
            }
        }
    }
    DisposableEffect(player) {
        val made = player
        onDispose { made?.close() }
    }
    LaunchedEffect(open) { if (!open) player?.close() } // silent at once: this screen is still composed while it leaves
    // Silent at once: the stop below can come seconds later. OK goes on if it never does.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { covered[0] = true; toggle(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { covered[0] = false }
    // HOME, standby, the screensaver: gone, whether or not this is recomposed before the TV wakes.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player?.close() }

    val cover = rememberArtCover(vm.image(show.item.backdrop, 1920, 1080), vm.image(show.item.backdrop, 64, 36))
    Box(
        Modifier
            .fillMaxSize()
            .remembersFocus("trailer-screen", vm.focus, isDefault = true)
            .onPreviewKeyEvent { e ->
                val first = e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause -> if (first && settled()) toggle(!show.paused)
                    Key.MediaPlay -> if (first) toggle(false)
                    Key.MediaPause -> if (first) toggle(true)
                    Key.DirectionLeft -> if (first && plays) player?.send("skip:-$SKIP_S")
                    Key.DirectionRight -> if (first && plays) player?.send("skip:$SKIP_S")
                    Key.DirectionUp, Key.DirectionDown -> Unit
                    else -> return@onPreviewKeyEvent false
                }
                true
            }
            .focusable(),
        contentAlignment = Alignment.Center,
    ) {
        player?.takeIf { open }?.let { p ->
            AndroidView(factory = { p }, update = { it.keepScreenOn = !show.paused }, modifier = Modifier.fillMaxSize()) // a still picture must not keep an OLED awake
        }
        if (open && !plays) {
            Box(Modifier.fillMaxSize().background(Color.Black).drawBehind { cover?.let { drawArtCover(it, 1f) } }, contentAlignment = Alignment.Center) { Spinner() }
        }
    }
}

/**
 * YouTube's embedded (IFrame) player in a WebView that can do nothing else: one page of ours around it, no other page, window,
 * file or permission. The page and Shelf talk over a message port, which only that page gets: YouTube's frame has no way in.
 * Made for one trailer and gone with it ([close]).
 */
@SuppressLint("ViewConstructor")
class YoutubePlayer private constructor(
    ctx: Context, private val id: String, private val silent: Boolean, private val onEvent: (YoutubeEvent) -> Unit,
) : FrameLayout(ctx) {
    private var web: WebView? = null
    private var port: WebMessagePort? = null

    @SuppressLint("SetJavaScriptEnabled") // YouTube's player is one
    private fun start() {
        val w = WebView(context)
        web = w
        w.setBackgroundColor(android.graphics.Color.BLACK)
        // The keys are Shelf's (YoutubeTrailer).
        w.isFocusable = false
        w.isFocusableInTouchMode = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        w.settings.apply {
            javaScriptEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.isForMainFrame || request.url.scheme != "https"

            /** Our page as this WebView names it: the first one to start. */
            private var ours: String? = null

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (ours == null) ours = url.orEmpty() else if (url.orEmpty() != ours) fail("another page")
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (port == null && web === view) connect(view)
            }

            /** The page's process crashed or was killed for memory: only the trailer goes with it. */
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                fail("the page's process is gone (crashed: ${detail.didCrash()})")
                return true
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean = true.also { result.cancel() }
            override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean = true.also { result.cancel() }
            override fun onJsPrompt(view: WebView, url: String?, message: String?, value: String?, result: JsPromptResult): Boolean = true.also { result.cancel() }
            override fun onJsBeforeUnload(view: WebView, url: String?, message: String?, result: JsResult): Boolean = true.also { result.confirm() }
        }
        addView(w, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The address is how YouTube wants an app to say who it is (error 153: a page that does not).
        w.loadDataWithBaseURL(ORIGIN, page(id, silent), "text/html", "utf-8", null)
    }

    private fun connect(view: WebView) {
        val (mine, theirs) = view.createWebMessageChannel()
        port = mine
        mine.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                if (web == null) return
                if (BuildConfig.DEBUG) Log.d(TAG, "youtube: ${message.data}")
                youtubeEvent(message.data)?.let {
                    if (it is YoutubeEvent.Failed) Log.w(TAG, "youtube: error ${it.code}")
                    onEvent(it)
                }
            }
        })
        view.postWebMessage(WebMessage("", arrayOf(theirs)), Uri.parse(ORIGIN))
    }

    private fun fail(why: String) {
        if (web == null) return
        Log.w(TAG, "youtube: $why")
        close()
        onEvent(YoutubeEvent.Failed(0))
    }

    /** "play", "pause", "skip:<seconds>". */
    fun send(command: String) {
        port?.postMessage(WebMessage(command))
    }

    /** Stops the sound and takes the WebView down. */
    fun close() {
        val w = web ?: return
        web = null
        val _ = runCatching { port?.close() }
        port = null
        removeView(w)
        w.destroy()
    }

    companion object {
        /** Who the player's page says it is. */
        private const val ORIGIN = "https://" + BuildConfig.APPLICATION_ID

        /** The device has a WebView. */
        fun available(): Boolean = runCatching { WebView.getCurrentWebViewPackage() }.getOrNull() != null

        /** Loads the WebView's code, which would hold up the main thread at the first one; false: it cannot be loaded. */
        fun warmUp(ctx: Context): Boolean = runCatching { WebSettings.getDefaultUserAgent(ctx) }.onFailure { Log.w(TAG, "youtube: no WebView: $it") }.isSuccess

        /** Null when the WebView cannot be made (being updated, broken). */
        fun create(ctx: Context, id: String, silent: Boolean, onEvent: (YoutubeEvent) -> Unit): YoutubePlayer? {
            val player = YoutubePlayer(ctx, id, silent, onEvent)
            return runCatching { player.start(); player }.onFailure { Log.w(TAG, "youtube: no WebView: $it"); player.close() }.getOrNull()
        }

        /** The page: YouTube's script and the player, nothing else may load ([id] is a checked one, see [youtubeId]). */
        private fun page(id: String, silent: Boolean): String = """
<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline' https://www.youtube.com; frame-src https://www.youtube-nocookie.com">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}iframe{position:absolute;left:0;top:0;width:100%;height:100%;border:0}</style></head>
<body><div id="player"></div><script>
var port, player, target = 0, targetAt = 0, last = 0;
function say(m) { port.postMessage(m); }
window.onmessage = function (e) {
  if (port || !e.ports.length) return;
  port = e.ports[0];
  port.onmessage = function (m) { command(m.data); };
  var s = document.createElement('script');
  s.src = 'https://www.youtube.com/iframe_api';
  s.onerror = function () { say('error:0'); };
  document.body.appendChild(s);
};
function onYouTubeIframeAPIReady() {
  player = new YT.Player('player', {
    host: 'https://www.youtube-nocookie.com', videoId: '$id', width: '100%', height: '100%',
    playerVars: { autoplay: 1, controls: 1, disablekb: 1, fs: 0, rel: 0, playsinline: 1, iv_load_policy: 3, mute: ${if (silent) 1 else 0}, origin: '$ORIGIN' },
    events: {
      onReady: function () { say('ready'); player.playVideo(); setInterval(watch, 1000); },
      onStateChange: function (e) { if (e.data === 1) captionsOff(); say('state:' + e.data); },
      onError: function (e) { say('error:' + e.data); }
    }
  });
}
// The player shows computer-made captions unasked, and no key of the remote reaches its CC button.
function captionsOff() { try { player.unloadModule('captions'); } catch (e) {} }
function watch() {
  var t = player.getCurrentTime();
  if (t !== last) { last = t; say('time:' + t.toFixed(1)); }
}
function command(c) {
  if (!player || !player.seekTo) return;
  if (c === 'play') player.playVideo();
  else if (c === 'pause') player.pauseVideo();
  else if (c.indexOf('skip:') === 0) {
    // Presses in quick succession add up: the player tells its new time only a while after a jump.
    var now = Date.now(), from = now - targetAt < 1500 ? target : player.getCurrentTime();
    target = Math.max(0, Math.min(from + Number(c.slice(5)), Math.max(0, player.getDuration() - 1)));
    targetAt = now;
    player.seekTo(target, true);
  }
}
</script></body></html>
""".trim()
    }
}
