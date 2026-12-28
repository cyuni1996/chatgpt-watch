package org.watchchat.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.widget.Toast
import org.json.JSONObject
import java.util.concurrent.Executors
import kotlin.random.Random

class WatchChatApplication : Application() {
    internal val watchControl by lazy { WatchControl(this) }
    internal val backgroundSpeech by lazy { BackgroundSpeech(this) }
    internal val taskWatch by lazy { TaskWatch(this) { watchControl.refresh() } }
}

internal class WatchControl(private val context: Context) {
    companion object {
        const val BACKGROUND_PREFERENCE = "watchControl.background"
        private const val WAIT_SECONDS = 25
    }

    private class Link(val profile: ComputerProfile, val bridge: BridgeClient) {
        var poller: BridgeClient? = null
    }
    private class Command(val id: String, val link: Link, val action: String) {
        var deadline: Runnable? = null
        var waking = false
    }

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    private val computers = ComputerProfiles(prefs)
    private val backgroundSpeech get() = (context as WatchChatApplication).backgroundSpeech
    private val taskWatch get() = (context as WatchChatApplication).taskWatch
    private val actions = WatchActions(context, ui)
    private val screen = WatchScreen(context, ui)
    private val poll = Runnable { pollCommand() }
    private var activity: MainActivity? = null
    private var accessibility: WatchAccessibility? = null
    private var backgroundStarting = false
    private var backgroundActive = false
    private var link: Link? = null
    private var polling: BridgeClient? = null
    private var command: Command? = null
    private var delivering: Command? = null
    private var failures = 0

    val accessibilityConnected: Boolean get() = accessibility != null
    val measuring: Boolean get() = actions.measuring
    fun heartPermitted(): Boolean = actions.permitted()
    fun permittedFor(profile: ComputerProfile): Boolean = prefs.getBoolean(preferenceKey(profile), false)
    fun backgroundRequested(): Boolean =
        link != null && prefs.getBoolean(BACKGROUND_PREFERENCE, false)
    fun connectionServiceRequested(): Boolean = backgroundRequested() || backgroundSpeech.requested || taskWatch.requested

