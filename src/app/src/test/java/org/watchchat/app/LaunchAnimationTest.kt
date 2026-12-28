package org.watchchat.app

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class LaunchAnimationTest {
    @Test fun launcherStartsAnimationAndSkipTouchDoesNotReplayOnResume() {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        val activity = controller.get()
        try {
            assertTrue(activity.hasLaunchAnimation())
            val start = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(start, start, action, 100f, 100f, 0)
                try {
                    assertTrue(activity.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
            assertFalse(activity.hasLaunchAnimation())
            controller.pause().resume()
            assertFalse(activity.hasLaunchAnimation())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun desktopPairingOpensWithoutAnimation() {
        val packageName = RuntimeEnvironment.getApplication().packageName
        val intent = Intent("$packageName.SETUP_INTERNET")
        val pairing = Robolectric.buildActivity(MainActivity::class.java, intent).create()
        try {
            assertFalse(pairing.get().hasLaunchAnimation())
        } finally {
            pairing.destroy()
        }
    }

    private fun MainActivity.hasLaunchAnimation(): Boolean {
        val content = findViewById<ViewGroup>(android.R.id.content)
        return (0 until content.childCount).any { content.getChildAt(it) is LaunchAnimationView }
    }
}
