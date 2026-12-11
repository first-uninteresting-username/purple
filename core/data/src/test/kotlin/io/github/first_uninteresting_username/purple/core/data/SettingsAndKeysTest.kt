package io.github.first_uninteresting_username.purple.core.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.core.DataStore
import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyKind
import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyStore
import io.github.first_uninteresting_username.purple.core.data.keys.SecretCipher
import io.github.first_uninteresting_username.purple.core.data.keys.gcmDecrypt
import io.github.first_uninteresting_username.purple.core.data.keys.gcmEncrypt
import io.github.first_uninteresting_username.purple.core.data.retention.Retention
import io.github.first_uninteresting_username.purple.core.data.settings.Settings
import io.github.first_uninteresting_username.purple.core.data.settings.SettingsRepository
import io.github.first_uninteresting_username.purple.core.data.settings.ThinkingDefault
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Software AES-GCM stand-in for the Android Keystore (unavailable on the JVM). */
class SoftwareCipher : SecretCipher {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    var broken = false
    override fun encrypt(plain: ByteArray) = gcmEncrypt(key, plain)
    override fun decrypt(blob: ByteArray): ByteArray { check(!broken) { "key invalidated" }; return gcmDecrypt(key, blob) }
}

class SettingsAndKeysTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun TestScope.store(name: String): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = CoroutineScope(backgroundScope.coroutineContext)) { File(tmp.root, "$name.preferences_pb") }

    @Test fun `settings default and round-trip`() = runTest {
        val repo = SettingsRepository(store("settings"))
        assertThat(repo.current()).isEqualTo(Settings())
        repo.update { it.copy(liveModel = "gemini-3.8-live", silenceTimeoutSec = null, retention = Retention.Days7, monthlyCapUsd = 5.0,
            thinkingDefault = ThinkingDefault.LOW, disabledTools = setOf("research"), voice = "achird", locationOnLockScreen = true, screenShareWithPrompt = true) }
        val s = repo.current()
        assertThat(s.liveModel).isEqualTo("gemini-3.8-live")
        assertThat(s.silenceTimeoutSec).isNull()
        assertThat(s.retention).isEqualTo(Retention.Days7)
        assertThat(s.monthlyCapUsd).isEqualTo(5.0)
        assertThat(s.thinkingDefault).isEqualTo(ThinkingDefault.LOW)
        assertThat(s.disabledTools).containsExactly("research")
        assertThat(s.locationOnLockScreen).isTrue()
        assertThat(s.screenShareWithPrompt).isTrue()
        repo.update { it.copy(monthlyCapUsd = null, voice = null) }
        assertThat(repo.current().monthlyCapUsd).isNull()
        assertThat(repo.current().voice).isNull()
    }

    @Test fun `settings validate ranges`() {
        assertThat(runCatching { Settings(silenceTimeoutSec = 3) }.isFailure).isTrue()
        assertThat(runCatching { Settings(silenceTimeoutSec = 61) }.isFailure).isTrue()
        assertThat(runCatching { Settings(monthlyCapUsd = 0.0) }.isFailure).isTrue()
    }

    @Test fun `api keys are stored encrypted and read back`() = runTest {
        val ds = store("keys")
        val keys = ApiKeyStore(ds, SoftwareCipher())
        assertThat(keys.get(ApiKeyKind.GEMINI)).isNull()
        keys.set(ApiKeyKind.GEMINI, "  AIza-secret-value  ")
        assertThat(keys.get(ApiKeyKind.GEMINI)).isEqualTo("AIza-secret-value")
        assertThat(keys.isSet(ApiKeyKind.GEMINI).first()).isTrue()
        assertThat(keys.isSet(ApiKeyKind.EXA).first()).isFalse()
        // nothing stored in clear text
        assertThat(ds.data.first().asMap().values.joinToString()).doesNotContain("AIza-secret-value")
        keys.clear(ApiKeyKind.GEMINI)
        assertThat(keys.get(ApiKeyKind.GEMINI)).isNull()
    }

    @Test fun `undecryptable key reads as missing`() = runTest {
        val cipher = SoftwareCipher()
        val keys = ApiKeyStore(store("keys2"), cipher)
        keys.set(ApiKeyKind.EXA, "exa-secret")
        cipher.broken = true
        assertThat(keys.get(ApiKeyKind.EXA)).isNull()
        assertThat(keys.isSet(ApiKeyKind.EXA).first()).isFalse()
    }
}
