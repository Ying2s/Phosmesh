package com.dian.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PLAYER_TICK_MS = 100L

internal sealed interface AudioPlaybackFailure {
    val message: String

    data class Resolve(override val message: String) : AudioPlaybackFailure

    data class Start(override val message: String) : AudioPlaybackFailure

    data class Playback(override val message: String) : AudioPlaybackFailure

    data class PermissionDenied(override val message: String) : AudioPlaybackFailure
}

internal data class AudioPlayerState(
    val activeAssetPath: String? = null,
    val title: String = "",
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val failure: AudioPlaybackFailure? = null,
)

internal class SingleAudioPlayer(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val supervisor = SupervisorJob()
    private val scope = CoroutineScope(supervisor + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(AudioPlayerState())
    val state: StateFlow<AudioPlayerState> = mutable.asStateFlow()

    private val audioAttributes = buildSpeechAttributes()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pauseActive()
        }
    }

    private var focusRequest: AudioFocusRequest? = null
    private var mediaPlayer: MediaPlayer? = null
    private var tickerJob: Job? = null
    private var generation = 0L

    fun toggle(assetPath: String, title: String, resolveFile: (String) -> File?) {
        val current = mutable.value
        val existing = mediaPlayer
        if (current.activeAssetPath == assetPath && existing != null && current.failure == null) {
            if (current.isPlaying) pauseActive() else resumeActive(existing)
            return
        }
        startNewTrack(assetPath, title, resolveFile)
    }

    fun pauseForBackground() {
        pauseActive()
    }

    fun stopAndClear() {
        generation++
        releasePlayer()
        abandonAudioFocus(audioManager, focusRequest)
        mutable.value = AudioPlayerState()
    }

    fun release() {
        stopAndClear()
        supervisor.cancel(null)
    }

    private fun startNewTrack(assetPath: String, title: String, resolveFile: (String) -> File?) {
        val token = ++generation
        releasePlayer()
        val resolved = resolveFile(assetPath)
        if (resolved == null || !resolved.isFile) {
            abandonAudioFocus(audioManager, focusRequest)
            mutable.value =
                AudioPlayerState(
                    activeAssetPath = assetPath,
                    title = title,
                    failure = AudioPlaybackFailure.Resolve("未找到音频文件：$assetPath"),
                )
            return
        }
        mutable.value = AudioPlayerState(activeAssetPath = assetPath, title = title)
        scope.launch {
            val prepared = preparePlayerInstance(resolved, audioAttributes)
            if (token != generation) {
                prepared.getOrNull()?.let(::releasePlayerInstance)
                return@launch
            }
            prepared
                .onSuccess { player -> beginPreparedPlayback(token, assetPath, title, player) }
                .onFailure { failure ->
                    abandonAudioFocus(audioManager, focusRequest)
                    mutable.value =
                        AudioPlayerState(
                            activeAssetPath = assetPath,
                            title = title,
                            failure = classifyStartFailure(failure),
                        )
                }
        }
    }

    private fun beginPreparedPlayback(
        token: Long,
        assetPath: String,
        title: String,
        player: MediaPlayer,
    ) {
        if (!acquireFocus()) {
            releasePlayerInstance(player)
            mutable.value =
                AudioPlayerState(
                    activeAssetPath = assetPath,
                    title = title,
                    failure = AudioPlaybackFailure.Start("无法获取系统音频焦点"),
                )
            return
        }
        player.setOnCompletionListener {
            if (token == generation) {
                tickerJob?.cancel(null)
                tickerJob = null
                abandonAudioFocus(audioManager, focusRequest)
                mutable.value =
                    mutable.value.copy(isPlaying = false, isPaused = false, positionMs = 0)
            }
        }
        player.setOnErrorListener { _, what, extra ->
            if (token == generation) {
                releasePlayer()
                abandonAudioFocus(audioManager, focusRequest)
                mutable.value =
                    AudioPlayerState(
                        activeAssetPath = assetPath,
                        title = title,
                        failure = AudioPlaybackFailure.Playback("音频播放中断 ($what/$extra)"),
                    )
            }
            true
        }
        val duration = player.duration.coerceAtLeast(0)
        player.start()
        mediaPlayer = player
        mutable.value =
            AudioPlayerState(
                activeAssetPath = assetPath,
                title = title,
                isPlaying = true,
                isPaused = false,
                positionMs = 0,
                durationMs = duration,
            )
        startTicker(player)
    }

    private fun pauseActive() {
        val player = mediaPlayer ?: return
        tickerJob?.cancel(null)
        tickerJob = null
        if (runCatching { player.isPlaying }.getOrDefault(false)) {
            runCatching { player.pause() }
        }
        abandonAudioFocus(audioManager, focusRequest)
        val current = mutable.value
        if (current.activeAssetPath != null) {
            mutable.value = current.copy(isPlaying = false, isPaused = true)
        }
    }

    private fun resumeActive(player: MediaPlayer) {
        if (!acquireFocus()) {
            mutable.value = mutable.value.copy(failure = AudioPlaybackFailure.Start("无法恢复音频焦点"))
            return
        }
        val started = runCatching { player.start() }.isSuccess
        if (started) {
            mutable.value = mutable.value.copy(isPlaying = true, isPaused = false, failure = null)
            startTicker(player)
        } else {
            mutable.value = mutable.value.copy(failure = AudioPlaybackFailure.Playback("恢复播放失败"))
        }
    }

    private fun startTicker(player: MediaPlayer) {
        tickerJob?.cancel(null)
        tickerJob = scope.launch {
            while (isActive && mediaPlayer === player) {
                val pos = runCatching { player.currentPosition.coerceAtLeast(0) }.getOrNull()
                if (pos != null) mutable.value = mutable.value.copy(positionMs = pos)
                delay(PLAYER_TICK_MS)
            }
        }
    }

    private fun acquireFocus(): Boolean {
        val req =
            focusRequest
                ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(audioAttributes)
                    .setOnAudioFocusChangeListener(focusListener)
                    .build()
                    .also { focusRequest = it }
        return audioManager?.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun releasePlayer() {
        tickerJob?.cancel(null)
        tickerJob = null
        mediaPlayer?.let(::releasePlayerInstance)
        mediaPlayer = null
    }
}

