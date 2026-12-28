package org.watchchat.app

import android.app.KeyguardManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchScreenTest {
    private val context = RuntimeEnvironment.getApplication()
    private val power = shadowOf(context.getSystemService(PowerManager::class.java))
    private val keyguard = shadowOf(context.getSystemService(KeyguardManager::class.java))
    private val looper = shadowOf(Looper.getMainLooper())
    private val screen = WatchScreen(context, Handler(Looper.getMainLooper()))
    private val results = mutableListOf<String?>()

    @Before fun resetScreen() {
        power.setIsInteractive(false)
        keyguard.setKeyguardLocked(false)
    }

    @Test fun wakeWaitsForAnInteractiveDisplay() {
        screen.wake(requireUnlocked = true, results::add)
        assertTrue(results.isEmpty())
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        power.setIsInteractive(true)
        looper.idleFor(Duration.ofMillis(100))
        assertEquals(listOf<String?>(null), results)
        assertTrue(screen.usable)
        screen.release()
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test fun wakeForUiNeverRunsThroughTheLockScreen() {
        keyguard.setKeyguardLocked(true)
        screen.wake(requireUnlocked = true, results::add)
        power.setIsInteractive(true)
        looper.idleFor(Duration.ofSeconds(3))
        assertEquals(listOf("手表已唤醒，请在手表上解锁"), results)
        assertFalse(screen.usable)
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }

    @Test fun explicitWakeCanLightTheLockScreen() {
        keyguard.setKeyguardLocked(true)
        screen.wake(requireUnlocked = false, results::add)
        power.setIsInteractive(true)
        looper.idleFor(Duration.ofMillis(100))
        assertEquals(listOf<String?>(null), results)
        assertTrue(screen.locked)
        screen.release()
    }

    @Test fun failedWakeReleasesTheScreenHold() {
        screen.wake(requireUnlocked = true, results::add)
        looper.idleFor(Duration.ofSeconds(3))
        assertEquals(listOf("手表未响应远程唤醒"), results)
        assertFalse(ShadowPowerManager.getLatestWakeLock().isHeld)
    }
}
