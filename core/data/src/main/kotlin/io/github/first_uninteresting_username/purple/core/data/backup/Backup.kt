package io.github.first_uninteresting_username.purple.core.data.backup

import io.github.first_uninteresting_username.purple.core.data.db.ConversationDao
import io.github.first_uninteresting_username.purple.core.data.db.ConversationEntity
import io.github.first_uninteresting_username.purple.core.data.db.MemoryDao
import io.github.first_uninteresting_username.purple.core.data.db.MemoryEntity
import io.github.first_uninteresting_username.purple.core.data.db.SourceEntity
import io.github.first_uninteresting_username.purple.core.data.db.SourceKind
import io.github.first_uninteresting_username.purple.core.data.db.Speaker
import io.github.first_uninteresting_username.purple.core.data.db.ToolCallEntity
import io.github.first_uninteresting_username.purple.core.data.db.ToolCallStatus
import io.github.first_uninteresting_username.purple.core.data.db.TurnEntity
import io.github.first_uninteresting_username.purple.core.data.retention.Retention
import io.github.first_uninteresting_username.purple.core.data.settings.LockScreenScope
import io.github.first_uninteresting_username.purple.core.data.settings.Settings
import io.github.first_uninteresting_username.purple.core.data.settings.SettingsRepository
import io.github.first_uninteresting_username.purple.core.data.settings.ThinkingDefault
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A conversation with everything recorded for it. */
data class ConversationBackup(
    val conversation: ConversationEntity,
    val turns: List<TurnEntity>,
    val sources: List<SourceEntity>,
    val toolCalls: List<ToolCallEntity>,
)

/** What goes into a backup (PLAN.md "Settings": settings + memory + history, never keys). */
data class BackupData(val settings: Settings, val memories: List<MemoryEntity>, val conversations: List<ConversationBackup>)

class BackupException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { WrongPassphrase, NotABackup, NewerVersion }
}

/**
 * The backup file: `PURPLEB1` ‖ salt (16) ‖ PBKDF2 iterations (4, big-endian) ‖ GCM IV (12) ‖
 * AES-256-GCM(gzip(JSON)), the 40-byte header as associated data. Key = PBKDF2-HMAC-SHA256 of the
 * user's passphrase. Thumbnail files are not included.
 */
object BackupCodec {
    private val MAGIC = "PURPLEB1".toByteArray()
    private const val HEADER = 8 + 16 + 4 + 12
    const val FORMAT_VERSION = 1
    const val DEFAULT_ITERATIONS = 600_000

