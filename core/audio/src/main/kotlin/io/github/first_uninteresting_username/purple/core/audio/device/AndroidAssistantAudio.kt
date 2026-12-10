package io.github.first_uninteresting_username.purple.core.audio.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import io.github.first_uninteresting_username.purple.core.audio.AmplitudeMeter
import io.github.first_uninteresting_username.purple.core.audio.AssistantAudio
import io.github.first_uninteresting_username.purple.core.audio.AudioFocusState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** [AssistantAudio] on AudioRecord / AudioTrack / AudioManager. */
class AndroidAssistantAudio(private val context: Context) : AssistantAudio {
    private val mic = MicRecorder()
    private val player = PcmPlayer()
    private val focusController = AudioFocusController(context)
    private val router = AudioRouter(context)
    private var routeJob: Job? = null
    private val micMeter = AmplitudeMeter(MicRecorder.SAMPLE_RATE)
    private val _inputLevel = MutableStateFlow(0f)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var focusJob: Job? = null

    override val inputLevel: StateFlow<Float> = _inputLevel.asStateFlow()
    override val outputLevel: StateFlow<Float> = player.level
    override val focus: StateFlow<AudioFocusState> = focusController.state
    override val routeNotices: Flow<String> = router.notices

    override fun start() {
        focusController.start()
        router.start()
        player.setVoiceCommunication(router.decision.value.voiceCommunicationUsage)
        player.start()
        routeJob = scope.launch { router.decision.collect { player.setVoiceCommunication(it.voiceCommunicationUsage) } }
        focusJob = scope.launch {
            focusController.state.collect {
                player.paused = it.outputPaused
                player.setVolume(it.outputVolume)
            }
        }
    }

    // RECORD_AUDIO is checked right here; lint can't see through the flow builder.
    @SuppressLint("MissingPermission")
    override fun microphone(): Flow<ByteArray> {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("RECORD_AUDIO not granted")
        }
        return mic.frames()
            .onEach { _inputLevel.value = micMeter.update(it, it.size) }
            .onCompletion { micMeter.reset(); _inputLevel.value = 0f }
    }

    override fun play(pcm24k: ByteArray) {
        if (focusController.state.value.focusLost) scope.launch { focusController.regainIfLost() }
        player.enqueue(pcm24k)
    }

    override fun endOfTurn() = player.endOfTurn()

    override fun flush() = player.flush()

    override fun stop() {
        focusJob?.cancel()
        routeJob?.cancel()
        player.stop()
        router.stop()
        focusController.stop()
    }
}
