package org.watchchat.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

class WatchAccessibility : AccessibilityService() {
    companion object {
        private val actions = setOf("screen", "screenshot", "tap", "swipe", "input", "key")

        internal fun handles(action: String): Boolean = action in actions
    }

    private val controller get() = (application as WatchChatApplication).watchControl
    private val images = Executors.newSingleThreadExecutor()
    private var monitoring = true

    override fun onServiceConnected() {
        super.onServiceConnected()
        monitoring = serviceInfo.eventTypes != 0
        controller.connectService(this)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        controller.disconnectService(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        controller.disconnectService(this)
        images.shutdown()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    internal fun setMonitoring(active: Boolean) {
        if (monitoring == active) return
        val info = serviceInfo ?: return
        info.eventTypes = if (active) AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED else 0
        serviceInfo = info
        monitoring = active
    }

    internal fun execute(action: String, args: JSONObject, complete: (JSONObject) -> Unit) {
        when (action) {
            "screen" -> complete(screen())
            "screenshot" -> screenshot(complete)
            "tap", "swipe" -> gesture(action, args, complete)
            "input" -> complete(input(args.optString("text")))
            "key" -> complete(key(args.optString("key")))
        }
    }

    @Suppress("DEPRECATION")
    private fun screen(): JSONObject {
        val root = rootInActiveWindow ?: return WatchActions.failure("系统未提供当前窗口的界面内容")
        val nodes = JSONArray()
        val bounds = Rect()
        var visited = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (nodes.length() >= 60 || visited++ >= 240 || depth > 24 || node.isPassword) return
            if (node.isVisibleToUser) {
                val label = node.text?.toString()?.take(100)?.takeIf(String::isNotBlank)
                    ?: node.contentDescription?.toString()?.take(100)?.takeIf(String::isNotBlank)
                if (label != null || node.isClickable || node.isEditable) {
                    node.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty) {
                        nodes.put(JSONObject().put("label", label.orEmpty())
                            .put("bounds", JSONArray(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)))
                            .put("clickable", node.isClickable).put("editable", node.isEditable)
                            .put("enabled", node.isEnabled))
                    }
                }
            }
            for (index in 0 until node.childCount) {
                if (nodes.length() >= 60 || visited >= 240) break
                val child = node.getChild(index) ?: continue
                try {
                    visit(child, depth + 1)
                } finally {
                    child.recycle()
                }
            }
        }
        return try {
            val size = displayBounds()
            visit(root, 0)
            WatchActions.success().put("package", root.packageName?.toString().orEmpty())
                .put("width", size.width()).put("height", size.height()).put("nodes", nodes)
                .put("truncated", nodes.length() >= 60 || visited >= 240)
        } finally {
            root.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private fun input(value: String): JSONObject {
        if (value.length > 1000) return WatchActions.failure("输入内容过长")
        val root = rootInActiveWindow ?: return WatchActions.failure("系统未提供当前窗口")
        try {
            val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: return WatchActions.failure("请先将光标放进输入框")
            try {
                if (!field.isEditable || field.isPassword || !field.isVisibleToUser) {
                    return WatchActions.failure("当前焦点不是可用的普通输入框")
                }
                val text = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
                }
                return if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text)) {
                    WatchActions.success()
                } else WatchActions.failure("当前输入框不支持无障碍写入")
            } finally {
                field.recycle()
            }
        } finally {
            root.recycle()
        }
    }

    private fun key(name: String): JSONObject {
        val action = when (name) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick-settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> return WatchActions.failure("不支持的系统按键")
        }
        return if (performGlobalAction(action)) WatchActions.success()
        else WatchActions.failure("手表系统未执行该按键")
    }

    private fun displayBounds(): Rect =
        runCatching { getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds }
            .getOrElse { resources.displayMetrics.let { Rect(0, 0, it.widthPixels, it.heightPixels) } }

    private fun gesture(action: String, args: JSONObject, complete: (JSONObject) -> Unit) {
        val bounds = displayBounds()
        val x = args.optInt("x", -1)
        val y = args.optInt("y", -1)
        val swipe = action == "swipe"
        val endX = if (swipe) args.optInt("toX", -1) else x
        val endY = if (swipe) args.optInt("toY", -1) else y
        val duration = if (swipe) args.optLong("durationMs", 0) else 55L
        if (!bounds.contains(x, y) || !bounds.contains(endX, endY) || (swipe && duration !in 80L..2000L)) {
            complete(WatchActions.failure("手势坐标或时长超出手表范围"))
            return
        }
        val path = Path().apply {
            moveTo(x.toFloat(), y.toFloat())
            if (swipe) lineTo(endX.toFloat(), endY.toFloat())
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) = complete(WatchActions.success())
            override fun onCancelled(gestureDescription: GestureDescription) =
                complete(WatchActions.failure("系统取消了手势"))
        }
        if (!dispatchGesture(gesture, callback, null)) {
            complete(WatchActions.failure("手表系统拒绝了手势"))
        }
    }

    private fun screenshot(complete: (JSONObject) -> Unit) {
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                val buffer = screenshot.hardwareBuffer
                if (images.isShutdown) {
                    buffer.close()
                    return
                }
                images.execute {
                    val result = buffer.use {
                        runCatching {
                            val hardware = Bitmap.wrapHardwareBuffer(it, screenshot.colorSpace)
                                ?: error("无法读取截图")
                            val bitmap = try {
                                hardware.copy(Bitmap.Config.ARGB_8888, false) ?: error("无法复制截图")
                            } finally {
                                hardware.recycle()
                            }
                            try {
                                val size = maxOf(bitmap.width, bitmap.height)
                                val image = if (size > 640) {
                                    Bitmap.createScaledBitmap(bitmap, (bitmap.width * 640 / size).coerceAtLeast(1),
                                        (bitmap.height * 640 / size).coerceAtLeast(1), true)
                                } else bitmap
                                try {
                                    val output = ByteArrayOutputStream()
                                    check(image.compress(Bitmap.CompressFormat.JPEG, 80, output))
                                    val jpeg = output.toByteArray()
                                    check(jpeg.size <= 380_000)
                                    WatchActions.success().put("width", image.width).put("height", image.height)
                                        .put("imageJpeg", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                                } finally {
                                    if (image !== bitmap) image.recycle()
                                }
                            } finally {
                                bitmap.recycle()
                            }
                        }.getOrElse { WatchActions.failure("手表截图编码失败") }
                    }
                    mainExecutor.execute { complete(result) }
                }
            }

            override fun onFailure(errorCode: Int) {
                complete(WatchActions.failure("手表系统未提供截图").put("errorCode", errorCode))
            }
        })
    }
}
