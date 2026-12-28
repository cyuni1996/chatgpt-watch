package org.watchchat.app

import android.animation.ValueAnimator
import android.provider.Settings
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/** Keeps the same page attached from the first drag through settlement. */
class BackMotion(
    private val target: () -> View,
    private val preview: () -> Unit,
    private val cleanup: () -> Unit,
    private val commit: () -> Unit,
    private val settled: () -> Unit
) {
    enum class Direction(val vertical: Boolean, val sign: Float) {
        LEFT(false, -1f), RIGHT(false, 1f), UP(true, -1f), DOWN(true, 1f)
    }

    private data class Travel(val view: View, val direction: Direction, val extent: Float, val opening: Boolean) {
        fun translate(distance: Float) {
            if (direction.vertical) view.translationY = distance else view.translationX = distance
        }
    }

    var settling = false
        private set
    val busy get() = active != null
    private var active: Travel? = null

    fun enabled(view: View) = ValueAnimator.areAnimatorsEnabled() &&
        Settings.Global.getFloat(view.context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

    fun begin(direction: Direction, opening: Boolean = false, extent: Float? = null) {
        if (busy) return
        val view = target()
        view.animate().withEndAction(null).cancel()
        view.alpha = 1f
        val size = extent ?: if (direction.vertical) view.height.toFloat() else view.width.toFloat()
        val travel = Travel(view, direction, size, opening)
        active = travel
        if (!opening) preview()
        travel.translate(if (opening) -size * direction.sign else 0f)
    }

    fun drag(distance: Float) {
        if (settling) return
        if (!busy) begin(if (distance < 0f) Direction.LEFT else Direction.RIGHT)
        val travel = active ?: return
        if (!enabled(travel.view)) return
        val progress = (distance * travel.direction.sign).coerceIn(0f, travel.extent)
        travel.translate((progress - if (travel.opening) travel.extent else 0f) * travel.direction.sign)
    }

    fun finish(goBack: Boolean) {
        if (settling) return
        if (!busy) begin(Direction.RIGHT)
        val travel = active ?: return
        settling = true

        fun end() {
            if (!settling || active !== travel) return
            settling = false
            active = null
            if (goBack) commit()
            cleanup()
            travel.translate(0f)
            settled()
        }

        if (!enabled(travel.view)) {
            end()
            return
        }
        val destination = when {
            goBack == travel.opening -> 0f
            travel.opening -> -travel.extent * travel.direction.sign
            else -> travel.extent * travel.direction.sign
        }
        val distance = abs(destination - if (travel.direction.vertical) travel.view.translationY else travel.view.translationX)
        if (distance < 1f) {
            end()
            return
        }
        val animator = travel.view.animate()
        if (travel.direction.vertical) animator.translationY(destination) else animator.translationX(destination)
        animator.setDuration(if (goBack) 220L else 180L).setInterpolator(DecelerateInterpolator())
            .withEndAction { end() }.start()
    }

    fun back() {
        if (!busy) finish(true)
    }

    fun cancel() {
        val travel = active
        active = null
        settling = false
        travel?.let { it.view.animate().withEndAction(null).cancel() }
        cleanup()
        travel?.translate(0f)
    }
}
