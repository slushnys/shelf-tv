package dev.shelf.tv

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import coil.load
import dev.shelf.tv.data.HomeCache
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.ui.clockText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Screensaver: a slow Ken Burns slideshow of the library's backdrop art with the title
 * and a clock, built from the cached home snapshot (works even if the server is asleep
 * for anything already cached by the image loader).
 */
class ShelfDream : DreamService() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var a: ImageView
    private lateinit var b: ImageView
    private lateinit var title: TextView
    private lateinit var clock: TextView
    private var slides: List<Pair<String, String>> = emptyList()
    private var index = 0
    private var front = true
    private var scope: CoroutineScope? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        a = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        b = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        root.addView(a, FrameLayout.LayoutParams(-1, -1))
        root.addView(b, FrameLayout.LayoutParams(-1, -1))
        root.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(200, 0, 0, 0), Color.TRANSPARENT, Color.TRANSPARENT),
            )
        }, FrameLayout.LayoutParams(-1, -1))
        val pad = (resources.displayMetrics.widthPixels * 0.045f).toInt()
        title = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 30f; typeface = Typeface.DEFAULT_BOLD; alpha = 0.9f
        }
        clock = TextView(this).apply { setTextColor(Color.WHITE); textSize = 34f; alpha = 0.9f }
        root.addView(title, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(pad, 0, 0, pad) })
        root.addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, pad, pad) })
        setContentView(root)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        tick.run()
        // The snapshot is JSON on disk: decode it in the background, start the slides once ready.
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { s ->
            s.launch {
                slides = withContext(Dispatchers.IO) { loadSlides() }
                next.run()
            }
        }
    }

    override fun onDreamingStopped() {
        scope?.cancel(); scope = null
        handler.removeCallbacksAndMessages(null)
        super.onDreamingStopped()
    }

    private fun loadSlides(): List<Pair<String, String>> {
        val snap = HomeCache.read(this)
        val server = snap?.server ?: return emptyList()
        val items: List<PlexItem> = (snap.continueWatching + snap.recent.flatMap { it.items })
            .distinctBy { it.titleOwnerKey }
        return items.mapNotNull { item ->
            val art = item.art ?: item.grandparentArt ?: return@mapNotNull null
            imageUrl(server, art)?.let { it to item.headline }
        }.shuffled()
    }

    /** Same URL PlexClient.imageUrl builds (1920×1080), without constructing a client for it. */
    private fun imageUrl(server: PlexServer, path: String): String? {
        if (path.isBlank()) return null
        if (path.startsWith("http")) return path
        return server.baseUrl + "/photo/:/transcode?width=1920&height=1080&minSize=1&upscale=1" +
            "&url=" + Uri.encode(path) + "&X-Plex-Token=" + server.token
    }

    private val tick = object : Runnable {
        override fun run() {
            clock.text = clockText(this@ShelfDream)
            handler.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L) // next minute boundary
        }
    }

    private val next = object : Runnable {
        override fun run() {
            if (slides.isEmpty()) { title.text = "Shelf"; return }
            val (url, name) = slides[index++ % slides.size]
            val incoming = if (front) a else b
            val outgoing = if (front) b else a
            front = !front
            incoming.load(url) {
                crossfade(false)
                listener(onSuccess = { _, _ ->
                    title.text = name
                    incoming.bringToFront(); title.bringToFront(); clock.bringToFront()
                    incoming.scaleX = 1.0f; incoming.scaleY = 1.0f
                    AnimatorSet().apply {
                        playTogether(
                            ObjectAnimator.ofFloat(incoming, View.ALPHA, 0f, 1f).setDuration(2500),
                            ObjectAnimator.ofFloat(outgoing, View.ALPHA, outgoing.alpha, 0f).setDuration(2500),
                            ObjectAnimator.ofFloat(incoming, View.SCALE_X, 1.0f, 1.08f).setDuration(16_000).apply { interpolator = LinearInterpolator() },
                            ObjectAnimator.ofFloat(incoming, View.SCALE_Y, 1.0f, 1.08f).setDuration(16_000).apply { interpolator = LinearInterpolator() },
                        )
                        start()
                    }
                })
            }
            handler.postDelayed(this, 14_000)
        }
    }
}
