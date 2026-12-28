package org.watchchat.app

import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.util.concurrent.Executors
import org.json.JSONObject

/** Polls the active paired computer without opening or creating conversations. */
internal class AutomaticTaskAlerts(
    private val context: Context,
    private val notify: (String, String, Boolean, TaskStatus, String) -> Unit,
    private val clearWaiting: (String, String, String) -> Unit,
    private val changed: () -> Unit
) {
    companion object {
        const val ENABLED = "taskAlerts.automatic"
        const val COMPLETED = "taskAlerts.completed"
        const val RESULT_POPUP = "taskAlerts.resultPopup"
    }

    private class Monitor(val profile: ComputerProfile, val client: BridgeClient, saved: JSONObject) {
        var checkedAt = saved.optLong("checkedAt")
        var enabledAt = saved.optLong("enabledAt")
        val turns = linkedMapOf<String, String>()
        var pending = false
        var failures = 0

        init {
            saved.optJSONObject("turns")?.let { values ->
                for (thread in values.keys()) turns[thread] = values.getString(thread)
            }
        }
    }

    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    private val computers = ComputerProfiles(prefs)
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val poll = Runnable { check() }
    private var monitor: Monitor? = null
    private var attached = false
    var status: String = ""
        private set

    val requested: Boolean
        get() = prefs.getBoolean(ENABLED, false) && computers.activeId().isNotEmpty() &&
            context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    fun refresh() {
        val profile = computers.active()?.takeIf { requested }
        val previous = monitor
        if (!prefs.getBoolean(ENABLED, false)) {
            for (computer in computers.all()) {
                val snapshot = saved(computer.id)
                if (snapshot.length() == 0) continue
                snapshot.optJSONObject("turns")?.let { turns ->
                    for (thread in turns.keys()) clearWaiting(computer.id, thread, turns.getString(thread))
                }
                prefs.edit().remove(stateKey(computer.id)).apply()
            }
        }
        if (previous?.profile == profile) return
        previous?.client?.setForeground(false)
        monitor = profile?.let {
            runCatching { Monitor(it, BridgeClient(it.url, it.token, it.pin), saved(it.id)) }.getOrNull()
        }
        status = if (monitor != null) "正在连接电脑…" else ""
        schedule()
    }

    fun attachService(value: Boolean) {
        if (attached == value) return
        attached = value
        monitor?.let {
            it.client.setForeground(value)
            if (!value) it.pending = false
        }
        // Drop callbacks from a request canceled by a stopped service.
        if (!value) monitor = null
        refresh()
        schedule()
    }

    fun checkSoon() {
        monitor?.failures = 0
        schedule()
    }

    private fun stateKey(computer: String) = computers.stateKey("taskAlerts.monitor", computer)

    private fun saved(computer: String) =
        runCatching { JSONObject(prefs.getString(stateKey(computer), "{}").orEmpty()) }.getOrDefault(JSONObject())

    private fun schedule(delay: Long = 0) {
        ui.removeCallbacks(poll)
        if (attached && requested && monitor?.pending == false) ui.postDelayed(poll, delay)
    }

    private fun check() {
        val current = monitor ?: return
        if (!requested || current.pending || computers.active() != current.profile) return
        val request = JSONObject().put("tracked", JSONObject(current.turns)).put("after", current.checkedAt)
        current.pending = true
        worker.execute {
            val result = runCatching { current.client.json("/api/task/overview", request) }
            ui.post {
                if (monitor !== current || !attached || !requested) return@post
                current.pending = false
                val updated = result.getOrNull()?.let { runCatching { observe(current, it) }.isSuccess } == true
                current.failures = if (updated) 0 else (current.failures + 1).coerceAtMost(5)
                val next = when {
                    updated -> "正在接收当前电脑的提醒"
                    (result.exceptionOrNull() as? BridgeClient.HttpError)?.status in setOf(404, 405) -> "请更新电脑连接服务"
                    else -> "电脑离线或连接失败，正在重试"
                }
                if (status != next) {
                    status = next
                    changed()
                }
                val responsive = context.getSystemService(PowerManager::class.java).isInteractive ||
                    prefs.getBoolean(WatchConnectionService.REALTIME_PREFERENCE, false)
                schedule(PollPolicy.taskDelayMillis(current.turns.isNotEmpty(), responsive, current.failures))
            }
        }
    }

    private fun observe(current: Monitor, response: JSONObject) {
        val rows = response.getJSONArray("tasks")
        val unavailable = response.getJSONArray("unavailable")
        val checkedAt = response.getLong("checkedAt")
        val tasks = (0 until rows.length()).map { TaskStatus.fromJson(rows.getJSONObject(it)) }
        val retry = (0 until unavailable.length()).map { unavailable.getString(it) }.toSet()
        val computer = current.profile.id
        val active = linkedMapOf<String, String>()
        for (task in tasks) {
            val old = current.turns[task.thread]
            if (task.active) active[task.thread] = task.turn
            if (task.waiting.isNotEmpty()) {
                notify(computer, task.thread, true, task, "waiting")
            } else if (task.status in setOf("completed", "failed") &&
                (old == task.turn || current.checkedAt > 0 && task.startedAt >= current.checkedAt)) {
                val newResult = old == task.turn || task.startedAt >= current.enabledAt
                if (newResult && (task.status == "failed" || prefs.getBoolean(COMPLETED, true))) {
                    notify(computer, task.thread, true, task, task.status)
                }
            }
        }
        val stillWaiting = tasks.filter { it.waiting.isNotEmpty() }.map { it.thread to it.turn }.toSet()
        for ((thread, turn) in current.turns) {
            if (thread !in retry && turn.isNotEmpty() && (thread to turn) !in stillWaiting) {
                clearWaiting(computer, thread, turn)
            }
        }
        for (thread in retry) active.putIfAbsent(thread, current.turns[thread].orEmpty())
        current.turns.clear()
        current.turns.putAll(active.entries.take(100).associate { it.toPair() })
        // Keep a short overlap for a recent-catalog refresh that lags the task lookup.
        if (current.enabledAt == 0L) current.enabledAt = checkedAt
        current.checkedAt = maxOf(current.checkedAt, checkedAt - 5)
        val snapshot = JSONObject().put("checkedAt", current.checkedAt).put("enabledAt", current.enabledAt)
            .put("turns", JSONObject(current.turns))
        prefs.edit().putString(stateKey(computer), snapshot.toString()).apply()
    }
}
