package com.dian.app

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val AUDIO_SAMPLE_RATE = 44_100
private const val AUDIO_BIT_RATE = 96_000
private const val AUDIO_CHANNELS = 1
private const val MAX_RECORDING_BYTES = 8L * 1024L * 1024L
private const val MAX_RECORDING_DURATION_MS = 300_000
private const val MIN_RECORDING_DURATION_MS = 500L
private const val TICK_MS = 50L
private const val MAX_AMPLITUDE = 32_767f

internal enum class RecordingPhase {
    IDLE,
    RECORDING,
    UPLOADING,
}

internal data class VoiceRecordingState(
    val phase: RecordingPhase = RecordingPhase.IDLE,
    val elapsedMs: Long = 0L,
    val amplitude: Float = 0f,
    val error: String? = null,
)

internal class RecordedAudioClip(val durationMs: Long, val bytes: ByteArray)

internal sealed interface RecorderSlot {
    data object Idle : RecorderSlot

    data class Active(
        val recorder: MediaRecorder,
        val file: File,
        val startedAtMs: Long,
        val asyncError: AtomicReference<String?>,
    ) : RecorderSlot
}

internal class MediaAudioRecorder(private val context: Context) {
    private val mutex = Mutex()
    private val supervisor = SupervisorJob()
    private val scope = CoroutineScope(supervisor + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(VoiceRecordingState())
    val state: StateFlow<VoiceRecordingState> = mutable.asStateFlow()

    private var slot: RecorderSlot = RecorderSlot.Idle
    private var tickerJob: Job? = null

    suspend fun startRecording(): Result<Unit> = mutex.withLock {
        if (slot !is RecorderSlot.Idle) {
            return@withLock Result.failure(IllegalStateException("正在录音，请先完成或取消当前录音"))
        }
        val dir = File(context.cacheDir, "voice_captures").apply { mkdirs() }
        val tempFile = File(dir, "${UUID.randomUUID()}.m4a")
        val asyncError = AtomicReference<String?>(null)
        val recorder = createRecorder(context)
        try {
            configureRecorder(recorder, tempFile, asyncError)
            recorder.prepare()
            recorder.start()
            val active =
                RecorderSlot.Active(
                    recorder = recorder,
                    file = tempFile,
                    startedAtMs = SystemClock.elapsedRealtime(),
                    asyncError = asyncError,
                )
            slot = active
            mutable.value = VoiceRecordingState(phase = RecordingPhase.RECORDING)
            startTicker(active)
            Result.success(Unit)
        } catch (failure: CancellationException) {
            cleanupFailedStart(recorder, tempFile)
            throw failure
        } catch (failure: IOException) {
            cleanupFailedStart(recorder, tempFile)
            mutable.value = VoiceRecordingState(error = "无法启动录音：${failure.message ?: "存储异常"}")
            Result.failure(failure)
        } catch (failure: IllegalStateException) {
            cleanupFailedStart(recorder, tempFile)
            mutable.value = VoiceRecordingState(error = "麦克风忙碌或暂不可用，请稍后重试")
            Result.failure(failure)
        } catch (failure: SecurityException) {
            cleanupFailedStart(recorder, tempFile)
            mutable.value = VoiceRecordingState(error = "缺少录音权限")
            Result.failure(failure)
        }
    }

    suspend fun stopAndCollect(): Result<RecordedAudioClip> = mutex.withLock {
        val active = slot as? RecorderSlot.Active
        if (active == null) {
            return@withLock Result.failure(IllegalStateException("当前没有正在进行的录音"))
        }
        tickerJob?.cancel(null)
        tickerJob = null
        slot = RecorderSlot.Idle
        val elapsedMs = (SystemClock.elapsedRealtime() - active.startedAtMs).coerceAtLeast(0L)
        val stopOk = runCatching { active.recorder.stop() }.isSuccess
        releaseQuietly(active.recorder)
        return@withLock try {
            val validated = collectValidatedClip(active, stopOk, elapsedMs)
            validated.onFailure { failure ->
                mutable.value = VoiceRecordingState(error = failure.message)
            }
            validated.onSuccess {
                mutable.value =
                    VoiceRecordingState(phase = RecordingPhase.UPLOADING, elapsedMs = elapsedMs)
            }
            validated
        } finally {
            active.file.delete()
            if (mutable.value.phase == RecordingPhase.RECORDING) {
                mutable.value = VoiceRecordingState()
            }
        }
    }

    fun setUploading(uploading: Boolean) {
        if (uploading) {
            mutable.value = VoiceRecordingState(phase = RecordingPhase.UPLOADING)
        } else if (slot is RecorderSlot.Idle) {
            mutable.value = VoiceRecordingState()
        }
    }

    fun clearError() {
        if (mutable.value.error != null) {
            mutable.value = mutable.value.copy(error = null)
        }
    }

    fun cancelRecording() {
        scope.launch { stopAndDiscard(errorMessage = null) }
    }

    fun cancelForBackground() {
        scope.launch {
            val wasActive = mutex.withLock { slot is RecorderSlot.Active }
            if (wasActive) stopAndDiscard("应用进入后台，已安全取消未完成录音")
        }
    }

    fun release() {
        tickerJob?.cancel(null)
        tickerJob = null
        val active = slot as? RecorderSlot.Active
        slot = RecorderSlot.Idle
        if (active != null) {
            runCatching { active.recorder.stop() }
            releaseQuietly(active.recorder)
            active.file.delete()
        }
        supervisor.cancel(null)
    }

    private fun startTicker(active: RecorderSlot.Active) {
        tickerJob?.cancel(null)
        tickerJob = scope.launch {
            while (isActive) {
                val asyncMessage = active.asyncError.get()
                if (asyncMessage != null) {
                    stopAndDiscard(asyncMessage)
                    break
                }
                val amp = runCatching {
                    (active.recorder.maxAmplitude.toFloat() / MAX_AMPLITUDE).coerceIn(
                        0f,
                        1f,
                    )
                }
                    .getOrDefault(0f)
                val elapsed = (SystemClock.elapsedRealtime() - active.startedAtMs).coerceAtLeast(0L)
                mutable.value =
                    VoiceRecordingState(
                        phase = RecordingPhase.RECORDING,
                        elapsedMs = elapsed,
                        amplitude = amp,
                    )
                delay(TICK_MS)
            }
        }
    }

    private suspend fun stopAndDiscard(errorMessage: String?) {
        mutex.withLock {
            tickerJob?.cancel(null)
            tickerJob = null
            val active = slot as? RecorderSlot.Active ?: return@withLock
            slot = RecorderSlot.Idle
            runCatching { active.recorder.stop() }
            releaseQuietly(active.recorder)
            active.file.delete()
            mutable.value = VoiceRecordingState(error = errorMessage)
        }
    }

    private fun cleanupFailedStart(recorder: MediaRecorder, file: File) {
        releaseQuietly(recorder)
        file.delete()
        slot = RecorderSlot.Idle
    }
}

internal fun collectValidatedClip(
    active: RecorderSlot.Active,
    stopOk: Boolean,
    elapsedMs: Long,
): Result<RecordedAudioClip> {
    val asyncMessage = active.asyncError.get()
    val rejection =
        when {
            asyncMessage != null -> asyncMessage
            elapsedMs < MIN_RECORDING_DURATION_MS -> "录音时间过短（需不少于 0.5 秒）"
            !stopOk -> "录音未能正常完成，已放弃残缺文件"
            !active.file.isFile || active.file.length() <= 0L -> "未录到有效音频内容"
            active.file.length() > MAX_RECORDING_BYTES -> "录音文件超过 8 MB 上限"
            else -> null
        }
    return if (rejection != null) {
        Result.failure(IllegalStateException(rejection))
    } else {
        Result.success(RecordedAudioClip(elapsedMs, active.file.readBytes()))
    }
}

internal fun configureRecorder(
    recorder: MediaRecorder,
    file: File,
    asyncError: AtomicReference<String?>,
) {
    recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
    recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
    recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
    recorder.setAudioChannels(AUDIO_CHANNELS)
    recorder.setAudioSamplingRate(AUDIO_SAMPLE_RATE)
    recorder.setAudioEncodingBitRate(AUDIO_BIT_RATE)
    recorder.setMaxFileSize(MAX_RECORDING_BYTES)
    recorder.setMaxDuration(MAX_RECORDING_DURATION_MS)
    recorder.setOutputFile(file.absolutePath)
    recorder.setOnErrorListener { _, what, _ ->
        asyncError.compareAndSet(null, "录音设备发生错误 ($what)，已安全停止")
    }
    recorder.setOnInfoListener { _, what, _ ->
        if (
            what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ||
                what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
        ) {
            asyncError.compareAndSet(null, "录音达到时长或大小上限，已安全停止")
        }
    }
}

internal fun createRecorder(context: Context): MediaRecorder =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        MediaRecorder(context)
    } else {
        MediaRecorder::class.java.getDeclaredConstructor().newInstance()
    }

internal fun releaseQuietly(recorder: MediaRecorder) {
    runCatching { recorder.reset() }
    runCatching { recorder.release() }
}
