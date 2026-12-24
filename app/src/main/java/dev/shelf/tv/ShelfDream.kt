package dev.shelf.tv

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.dreams.DreamService
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import dev.shelf.tv.data.HomeCache
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.server.safeError
import dev.shelf.tv.server.serverImageUrl
import dev.shelf.tv.ui.clockText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the title and the clock stand: [swapped] = the clock on the left; moved [dx], [dy] inwards from the corners, in steps of a 1920-wide screen's px. */
internal data class DreamPlace(val swapped: Boolean, val dx: Int, val dy: Int)

/** The place after [step] moves: another one each time, the corners changed every eighth, so no pixel of an OLED panel holds the text for long. */
internal fun dreamPlace(step: Int): DreamPlace {
    val across = intArrayOf(0, 36, 72, 18, 54)
    val up = intArrayOf(0, 28, 56)
    return DreamPlace((step / 8) % 2 == 1, across[step % across.size], up[step % up.size])
}

/** Pictures tried for one slide before the last good one simply stays. */
internal const val DREAM_TRIES = 3

/** The time until the next slide, after [failedTurns] turns in a row without a picture: a server that is away is left in peace. */
internal fun dreamWait(failedTurns: Int): Long = minOf(14_000L shl failedTurns.coerceIn(0, 5), 300_000L)

private const val TEXT_ALPHA = 0.7f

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
    /** The picture on screen is [a]'s (else [b]'s, or none yet). */
    private var showsA = false
    private lateinit var scrim: View
    private var name = ""
    private var step = 0
    private var movedAt = 0L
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
        scrim = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(Color.argb(200, 0, 0, 0), Color.TRANSPARENT, Color.TRANSPARENT),
            )
        }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        title = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 30f; typeface = Typeface.DEFAULT_BOLD; alpha = 0f
            maxWidth = (resources.displayMetrics.widthPixels * 0.6f).toInt()
        }
        clock = TextView(this).apply { setTextColor(Color.WHITE); textSize = 34f; alpha = 0f }
        root.addView(title, FrameLayout.LayoutParams(-2, -2))
        root.addView(clock, FrameLayout.LayoutParams(-2, -2))
        place()
        setContentView(root)
    }

    /** Puts the texts at their next place, at once. */
    private fun place() {
        val screen = resources.displayMetrics.widthPixels
        val pad = (screen * 0.045f).toInt()
        val p = dreamPlace(step++)
        val x = pad + p.dx * screen / 1920
        val y = pad + p.dy * screen / 1920
        fun View.at(start: Boolean) {
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or if (start) Gravity.START else Gravity.END).apply { setMargins(x, 0, x, y) }
        }
        title.text = name
        title.at(!p.swapped)
        clock.at(p.swapped)
    }

    /** The texts fade out, move and fade in again, with the slide's title. A text view without a background fades without a buffer. */
    private fun moveTexts() {
        movedAt = SystemClock.elapsedRealtime()
        for (v in listOf(title, clock)) v.animate().cancel()
        title.animate().alpha(0f).setDuration(600)
        clock.animate().alpha(0f).setDuration(600).withEndAction {
            place()
            title.animate().alpha(TEXT_ALPHA).setDuration(900)
            clock.animate().alpha(TEXT_ALPHA).setDuration(900)
        }
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        tick.run()
        // The snapshot is JSON on disk: decode it in the background, start the slides once ready.
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { s ->
            s.launch {
                slides = withContext(Dispatchers.IO) { loadSlides() }
                if (slides.isEmpty()) { name = "Shelf"; moveTexts() } else playSlides()
            }
        }
    }

    override fun onDreamingStopped() {
        scope?.cancel(); scope = null
        handler.removeCallbacksAndMessages(null)
        for (v in listOf(title, clock)) v.animate().cancel()
        super.onDreamingStopped()
    }

    private fun loadSlides(): List<Pair<String, String>> {
        val snap = HomeCache.read(this)
        val server = snap?.server ?: return emptyList()
        val items: List<PlexItem> = (snap.continueWatching + snap.recent.flatMap { it.items })
            .distinctBy { it.titleOwnerKey }
        return items.mapNotNull { item ->
            val art = item.art ?: item.grandparentArt ?: return@mapNotNull null
            serverImageUrl(server, art, 1920, 1080)?.let { it to item.headline }
        }.shuffled()
    }

    private val tick = object : Runnable {
        override fun run() {
            clock.text = clockText(this@ShelfDream)
            // Slides move the texts; without any (nothing saved, the server away) the minute does.
            if (SystemClock.elapsedRealtime() - movedAt > 50_000) moveTexts()
            handler.postDelayed(this, 60_000L - System.currentTimeMillis() % 60_000L) // next minute boundary
        }
    }

    private suspend fun playSlides() {
        var failedTurns = 0
        while (scope?.isActive == true) {
            if (nextSlide()) failedTurns = 0 else failedTurns++
            if (failedTurns > 0) Log.i("Shelf", "dream: no picture, next try in ${dreamWait(failedTurns) / 1000}s")
            delay(dreamWait(failedTurns))
        }
    }

    /** Loads the next picture that can be had (at most [DREAM_TRIES] tried), and only then changes to it. False: the one on screen stays. */
    private suspend fun nextSlide(): Boolean {
        val screen = resources.displayMetrics
        repeat(minOf(DREAM_TRIES, slides.size)) {
            val (url, headline) = slides[index++ % slides.size]
            val result = imageLoader.execute(ImageRequest.Builder(this).data(url).size(screen.widthPixels, screen.heightPixels).build())
            if (result is SuccessResult) {
                show(result.drawable, headline)
                return true
            }
            (result as? coil.request.ErrorResult)?.let { Log.w("Shelf", "dream: ${safeError(it.throwable)}") }
        }
        return false
    }

    private fun show(picture: Drawable, headline: String) {
        val incoming = if (showsA) b else a
        val outgoing = if (showsA) a else b
        showsA = !showsA
        incoming.setImageDrawable(picture)
        // Above the picture before it, and the scrim and the texts above both.
        incoming.bringToFront(); scrim.bringToFront(); title.bringToFront(); clock.bringToFront()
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
        name = headline
        moveTexts()
    }
}
