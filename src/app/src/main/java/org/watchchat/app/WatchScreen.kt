package org.watchchat.app

import android.app.KeyguardManager
import android.content.Context
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock

internal class WatchScreen(context: Context, private val ui: Handler) {
    private companion object {
        const val HOLD_MS = 30_000L
        const val WAKE_TIMEOUT_MS = 3_000L
        const val CHECK_INTERVAL_MS = 100L
    }

    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private var hold: PowerManager.WakeLock? = null
    private var check: Runnable? = null

    val interactive: Boolean get() = power?.isInteractive == true
    val locked: Boolean get() = keyguard?.isKeyguardLocked != false
    val usable: Boolean get() = interactive && !locked

    @Suppress("DEPRECATION") // This wakes the current app without switching the foreground activity.
    fun wake(requireUnlocked: Boolean, complete: (String?) -> Unit) {
        release()
        try {
            val lock = hold ?: power?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "WatchChat:remoteScreen"
            )?.apply { setReferenceCounted(false) }?.also { hold = it }
            if (lock == null) {
                complete("手表电源服务不可用")
                return
            }
            lock.acquire(HOLD_MS)
        } catch (_: SecurityException) {
            complete("手表系统拒绝远程唤醒")
            return
        } catch (_: RuntimeException) {
            complete("手表无法启动远程唤醒")
            return
        }

        val deadline = SystemClock.uptimeMillis() + WAKE_TIMEOUT_MS
        val task = object : Runnable {
            override fun run() {
                if (interactive && (!requireUnlocked || !locked)) {
                    check = null
                    complete(null)
                } else if (SystemClock.uptimeMillis() >= deadline) {
                    val error = if (interactive) "手表已唤醒，请在手表上解锁" else "手表未响应远程唤醒"
                    release()
                    complete(error)
                } else {
                    ui.postDelayed(this, CHECK_INTERVAL_MS)
                }
            }
        }
        check = task
        task.run()
    }

    fun release() {
        check?.let(ui::removeCallbacks)
        check = null
        hold?.takeIf { it.isHeld }?.release()
    }
}
