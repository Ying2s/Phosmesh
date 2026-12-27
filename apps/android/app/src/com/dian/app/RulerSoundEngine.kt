package com.dian.app

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import androidx.core.content.getSystemService

private const val MAX_SOUND_STREAMS = 1
private const val PLAY_PRIORITY = 1
private const val PLAY_LOOP_NONE = 0
private const val PLAY_RATE_NORMAL = 1f
private const val NORMAL_TICK_VOLUME = 0.45f
private const val ACCENT_TICK_VOLUME = 0.65f
private const val LOAD_PRIORITY_DEFAULT = 1

internal class RulerSoundEngine(
    private val context: Context,
    private val audioRecorder: MediaAudioRecorder,
) {
    private val audioManager = context.getSystemService<AudioManager>()
    private val notificationManager = context.getSystemService<NotificationManager>()
    private val lock = Any()
    private val readySamples = HashSet<Int>()

    private var soundPool: SoundPool? = null
    private var normalSampleId: Int = 0
    private var accentSampleId: Int = 0
    private var activeStreamId: Int = 0

    fun acquire() {
        synchronized(lock) {
            if (soundPool != null) return
            val attributes =
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            val pool =
                SoundPool.Builder()
                    .setMaxStreams(MAX_SOUND_STREAMS)
                    .setAudioAttributes(attributes)
                    .build()
            pool.setOnLoadCompleteListener { loadedPool, sampleId, status ->
                if (status == 0) {
                    synchronized(lock) {
                        if (soundPool === loadedPool) {
                            readySamples.add(sampleId)
                        }
                    }
                }
            }
            soundPool = pool
            normalSampleId = pool.load(context, R.raw.ruler_tick_normal, LOAD_PRIORITY_DEFAULT)
            accentSampleId = pool.load(context, R.raw.ruler_tick_accent, LOAD_PRIORITY_DEFAULT)
        }
    }

    fun playTick(accent: Boolean) {
        if (isSuppressed()) {
            stopActive()
        } else {
            synchronized(lock) {
                val pool = soundPool
                val sampleId = if (accent) accentSampleId else normalSampleId
                if (pool != null && sampleId != 0 && sampleId in readySamples) {
                    if (activeStreamId != 0) {
                        pool.stop(activeStreamId)
                    }
                    val volume = if (accent) ACCENT_TICK_VOLUME else NORMAL_TICK_VOLUME
                    activeStreamId =
                        pool.play(
                            sampleId,
                            volume,
                            volume,
                            PLAY_PRIORITY,
                            PLAY_LOOP_NONE,
                            PLAY_RATE_NORMAL,
                        )
                }
            }
        }
    }

    fun stopActive() {
        synchronized(lock) {
            val stream = activeStreamId
            activeStreamId = 0
            if (stream != 0) {
                soundPool?.stop(stream)
            }
        }
    }

    fun release() {
        synchronized(lock) {
            val stream = activeStreamId
            activeStreamId = 0
            val pool = soundPool
            soundPool = null
            normalSampleId = 0
            accentSampleId = 0
            readySamples.clear()
            if (pool != null) {
                if (stream != 0) pool.stop(stream)
                pool.release()
            }
        }
    }

    private fun isSuppressed(): Boolean {
        val recording = audioRecorder.state.value.phase == RecordingPhase.RECORDING
        val audio = audioManager
        val callOrComm = audio != null && audio.mode != AudioManager.MODE_NORMAL
        val ringerBlocked = audio != null && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL
        val systemMuted = isSystemStreamMuted(audio)
        val dndBlocked = isInterruptionBlocked()
        return listOf(recording, callOrComm, ringerBlocked, systemMuted, dndBlocked).any { it }
    }

    private fun isSystemStreamMuted(audio: AudioManager?): Boolean {
        if (audio == null) return false
        val muted = audio.isStreamMute(AudioManager.STREAM_SYSTEM)
        val zeroVolume = audio.getStreamVolume(AudioManager.STREAM_SYSTEM) <= 0
        return muted || zeroVolume
    }

    private fun isInterruptionBlocked(): Boolean {
        val filter = notificationManager?.currentInterruptionFilter
        return filter != null &&
            filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }
}