internal fun abandonAudioFocus(audioManager: AudioManager?, request: AudioFocusRequest?) {
    request?.let { audioManager?.abandonAudioFocusRequest(it) }
}

internal fun buildSpeechAttributes(): AudioAttributes =
    AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

internal suspend fun preparePlayerInstance(
    file: File,
    attributes: AudioAttributes,
): Result<MediaPlayer> =
    withContext(Dispatchers.IO) {
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(attributes)
            FileInputStream(file).use { stream -> player.setDataSource(stream.fd) }
            player.prepare()
            Result.success(player)
        } catch (failure: CancellationException) {
            releasePlayerInstance(player)
            throw failure
        } catch (failure: IOException) {
            releasePlayerInstance(player)
            Result.failure(failure)
        } catch (failure: SecurityException) {
            releasePlayerInstance(player)
            Result.failure(failure)
        } catch (failure: IllegalArgumentException) {
            releasePlayerInstance(player)
            Result.failure(failure)
        } catch (failure: IllegalStateException) {
            releasePlayerInstance(player)
            Result.failure(failure)
        }
    }

internal fun classifyStartFailure(failure: Throwable): AudioPlaybackFailure =
    if (failure is SecurityException) {
        AudioPlaybackFailure.PermissionDenied("无权读取音频：${failure.message ?: ""}")
    } else {
        AudioPlaybackFailure.Start("无法启动播放：${failure.message ?: "音频解码失败"}")
    }

internal fun releasePlayerInstance(player: MediaPlayer) {
    runCatching { if (player.isPlaying) player.stop() }
    runCatching { player.reset() }
    runCatching { player.release() }
}
