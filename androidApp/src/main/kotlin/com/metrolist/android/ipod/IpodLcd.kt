package com.metrolist.android.ipod

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Everything the LCD needs for one frame. */
data class LcdFrame(
    val page: IpodPage,
    val previous: IpodPage?,
    val slide: Float,
    val items: List<MenuItem>,
    val previousItems: List<MenuItem>,
    val backlit: Float,
    val isPlaying: Boolean,
    val hasSong: Boolean,
    val battery: Float,
    val charging: Boolean,
    val songTitle: String,
    val songArtist: String,
    val songAlbum: String,
    val queueIndex: Int,
    val queueSize: Int,
    val shuffle: Boolean,
    val repeat: Int,
    val positionMs: Long,
    val durationMs: Long,
    val mode: NowPlayingMode,
    /** 0 = progress bar shown, 1 = volume bar shown; animates between. */
    val volumeShift: Float,
    val scrubMs: Long,
    val volume: Int,
    val volumeMax: Int,
    val loadingQueue: Boolean,
    /** 0 = not casting, 1 = connecting (icon blinks), 2 = connected. */
    val castIcon: Int = 0,
    val now: Long,
)

/**
 * Draws the first-generation iPod screen. Geometry follows a 273x223 logical screen
 * (title bar 37, six 30-unit rows), the proportions of the original 160x128 panel at Chicago 12.
 */
