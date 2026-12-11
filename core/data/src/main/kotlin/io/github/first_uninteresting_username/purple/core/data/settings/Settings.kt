package io.github.first_uninteresting_username.purple.core.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import io.github.first_uninteresting_username.purple.core.data.retention.Retention
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

enum class ThinkingDefault { MINIMAL, LOW, MEDIUM, HIGH }

enum class LockScreenScope { LIMITED, EVERYTHING_REQUIRES_UNLOCK }

/** User settings (PLAN.md "Settings"); keys live in [io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyStore]. */
data class Settings(
    val liveModel: String = "gemini-4-live",
    val voice: String? = null,
    val favouriteVoices: Set<String> = emptySet(),
    /**
     * The language Purple speaks (BCP-47), English by default (user, 2026-12-11): the model always
     * replies in it. "" = reply in the language the user speaks. Changed only under Advanced.
     */
    val language: String = DEFAULT_LANGUAGE,
    val thinkingDefault: ThinkingDefault = ThinkingDefault.MINIMAL,
    /** Seconds of silence before the session ends; null = never. 5–60. */
    val silenceTimeoutSec: Int? = 10,
    val retention: Retention = Retention.Default,
    val confirmations: Boolean = true,
    val lockScreenScope: LockScreenScope = LockScreenScope.LIMITED,
    /** get_location (and weather for "here") while the phone is locked; off = needs unlock. */
    val locationOnLockScreen: Boolean = false,
    /** Screen sharing through Android's screen-share prompt (MediaProjection) even when phone control could capture without it. */
    val screenShareWithPrompt: Boolean = false,
    /** Soft monthly cap in USD across Gemini + Exa; null = off. */
    val monthlyCapUsd: Double? = null,
    val customInstructions: String = "",
    /** Edited main system prompt (Settings → Advanced); null = the built-in one. */
    val systemPrompt: String? = null,
    val disabledTools: Set<String> = emptySet(),
    val earcons: Boolean = true,
    val proactiveVideoDefault: Boolean = false,
    val onboardingDone: Boolean = false,
    /** Sub-agent endpoint for delegate_task (PLAN.md "Sub-agent"); null api = off. Key in the key store. */
    val agentApi: String? = null,
    /** "" = the API's own base URL. */
    val agentBaseUrl: String = "",
    val agentModel: String = "",
) {
    companion object {
        const val DEFAULT_LANGUAGE = "en-US"
    }

    init {
        silenceTimeoutSec?.let { require(it in 5..60) { "silence timeout must be 5–60 s or never" } }
        monthlyCapUsd?.let { require(it > 0) { "cap must be positive" } }
    }
}

class SettingsRepository(private val store: DataStore<Preferences>) {
    val settings: Flow<Settings> = store.data.map(::read)

    suspend fun current(): Settings = settings.first()

    suspend fun update(transform: (Settings) -> Settings) {
        store.edit { p -> write(p, transform(read(p))) }
    }

    private object K {
        val model = stringPreferencesKey("live_model")
        val voice = stringPreferencesKey("voice")
        val favVoices = stringSetPreferencesKey("favourite_voices")
        val language = stringPreferencesKey("language")
        val thinking = stringPreferencesKey("thinking_default")
        val silence = intPreferencesKey("silence_timeout_sec") // 0 = never
        val retention = stringPreferencesKey("retention")
        val confirmations = booleanPreferencesKey("confirmations")
        val lockScope = stringPreferencesKey("lock_screen_scope")
        val lockLocation = booleanPreferencesKey("location_on_lock_screen")
        val sharePrompt = booleanPreferencesKey("screen_share_with_prompt")
        val cap = doublePreferencesKey("monthly_cap_usd")
        val custom = stringPreferencesKey("custom_instructions")
        val systemPrompt = stringPreferencesKey("system_prompt")
        val disabledTools = stringSetPreferencesKey("disabled_tools")
        val earcons = booleanPreferencesKey("earcons")
        val proactive = booleanPreferencesKey("proactive_video_default")
        val onboarding = booleanPreferencesKey("onboarding_done")
        val agentApi = stringPreferencesKey("agent_api")
        val agentBaseUrl = stringPreferencesKey("agent_base_url")
        val agentModel = stringPreferencesKey("agent_model")
    }

    private fun read(p: Preferences): Settings {
        val d = Settings()
        return Settings(
            liveModel = p[K.model] ?: d.liveModel,
            voice = p[K.voice],
            favouriteVoices = p[K.favVoices] ?: d.favouriteVoices,
            language = p[K.language] ?: d.language,
            thinkingDefault = p[K.thinking]?.let { v -> ThinkingDefault.entries.firstOrNull { it.name == v } } ?: d.thinkingDefault,
            silenceTimeoutSec = when (val s = p[K.silence]) { null -> d.silenceTimeoutSec; 0 -> null; else -> s.coerceIn(5, 60) },
            retention = p[K.retention]?.let { v -> Retention.entries.firstOrNull { it.name == v } } ?: d.retention,
            confirmations = p[K.confirmations] ?: d.confirmations,
            lockScreenScope = p[K.lockScope]?.let { v -> LockScreenScope.entries.firstOrNull { it.name == v } } ?: d.lockScreenScope,
            locationOnLockScreen = p[K.lockLocation] ?: d.locationOnLockScreen,
            screenShareWithPrompt = p[K.sharePrompt] ?: d.screenShareWithPrompt,
            monthlyCapUsd = p[K.cap]?.takeIf { it > 0 },
            customInstructions = p[K.custom] ?: d.customInstructions,
            systemPrompt = p[K.systemPrompt]?.takeIf { it.isNotBlank() },
            disabledTools = p[K.disabledTools] ?: d.disabledTools,
            earcons = p[K.earcons] ?: d.earcons,
            proactiveVideoDefault = p[K.proactive] ?: d.proactiveVideoDefault,
            onboardingDone = p[K.onboarding] ?: d.onboardingDone,
            agentApi = p[K.agentApi]?.takeIf { it.isNotBlank() },
            agentBaseUrl = p[K.agentBaseUrl] ?: d.agentBaseUrl,
            agentModel = p[K.agentModel] ?: d.agentModel,
        )
    }

    private fun write(p: MutablePreferences, s: Settings) {
        p[K.model] = s.liveModel
        s.voice?.let { p[K.voice] = it } ?: p.remove(K.voice)
        p[K.favVoices] = s.favouriteVoices
        p[K.language] = s.language.trim()
        p[K.thinking] = s.thinkingDefault.name
        p[K.silence] = s.silenceTimeoutSec ?: 0
        p[K.retention] = s.retention.name
        p[K.confirmations] = s.confirmations
        p[K.lockScope] = s.lockScreenScope.name
        p[K.lockLocation] = s.locationOnLockScreen
        p[K.sharePrompt] = s.screenShareWithPrompt
        s.monthlyCapUsd?.let { p[K.cap] = it } ?: p.remove(K.cap)
        p[K.custom] = s.customInstructions
        s.systemPrompt?.takeIf { it.isNotBlank() }?.let { p[K.systemPrompt] = it } ?: p.remove(K.systemPrompt)
        p[K.disabledTools] = s.disabledTools
        p[K.earcons] = s.earcons
        p[K.proactive] = s.proactiveVideoDefault
        p[K.onboarding] = s.onboardingDone
        s.agentApi?.let { p[K.agentApi] = it } ?: p.remove(K.agentApi)
        p[K.agentBaseUrl] = s.agentBaseUrl.trim()
        p[K.agentModel] = s.agentModel.trim()
    }
}
