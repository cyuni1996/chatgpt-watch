package org.watchchat.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

internal data class TaskStatus(
    val turn: String, val status: String, val waiting: Set<String>,
    val thread: String = "", val title: String = "", val startedAt: Long = 0,
    val needsApproval: Boolean = false
) {
    val active: Boolean get() = status == "inProgress" || status == "in_progress" ||
        status == "running" || waiting.isNotEmpty()

    companion object {
        fun read(client: BridgeClient, session: String, turn: String = ""): TaskStatus {
            val query = Uri.Builder().appendQueryParameter("sessionId", session)
                .appendQueryParameter("details", "1").apply {
                if (turn.isNotEmpty()) appendQueryParameter("turnId", turn)
            }.build().encodedQuery
            return fromJson(client.json("/api/task/status?$query"))
        }

        fun fromJson(json: JSONObject): TaskStatus {
            val waiting = json.getJSONArray("waiting")
            return TaskStatus(json.getString("turnId"), json.getString("status"),
                (0 until waiting.length()).mapTo(linkedSetOf()) { waiting.getString(it) },
                json.optString("threadId"), json.optString("title"), json.optLong("startedAt"),
                json.optString("waitingKind") == "approval")
        }
    }
}

internal class TaskWatch(private val context: Context, private val changed: () -> Unit) {
    companion object {
        const val PERMISSION_REQUEST = 43
        const val CHANNEL = "watchchat_task_alerts"
        const val WAITING_CHANNEL = "watchchat_task_attention"
        const val RESULT_POPUP_CHANNEL = "watchchat_task_result_popup"
        private const val PREFERENCE = "watchedTask"
        private const val NOTIFICATION_ID = 4102
        private const val WAITING_ID = 4103
        private const val TAG = "WatchChatTask"
        fun openAction(context: Context) = "${context.packageName}.OPEN_TASK"
    }

    private data class Target(val computer: String, val session: String, val baseline: String,
        var turn: String, var waiting: Boolean = false,
        var thread: String = "", var title: String = "") {
        fun json() = JSONObject().put("computer", computer).put("session", session)
            .put("baseline", baseline).put("turn", turn).put("waiting", waiting)
            .put("thread", thread).put("title", title)
    }

    private data class Link(val profile: ComputerProfile, val client: BridgeClient)

    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    private val computers = ComputerProfiles(prefs)
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val poll = Runnable { checkTask() }
    private var target = runCatching {
        val saved = JSONObject(prefs.getString(PREFERENCE, "").orEmpty())
        Target(saved.getString("computer"), saved.getString("session"), saved.getString("baseline"),
            saved.getString("turn"),
            saved.optBoolean("waiting"), saved.optString("thread"), saved.optString("title"))
    }.getOrNull()
    private var attached = false
    private var link: Link? = null
    private var request: Any? = null
    private var failures = 0

    private val automatic = AutomaticTaskAlerts(context, ::post, ::clearWaiting, changed)
    val requested: Boolean get() = automatic.requested || (target != null && notificationsEnabled())
    val automaticStatus: String get() = automatic.status

    fun watching(computer: String, session: String) = target?.let { it.computer == computer && it.session == session } == true

    fun notificationsEnabled() = manager.areNotificationsEnabled()

    fun refresh() {
        automatic.refresh()
        if (attached && target != null && request == null && !ui.hasCallbacks(poll)) schedule()
    }

    fun start(computer: String, session: String, baseline: TaskStatus) {
        stopRequest()
        target?.takeUnless(::alsoAutomatic)?.let(::clearWaiting)
        target = Target(computer, session, baseline.turn, baseline.turn.takeIf { baseline.active }.orEmpty(),
            thread = baseline.thread, title = baseline.title)
        persist()
        failures = 0
        changed()
        schedule()
    }

    fun cancel() {
        target?.takeUnless(::alsoAutomatic)?.let(::clearWaiting)
        finish()
    }

    fun attachService(value: Boolean) {
        attached = value
        if (!value) stopRequest()
        automatic.attachService(value)
        schedule()
    }

    fun networkAvailable() {
        failures = 0
        automatic.checkSoon()
        schedule()
    }

    fun screenOn() {
        automatic.checkSoon()
        schedule()
    }

    private fun persist() {
        prefs.edit().putString(PREFERENCE, target?.json()?.toString()).apply()
    }

    private fun stopRequest() {
        link?.client?.setForeground(false)
        link = null
        request = null
    }

    private fun finish() {
        stopRequest()
        target = null
        persist()
        schedule()
        changed()
    }

    private fun schedule(delay: Long = 0) {
        ui.removeCallbacks(poll)
        if (attached && target != null && notificationsEnabled() && request == null) ui.postDelayed(poll, delay)
    }

    private fun checkTask() {
        val current = target ?: return
        if (!notificationsEnabled()) return
        val profile = computers.all().firstOrNull { it.id == current.computer } ?: return cancel()
        if (link?.profile != profile) {
            stopRequest()
            link = runCatching { Link(profile, BridgeClient(profile.url, profile.token, profile.pin)) }.getOrNull()
        }
        val client = link?.client
        if (client == null) {
            schedule(30_000)
            return
        }
        val pending = Any()
        request = pending
        val turn = current.turn
        worker.execute {
            val result = runCatching { TaskStatus.read(client, current.session, turn) }
            ui.post {
                if (request !== pending || target !== current) return@post
                request = null
                val status = result.getOrNull()
                failures = if (status == null) (failures + 1).coerceAtMost(5) else 0
                if (status != null) observe(current, status)
                val responsive = power.isInteractive ||
                    prefs.getBoolean(WatchConnectionService.REALTIME_PREFERENCE, false)
                schedule(PollPolicy.taskDelayMillis(current.turn.isNotEmpty(), responsive, failures))
            }
        }
    }

