package io.github.first_uninteresting_username.purple.core.audio

/** Output devices Purple can route to (`AudioDeviceInfo.TYPE_*` reduced). */
enum class RouteKind {
    BuiltinSpeaker,
    WiredHeadset,
    UsbHeadset,
    /** LE audio (BLE headset). */
    BleHeadset,
    BluetoothSco,
    HearingAid,
    /** Earpiece, car, dock, …: never chosen automatically. */
    Other,
    ;

    val bluetooth get() = this == BleHeadset || this == BluetoothSco || this == HearingAid
}

data class RouteDevice(val id: Int, val kind: RouteKind, val name: String)

/** What to do with the audio path. */
data class RouteDecision(
    val device: RouteDevice?,
    /** Select [device] with `setCommunicationDevice` (else clear any selection). */
    val selectAsCommunicationDevice: Boolean,
    /** Play the model on the voice-communication usage so it follows the selected device. */
    val voiceCommunicationUsage: Boolean,
)

/**
 * Audio routing (PLAN.md "Audio & lifecycle": headset/car → audio on the headset, BT SCO / LE audio).
 * Order: a plugged-in headset (deliberate), then LE audio, BT SCO, hearing aid, then the speaker.
 * Bluetooth needs the communication-device API so the headset mic is used too; wired and USB
 * headsets get mic and speaker from the platform's default routing.
 */
object AudioRouting {
    val ORDER = listOf(RouteKind.WiredHeadset, RouteKind.UsbHeadset, RouteKind.BleHeadset, RouteKind.BluetoothSco, RouteKind.HearingAid, RouteKind.BuiltinSpeaker)

    fun choose(available: List<RouteDevice>): RouteDecision {
        val best = ORDER.firstNotNullOfOrNull { kind -> available.firstOrNull { it.kind == kind } }
        val bt = best?.kind?.bluetooth == true
        return RouteDecision(best, selectAsCommunicationDevice = bt, voiceCommunicationUsage = bt)
    }

    /** Caption-style notice when the route changes mid-session (null = say nothing). */
    fun changeNotice(before: RouteDevice?, after: RouteDevice?): String? = when {
        before?.id == after?.id -> null
        before == null -> null
        after == null || after.kind == RouteKind.BuiltinSpeaker -> "Audio moved to the phone speaker"
        else -> "Audio moved to ${after.name}"
    }
}
