package org.watchchat.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.io.File
import java.util.concurrent.Executors
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** Continues following the selected conversation when the display becomes non-interactive. */
internal class BackgroundSpeech(private val context: Context) {
    companion object {
        private const val TAG = "WatchChatSpeech"
    }

    private data class Selection(val profile: ComputerProfile, val session: String)
    private class Link(val selection: Selection, val client: BridgeClient) {
        var heard: String? = null
    }

    private val prefs = context.getSharedPreferences("connection", Context.MODE_PRIVATE)
    private val computers = ComputerProfiles(prefs)
    private val power = context.getSystemService(PowerManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val poll = Runnable { checkReply() }
    private var foreground = false
    private var service: WatchConnectionService? = null
    private var link: Link? = null
    private var polling: Any? = null
    private var playback: SpeechPlayback? = null
    private var failures = 0
    var onPlaybackChanged: (() -> Unit)? = null
    var started = false
        private set

    val requested: Boolean get() = link != null
    val playing: Boolean get() = playback != null

    fun refresh() {
        val selected = if (prefs.getBoolean("autoRead", false)) {
            val profile = computers.active()
            val session = computers.getState("sessionId")
            if (profile != null && session.isNotBlank()) Selection(profile, session) else null
        } else null
        if (link?.selection != selected) {
            stopPlayback()
            link?.client?.setForeground(false)
            polling = null
            failures = 0
            link = selected?.let { selection ->
                val profile = selection.profile
                runCatching { Link(selection, BridgeClient(profile.url, profile.token, profile.pin)) }.getOrNull()
            }
        }
        schedule()
    }

    fun attachService(value: WatchConnectionService?) {
        service = value
        if (value == null) {
            stopPlayback()
            link?.client?.setForeground(false)
            polling = null
        }
        schedule()
    }

    fun setForeground(value: Boolean) {
        foreground = value
        schedule()
    }

    fun screenChanged() = schedule()

    fun seed(session: String, message: String): String {
        val current = link?.takeIf { it.selection.session == session } ?: return message
        if (current.heard == null) current.heard = message
        return current.heard ?: message
    }

    fun claim(session: String, message: String): Boolean {
        val current = link?.takeIf { it.selection.session == session } ?: return true
        if (current.heard == message) return false
        current.heard = message
        return true
    }

    fun stopPlayback() {
        val reading = playback ?: return
        playback = null
        started = false
        reading.cancel()
        service?.setReading(false)
        onPlaybackChanged?.invoke()
        schedule()
    }

    private fun eligible() = service != null && !foreground && !power.isInteractive

    private fun schedule(delay: Long = 0) {
        ui.removeCallbacks(poll)
        if (!eligible()) {
            if (polling != null) link?.client?.setForeground(false)
        } else if (link != null && polling == null && !playing) {
            ui.postDelayed(poll, delay)
        }
    }

    private fun checkReply() {
        val current = link ?: return
        if (!eligible() || polling != null || playing) return
        val selected = current.selection
        val query = selected.profile.url.toHttpUrl().newBuilder()
            .encodedPath("/api/speech/latest").addQueryParameter("sessionId", selected.session).build().encodedQuery
        val request = Any()
        polling = request
        current.client.setForeground(true)
        executor.execute {
            val reply = runCatching { current.client.json("/api/speech/latest?$query") }.getOrNull()
            ui.post {
                if (polling !== request || link !== current) return@post
                polling = null
                if (!eligible()) return@post
                failures = if (reply == null) (failures + 1).coerceAtMost(5) else 0
                val busy = reply?.optBoolean("busy") == true
                val message = reply?.optString("messageId").orEmpty()
                if (reply != null && current.heard == null && !busy) {
                    current.heard = message
                } else if (message.isNotBlank() && claim(selected.session, message)) {
                    read(current, message)
                    return@post
                }
                schedule(PollPolicy.speechDelayMillis(
                    busy, prefs.getBoolean(WatchConnectionService.REALTIME_PREFERENCE, false), failures
                ))
            }
        }
    }

    private fun read(current: Link, message: String) {
        val request = SpeechPlayback(System.nanoTime(), ::reportStarted)
        playback = request
        val desktop = prefs.getBoolean("readOnComputer", false)
        service?.setReading(true)
        onPlaybackChanged?.invoke()
        Log.i(TAG, "background_read_started screenInteractive=${power.isInteractive}")
        executor.execute {
            val result = runCatching {
                val wav = current.client.speak(JSONObject().put("sessionId", current.selection.session)
                    .put("messageId", message), request, desktop)
                if (wav != null) playWav(wav, request)
            }
            ui.post {
                if (playback !== request) return@post
                playback = null
                started = false
                service?.setReading(false)
                onPlaybackChanged?.invoke()
                if (result.isSuccess) Log.i(TAG, "background_read_finished screenInteractive=${power.isInteractive}")
                else {
                    request.cancel()
                    Log.w(TAG, "Background read-aloud failed")
                }
                schedule()
            }
        }
    }

    private fun reportStarted(request: SpeechPlayback) {
        ui.post {
            if (playback !== request) return@post
            started = true
            onPlaybackChanged?.invoke()
        }
    }

    private fun playWav(audio: ByteArray, request: SpeechPlayback) {
        val file = File.createTempFile("background-reply-", ".wav", context.cacheDir)
        try {
            file.writeBytes(audio)
            val player = MediaPlayer()
            try {
                player.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                player.setDataSource(file.absolutePath)
                player.prepare()
                request.ensureActive()
                player.start()
                reportStarted(request)
                while (player.isPlaying) {
                    request.ensureActive()
                    Thread.sleep(50)
                }
            } finally {
                player.release()
            }
        } finally {
            file.delete()
        }
    }
}
