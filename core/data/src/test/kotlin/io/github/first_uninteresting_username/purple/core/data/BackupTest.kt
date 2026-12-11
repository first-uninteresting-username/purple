package io.github.first_uninteresting_username.purple.core.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.data.backup.BackupCodec
import io.github.first_uninteresting_username.purple.core.data.backup.BackupException
import io.github.first_uninteresting_username.purple.core.data.backup.BackupService
import io.github.first_uninteresting_username.purple.core.data.db.ConversationEntity
import io.github.first_uninteresting_username.purple.core.data.db.MemoryEntity
import io.github.first_uninteresting_username.purple.core.data.db.PurpleDatabase
import io.github.first_uninteresting_username.purple.core.data.db.SourceEntity
import io.github.first_uninteresting_username.purple.core.data.db.SourceKind
import io.github.first_uninteresting_username.purple.core.data.db.Speaker
import io.github.first_uninteresting_username.purple.core.data.db.ToolCallEntity
import io.github.first_uninteresting_username.purple.core.data.db.TurnEntity
import io.github.first_uninteresting_username.purple.core.data.retention.Retention
import io.github.first_uninteresting_username.purple.core.data.settings.SettingsRepository
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: PurpleDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), PurpleDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() = db.close()

    private suspend fun seed() {
        val id = db.conversations().insert(ConversationEntity(startedAt = 1000, title = "Weather", model = "gemini-4-live"))
        db.conversations().insertTurn(TurnEntity(conversationId = id, speaker = Speaker.USER, text = "Weather?", at = 1001, thumbnailPath = "/data/x.jpg"))
        db.conversations().insertTurn(TurnEntity(conversationId = id, speaker = Speaker.MODEL, text = "Sunny.", at = 1002))
        db.conversations().insertSource(SourceEntity(conversationId = id, url = "https://w", title = "W", kind = SourceKind.EXA, at = 1001))
        db.conversations().insertToolCall(ToolCallEntity(conversationId = id, callId = "c", name = "quick_search", argsJson = "{}", startedAt = 1001))
        db.memories().insert(MemoryEntity(text = "Prefers metric units", createdAt = 1, updatedAt = 1))
    }

    @Test fun `round trip through the encrypted file, never with keys or thumbnails`() = runTest {
        seed()
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = CoroutineScope(backgroundScope.coroutineContext)) { File(tmp.root, "s.preferences_pb") })
        settings.update { it.copy(voice = "kore", retention = Retention.Days30, monthlyCapUsd = 5.0, silenceTimeoutSec = null, locationOnLockScreen = true, screenShareWithPrompt = true) }
        val service = BackupService(db.conversations(), db.memories(), settings)
        val file = BackupCodec.encrypt(service.collect(), "correct horse".toCharArray(), iterations = 1000)
        assertThat(String(file.copyOfRange(0, 8))).isEqualTo("PURPLEB1")
        assertThat(String(file)).doesNotContain("Weather?") // encrypted

        val back = BackupCodec.decrypt(file, "correct horse".toCharArray())
        assertThat(back.settings.voice).isEqualTo("kore")
        assertThat(back.settings.retention).isEqualTo(Retention.Days30)
        assertThat(back.settings.monthlyCapUsd).isEqualTo(5.0)
        assertThat(back.settings.silenceTimeoutSec).isNull()
        assertThat(back.settings.locationOnLockScreen).isTrue()
        assertThat(back.settings.screenShareWithPrompt).isTrue()
        assertThat(back.memories.map { it.text }).containsExactly("Prefers metric units")
        val c = back.conversations.single()
        assertThat(c.turns.map { it.text }).containsExactly("Weather?", "Sunny.").inOrder()
        assertThat(c.turns.all { it.thumbnailPath == null }).isTrue()
        assertThat(c.sources.single().url).isEqualTo("https://w")
        assertThat(c.toolCalls.single().name).isEqualTo("quick_search")
    }

    @Test fun `wrong passphrase and foreign files are told apart`() {
        val file = BackupCodec.encrypt(BackupCodec.fromJson(kotlinx.serialization.json.Json.parseToJsonElement("""{"format":1}""").let { it as kotlinx.serialization.json.JsonObject }), "a".toCharArray(), iterations = 1000)
        assertThat(assertThrows(BackupException::class.java) { BackupCodec.decrypt(file, "b".toCharArray()) }.kind).isEqualTo(BackupException.Kind.WrongPassphrase)
        assertThat(assertThrows(BackupException::class.java) { BackupCodec.decrypt("hello".toByteArray(), "a".toCharArray()) }.kind).isEqualTo(BackupException.Kind.NotABackup)
        val tampered = file.clone().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
        assertThat(assertThrows(BackupException::class.java) { BackupCodec.decrypt(tampered, "a".toCharArray()) }.kind).isEqualTo(BackupException.Kind.WrongPassphrase)
    }

    @Test fun `newer format is refused`() {
        val e = assertThrows(BackupException::class.java) {
            BackupCodec.fromJson(kotlinx.serialization.json.Json.parseToJsonElement("""{"format":99}""") as kotlinx.serialization.json.JsonObject)
        }
        assertThat(e.kind).isEqualTo(BackupException.Kind.NewerVersion)
    }

    @Test fun `restore merges without duplicates`() = runTest {
        seed()
        val settings = SettingsRepository(PreferenceDataStoreFactory.create(scope = CoroutineScope(backgroundScope.coroutineContext)) { File(tmp.root, "r.preferences_pb") })
        val service = BackupService(db.conversations(), db.memories(), settings)
        val data = service.collect()
        assertThat(service.restore(data)).isEqualTo(0) // same conversation already there
        assertThat(db.memories().all()).hasSize(1)
        db.conversations().deleteAll()
        assertThat(service.restore(data)).isEqualTo(1)
        val restored = db.conversations().search("sunny*").single()
        assertThat(db.conversations().turns(restored.id).map { it.text }).containsExactly("Weather?", "Sunny.").inOrder()
    }
}
