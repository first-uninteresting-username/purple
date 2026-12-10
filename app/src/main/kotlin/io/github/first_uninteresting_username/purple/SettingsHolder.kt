package io.github.first_uninteresting_username.purple

import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyKind
import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyStore
import io.github.first_uninteresting_username.purple.core.data.settings.SettingsRepository
import io.github.first_uninteresting_username.purple.core.live.catalog.CatalogException
import io.github.first_uninteresting_username.purple.core.live.catalog.GeminiCatalog
import io.github.first_uninteresting_username.purple.feature.settings.KeyCheck
import io.github.first_uninteresting_username.purple.feature.settings.SettingsActions
import io.github.first_uninteresting_username.purple.feature.settings.SettingsUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Backs the minimal settings screen: keys (validated with a models call), Live model, voice. */
class SettingsHolder(
    private val scope: CoroutineScope,
    private val settings: SettingsRepository,
    private val keys: ApiKeyStore,
    private val catalog: GeminiCatalog,
) {
    private val local = MutableStateFlow(SettingsUiState())

    val state: StateFlow<SettingsUiState> = combine(
        local, settings.settings, keys.isSet(ApiKeyKind.GEMINI), keys.isSet(ApiKeyKind.EXA),
    ) { l, s, gemini, exa ->
        l.copy(geminiKeySet = gemini, exaKeySet = exa, model = s.liveModel, voice = s.voice)
    }.stateIn(scope, SharingStarted.Eagerly, SettingsUiState())

    val actions = SettingsActions(
        onSaveGeminiKey = { key -> scope.launch { keys.set(ApiKeyKind.GEMINI, key); refreshCatalog() } },
        onClearGeminiKey = { scope.launch { keys.clear(ApiKeyKind.GEMINI); local.update { it.copy(geminiCheck = KeyCheck.NotChecked, models = emptyList(), voices = emptyList()) } } },
        onSaveExaKey = { key -> scope.launch { keys.set(ApiKeyKind.EXA, key) } },
        onClearExaKey = { scope.launch { keys.clear(ApiKeyKind.EXA) } },
        onModel = { id -> scope.launch { settings.update { it.copy(liveModel = id.removePrefix("models/")) } } },
        onVoice = { id -> scope.launch { settings.update { it.copy(voice = id) } } },
    )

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
