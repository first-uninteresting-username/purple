package io.github.first_uninteresting_username.purple.core.audio.device

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import io.github.first_uninteresting_username.purple.core.audio.AudioRouting
import io.github.first_uninteresting_username.purple.core.audio.RouteDecision
import io.github.first_uninteresting_username.purple.core.audio.RouteDevice
import io.github.first_uninteresting_username.purple.core.audio.RouteKind
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Applies [AudioRouting] for a session with the communication-device API (replaces
 * startBluetoothSco/setSpeakerphoneOn) and re-evaluates when devices come and go.
 */
class AudioRouter(context: Context) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val _decision = MutableStateFlow(RouteDecision(null, false, false))
    val decision: StateFlow<RouteDecision> = _decision.asStateFlow()
    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** "Audio moved to Buds" when the route changes mid-session. */
    val notices: SharedFlow<String> = _notices.asSharedFlow()
    private var started = false

    private val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = evaluate()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = evaluate()
    }

    fun start() {
        if (started) return
        started = true
        // Registering delivers onAudioDevicesAdded for current devices, which evaluates.
        audioManager.registerAudioDeviceCallback(callback, handler)
        evaluate()
    }

    fun stop() {
        if (!started) return
        started = false
        audioManager.unregisterAudioDeviceCallback(callback)
        audioManager.clearCommunicationDevice()
        _decision.value = RouteDecision(null, false, false)
    }

    private fun evaluate() {
        if (!started) return
        val infos = audioManager.availableCommunicationDevices
        val devices = infos.map { RouteDevice(it.id, kind(it.type), it.productName?.toString()?.takeIf { n -> n.isNotBlank() } ?: label(kind(it.type))) }
        val next = AudioRouting.choose(devices)
        val before = _decision.value
        if (next == before) return
        if (next.selectAsCommunicationDevice) {
            val info = infos.firstOrNull { it.id == next.device?.id }
            if (info == null || !audioManager.setCommunicationDevice(info)) {
                // Rejected (device just went away): fall back to the platform default.
                audioManager.clearCommunicationDevice()
                _decision.value = RouteDecision(devices.firstOrNull { it.kind == RouteKind.BuiltinSpeaker }, false, false)
                return
            }
        } else {
            audioManager.clearCommunicationDevice()
        }
        _decision.value = next
        AudioRouting.changeNotice(before.device, next.device)?.let { _notices.tryEmit(it) }
    }

    private fun kind(type: Int): RouteKind = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> RouteKind.BuiltinSpeaker
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> RouteKind.WiredHeadset
        AudioDeviceInfo.TYPE_USB_HEADSET -> RouteKind.UsbHeadset
        AudioDeviceInfo.TYPE_BLE_HEADSET -> RouteKind.BleHeadset
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> RouteKind.BluetoothSco
        AudioDeviceInfo.TYPE_HEARING_AID -> RouteKind.HearingAid
        else -> RouteKind.Other
    }

    private fun label(k: RouteKind) = when (k) {
        RouteKind.BuiltinSpeaker -> "the phone speaker"
        RouteKind.WiredHeadset, RouteKind.UsbHeadset -> "the headset"
        else -> "the Bluetooth headset"
    }
}
