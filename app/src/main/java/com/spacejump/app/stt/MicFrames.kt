package com.spacejump.app.stt

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import com.spacejump.app.stt.core.Endpointer
import java.io.Closeable

/**
 * Reads the microphone in 20 ms frames of 16 kHz mono audio, on its own thread. Uses the
 * voice-call input with the phone's echo filter when it has one, so Jarvis's own voice is
 * mostly filtered out; otherwise the plain microphone.
 */
class MicFrames(
    private val onFrame: (FloatArray) -> Unit,
    private val onFailure: (String) -> Unit,
) : Closeable {
    @Volatile private var closed = false
    private var recorder: AudioRecord? = null
    private var echo: AcousticEchoCanceler? = null
    /** How the microphone is set up, for the log. */
    var description = ""
        private set

    // Callers check RECORD_AUDIO first.
    @SuppressLint("MissingPermission")
    fun start() {
        val format = AudioFormat.ENCODING_PCM_16BIT
        val channel = AudioFormat.CHANNEL_IN_MONO
        val minimum = AudioRecord.getMinBufferSize(Endpointer.RATE, channel, format)
        check(minimum > 0) { "unsupported microphone format" }
        val source = if (AcousticEchoCanceler.isAvailable()) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val mic = AudioRecord(source, Endpointer.RATE, channel, format, maxOf(minimum, 6400))
        check(mic.state == AudioRecord.STATE_INITIALIZED) { "microphone unavailable" }
        recorder = mic
        echo = if (source == MediaRecorder.AudioSource.VOICE_COMMUNICATION) {
            runCatching { AcousticEchoCanceler.create(mic.audioSessionId)?.also { it.enabled = true } }.getOrNull()
        } else null
        description = if (echo?.enabled == true) "voice input with echo filter" else "plain microphone"
        mic.startRecording()
        check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "microphone is busy" }
        Thread({
            val pcm = ShortArray(Endpointer.FRAME)
            try {
                while (!closed) {
                    var have = 0
                    while (have < pcm.size && !closed) {
                        val n = mic.read(pcm, have, pcm.size - have)
                        check(n > 0) { "microphone read failed ($n)" }
                        have += n
                    }
                    if (closed) break
                    onFrame(FloatArray(pcm.size) { pcm[it] / 32768f })
                }
            } catch (e: Exception) {
                if (!closed) onFailure(e.message ?: "microphone failed")
            } finally {
                runCatching { echo?.release() }
                runCatching { mic.release() }
            }
        }, "Jarvis-mic").start()
    }

    override fun close() {
        closed = true
        runCatching { recorder?.stop() }
    }
}
