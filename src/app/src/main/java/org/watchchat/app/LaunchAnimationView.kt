package org.watchchat.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs

internal class LaunchAnimationView(context: Context, private val onFinished: () -> Unit) : View(context) {
    private val portrait = DragonTheme.bitmap(context, R.drawable.launch_dragon_portrait)
    private val artBounds = Rect(0, 0, PORTRAIT_SIZE, PORTRAIT_SIZE)
    // Position of the registered eye crops within the 640px master.
    private val eyesBounds = Rect(226, 199, 413, 266)
    private val closedEyes = EyeFrame(DragonTheme.bitmap(context, R.drawable.launch_dragon_eyes_closed), 40f)
    private val halfOpenEyes = EyeFrame(DragonTheme.bitmap(context, R.drawable.launch_dragon_eyes_half_open), 32f)
    private val openEyes = EyeFrame(DragonTheme.bitmap(context, R.drawable.launch_dragon_eyes_open), 23f)
    private val mesh = FloatArray((MESH_COLUMNS + 1) * (MESH_ROWS + 1) * 2)
    private val eyelidWeights = FloatArray(MESH_COLUMNS + 1) { column ->
        val x = eyesBounds.width() * column.toFloat() / MESH_COLUMNS
        maxOf(
            eyelidWeight(x - 53f, towardNose = x > 53f),
            eyelidWeight(x - 136f, towardNose = x < 136f),
        )
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val leftShade = LinearGradient(
        184f, 0f, 338f, 0f, DragonTheme.NIGHT, DragonTheme.NIGHT and 0xFFFFFF, Shader.TileMode.CLAMP,
    )
    private val cheekScan = Path().apply {
        moveTo(370f, 232f)
        lineTo(385f, 248f)
        lineTo(373f, 269f)
        lineTo(352f, 283f)
        lineTo(361f, 255f)
        lineTo(385f, 248f)
        moveTo(370f, 232f)
        lineTo(361f, 255f)
        lineTo(373f, 269f)
        moveTo(352f, 283f)
        lineTo(335f, 290f)
    }
    private val eyeLight = RadialGradient(
        360f, 227f, 16f, 0xFFDFC6FF.toInt(), 0x00C3A0F8, Shader.TileMode.CLAMP,
    )
    private val titleLight = LinearGradient(
        -34f, TITLE_BASELINE + 12f, 34f, TITLE_BASELINE - 40f,
        intArrayOf(0xFFD3C5EF.toInt(), 0xFFFFFFFF.toInt(), 0xFFD3C5EF.toInt()), null,
        Shader.TileMode.CLAMP,
    )
    private val railLight = LinearGradient(
        -58f, 0f, 7f, 0f,
        intArrayOf(0x00D5BEF7, 0xFFD5BEF7.toInt(), 0x00D5BEF7), floatArrayOf(0f, .86f, 1f),
        Shader.TileMode.CLAMP,
    )
    private val lightPosition = Matrix()
    private val wordmark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC)
        textSize = 50f
    }
    private val titleWidth = wordmark.measureText(TITLE)
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var firstFrame = true
    private val startAnimation = Runnable {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            onFinished()
        } else {
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 4900L
                interpolator = LinearInterpolator()
                addUpdateListener {
                    progress = it.animatedFraction
                    alpha = 1f - ease(FADE_TO_CHAT, 1f)
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = onFinished()
                })
                start()
            }
        }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        if (firstFrame) {
            firstFrame = false
            post(startAnimation)
        }
        canvas.drawColor(DragonTheme.NIGHT)
        if (progress == 0f) return
        val diameter = minOf(width, height).toFloat()
        canvas.save()
        canvas.translate((width - diameter) / 2f, (height - diameter) / 2f)
        canvas.scale(diameter / PORTRAIT_SIZE, diameter / PORTRAIT_SIZE)
        canvas.clipRect(0f, 0f, PORTRAIT_SIZE.toFloat(), PORTRAIT_SIZE.toFloat())
        drawPortrait(canvas)
        drawTitle(canvas)
        canvas.restore()
    }

    private fun drawPortrait(canvas: Canvas) {
        val reveal = ease(.025f, .135f)
        if (reveal <= 0f) return
        canvas.save()
        canvas.translate(104f + 20f * (1f - reveal), 26f)
        canvas.scale(.94f, .94f)
        paint.alpha = 255
        canvas.drawBitmap(portrait, null, artBounds, paint)
        val openness = ease(EYES_START_OPENING, EYES_OPEN)
        when {
            openness == 0f -> canvas.drawBitmap(closedEyes.image, null, eyesBounds, paint)
            openness < .5f -> drawEyeTransition(canvas, closedEyes, halfOpenEyes, openness * 2f)
            openness < 1f -> drawEyeTransition(canvas, halfOpenEyes, openEyes, (openness - .5f) * 2f)
        }
        drawFaceScan(canvas)
        canvas.restore()

        paint.shader = leftShade
        paint.alpha = 255
        canvas.drawRect(0f, 0f, 338f, PORTRAIT_SIZE.toFloat(), paint)
        paint.shader = null
        if (reveal < 1f) {
            val shade = ((1f - reveal) * 255).toInt()
            canvas.drawColor((DragonTheme.NIGHT and 0xFFFFFF) or (shade shl 24))
        }
    }

    private fun drawFaceScan(canvas: Canvas) {
        val wireframe = ease(.055f, .135f) * (1f - ease(.16f, .245f))
        if (wireframe > 0f) {
            paint.color = DragonTheme.ACCENT
            paint.alpha = (wireframe * 105).toInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.05f
            canvas.drawPath(cheekScan, paint)
            paint.style = Paint.Style.FILL
            canvas.drawCircle(385f, 248f, 1.7f, paint)
        }
        val glint = ease(.29f, .40f) * (1f - ease(.43f, .55f))
        if (glint > 0f) {
            paint.shader = eyeLight
            paint.alpha = (glint * 91).toInt()
            canvas.drawCircle(360f, 227f, 16f, paint)
            paint.shader = null
        }
    }

    private fun drawEyeTransition(canvas: Canvas, from: EyeFrame, to: EyeFrame, fraction: Float) {
        val lashRow = from.lashRow + (to.lashRow - from.lashRow) * fraction
        drawAlignedEyes(canvas, from, lashRow, 255)
        drawAlignedEyes(canvas, to, lashRow, (fraction * 255).toInt())
    }

    private fun drawAlignedEyes(canvas: Canvas, frame: EyeFrame, lashRow: Float, opacity: Int) {
        val height = eyesBounds.height()
        val width = eyesBounds.width()
        val shift = lashRow - frame.lashRow
        var vertex = 0
        // Move both upper lash lines to the same height before blending. Keep the crop edges anchored.
        for (row in 0..MESH_ROWS) {
            val y = height * row.toFloat() / MESH_ROWS
            val verticalWeight = if (y <= frame.lashRow) y / frame.lashRow
                else (height - y) / (height - frame.lashRow)
            for (column in 0..MESH_COLUMNS) {
                mesh[vertex++] = eyesBounds.left + width * column.toFloat() / MESH_COLUMNS
                mesh[vertex++] = eyesBounds.top + y + shift * verticalWeight * eyelidWeights[column]
            }
        }
        paint.alpha = opacity
        canvas.drawBitmapMesh(frame.image, MESH_COLUMNS, MESH_ROWS, mesh, 0, null, 0, paint)
    }

    private fun eyelidWeight(offset: Float, towardNose: Boolean): Float {
        val fullWidth = if (towardNose) 9f else 16f
        val edge = if (towardNose) 27f else 37f
        return ((edge - abs(offset)) / (edge - fullWidth)).coerceIn(0f, 1f)
    }

    private fun drawTitle(canvas: Canvas) {
        if (progress < .055f) return
        val left = TITLE_LEFT - 5f
        val span = titleWidth + 13f
        val trace = ease(.085f, .33f)
        val fill = ease(.33f, .49f)
        val railY = TITLE_BASELINE + 12f

        paint.strokeWidth = 1.4f
        paint.color = DragonTheme.ACCENT
        paint.alpha = (ease(.055f, .13f) * 47).toInt()
        canvas.drawLine(left, railY, left + span, railY, paint)
        val railX = left + span * ease(.06f, .33f)
        lightPosition.setTranslate(railX, 0f)
        railLight.setLocalMatrix(lightPosition)
        paint.shader = railLight
        paint.alpha = (ease(.055f, .13f) * (1f - ease(.29f, .38f)) * 227).toInt()
        canvas.drawLine(left, railY, left + span, railY, paint)
        paint.shader = null

        if (trace > 0f) {
            canvas.save()
            canvas.clipRect(left, TITLE_BASELINE - 55f, left + span * trace, TITLE_BASELINE + 7f)
            wordmark.style = Paint.Style.STROKE
            wordmark.strokeWidth = 1.55f
            wordmark.color = DragonTheme.ACCENT
            wordmark.alpha = 197
            canvas.drawText(TITLE, TITLE_LEFT, TITLE_BASELINE, wordmark)
            canvas.restore()
        }
        if (fill > 0f) {
            canvas.save()
            canvas.clipRect(left, TITLE_BASELINE - 55f, left + span * fill, TITLE_BASELINE + 7f)
            wordmark.style = Paint.Style.STROKE
            wordmark.strokeWidth = 4f
            wordmark.color = DragonTheme.NIGHT
            canvas.drawText(TITLE, TITLE_LEFT, TITLE_BASELINE, wordmark)
            val lightX = left + (span + 45f) * ease(.33f, .54f)
            lightPosition.setTranslate(lightX, 0f)
            titleLight.setLocalMatrix(lightPosition)
            wordmark.style = Paint.Style.FILL
            wordmark.shader = titleLight
            canvas.drawText(TITLE, TITLE_LEFT, TITLE_BASELINE, wordmark)
            wordmark.shader = null
            canvas.restore()
        }
    }

    private fun ease(start: Float, end: Float): Float {
        val fraction = ((progress - start) / (end - start)).coerceIn(0f, 1f)
        return fraction * fraction * (3f - 2f * fraction)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(startAnimation)
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private class EyeFrame(val image: Bitmap, val lashRow: Float)

    private companion object {
        const val PORTRAIT_SIZE = 640
        const val MESH_COLUMNS = 24
        const val MESH_ROWS = 16
        const val EYES_START_OPENING = .205f
        const val EYES_OPEN = .42f
        const val FADE_TO_CHAT = .9f
        const val TITLE = "WatchChat"
        const val TITLE_LEFT = 54f
        const val TITLE_BASELINE = 275f
    }
}
