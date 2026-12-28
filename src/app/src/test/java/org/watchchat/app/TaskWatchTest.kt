package org.watchchat.app

import android.app.NotificationManager
import android.os.PowerManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskWatchTest {
    @Test fun failureNotificationOpensTheWatchedChatFromADifferentChat() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("connection", 0)
        prefs.edit().clear().commit()
        val profiles = ComputerProfiles(prefs)
        profiles.save(ComputerProfile("desktop", "测试电脑", "https://127.0.0.1:1", "token", "a".repeat(64)))
        profiles.putState("sessionId", "another-chat")
        val manager = context.getSystemService(NotificationManager::class.java)
        shadowOf(manager).setNotificationsEnabled(true)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(false)

        val watch = TaskWatch(context) {}
        watch.start("desktop", "original-chat", TaskStatus("tracked", "inProgress", emptySet()))
        val target = TaskWatch::class.java.getDeclaredField("target").apply { isAccessible = true }.get(watch)
        val observe = TaskWatch::class.java.getDeclaredMethod("observe", target.javaClass, TaskStatus::class.java)
            .apply { isAccessible = true }
        observe.invoke(watch, target, TaskStatus("unrelated", "completed", emptySet()))
        assertTrue(manager.activeNotifications.isEmpty())
        observe.invoke(watch, target, TaskStatus("tracked", "failed", emptySet()))

        assertFalse(watch.requested)
        assertTrue(manager.getNotificationChannel(TaskWatch.CHANNEL).shouldVibrate())
        val notification = manager.activeNotifications.single().notification
        assertEquals("任务失败", notification.extras.getCharSequence("android.title"))
        val route = shadowOf(notification.contentIntent).savedIntent
        val activity = Robolectric.buildActivity(MainActivity::class.java, route).setup()
        try {
            assertEquals("original-chat", profiles.getState("sessionId"))
        } finally {
            activity.pause().stop().destroy()
        }
    }
}
