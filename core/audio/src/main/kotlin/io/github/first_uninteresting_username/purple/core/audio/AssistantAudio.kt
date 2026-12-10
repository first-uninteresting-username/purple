package io.github.first_uninteresting_username.purple.core.audio

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Audio for one assistant session: the session controller only sees this (and fakes it in
 * tests). Android implementation: [io.github.first_uninteresting_username.purple.core.audio.device.AndroidAssistantAudio].
 */
interface AssistantAudio {
    /** Smoothed 0..1 level of the user's voice (0 while not recording). */
    val inputLevel: StateFlow<Float>
    /** Smoothed 0..1 level of the model's voice as it is played. */
    val outputLevel: StateFlow<Float>
    val focus: StateFlow<AudioFocusState>
    /** "Audio moved to Buds" when the output route changes mid-session. */
    val routeNotices: Flow<String> get() = kotlinx.coroutines.flow.emptyFlow()

    /** Requests audio focus and starts the player. */
    fun start()
    /** 16 kHz mono 16-bit PCM chunks; recording runs while collected. */
    fun microphone(): Flow<ByteArray>
    /** Queues 24 kHz mono 16-bit PCM from the model. */
    fun play(pcm24k: ByteArray)
    /** The model's turn is complete: play out the tail without waiting for more. */
    fun endOfTurn()
    /** Drops queued model audio immediately (barge-in, tap-to-interrupt). */
    fun flush()
    /** Stops playback and releases focus. */
    fun stop()
}