    private fun observe(current: Target, value: TaskStatus) {
        if (value.turn.isEmpty()) return
        if (current.turn.isEmpty()) {
            if (value.turn == current.baseline && !value.active) return
            current.turn = value.turn
            persist()
        }
        if (value.turn != current.turn) return
        if (value.thread.isNotBlank() && value.thread != current.thread) {
            if (current.waiting) clearWaiting(current)
            current.thread = value.thread
        }
        if (value.title.isNotBlank()) current.title = value.title

        if (value.waiting.isNotEmpty()) {
            post(current.computer, current.thread.ifBlank { current.session }, current.thread.isNotBlank(),
                value.copy(title = current.title), "waiting")
            if (!current.waiting) {
                current.waiting = true
                persist()
            }
            return
        }
        if (current.waiting) {
            current.waiting = false
            clearWaiting(current)
            persist()
        }
        when (value.status) {
            "completed", "failed" -> {
                post(current.computer, current.thread.ifBlank { current.session }, current.thread.isNotBlank(),
                    value.copy(title = current.title), value.status)
                finish()
            }
            "interrupted" -> cancel()
        }
    }

    private fun notificationTag(computer: String, chat: String, turn: String) = "task:$computer:$chat:$turn"

    private fun alsoAutomatic(current: Target) = automatic.requested &&
        current.computer == computers.activeId() && current.thread.isNotBlank()

    private fun clearWaiting(current: Target) {
        clearWaiting(current.computer, current.thread.ifBlank { current.session }, current.turn)
        manager.cancel("task:${current.computer}:${current.session}", NOTIFICATION_ID)
    }

    private fun clearWaiting(computer: String, chat: String, turn: String) {
        val tag = notificationTag(computer, chat, turn)
        manager.cancel(tag, WAITING_ID)
        val preference = computers.stateKey("taskAlerts.delivered", computer)
        val delivered = JSONObject(prefs.getString(preference, "{}").orEmpty())
        val key = "$tag:waiting"
        val seen = delivered.optJSONArray(key) ?: return
        val specific = (0 until seen.length()).map { seen.getString(it) }.filterNot { it == "waiting" }
        if (specific.size == seen.length()) return
        if (specific.isEmpty()) delivered.remove(key) else delivered.put(key, JSONArray(specific))
        prefs.edit().putString(preference, delivered.toString()).apply()
    }

    fun createChannels() {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "任务结果", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            vibrationPattern = longArrayOf(0, 180)
            enableVibration(true)
        })
        manager.createNotificationChannel(NotificationChannel(WAITING_CHANNEL, "待回复与审批", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            vibrationPattern = longArrayOf(0, 210, 120, 210)
            enableVibration(true)
        })
        if (prefs.getBoolean(AutomaticTaskAlerts.RESULT_POPUP, false)) {
            manager.createNotificationChannel(NotificationChannel(RESULT_POPUP_CHANNEL, "任务结果横幅", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                vibrationPattern = longArrayOf(0, 180)
                enableVibration(true)
            })
        }
    }

    @Suppress("MissingPermission") // Checked through the system NotificationManager before posting.
    private fun post(computer: String, chat: String, isThread: Boolean, task: TaskStatus, kind: String) {
        if (!notificationsEnabled()) return
        createChannels()
        val waiting = kind == "waiting"
        val channel = when {
            waiting -> WAITING_CHANNEL
            prefs.getBoolean(AutomaticTaskAlerts.RESULT_POPUP, false) -> RESULT_POPUP_CHANNEL
            else -> CHANNEL
        }
        if (manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return
        val tag = notificationTag(computer, chat, task.turn)
        val key = if (waiting) "$tag:waiting" else "$tag:result"
        val preference = computers.stateKey("taskAlerts.delivered", computer)
        val delivered = JSONObject(prefs.getString(preference, "{}").orEmpty())
        val previous = delivered.optJSONArray(key)?.let { tokens ->
            (0 until tokens.length()).map { tokens.getString(it) }.toSet()
        }.orEmpty()
        val current = if (waiting) task.waiting else setOf(kind)
        val fresh = current - previous
        if (fresh.isEmpty() || (current == setOf("waiting") && previous.isNotEmpty())) return
        // The desktop may report a generic wait before it exposes the actual request.
        val replacingGeneric = "waiting" in previous
        val title = when (kind) {
            "waiting" -> if (task.needsApproval) "需要审批" else "需要回复"
            "failed" -> "任务失败"
            else -> "任务完成"
        }
        val route = Uri.Builder().scheme("watchchat").authority(if (isThread) "task-thread" else "task")
            .appendPath(computer).appendPath(chat).build()
        val intent = Intent(context, MainActivity::class.java).setAction(openAction(context)).setData(route)
        val tap = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.mipmap.ic_launcher).setContentTitle(title)
            .setContentText(task.title.trim().take(64).ifBlank { "点按回到原对话" })
            .setCategory(Notification.CATEGORY_STATUS).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setLocalOnly(true).setAutoCancel(true).setContentIntent(tap)
            .setOnlyAlertOnce(replacingGeneric).build()
        val id = if (waiting) WAITING_ID else NOTIFICATION_ID
        if (!replacingGeneric || manager.activeNotifications.any { it.tag == tag && it.id == id }) {
            manager.notify(tag, id, notification)
        }
        delivered.remove(key)
        delivered.put(key, JSONArray(((previous - "waiting") + current).toList().takeLast(64)))
        while (delivered.length() > 192) delivered.remove(delivered.keys().next())
        prefs.edit().putString(preference, delivered.toString()).apply()
        Log.i(TAG, "posted kind=$kind screenInteractive=${power.isInteractive}")
    }
}
