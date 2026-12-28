package org.watchchat.app

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import kotlin.math.abs
import okhttp3.Call

/** Owns a single read-aloud request and its streaming audio track. */
internal class SpeechPlayback(
    private val clickedAtNanos: Long,
    private val onStarted: (SpeechPlayback) -> Unit = {}
) {
    companion object {
        const val SAMPLE_RATE = 24000
        private const val FRAME_BYTES = 2
        private const val TAG = "WatchChatSpeech"
    }

    @Volatile private var cancelled = false
    @Volatile private var call: Call? = null
    private val audioLock = Any()
    private var audioTrack: AudioTrack? = null
    private val cancelLock = Any()
    private var stopDesktop: (() -> Unit)? = null

    fun onCancel(action: () -> Unit) {
        synchronized(cancelLock) {
            if (!cancelled) stopDesktop = action
        }
    }

    fun attach(request: Call) {
        call = request
        if (cancelled) request.cancel()
    }

    fun detach() { call = null }

    fun cancel() {
        val stop = synchronized(cancelLock) {
            if (cancelled) return
            cancelled = true
            stopDesktop.also { stopDesktop = null }
        }
        val pending = call
        // Stop buffered sound before closing a TLS request, which may block.
        Thread({
            synchronized(audioLock) { audioTrack?.let { runCatching { it.pause(); it.flush() } } }
            try { pending?.cancel() } finally { stop?.invoke() }
        }, "speech-cancel").apply { isDaemon = true; start() }
    }

    internal fun ensureActive() {
        if (cancelled || Thread.currentThread().isInterrupted) throw InterruptedIOException("朗读已取消")
    }

    fun play(input: InputStream) {
        val minBytes = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBytes <= 0) throw IOException("手表无法播放流式朗读")
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBytes, SAMPLE_RATE * FRAME_BYTES / 5))
            .build()
        try {
            if (track.state != AudioTrack.STATE_INITIALIZED) throw IOException("手表音频初始化失败")
            if (Build.VERSION.SDK_INT >= 31) {
                track.setStartThresholdInFrames(minOf(track.bufferSizeInFrames, SAMPLE_RATE / 25))
            }
            val buffer = ByteArray(SAMPLE_RATE * FRAME_BYTES / 25)
            var remainder = 0
            var writtenFrames = 0L
            var firstSpeechFrame = -1L
            var reported = false
            val stamp = AudioTimestamp()

            fun reportPresentation() {
                if (reported || firstSpeechFrame < 0 || !track.getTimestamp(stamp) || stamp.framePosition <= firstSpeechFrame) return
                val at = stamp.nanoTime - (stamp.framePosition - firstSpeechFrame) * 1_000_000_000L / SAMPLE_RATE
                if (at < clickedAtNanos) return
                val route = track.routedDevice?.type
                val speaker = route == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || route == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE
                Log.i(TAG, "first_audio_ms=${(at - clickedAtNanos) / 1_000_000} speaker=$speaker")
                reported = true
            }

            synchronized(audioLock) {
                ensureActive()
                track.play()
                audioTrack = track
            }
            while (true) {
                ensureActive()
                val read = input.read(buffer, remainder, buffer.size - remainder)
                if (read == -1) break
                val total = read + remainder
                val count = total - total % FRAME_BYTES
                if (firstSpeechFrame < 0) {
                    for (offset in 0 until count step FRAME_BYTES) {
                        val sample = (buffer[offset].toInt() and 0xff) or (buffer[offset + 1].toInt() shl 8)
                        if (abs(sample) >= 200) {
                            firstSpeechFrame = writtenFrames + offset / FRAME_BYTES
                            break
                        }
                    }
                }
                var offset = 0
                while (offset < count) {
                    ensureActive()
                    val size = track.write(buffer, offset, count - offset, AudioTrack.WRITE_BLOCKING)
                    if (size <= 0 || size % FRAME_BYTES != 0) throw IOException("手表音频写入失败")
                    if (writtenFrames == 0L) onStarted(this)
                    offset += size
                    writtenFrames += size / FRAME_BYTES
                    reportPresentation()
                }
                remainder = total - count
                if (remainder != 0) buffer[0] = buffer[count]
            }
            if (remainder != 0 || writtenFrames == 0L) throw IOException("电脑返回了不完整的朗读音频")
            if (Build.VERSION.SDK_INT >= 31 && writtenFrames < track.startThresholdInFrames) {
                track.setStartThresholdInFrames(writtenFrames.toInt())
            }
            val deadline = System.nanoTime() + 2_000_000_000L + track.bufferSizeInFrames * 1_000_000_000L / SAMPLE_RATE
            while (track.playbackHeadPosition.toUInt().toLong() < writtenFrames) {
                ensureActive()
                if (System.nanoTime() >= deadline) throw IOException("手表音频播放超时")
                reportPresentation()
                Thread.sleep(15)
            }
            reportPresentation()
            Log.i(TAG, "stream_complete frames=$writtenFrames underruns=${track.underrunCount}")
        } finally {
            synchronized(audioLock) {
                audioTrack = null
                try {
                    if (track.state == AudioTrack.STATE_INITIALIZED) {
                        track.pause()
                        track.flush()
                    }
                } finally {
                    track.release()
                }
            }
        }
    }
}
