package org.watchchat.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import org.json.JSONObject

internal class CompanionAvatar(context: Context) : View(context) {
    private data class Pose(
        val name: String,
        val y: Float = 0f,
        val x: Float = 0f,
        val angle: Float = 0f,
        val scale: Float = 1f
    )
    private data class Key(val fraction: Float, val pose: Pose)
    private data class Clip(val duration: Int, val keys: List<Key>)
    private data class Playback(val clip: Clip, val started: Long)

    private val clips = loadClips()
    private val sprites = mapOf(
        "neutral" to R.drawable.companion_neutral,
        "blink" to R.drawable.companion_blink,
        "listen" to R.drawable.companion_listen,
        "think" to R.drawable.companion_think,
        "pet" to R.drawable.companion_pet,
        "comfort" to R.drawable.companion_comfort,
        "wave_in" to R.drawable.companion_wave_in,
        "wave_mid" to R.drawable.companion_wave_mid,
        "talk_closed" to R.drawable.companion_talk_closed,
        "talk_mid" to R.drawable.companion_talk_mid,
        "talk_open" to R.drawable.companion_talk_open,
        "joy_low" to R.drawable.companion_joy_low,
        "joy_mid" to R.drawable.companion_joy_mid,
        "joy_high" to R.drawable.companion_joy_high
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val actions = ArrayDeque<String>()
    private var base = "idle"
    private var activeBase = "idle"
    private var baseStarted = SystemClock.uptimeMillis()
    private var playback: Playback? = null
    private var pose = Pose("neutral")
    private var running = false

    fun setBase(name: String) {
        if (base == name) return
        base = name
        baseStarted = SystemClock.uptimeMillis()
        invalidate()
    }

    fun play(names: List<String>) {
        actions.addAll(names.filter { it in clips }.take((6 - actions.size).coerceAtLeast(0)))
        invalidate()
    }

    fun start() {
        running = true
        invalidate()
    }

    fun stop() {
        running = false
        actions.clear()
        playback = null
        baseStarted = SystemClock.uptimeMillis()
        pose = clips.getValue(base).keys.first().pose
        activeBase = base
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        if (running && isShown && windowVisibility == VISIBLE && ValueAnimator.areAnimatorsEnabled()) {
            animate(canvas, now)
            postInvalidateDelayed(33L)
        } else {
            val next = if (running && playback == null) actions.removeFirstOrNull() else null
            if (next != null) {
                playback = Playback(clips.getValue(next), now)
            }
            if (playback?.let { now - it.started >= it.clip.duration } == true) playback = null
            val still = playback?.clip?.keys?.getOrNull(2)?.pose ?: clips.getValue(base).keys.first().pose
            drawSprite(canvas, still, still.name, 255)
            if (running && isShown && windowVisibility == VISIBLE && (playback != null || actions.isNotEmpty())) {
                postInvalidateDelayed(200L)
            }
        }
    }

    private fun animate(canvas: Canvas, now: Long) {
        var current = playback
        if (current != null && now - current.started >= current.clip.duration) {
            pose = current.clip.keys.last().pose
            playback = null
            current = null
            baseStarted = now
        }
        if (current == null) {
            val next = actions.firstOrNull()
            val target = if (next == null) clips.getValue(base).keys.first().pose else Pose("neutral")
            if ((next != null || activeBase != base || baseStarted == now) && pose != target) {
                current = Playback(Clip(140, listOf(Key(0f, pose), Key(1f, target))), now)
            } else if (next != null) {
                actions.removeFirst()
                current = Playback(clips.getValue(next), now)
            } else if (activeBase != base) {
                activeBase = base
                baseStarted = now
            }
            playback = current
        }
        val clip = current?.clip ?: clips.getValue(base)
        val fraction = if (current != null) (now-current.started).toFloat()/clip.duration
            else ((now-baseStarted) % clip.duration).toFloat()/clip.duration
        val index = clip.keys.indexOfFirst { it.fraction >= fraction }.coerceAtLeast(1)
        val (start, from) = clip.keys[index-1]
        val (end, to) = clip.keys[index]
        val amount = ((fraction-start)/(end-start)).coerceIn(0f, 1f)
        val eased = amount*amount*(3f-2f*amount)
        fun mix(a: Float, b: Float) = a+(b-a)*eased
        pose = Pose(if (eased < .5f) from.name else to.name, mix(from.y,to.y),
            mix(from.x,to.x), mix(from.angle,to.angle), mix(from.scale,to.scale))
        if (from.name == to.name) drawSprite(canvas, pose, from.name, 255)
        else {
            drawSprite(canvas, pose, from.name, (255*(1f-eased)).toInt())
            drawSprite(canvas, pose, to.name, (255*eased).toInt())
        }
    }

    private fun drawSprite(canvas: Canvas, pose: Pose, image: String, alpha: Int) {
        val bitmap = DragonTheme.bitmap(context, sprites.getValue(image))
        val size = minOf(width/340f, height/352f)
        canvas.save()
        canvas.translate(width/2f, (height-352*size)/2+315*size)
        canvas.scale(size, size)
        canvas.translate(pose.x, pose.y)
        canvas.rotate(pose.angle)
        canvas.scale(pose.scale, pose.scale)
        paint.alpha = alpha
        canvas.drawBitmap(bitmap, -150f, -308f, paint)
        canvas.restore()
    }

    private fun loadClips(): Map<String, Clip> {
        val contents = resources.openRawResource(R.raw.companion_motion).bufferedReader().use { it.readText() }
        val data = JSONObject(contents)
        return data.keys().asSequence().associateWith { name ->
            val clip = data.getJSONObject(name)
            val frames = clip.getJSONArray("frames")
            Clip(clip.getInt("duration"), (0 until frames.length()).map { index ->
                val frame = frames.getJSONArray(index)
                Key(frame.getDouble(0).toFloat(), Pose(frame.getString(1), frame.optDouble(2, 0.0).toFloat(),
                    frame.optDouble(3, 0.0).toFloat(), frame.optDouble(4, 0.0).toFloat(), frame.optDouble(5, 1.0).toFloat()))
            })
        }
    }
}
