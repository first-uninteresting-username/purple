package io.github.first_uninteresting_username.purple.core.data.keys

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Secrets in the encrypted store. T3_CREDENTIAL = the paired T3 Code server (origin + bearer, JSON); AGENT = the sub-agent endpoint's key. */
enum class ApiKeyKind(val prefName: String) { GEMINI("gemini_key"), EXA("exa_key"), T3_CREDENTIAL("t3_credential"), AGENT("agent_key") }

/** Encrypts small secrets; the key material never leaves the provider. */
interface SecretCipher {
    /** Returns IV ‖ ciphertext. */
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(blob: ByteArray): ByteArray
}

/** AES-256-GCM with a non-exportable key in the Android Keystore. */
class AndroidKeystoreCipher(private val alias: String = "purple_api_keys") : SecretCipher {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            android.security.keystore.KeyGenParameterSpec.Builder(
                alias,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun encrypt(plain: ByteArray): ByteArray = gcmEncrypt(key(), plain)
    override fun decrypt(blob: ByteArray): ByteArray = gcmDecrypt(key(), blob)
}

internal fun gcmEncrypt(key: SecretKey, plain: ByteArray): ByteArray {
    val c = Cipher.getInstance("AES/GCM/NoPadding")
    c.init(Cipher.ENCRYPT_MODE, key)
    return c.iv + c.doFinal(plain)
}

internal fun gcmDecrypt(key: SecretKey, blob: ByteArray): ByteArray {
    require(blob.size > GCM_IV_BYTES) { "ciphertext too short" }
    val c = Cipher.getInstance("AES/GCM/NoPadding")
    c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, GCM_IV_BYTES))
    return c.doFinal(blob, GCM_IV_BYTES, blob.size - GCM_IV_BYTES)
}

private const val GCM_IV_BYTES = 12

/**
 * BYO API keys, stored only as Keystore-encrypted blobs in a dedicated DataStore (never in settings
 * export). A blob that no longer decrypts (key invalidated, restored backup) reads as "no key".
 */
class ApiKeyStore(private val store: DataStore<Preferences>, private val cipher: SecretCipher) {
    private fun pref(kind: ApiKeyKind) = stringPreferencesKey(kind.prefName)

    suspend fun set(kind: ApiKeyKind, value: String) {
        val blob = Base64.getEncoder().encodeToString(cipher.encrypt(value.trim().toByteArray()))
        store.edit { it[pref(kind)] = blob }
    }

    suspend fun clear(kind: ApiKeyKind) {
        store.edit { it.remove(pref(kind)) }
    }

    suspend fun get(kind: ApiKeyKind): String? = store.data.first()[pref(kind)]?.let(::open)

    /** Named secrets (e.g. one MCP auth header per server), stored like the API keys. */
    suspend fun setNamed(name: String, value: String) {
        val blob = Base64.getEncoder().encodeToString(cipher.encrypt(value.trim().toByteArray()))
        store.edit { it[stringPreferencesKey("named_$name")] = blob }
    }

    suspend fun getNamed(name: String): String? = store.data.first()[stringPreferencesKey("named_$name")]?.let(::open)

    suspend fun clearNamed(name: String) {
        store.edit { it.remove(stringPreferencesKey("named_$name")) }
    }

    fun isSet(kind: ApiKeyKind): Flow<Boolean> = store.data.map { p -> p[pref(kind)]?.let(::open) != null }

    private fun open(blob: String): String? =
        runCatching { String(cipher.decrypt(Base64.getDecoder().decode(blob))) }.getOrNull()
}
