package io.github.first_uninteresting_username.purple.core.live.catalog

import io.github.first_uninteresting_username.purple.core.live.session.LiveConnector
import io.github.first_uninteresting_username.purple.core.live.session.LiveEvent
import io.github.first_uninteresting_username.purple.core.live.session.LiveException
import io.github.first_uninteresting_username.purple.core.live.session.LiveFailure
import io.github.first_uninteresting_username.purple.core.live.session.LiveSetup
import io.github.first_uninteresting_username.purple.core.live.session.LiveTools
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeout

/** Stores generated previews (24 kHz mono 16-bit PCM) per voice id. */
interface VoicePreviewCache {
    fun get(voiceId: String): ByteArray?
    fun put(voiceId: String, pcm: ByteArray)
}

/** One file per voice in [dir] (the app's cache dir: the OS may clear it, we just regenerate). */
class FileVoicePreviewCache(private val dir: File) : VoicePreviewCache {
    private fun file(voiceId: String) = File(dir, voiceId.lowercase().replace(Regex("[^a-z0-9_-]+"), "_") + ".pcm")

    override fun get(voiceId: String): ByteArray? = file(voiceId).takeIf { it.isFile }?.readBytes()

    override fun put(voiceId: String, pcm: ByteArray) {
        dir.mkdirs()
        val f = file(voiceId)
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeBytes(pcm)
        tmp.renameTo(f)
    }
}

class VoicePreviewException(val failure: LiveFailure?, message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Voice previews (docs/verify.md (c)): the voices API has no sample audio, so a preview is a short
 * Live session in that voice reading [PREVIEW_TEXT], cached per voice id.
 */
class VoicePreviewer(
    private val connector: LiveConnector,
    private val model: () -> String,
    private val cache: VoicePreviewCache,
) {
    /** 24 kHz mono 16-bit PCM of the voice reading [PREVIEW_TEXT]. */
    suspend fun preview(voiceId: String): ByteArray {
        cache.get(voiceId)?.let { return it }
        val pcm = try {
            withTimeout(TIMEOUT) { generate(voiceId) }
        } catch (e: CancellationException) {
            if (e is kotlinx.coroutines.TimeoutCancellationException) throw VoicePreviewException(LiveFailure.Network, "Preview timed out", e)
            throw e
        } catch (e: LiveException) {
            throw VoicePreviewException(e.failure, e.message ?: "Preview failed", e)
        }
        if (pcm.isEmpty()) throw VoicePreviewException(null, "No audio for this voice")
        cache.put(voiceId, pcm)
        return pcm
    }

    private suspend fun generate(voiceId: String): ByteArray {
        val session = connector.connect(
            LiveSetup(
                model = model(),
                systemInstruction = "Read the user's text aloud exactly, nothing else.",
                tools = LiveTools(emptyList(), googleSearch = false),
                voice = voiceId,
                transcription = false,
                contextCompression = false,
            ),
        )
        try {
            val out = ByteArrayOutputStream()
            session.sendText(PREVIEW_TEXT)
            session.events.takeWhile { it !is LiveEvent.TurnComplete }.collect { e ->
                if (e is LiveEvent.Audio) out.write(e.pcm)
            }
            return out.toByteArray()
        } finally {
            session.close()
        }
    }

    companion object {
        const val PREVIEW_TEXT = "Hi, I'm Purple. How can I help?"
        private val TIMEOUT = 20.seconds
    }
}
