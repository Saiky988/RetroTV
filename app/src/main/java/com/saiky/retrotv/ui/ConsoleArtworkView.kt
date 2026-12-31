package com.saiky.retrotv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.LruCache
import android.view.View
import com.saiky.retrotv.data.ConsoleSystem
import com.saiky.retrotv.data.GameItem
import java.io.File
import kotlin.math.abs

/**
 * Renders either real game cover art (assets/covers or user_covers uploaded from Web Portal)
 * or refined hardware-inspired box artwork specific to each console family — no initials-in-a-box.
 */
class ConsoleArtworkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var game: GameItem? = null
    private var coverBitmap: Bitmap? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5F6F8")
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 245, 246, 248)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        letterSpacing = 0.14f
    }
    private val clipPath = Path()
    private val rect = RectF()
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun bind(item: GameItem, userCoverFile: File?) {
        game = item
        coverBitmap = loadCoverCached(item, userCoverFile)
        invalidate()
    }

    private fun loadCoverCached(item: GameItem, userCoverFile: File?): Bitmap? {
        val key = userCoverFile?.let { "u:${it.absolutePath}:${it.lastModified()}" }
            ?: item.coverAssetPath?.let { "a:$it" }
            ?: return null

        bitmapCache.get(key)?.let { return it }

        val bmp = runCatching {
            when {
                userCoverFile != null && userCoverFile.isFile ->
                    BitmapFactory.decodeFile(userCoverFile.absolutePath)
                item.coverAssetPath != null ->
                    context.assets.open(item.coverAssetPath).use { BitmapFactory.decodeStream(it) }
                else -> null
            }
        }.getOrNull()

        if (bmp != null) {
            bitmapCache.put(key, bmp)
        }
        return bmp
    }

    override fun onDraw(canvas: Canvas) {
        val item = game ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val corner = 18f
        rect.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(rect, corner, corner, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)

        val bmp = coverBitmap
        if (bmp != null) {
            drawCenterCrop(canvas, bmp, w, h)
            // Soft bottom vignette for consistent readability
            bgPaint.shader = LinearGradient(
                0f, h * 0.55f, 0f, h,
                intArrayOf(Color.TRANSPARENT, Color.argb(165, 10, 11, 14)),
                null,
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(rect, bgPaint)
            canvas.restore()
            return
        }

        // Studio procedural cover inspired by real cartridge/jewel-case geometry
        val topColor = item.system.cardTopHex.toInt()
        val bottomColor = item.system.cardBottomHex.toInt()
        val accent = item.system.accentColorHex.toInt()
        val seed = abs(item.id.hashCode())

        bgPaint.shader = LinearGradient(0f, 0f, w * 0.8f, h, topColor, bottomColor, Shader.TileMode.CLAMP)
        canvas.drawRect(rect, bgPaint)

        // Diagonal studio light wash
        shapePaint.shader = LinearGradient(
            0f, 0f, w, h * 0.75f,
            intArrayOf(Color.argb(38, 255, 255, 255), Color.argb(0, 255, 255, 255)),
            null,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(rect, shapePaint)
        shapePaint.shader = null

        // Console-specific subtle silhouette motif (no cartoons, no neon)
        drawConsoleMotif(canvas, item.system, w, h, accent, seed)

        // Hairline top console stripe
        shapePaint.color = Color.argb(180, Color.red(accent), Color.green(accent), Color.blue(accent))
        canvas.drawRect(0f, 0f, w, 5f, shapePaint)

        // Small crisp manufacturer / system caption top-left
        labelPaint.textSize = (h * 0.085f).coerceIn(13f, 20f)
        canvas.drawText(item.system.shortLabel, 20f, 34f, labelPaint)

        // Subtle player mark top-right
        if (item.players >= 2) {
            val pText = "2P"
            val pW = labelPaint.measureText(pText)
            canvas.drawText(pText, w - pW - 20f, 34f, labelPaint)
        }

        // Clean bottom title inside artwork card (editorial left-aligned typography)
        val titleSize = (h * 0.145f).coerceIn(19f, 30f)
        textPaint.textSize = titleSize
        val lines = wrapTitle(item.title, textPaint, w - 40f, maxLines = 2)
        val lineH = titleSize * 1.18f
        var y = h - 22f - (lines.size - 1) * lineH
        for (line in lines) {
            canvas.drawText(line, 20f, y, textPaint)
            y += lineH
        }

        // Crisp inner glass rim
        strokePaint.color = Color.argb(28, 255, 255, 255)
        canvas.drawRoundRect(0.75f, 0.75f, w - 0.75f, h - 0.75f, corner, corner, strokePaint)
        canvas.restore()
    }

    private fun drawConsoleMotif(
        canvas: Canvas,
        system: ConsoleSystem,
        w: Float,
        h: Float,
        accent: Int,
        seed: Int,
    ) {
        val subtleWhite = Color.argb(16, 255, 255, 255)
        val subtleAccent = Color.argb(46, Color.red(accent), Color.green(accent), Color.blue(accent))
        when (system) {
            ConsoleSystem.PSX, ConsoleSystem.PCE -> {
                // Optical disc reflection arcs
                strokePaint.strokeWidth = 2f
                strokePaint.color = subtleWhite
                val cx = w * 0.84f
                val cy = h * 0.34f
                canvas.drawCircle(cx, cy, h * 0.34f, strokePaint)
                canvas.drawCircle(cx, cy, h * 0.14f, strokePaint)
                shapePaint.color = subtleAccent
                canvas.drawCircle(cx, cy, h * 0.09f, shapePaint)
            }
            ConsoleSystem.N64 -> {
                // Architectural cartridge ribs echoing N64 cart shell
                shapePaint.color = subtleWhite
                val rx = w * 0.64f
                for (i in 0 until 3) {
                    val left = rx + i * 24f
                    canvas.drawRoundRect(left, h * 0.14f, left + 12f, h * 0.68f, 6f, 6f, shapePaint)
                }
                shapePaint.color = subtleAccent
                canvas.drawCircle(w * 0.78f, h * 0.42f, h * 0.24f, shapePaint)
            }
            else -> {
                // Geometric layered cartridge card motif with deterministic offset
                val shift = ((seed % 5) - 2) * 8f
                shapePaint.color = subtleAccent
                canvas.drawRoundRect(w * 0.60f + shift, -h * 0.12f, w * 1.08f + shift, h * 0.62f, 24f, 24f, shapePaint)
                strokePaint.strokeWidth = 1.5f
                strokePaint.color = subtleWhite
                canvas.drawRoundRect(w * 0.56f + shift, h * 0.12f, w * 0.94f + shift, h * 0.72f, 18f, 18f, strokePaint)
                // Horizontal micro-grooves on right edge like classic cart grip
                shapePaint.color = Color.argb(14, 255, 255, 255)
                for (i in 0 until 4) {
                    val gy = h * 0.26f + i * 11f
                    canvas.drawRect(w * 0.78f, gy, w - 18f, gy + 3f, shapePaint)
                }
            }
        }
    }

    private fun drawCenterCrop(canvas: Canvas, bmp: Bitmap, vw: Float, vh: Float) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val scale = maxOf(vw / bw, vh / bh)
        val dx = (vw - bw * scale) / 2f
        val dy = (vh - bh * scale) / 2f
        val dst = RectF(dx, dy, dx + bw * scale, dy + bh * scale)
        canvas.drawBitmap(bmp, null, dst, bmpPaint)
    }

    private fun wrapTitle(title: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val words = title.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return listOf(title)
        val lines = mutableListOf<String>()
        var current = ""
        for (word in words) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = candidate
            } else {
                if (current.isNotEmpty()) lines += current
                current = word
                if (lines.size == maxLines - 1) break
            }
        }
        val consumed = lines.sumOf { it.split(" ").size }
        val remainder = words.drop(consumed).joinToString(" ")
        if (remainder.isNotEmpty() && lines.size < maxLines) {
            var last = remainder
            while (last.length > 3 && paint.measureText(last) > maxWidth) {
                last = last.dropLast(2).trimEnd() + "…"
            }
            lines += last
        }
        return lines
    }

    companion object {
        private val bitmapCache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
        }
    }
}