    fun encrypt(data: BackupData, passphrase: CharArray, iterations: Int = DEFAULT_ITERATIONS, random: SecureRandom = SecureRandom()): ByteArray {
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER).put(MAGIC).put(salt).putInt(iterations).put(iv).array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(passphrase, salt, iterations), GCMParameterSpec(128, iv))
        cipher.updateAAD(header)
        return header + cipher.doFinal(gzip(toJson(data).toString().toByteArray()))
    }

    fun decrypt(file: ByteArray, passphrase: CharArray): BackupData {
        if (file.size < HEADER + 16 || !file.copyOfRange(0, 8).contentEquals(MAGIC)) {
            throw BackupException(BackupException.Kind.NotABackup, "This isn't a Purple backup file.")
        }
        val buf = ByteBuffer.wrap(file)
        buf.position(8)
        val salt = ByteArray(16).also { buf.get(it) }
        val iterations = buf.int
        val iv = ByteArray(12).also { buf.get(it) }
        if (iterations !in 1..10_000_000) throw BackupException(BackupException.Kind.NotABackup, "This isn't a Purple backup file.")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(passphrase, salt, iterations), GCMParameterSpec(128, iv))
        cipher.updateAAD(file, 0, HEADER)
        val plain = try {
            cipher.doFinal(file, HEADER, file.size - HEADER)
        } catch (e: AEADBadTagException) {
            throw BackupException(BackupException.Kind.WrongPassphrase, "Wrong passphrase (or the file is damaged).")
        }
        return fromJson(Json.parseToJsonElement(gunzip(plain).decodeToString()).jsonObject)
    }

    private fun key(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, iterations, 256)
        try {
            return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun gzip(b: ByteArray) = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray()
    private fun gunzip(b: ByteArray) = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

    fun toJson(d: BackupData): JsonObject = buildJsonObject {
        put("format", FORMAT_VERSION)
        put("settings", settingsJson(d.settings))
        put("memories", buildJsonArray { d.memories.forEach { m -> add(buildJsonObject { put("text", m.text); put("createdAt", m.createdAt); put("updatedAt", m.updatedAt) }) } })
        put("conversations", buildJsonArray {
            d.conversations.forEach { c ->
                add(buildJsonObject {
                    put("startedAt", c.conversation.startedAt)
                    c.conversation.endedAt?.let { put("endedAt", it) }
                    c.conversation.title?.let { put("title", it) }
                    put("model", c.conversation.model)
                    put("turns", buildJsonArray { c.turns.forEach { t -> add(buildJsonObject { put("speaker", t.speaker.name); put("text", t.text); put("at", t.at) }) } })
                    put("sources", buildJsonArray { c.sources.forEach { s -> add(buildJsonObject { put("url", s.url); s.title?.let { put("title", it) }; put("kind", s.kind.name); put("at", s.at) }) } })
                    put("toolCalls", buildJsonArray {
                        c.toolCalls.forEach { t ->
                            add(buildJsonObject {
                                put("callId", t.callId); put("name", t.name); put("argsJson", t.argsJson)
                                t.resultJson?.let { put("resultJson", it) }
                                put("status", t.status.name); put("startedAt", t.startedAt)
                                t.finishedAt?.let { put("finishedAt", it) }
                            })
                        }
                    })
                })
            }
        })
    }

    fun fromJson(o: JsonObject): BackupData {
        val format = o.int("format") ?: throw BackupException(BackupException.Kind.NotABackup, "This isn't a Purple backup file.")
        if (format > FORMAT_VERSION) throw BackupException(BackupException.Kind.NewerVersion, "This backup is from a newer Purple; update Purple first.")
        return BackupData(
            settings = settingsFrom(o["settings"]?.jsonObject ?: JsonObject(emptyMap())),
            memories = o.arr("memories").map { m ->
                val mo = m.jsonObject
                MemoryEntity(text = mo.str("text")!!, createdAt = mo.long("createdAt") ?: 0, updatedAt = mo.long("updatedAt") ?: 0)
            },
            conversations = o.arr("conversations").map { c ->
                val co = c.jsonObject
                ConversationBackup(
                    conversation = ConversationEntity(
                        startedAt = co.long("startedAt") ?: 0, endedAt = co.long("endedAt"), title = co.str("title"),
                        model = co.str("model") ?: "",
                    ),
                    turns = co.arr("turns").map { t ->
                        val to = t.jsonObject
                        TurnEntity(conversationId = 0, speaker = enumOr(to.str("speaker"), Speaker.USER), text = to.str("text") ?: "", at = to.long("at") ?: 0)
                    },
                    sources = co.arr("sources").map { s ->
                        val so = s.jsonObject
                        SourceEntity(conversationId = 0, url = so.str("url") ?: "", title = so.str("title"), kind = enumOr(so.str("kind"), SourceKind.EXA), at = so.long("at") ?: 0)
                    },
                    toolCalls = co.arr("toolCalls").map { t ->
                        val to = t.jsonObject
                        ToolCallEntity(
                            conversationId = 0, callId = to.str("callId") ?: "", name = to.str("name") ?: "", argsJson = to.str("argsJson") ?: "{}",
                            resultJson = to.str("resultJson"), status = enumOr(to.str("status"), ToolCallStatus.OK),
                            startedAt = to.long("startedAt") ?: 0, finishedAt = to.long("finishedAt"),
                        )
                    },
                )
            },
        )
    }

    private fun settingsJson(s: Settings) = buildJsonObject {
        put("liveModel", s.liveModel)
        s.voice?.let { put("voice", it) }
        put("favouriteVoices", JsonArray(s.favouriteVoices.map(::JsonPrimitive)))
        put("language", s.language)
        put("thinkingDefault", s.thinkingDefault.name)
        put("silenceTimeoutSec", s.silenceTimeoutSec?.let(::JsonPrimitive) ?: JsonNull)
        put("retention", s.retention.name)
        put("confirmations", s.confirmations)
        put("lockScreenScope", s.lockScreenScope.name)
        put("locationOnLockScreen", s.locationOnLockScreen)
        put("screenShareWithPrompt", s.screenShareWithPrompt)
        put("monthlyCapUsd", s.monthlyCapUsd?.let(::JsonPrimitive) ?: JsonNull)
        put("customInstructions", s.customInstructions)
        s.systemPrompt?.let { put("systemPrompt", it) }
        put("disabledTools", JsonArray(s.disabledTools.map(::JsonPrimitive)))
        put("earcons", s.earcons)
        put("proactiveVideoDefault", s.proactiveVideoDefault)
        // The sub-agent's endpoint, never its key.
        s.agentApi?.let { put("agentApi", it) }
        put("agentBaseUrl", s.agentBaseUrl)
        put("agentModel", s.agentModel)
    }

    private fun settingsFrom(o: JsonObject): Settings {
        val d = Settings()
        return Settings(
            liveModel = o.str("liveModel") ?: d.liveModel,
            voice = o.str("voice"),
            favouriteVoices = o.arr("favouriteVoices").mapNotNull { (it as? JsonPrimitive)?.content }.toSet(),
            // "" (follow the user's language) must survive; a missing value (older exports) = the default.
            language = (o["language"] as? JsonPrimitive)?.content ?: d.language,
            thinkingDefault = enumOr(o.str("thinkingDefault"), d.thinkingDefault),
            silenceTimeoutSec = if (o["silenceTimeoutSec"] is JsonNull) null else o.int("silenceTimeoutSec")?.takeIf { it in 5..60 } ?: d.silenceTimeoutSec,
            retention = enumOr(o.str("retention"), d.retention),
            confirmations = o.bool("confirmations") ?: d.confirmations,
            lockScreenScope = enumOr(o.str("lockScreenScope"), d.lockScreenScope),
            locationOnLockScreen = o.bool("locationOnLockScreen") ?: d.locationOnLockScreen,
            screenShareWithPrompt = o.bool("screenShareWithPrompt") ?: d.screenShareWithPrompt,
            monthlyCapUsd = (o["monthlyCapUsd"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 },
            customInstructions = o.str("customInstructions") ?: "",
            systemPrompt = o.str("systemPrompt")?.takeIf { it.isNotBlank() },
            disabledTools = o.arr("disabledTools").mapNotNull { (it as? JsonPrimitive)?.content }.toSet(),
            earcons = o.bool("earcons") ?: d.earcons,
            proactiveVideoDefault = o.bool("proactiveVideoDefault") ?: d.proactiveVideoDefault,
            onboardingDone = true,
            agentApi = o.str("agentApi"),
            agentBaseUrl = o.str("agentBaseUrl") ?: d.agentBaseUrl,
            agentModel = o.str("agentModel") ?: d.agentModel,
        )
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E = enumValues<E>().firstOrNull { it.name == name } ?: fallback
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.arr(k: String): List<JsonElement> = (this[k] as? JsonArray).orEmpty()
}

/** Reads and writes backups against the database and settings. */
class BackupService(
    private val conversations: ConversationDao,
    private val memories: MemoryDao,
    private val settings: SettingsRepository,
) {
    suspend fun collect(): BackupData = BackupData(
        settings = settings.current(),
        memories = memories.all(),
        conversations = conversations.observeAll().first().map { c ->
            ConversationBackup(c, conversations.turns(c.id).map { it.copy(thumbnailPath = null) }, conversations.sources(c.id), conversations.toolCalls(c.id))
        },
    )

    /**
     * Restores [d] next to what is there: settings are replaced, memories added unless the same
     * text exists, conversations added unless one with the same start time and title exists.
     * Returns how many conversations were added.
     */
    suspend fun restore(d: BackupData): Int {
        settings.update { d.settings }
        val known = memories.all().map { it.text.trim().lowercase() }.toMutableSet()
        d.memories.forEach { m -> if (known.add(m.text.trim().lowercase())) memories.insert(m.copy(id = 0)) }
        val existing = conversations.observeAll().first().map { it.startedAt to it.title }.toSet()
        var added = 0
        d.conversations.forEach { c ->
            if ((c.conversation.startedAt to c.conversation.title) in existing) return@forEach
            val id = conversations.insert(c.conversation.copy(id = 0))
            c.turns.forEach { conversations.insertTurn(it.copy(id = 0, conversationId = id)) }
            c.sources.forEach { conversations.insertSource(it.copy(id = 0, conversationId = id)) }
            c.toolCalls.forEach { conversations.insertToolCall(it.copy(id = 0, conversationId = id)) }
            added++
        }
        return added
    }
}