    fun batteryExempt(): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    init {
        val screenEvents = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val active = command
                if (intent.action == Intent.ACTION_SCREEN_OFF && active?.waking != true) screen.release()
                if (active != null && !active.waking && requiresScreen(active.action) && !screen.usable) {
                    actions.cancel()
                    finish(active, WatchActions.failure("手表屏幕已关闭或锁定"))
                }
                schedule()
                backgroundSpeech.screenChanged()
                if (intent.action == Intent.ACTION_SCREEN_ON) taskWatch.screenOn()
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, screenEvents, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, screenEvents)
        }
    }

    fun preferenceKey(profile: ComputerProfile): String =
        computers.stateKey("watchControl:${profile.pin}", profile.id)

    fun attach(value: MainActivity) {
        activity = value
        backgroundSpeech.setForeground(true)
        refresh()
    }

    fun detach(value: MainActivity) {
        if (activity !== value) return
        activity = null
        backgroundSpeech.setForeground(false)
        val active = command
        if (active != null && actions.measuring) {
            actions.cancel()
            finish(active, WatchActions.failure("WatchChat 已离开前台"))
        }
        schedule()
    }

    fun setBackgroundActive(active: Boolean) {
        backgroundStarting = false
        backgroundActive = active
        refresh()
    }

    fun networkAvailable() {
        failures = 0
        link?.let(::stopPolling)
        schedule()
        backgroundSpeech.screenChanged()
        taskWatch.networkAvailable()
    }

    fun connectService(value: WatchAccessibility) {
        if (accessibility !== value) link?.let(::stopPolling)
        accessibility = value
        refresh()
        activity?.updateWatchAuthorizationStatus()
    }

    fun disconnectService(value: WatchAccessibility) {
        if (accessibility !== value) return
        value.setMonitoring(false)
        accessibility = null
        link?.let(::stopPolling)
        val active = command
        if (active != null && WatchAccessibility.handles(active.action)) {
            finish(active, WatchActions.failure("无障碍服务已关闭"))
        }
        schedule()
        activity?.updateWatchAuthorizationStatus()
    }

    fun refresh() {
        val profile = computers.active()?.takeIf(::permittedFor)
        if (link?.profile != profile) {
            actions.cancel()
            screen.release()
            activity?.updateWatchScreen()
            link?.let {
                stopPolling(it)
                it.bridge.setForeground(false)
            }
            command?.deadline?.let(ui::removeCallbacks)
            command = null
            delivering = null
            failures = 0
            link = profile?.let { runCatching { Link(it, BridgeClient(it.url, it.token, it.pin)) }.getOrNull() }
        }
        backgroundSpeech.refresh()
        taskWatch.refresh()
        activity?.updateTaskWatchButton()
        val service = Intent(context, WatchConnectionService::class.java)
        if (!connectionServiceRequested()) {
            if (backgroundStarting || backgroundActive) {
                cancelWake("后台控制已关闭")
                context.stopService(service)
            }
            backgroundStarting = false
        } else if (activity != null && !backgroundStarting && !backgroundActive) {
            backgroundStarting = runCatching { context.startForegroundService(service) }.isSuccess
        }
        if (!backgroundRequested() && activity == null) cancelWake("后台控制已关闭")
        schedule()
    }

    private fun cancelWake(reason: String) {
        screen.release()
        command?.takeIf { it.waking }?.let { finish(it, WatchActions.failure(reason)) }
    }

    private fun eligible(): Boolean =
        (activity != null && screen.usable) || (backgroundActive && backgroundRequested())

    private fun requiresScreen(action: String): Boolean = when (action) {
        "open", "heart-rate", "sensors" -> true
        else -> WatchAccessibility.handles(action)
    }

    private fun stopPolling(current: Link) {
        val client = current.poller ?: return
        current.poller = null
        if (polling === client) polling = null
        client.setForeground(false)
    }

    private fun schedule(delay: Long = 0) {
        ui.removeCallbacks(poll)
        val current = link
        val active = current != null && eligible()
        accessibility?.setMonitoring(active && screen.usable)
        if (!active) {
            current?.let(::stopPolling)
            failures = 0
        } else if (command == null && polling == null && delivering == null) {
            ui.postDelayed(poll, delay)
        }
    }

    private fun pollCommand() {
        val current = link ?: return
        if (!eligible() || command != null || polling != null || delivering != null) return
        val client = current.poller ?: current.profile.let { BridgeClient(it.url, it.token, it.pin) }
            .also { current.poller = it }
        polling = client
        val state = JSONObject().put("accessibility", accessibilityConnected)
            .put("background", activity == null || !screen.usable).put("waitSeconds", WAIT_SECONDS)
        worker.execute {
            val response = runCatching { client.json("/api/watch/next", state) }
            ui.post {
                if (link !== current || polling !== client) return@post
                polling = null
                val reply = response.getOrNull()
                failures = if (reply == null) (failures + 1).coerceAtMost(5) else 0
                val request = reply?.optJSONObject("command")
                val id = request?.optString("id").orEmpty()
                if (request == null || !id.matches(Regex("[0-9a-f]{32}"))) {
                    val delay = when {
                        reply == null -> (2_000L shl failures) + Random.nextLong(500L)
                        reply.optBoolean("longPoll") -> 300L
                        else -> 3000L
                    }
                    schedule(delay)
                    return@post
                }
                val operation = Command(id, current, request.optString("action"))
                command = operation
                operation.deadline = Runnable {
                    if (command === operation) {
                        actions.cancel()
                        finish(operation, WatchActions.failure("手表执行指令超时"))
                    }
                }.also { ui.postDelayed(it, 35_000) }
                execute(operation, request.optJSONObject("args") ?: JSONObject())
            }
        }
    }

    private fun execute(operation: Command, arguments: JSONObject) {
        fun done(result: JSONObject) = finish(operation, result)
        if (!eligible()) {
            done(WatchActions.failure("手表控制已暂停"))
            return
        }
        val action = operation.action
        if (WatchAccessibility.handles(action) && accessibility == null) {
            done(WatchActions.failure("无障碍未启用，请通过电脑客户端安装 WatchChat"))
            return
        }
        if (action == "wake" || (requiresScreen(action) && !screen.usable)) {
            operation.waking = true
            screen.wake(requireUnlocked = action != "wake") { error ->
                if (command !== operation) return@wake
                operation.waking = false
                when {
                    error != null -> done(WatchActions.failure(error))
                    !eligible() -> done(WatchActions.failure("手表控制已暂停"))
                    action == "wake" -> done(WatchActions.success()
                        .put("screenInteractive", screen.interactive).put("screenLocked", screen.locked))
                    else -> executeReady(operation, arguments)
                }
            }
        } else {
            executeReady(operation, arguments)
        }
    }

    private fun executeReady(operation: Command, arguments: JSONObject) {
        fun done(result: JSONObject) = finish(operation, result)
        if (requiresScreen(operation.action)) {
            if (!screen.usable) {
                done(WatchActions.failure("手表屏幕已关闭或锁定"))
                return
            }
            accessibility?.setMonitoring(true)
        }
        try {
            when {
                WatchAccessibility.handles(operation.action) -> {
                    val service = accessibility
                    if (service == null) done(WatchActions.failure("无障碍未启用，请通过电脑客户端安装 WatchChat"))
                    else service.execute(operation.action, arguments, ::done)
                }
                operation.action == "open" -> {
                    val launcher: Context? = activity ?: accessibility
                    if (launcher == null) done(WatchActions.failure("手表界面暂不可用"))
                    else done(actions.open(launcher, arguments.optString("target")))
                }
                (operation.action == "heart-rate" || operation.action == "sensors") && activity == null ->
                    done(WatchActions.failure("请将 WatchChat 打开到前台后再读取传感器"))
                else -> {
                    actions.execute(operation.action, ::done)
                    if (actions.measuring) {
                        activity?.updateWatchScreen()
                        if (operation.action == "heart-rate") {
                            Toast.makeText(context, "正在为已配对电脑测量心率", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
            actions.cancel()
            done(WatchActions.failure("手表暂时无法执行此指令"))
        }
    }

    private fun finish(operation: Command, result: JSONObject) {
        if (command !== operation || link !== operation.link) return
        if (operation.waking) screen.release()
        operation.deadline?.let(ui::removeCallbacks)
        command = null
        delivering = operation
        activity?.updateWatchScreen()
        worker.execute {
            runCatching {
                operation.link.bridge.json("/api/watch/result",
                    JSONObject().put("id", operation.id).put("result", result))
            }
            ui.post {
                if (delivering === operation) {
                    delivering = null
                    schedule()
                }
            }
        }
    }
}