class IpodLcd(
    chicago: Typeface,
) {
    private val text =
        TextPaint().apply {
            isAntiAlias = true
            typeface = chicago
            textSize = 26f
            color = INK
        }
    private val fill = Paint().apply { isAntiAlias = true }
    private val stroke = Paint().apply { isAntiAlias = true; style = Paint.Style.STROKE }
    private val clock = SimpleDateFormat("H:mm", Locale.getDefault())
    // The whole iPod UI is English, as on the 1G, so the date follows it rather than the system language.
    private val date = SimpleDateFormat("EEE d MMM yyyy", Locale.ENGLISH)
    private lateinit var canvas: Canvas
    private var inverse = INVERSE
    private var frameNow = 0L

    fun render(target: Canvas, widthPx: Float, f: LcdFrame) {
        canvas = target
        val heightPx = widthPx * H / W
        ensureCache(widthPx.toInt(), heightPx.toInt())
        target.drawBitmap(glassUnlit!!, 0f, 0f, null)
        if (f.backlit > 0f) {
            bitmapPaint.alpha = (f.backlit * 255).toInt()
            target.drawBitmap(glassLit!!, 0f, 0f, bitmapPaint)
        }
        canvas.save()
        canvas.scale(widthPx / W, widthPx / W)
        inverse = blend(INVERSE, INVERSE_BACKLIT, f.backlit)
        frameNow = f.now
        drawTitleBar(f)

        val dx = f.slide * W
        canvas.save()
        canvas.clipRect(0f, CONTENT_TOP, W, H)
        if (dx != 0f && f.previous != null) {
            // Forward: old page leaves to the left; back: old page leaves to the right.
            canvas.save()
            canvas.translate(if (dx > 0) dx - W else dx + W, 0f)
            drawPage(f.previous, f.previousItems, f)
            canvas.restore()
        }
        canvas.save()
        canvas.translate(dx, 0f)
        drawPage(f.page, f.items, f)
        canvas.restore()
        canvas.restore()
        canvas.restore()
        target.drawBitmap(edge!!, 0f, 0f, null)
    }

    private val bitmapPaint = Paint()
    private var glassUnlit: Bitmap? = null
    private var glassLit: Bitmap? = null
    private var edge: Bitmap? = null

    /** The glass, backlight and recessed edge never change, so they are painted once per size. */
    private fun ensureCache(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || glassUnlit?.width == w && glassUnlit?.height == h) return
        val sx = w / W
        glassUnlit = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
            Canvas(b).apply { scale(sx, sx); paintGlass(this, lit = false) }
        }
        glassLit = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
            Canvas(b).apply { scale(sx, sx); paintGlass(this, lit = true) }
        }
        edge = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
            val p =
                Paint().apply {
                    style = Paint.Style.STROKE
                    strokeWidth = w * 0.03f
                    color = 0x664D4D4D
                    maskFilter = BlurMaskFilter(w * 0.03f, BlurMaskFilter.Blur.NORMAL)
                }
            Canvas(b).drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        }
    }

    // region glass and chrome

    private fun paintGlass(
        c: Canvas,
        lit: Boolean,
    ) {
        val p = Paint().apply { isAntiAlias = true }
        if (!lit) {
            p.shader = LinearGradient(0f, 0f, W, H, GLASS_DARK, GLASS_LIGHT, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, W, H, p)
            p.shader = null
            p.color = Color.argb(26, 72, 70, 71)
            c.drawRect(0f, 0f, W, H, p)
            return
        }
        // Side-lit LED backlight: a cool blue cast with three warm bulbs along the left edge.
        p.shader = LinearGradient(0f, 0f, W, H, LIT_DARK, LIT_LIGHT, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W, H, p)
        for (y in floatArrayOf(0.19f, 0.53f, 0.83f)) {
            p.shader =
                RadialGradient(
                    -6f, H * y, H * 0.6f,
                    intArrayOf(Color.argb(90, 254, 249, 220), Color.argb(30, 254, 249, 220), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.25f, 1f),
                    Shader.TileMode.CLAMP,
                )
            c.drawRect(0f, 0f, W, H, p)
        }
    }

    private fun drawTitleBar(f: LcdFrame) {
        text.color = INK
        text.textSize = 26f
        text.textAlign = Paint.Align.CENTER
        canvas.drawText(ellipsize(f.page.title, W - 86f), W / 2f, 28f, text)
        text.textAlign = Paint.Align.LEFT
        pixRect(3, 22, toPx(W) - 6, 1)

        if (f.hasSong) sprite(5, 6, if (f.isPlaying) PLAY else PAUSE)
        // AirPlay-style glyph, Apple's own mark for "playing on another device"; blinks while connecting.
        if (f.castIcon == 2 || f.castIcon == 1 && frameNow / 500 % 2 == 0L) sprite(if (f.hasSong) 13 else 5, 6, CAST)
        drawBattery(f.battery, f.charging)
    }

    /** Status battery as in Apple's 1G guide: four cells; while charging a bolt sits on its left edge and the cells fill in turn. */
    private fun drawBattery(level: Float, charging: Boolean) {
        val x = 143
        val y = 7
        sprite(x, y, if (charging) BATTERY_UNDER_BOLT else BATTERY)
        val cells =
            if (charging) {
                (frameNow / 600 % 5).toInt()
            } else {
                (level.coerceIn(0f, 1f) * 4 + 0.5f).toInt().coerceIn(if (level > 0.02f) 1 else 0, 4)
            }
        for (i in 0 until cells) {
            val cx = x + 2 + i * 4
            // Keep the gap around the bolt clear of the first cell too.
            if (charging && i == 0) sprite(cx, y + 2, CELL_UNDER_BOLT) else pixRect(cx, y + 2, 3, 6)
        }
        if (charging) sprite(x + BOLT_DX, y + BOLT_DY, BOLT)
    }

    /** Draws pixel art ('#' = ink) with its top-left corner at panel pixel (px, py). */
    private fun sprite(
        px: Int,
        py: Int,
        art: Array<String>,
        color: Int = INK,
    ) {
        art.forEachIndexed { r, row ->
            var c = 0
            while (c < row.length) {
                if (row[c] != '#') {
                    c++
                    continue
                }
                val start = c
                while (c < row.length && row[c] == '#') c++
                pixRect(px + start, py + r, c - start, 1, color)
            }
        }
    }

    private fun pixRect(
        px: Int,
        py: Int,
        w: Int,
        h: Int,
        color: Int = INK,
    ) {
        fill.color = color
        fill.isAntiAlias = false
        canvas.drawRect(px * LCD_PX, py * LCD_PX, (px + w) * LCD_PX, (py + h) * LCD_PX, fill)
        fill.isAntiAlias = true
    }

    private fun toPx(units: Float) = Math.round(units / LCD_PX)

    // endregion

    private fun drawPage(page: IpodPage, items: List<MenuItem>, f: LcdFrame) {
        when (page) {
            is MenuPage -> drawMenu(page, items)
            is NowPlayingPage -> drawNowPlaying(f)
            is TextPage -> drawLines(page.lines())
            is ClockPage -> drawClock(f.now)
        }
    }

    // region menu

    private fun drawMenu(page: MenuPage, items: List<MenuItem>) {
        text.textSize = 26f
        text.color = INK
        when {
            page.loading -> drawLoading()
            page.failed -> {
                centered("Can't connect", 110f)
                centered("to YouTube Music", 140f)
            }
            items.isEmpty() -> centered(page.emptyText ?: "No Music", 125f)
            else -> drawRows(page, items)
        }
    }

    private fun drawLoading() {
        // Eight 2x2-pixel blocks on the panel's own pixel grid; the head and a two-block tail are dark.
        val cx = W / 2f
        val cy = 125f
        val head = (frameNow / 110 % 8).toInt()
        fill.isAntiAlias = false
        for (i in 0 until 8) {
            val a = Math.toRadians(i * 45.0)
            val bx = Math.round(Math.sin(a) * 4.5 - 1).toFloat()
            val by = Math.round(-Math.cos(a) * 4.5 - 1).toFloat()
            val age = (head - i + 8) % 8
            fill.color = INK
            fill.alpha = when (age) {
                0 -> 255
                1 -> 200
                2 -> 140
                else -> 45
            }
            val x = snap(cx) + bx * LCD_PX
            val y = snap(cy) + by * LCD_PX
            canvas.drawRect(x, y, x + 2 * LCD_PX, y + 2 * LCD_PX, fill)
        }
        fill.alpha = 255
        fill.isAntiAlias = true
    }

    /** Rounds a coordinate to the panel pixel grid. */
    private fun snap(v: Float) = Math.round(v / LCD_PX) * LCD_PX

    private fun drawRows(page: MenuPage, items: List<MenuItem>) {
        val rows = IpodController.VISIBLE_ROWS
        val scroll = items.size > rows
        val right = if (scroll) W - SCROLLBAR_W else W - 5f
        val top = page.top.coerceIn(0, (items.size - rows).coerceAtLeast(0))
        for (row in 0 until rows) {
            val index = top + row
            val item = items.getOrNull(index) ?: break
            val y = ROWS_TOP + row * ROW_H
            val selected = index == page.selected
            fill.color = INK
            if (selected) canvas.drawRect(5f, y, right, y + ROW_H, fill)
            val color = if (selected) inverse else INK
            text.color = color
            fill.color = color
            val baseline = y + 24f
            var textRight = right - 12f
            if (item.arrow) {
                drawChevron(right - 20f, y + 8f, color)
                textRight = right - 28f
            }
            item.detail?.invoke()?.let { detail ->
                text.textAlign = Paint.Align.RIGHT
                canvas.drawText(detail, textRight, baseline, text)
                textRight -= text.measureText(detail) + 12f
                text.textAlign = Paint.Align.LEFT
            }
            canvas.drawText(ellipsize(item.label, textRight - 17f), 17f, baseline, text)
        }
        text.color = INK
        fill.color = INK
        if (scroll) drawScrollbar(top, items.size)
    }

    private fun drawChevron(x: Float, y: Float, color: Int) {
        sprite(toPx(x), toPx(y + 1f), CHEVRON, color)
    }

    private fun drawScrollbar(top: Int, total: Int) {
        val visible = IpodController.VISIBLE_ROWS
        val x = toPx(W) - 7
        val y0 = toPx(ROWS_TOP)
        val h = toPx(ROWS_TOP + ROW_H * visible) - y0
        pixRect(x, y0, 7, 1)
        pixRect(x, y0 + h - 1, 7, 1)
        pixRect(x, y0, 1, h)
        pixRect(x + 6, y0, 1, h)
        val track = h - 4
        val thumbH = (track * visible / total).coerceAtLeast(6)
        val thumbY = y0 + 2 + (track - thumbH) * top / (total - visible).coerceAtLeast(1)
        pixRect(x + 2, thumbY, 3, thumbH)
    }

    // endregion

    // region now playing

    private fun drawNowPlaying(f: LcdFrame) {
        text.color = INK
        fill.color = INK
        if (!f.hasSong) {
            text.textSize = 26f
            centered("No Music", 125f)
            return
        }
        val left = 15f
        val right = W - 15f
        text.textSize = 20f
        if (f.queueSize > 0) canvas.drawText("${f.queueIndex + 1} of ${f.queueSize}", left, ROWS_TOP + 20f, text)
        drawModeIcons(right, ROWS_TOP + 6f, f.shuffle, f.repeat)

        text.textSize = 26f
        val infoTop = ROWS_TOP + 4f + 20f + 6f
        centered(ellipsize(f.songTitle, right - left), infoTop + 23f)
        centered(ellipsize(f.songArtist, right - left), infoTop + 49f)
        if (f.songAlbum.isNotEmpty()) centered(ellipsize(f.songAlbum, right - left), infoTop + 75f)

        // Progress and volume sit side by side and slide, as on the original firmware.
        val shift = f.volumeShift * (right - left + 30f)
        val barTop = H - 7f - 32f - 15f
        canvas.save()
        canvas.clipRect(0f, barTop - 8f, W, H)
        canvas.translate(-shift, 0f)
        val showScrub = f.mode == NowPlayingMode.SCRUB
        val pos = if (showScrub) f.scrubMs else f.positionMs
        drawBar(left, barTop, right - left, if (f.durationMs > 0) pos.toFloat() / f.durationMs else 0f, showScrub)
        if (f.durationMs > 0) {
            text.textSize = 26f
            // Both labels come from the same whole-second split, so elapsed + remaining always equals the length.
            val elapsedSec = pos / 1000
            val totalSec = (f.durationMs + 500) / 1000
            canvas.drawText(formatTime(elapsedSec * 1000), left, barTop + 15f + 6f + 22f, text)
            text.textAlign = Paint.Align.RIGHT
            canvas.drawText("-" + formatTime((totalSec - elapsedSec).coerceAtLeast(0) * 1000), right, barTop + 15f + 6f + 22f, text)
            text.textAlign = Paint.Align.LEFT
        } else if (f.loadingQueue) {
            drawLoadingAt(W / 2f, barTop + 34f)
        }
        canvas.translate(right - left + 30f, 0f)
        drawVolume(left, barTop, right - left, if (f.volumeMax > 0) f.volume.toFloat() / f.volumeMax else 0f)
        canvas.restore()
    }

    private fun drawLoadingAt(x: Float, y: Float) {
        canvas.save()
        canvas.translate(x - W / 2f, y - 125f)
        drawLoading()
        canvas.restore()
    }

    private fun drawModeIcons(right: Float, top: Float, shuffle: Boolean, repeat: Int) {
        var x = toPx(right)
        val y = toPx(top) + 1
        if (repeat != 0) {
            x -= REPEAT[0].length
            sprite(x, y, REPEAT)
            if (repeat == 1) sprite(x + REPEAT[0].length + 1, y + 1, ONE)
            x -= 4
        }
        if (shuffle) sprite(x - SHUFFLE[0].length, y, SHUFFLE)
    }

    /** A 9-pixel-tall bar with one-pixel rounded corners; [diamond] shows the scrub marker instead of a fill. */
    private fun drawBar(x: Float, y: Float, w: Float, frac: Float, diamond: Boolean) {
        val px = toPx(x)
        val py = toPx(y)
        val pw = toPx(w)
        pixRect(px + 2, py, pw - 4, 1)
        pixRect(px + 2, py + 8, pw - 4, 1)
        pixRect(px + 1, py + 1, 1, 1)
        pixRect(px + pw - 2, py + 1, 1, 1)
        pixRect(px + 1, py + 7, 1, 1)
        pixRect(px + pw - 2, py + 7, 1, 1)
        pixRect(px, py + 2, 1, 5)
        pixRect(px + pw - 1, py + 2, 1, 5)
        val inner = pw - 2
        val n = Math.round(inner * frac.coerceIn(0f, 1f))
        if (diamond) {
            sprite(px + 1 + n - 4, py, DIAMOND)
        } else if (n > 0) {
            // The 1G panel had four grey levels; the bar fill is the mid grey, flush against the outline.
            pixRect(px + 1, py + 2, n, 5, BAR_FILL)
            if (n > 1) {
                pixRect(px + 2, py + 1, minOf(n - 1, pw - 4), 1, BAR_FILL)
                pixRect(px + 2, py + 7, minOf(n - 1, pw - 4), 1, BAR_FILL)
            }
        }
    }

    private fun drawVolume(x: Float, y: Float, w: Float, frac: Float) {
        val px = toPx(x)
        val py = toPx(y)
        val pw = toPx(w)
        sprite(px, py + 1, SPEAKER_QUIET)
        sprite(px + pw - SPEAKER_LOUD[0].length, py + 1, SPEAKER_LOUD)
        val barX = px + SPEAKER_QUIET[0].length + 3
        val barW = pw - SPEAKER_QUIET[0].length - SPEAKER_LOUD[0].length - 6
        drawBar(barX * LCD_PX, py * LCD_PX, barW * LCD_PX, frac, diamond = false)
    }

    // endregion

    private fun drawLines(lines: List<String>) {
        text.color = INK
        text.textSize = 26f
        lines.forEachIndexed { i, line ->
            centered(ellipsize(line, W - 30f), ROWS_TOP + 26f + i * 30f)
        }
    }

    private fun drawClock(now: Long) {
        text.color = INK
        text.textSize = 56f
        centered(clock.format(Date(now)), 128f)
        text.textSize = 22f
        centered(date.format(Date(now)), 170f)
        text.textSize = 26f
    }

    private fun centered(s: String, baseline: Float) {
        text.textAlign = Paint.Align.CENTER
        canvas.drawText(s, W / 2f, baseline, text)
        text.textAlign = Paint.Align.LEFT
    }

    private fun ellipsize(s: String, width: Float): String = TextUtils.ellipsize(s, text, width, TextUtils.TruncateAt.END).toString()

    private fun formatTime(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = total / 60 % 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(shift: Int) = ((a shr shift and 0xff) * (1 - k) + (b shr shift and 0xff) * k).toInt()
        return Color.argb(255, ch(16), ch(8), ch(0))
    }

    companion object {
        const val W = 273f
        const val H = 223f
        const val CONTENT_TOP = 37f
        const val ROWS_TOP = 38.7f
        const val ROW_H = 30f
        const val SCROLLBAR_W = 12f

        private val PLAY =
            arrayOf(
                "#....",
                "##...",
                "###..",
                "####.",
                "#####",
                "####.",
                "###..",
                "##...",
                "#....",
            )
        private val PAUSE = Array(9) { "##.##" }
        private val CAST =
            arrayOf(
                "###########",
                "#.........#",
                "#.........#",
                "#.........#",
                "#....#....#",
                "###.###.###",
                "...#####...",
                "..#######..",
                ".#########.",
            )
        private val BATTERY =
            arrayOf(
                "###################..",
                "#.................#..",
                "#.................#..",
                "#.................###",
                "#.................###",
                "#.................###",
                "#.................###",
                "#.................#..",
                "#.................#..",
                "###################..",
            )
        private val BOLT =
            arrayOf(
                "...####",
                "..####.",
                ".####..",
                "#######",
                "..####.",
                "..###..",
                ".###...",
                ".##....",
                "##.....",
                "#......",
                "#......",
            )
        private const val BOLT_DX = -4
        private const val BOLT_DY = -1

        private val BOLT_HALO =
            arrayOf(
                "...######",
                "..######.",
                ".######..",
                "#########",
                "#########",
                "..######.",
                "..#####..",
                ".#####...",
                ".####....",
                "####.....",
                "###......",
                "###......",
                "##.......",
            )

        /** [art] with every pixel under the bolt's halo cleared, so the bolt stands off the outline by a gap. */
        private fun masked(
            art: Array<String>,
            ox: Int,
            oy: Int,
        ): Array<String> =
            Array(art.size) { r ->
                String(
                    CharArray(art[r].length) { c ->
                        val hr = r - (BOLT_DY - 1 - oy)
                        val hc = c - (BOLT_DX - 1 - ox)
                        val under = hr in BOLT_HALO.indices && hc in BOLT_HALO[hr].indices && BOLT_HALO[hr][hc] == '#'
                        if (under) '.' else art[r][c]
                    },
                )
            }

        private val BATTERY_UNDER_BOLT by lazy { masked(BATTERY, 0, 0) }
        private val CELL_UNDER_BOLT by lazy { masked(Array(6) { "###" }, 2, 2) }
        private val CHEVRON =
            arrayOf(
                "##...",
                ".##..",
                "..##.",
                "...##",
                "..##.",
                ".##..",
                "##...",
            )
        private val DIAMOND =
            arrayOf(
                "....#....",
                "...###...",
                "..#####..",
                ".#######.",
                "#########",
                ".#######.",
                "..#####..",
                "...###...",
                "....#....",
            )
        private val SPEAKER_QUIET =
            arrayOf(
                "...#",
                "..##",
                "####",
                "####",
                "####",
                "..##",
                "...#",
            )
        private val SPEAKER_LOUD =
            arrayOf(
                "...#.....#.",
                "..##..#...#",
                "####...#..#",
                "####.#.#..#",
                "####...#..#",
                "..##..#...#",
                "...#.....#.",
            )
        private val SHUFFLE =
            arrayOf(
                "........#..",
                "##....#####",
                "..#..#..#..",
                "...##......",
                "..#..#..#..",
                "##....#####",
                "........#..",
            )
        private val REPEAT =
            arrayOf(
                ".#######..",
                "#.......#.",
                "#......###",
                "#.......#.",
                "#.........",
                ".########.",
            )
        private val ONE =
            arrayOf(
                ".#",
                "##",
                ".#",
                ".#",
                ".#",
            )

        /** One pixel of the original panel: Chicago's 64-unit pixel at the 26-unit text size. */
        const val LCD_PX = 26f * 64f / 1024f

        val INK = Color.rgb(0x48, 0x46, 0x47)

        /** Mid grey of the 2-bit panel, measured from the progress bar in Apple's 2002 guide (~45% towards ink). */
        val BAR_FILL = Color.argb(115, 0x48, 0x46, 0x47)
        val INVERSE = Color.rgb(0xAF, 0xAE, 0xA7)
        val INVERSE_BACKLIT = Color.rgb(0xB5, 0xC3, 0xD8)
        val GLASS_DARK = Color.rgb(0xA5, 0xA5, 0x9B)
        val GLASS_LIGHT = Color.rgb(0xD6, 0xD5, 0xD0)
        val LIT_DARK = Color.rgb(0xB4, 0xC6, 0xDE)
        val LIT_LIGHT = Color.rgb(0xDC, 0xEC, 0xFF)
    }
}
