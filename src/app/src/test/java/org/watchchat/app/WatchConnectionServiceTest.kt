package org.watchchat.app

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.PowerManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowPowerManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WatchConnectionServiceTest {
    @Test fun idleNetworkDoesNotHoldCpuUnlessRealtimeIsEnabled() {
        val app = RuntimeEnvironment.getApplication() as WatchChatApplication
        val prefs = app.getSharedPreferences("connection", Context.MODE_PRIVATE)
        app.taskWatch.start("desktop", "chat", TaskStatus("turn", "inProgress", emptySet()))
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        val lifecycle = Robolectric.buildService(WatchConnectionService::class.java).create()
        val service = lifecycle.get()
        service.onStartCommand(Intent(), 0, 1)
        try {
            val connectivity = app.getSystemService(ConnectivityManager::class.java)
            val callback = shadowOf(connectivity).networkCallbacks.single()
            val network = checkNotNull(connectivity.activeNetwork)
            callback.onAvailable(network)
            assertNull(ShadowPowerManager.getLatestWakeLock())

            service.setReading(true)
            val lock = checkNotNull(ShadowPowerManager.getLatestWakeLock())
            assertTrue(lock.isHeld)
            service.setReading(false)
            assertFalse(lock.isHeld)

            val key = WatchConnectionService.REALTIME_PREFERENCE
            prefs.edit().putBoolean(key, true).commit()
            assertTrue(lock.isHeld)
            callback.onLost(network)
            assertFalse(lock.isHeld)
            callback.onAvailable(network)
            assertTrue(lock.isHeld)
            prefs.edit().putBoolean(key, false).commit()
            assertFalse(lock.isHeld)
        } finally {
            lifecycle.destroy()
            app.taskWatch.cancel()
        }
    }
}
