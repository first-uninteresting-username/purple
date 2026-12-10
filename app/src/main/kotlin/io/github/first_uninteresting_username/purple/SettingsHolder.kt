package io.github.first_uninteresting_username.purple

import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyKind
import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyStore
import io.github.first_uninteresting_username.purple.core.data.settings.SettingsRepository
import io.github.first_uninteresting_username.purple.core.live.catalog.CatalogException
import io.github.first_uninteresting_username.purple.core.live.catalog.GeminiCatalog
import io.github.first_uninteresting_username.purple.feature.settings.KeyCheck
import io.github.first_uninteresting_username.purple.feature.settings.SettingsActions
import io.github.first_uninteresting_username.purple.feature.settings.SettingsUiState
import io.github.first_uninteresting_username.purple.core.live.catalog.VoicePreviewCache
import io.github.first_uninteresting_username.purple.core.live.catalog.VoicePreviewException
import io.github.first_uninteresting_username.purple.core.live.catalog.VoicePreviewer
import io.github.first_uninteresting_username.purple.core.live.session.LiveConnector
import io.github.first_uninteresting_username.purple.core.live.session.LiveFailure
import io.github.first_uninteresting_username.purple.core.tools.exa.ExaKeyStatus
import io.github.first_uninteresting_username.purple.feature.settings.VoicePreview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Plays a 24 kHz PCM clip (voice previews); [stop] cuts it. */
interface ClipOutput {
    fun play(pcm24k: ByteArray)
    fun stop()
}

/**
 * Backs the settings screen: keys (Gemini validated with a models call, Exa with a free probe),
 * Live model, voice with previews.
 */
class SettingsHolder(
    private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val keys: ApiKeyStore,
    private val catalog: GeminiCatalog,
    private val exaKeyCheck: suspend (String) -> ExaKeyStatus,
    /** A Live connector using the given Gemini key (voice previews). */
    private val liveConnector: (String) -> LiveConnector,
    private val previewCache: VoicePreviewCache,
    private val clips: ClipOutput,
) {
    private var previewJob: Job? = null

    private val local = MutableStateFlow(SettingsUiState())

    val state: StateFlow<SettingsUiState> = combine(
        local, settings.settings, keys.isSet(ApiKeyKind.GEMINI), keys.isSet(ApiKeyKind.EXA),
    ) { l, s, gemini, exa ->
        l.copy(geminiKeySet = gemini, exaKeySet = exa, model = s.liveModel, voice = s.voice)
    }.stateIn(scope, SharingStarted.Eagerly, SettingsUiState())

    val actions = SettingsActions(
        onSaveGeminiKey = { key -> scope.launch { keys.set(ApiKeyKind.GEMINI, key); refreshCatalog() } },
        onClearGeminiKey = { scope.launch { keys.clear(ApiKeyKind.GEMINI); local.update { it.copy(geminiCheck = KeyCheck.NotChecked, models = emptyList(), voices = emptyList()) } } },
        onSaveExaKey = { key -> scope.launch { keys.set(ApiKeyKind.EXA, key); checkExaKey() } },
        onClearExaKey = { scope.launch { keys.clear(ApiKeyKind.EXA); local.update { it.copy(exaCheck = KeyCheck.NotChecked) } } },
        onModel = { id -> scope.launch { settings.update { it.copy(liveModel = id.removePrefix("models/")) } } },
        onVoice = { id -> scope.launch { settings.update { it.copy(voice = id) } } },
        onPreviewVoice = ::preview,
    )

    /** Validates the saved Exa key (free call). */
    fun checkExaKey() {
        scope.launch {
            val key = keys.get(ApiKeyKind.EXA) ?: return@launch
            local.update { it.copy(exaCheck = KeyCheck.Checking) }
            val check = when (exaKeyCheck(key)) {
                ExaKeyStatus.Valid -> KeyCheck.Valid
                ExaKeyStatus.Invalid -> KeyCheck.Failed("Exa rejected this key.")
                ExaKeyStatus.OutOfCredits -> KeyCheck.Failed("The key works but the Exa account is out of credits.")
                ExaKeyStatus.RateLimited -> KeyCheck.Failed("Rate limited; try again in a minute.")
                ExaKeyStatus.ServerError -> KeyCheck.Failed("Exa had an error; try again later.")
                ExaKeyStatus.Network -> KeyCheck.Failed("No connection (or Purple has no network permission).")
            }
            local.update { it.copy(exaCheck = check) }
        }
    }

    /** Plays [voiceId] reading a short sentence: cached, else generated with a short Live session. */
    fun preview(voiceId: String) {
        previewJob?.cancel()
        clips.stop()
        previewJob = scope.launch {
            local.update { it.copy(preview = VoicePreview(voiceId, VoicePreview.Status.Loading)) }
            val status = try {
                val key = keys.get(ApiKeyKind.GEMINI) ?: throw VoicePreviewException(LiveFailure.InvalidKey, "no key")
                val pcm = VoicePreviewer(liveConnector(key), model = { state.value.model }, cache = previewCache).preview(voiceId)
                local.update { it.copy(preview = VoicePreview(voiceId, VoicePreview.Status.Playing)) }
                clips.play(pcm)
                delay(pcm.size / 48L + 200) // 24 kHz × 2 bytes = 48 bytes per ms
                null
            } catch (e: VoicePreviewException) {
                VoicePreview(voiceId, VoicePreview.Status.Failed(previewMessage(e)))
            }
            local.update { it.copy(preview = status) }
        }
    }

    private fun previewMessage(e: VoicePreviewException) = when (e.failure) {
        LiveFailure.InvalidKey -> "Gemini key missing or rejected."
        LiveFailure.QuotaExceeded -> "Rate limited; try again later."
        LiveFailure.ModelUnavailable -> "The selected Live model is unavailable."
        LiveFailure.NoNetworkPermission, LiveFailure.Network -> "No connection (or it timed out)."
        else -> e.message ?: "unknown error"
    }

    /** Validates the saved Gemini key and loads models + voices. */
    fun refreshCatalog() {
        scope.launch {
            val key = keys.get(ApiKeyKind.GEMINI) ?: return@launch
            local.update { it.copy(geminiCheck = KeyCheck.Checking, voicesLoading = true) }
            try {
                val models = catalog.liveModels(key)
                local.update { it.copy(geminiCheck = KeyCheck.Valid, models = models) }
                val voices = catalog.voices(key)
                local.update { it.copy(voices = voices.sortedBy { v -> v.displayName.lowercase() }) }
            } catch (e: CatalogException) {
                local.update { it.copy(geminiCheck = KeyCheck.Failed(message(e))) }
            } finally {
                local.update { it.copy(voicesLoading = false) }
            }
        }
    }

    private fun message(e: CatalogException) = when (e.kind) {
        CatalogException.Kind.InvalidKey -> "Gemini rejected this key."
        CatalogException.Kind.RateLimited -> "Rate limited; the key looks valid. Try again later."
        CatalogException.Kind.Network -> "No connection (or Purple has no network permission)."
        CatalogException.Kind.Server -> "Gemini error: ${e.message}"
    }
}
