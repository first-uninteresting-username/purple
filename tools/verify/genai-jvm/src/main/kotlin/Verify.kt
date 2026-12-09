// N2(d): does googleapis/kotlin-genai Live connect / stream / tool-call work on the JVM with
// gemini-4-live? Prints a findings JSON line per check; never prints the key.
import com.google.genai.kotlin.Client
import com.google.genai.kotlin.LiveSession
import com.google.genai.kotlin.types.AudioTranscriptionConfig
import com.google.genai.kotlin.types.Behavior
import com.google.genai.kotlin.types.Blob
import com.google.genai.kotlin.types.Content
import com.google.genai.kotlin.types.ContextWindowCompressionConfig
import com.google.genai.kotlin.types.FunctionDeclaration
import com.google.genai.kotlin.types.FunctionResponse
import com.google.genai.kotlin.types.FunctionResponseScheduling
import com.google.genai.kotlin.types.HttpOptions
import com.google.genai.kotlin.types.LiveClientContextUpdate
import com.google.genai.kotlin.types.LiveConnectConfig
import com.google.genai.kotlin.types.LiveServerMessage
import com.google.genai.kotlin.types.Modality
import com.google.genai.kotlin.types.Part
import com.google.genai.kotlin.types.Schema
import com.google.genai.kotlin.types.SessionResumptionConfig
import com.google.genai.kotlin.types.SlidingWindow
import com.google.genai.kotlin.types.ThinkingConfig
import com.google.genai.kotlin.types.ThinkingLevel
import com.google.genai.kotlin.types.Tool
import com.google.genai.kotlin.types.Type
import java.io.File
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive

val model = System.getenv("PURPLE_LIVE_MODEL") ?: "gemini-4-live"
val apiKey = File(System.getenv("PURPLE_KEYS_DIR") ?: "${System.getProperty("user.home")}/purple-night/keys", "gemini.key").readText().trim()
fun log(s: String) = println(s.replace(apiKey, "<redacted>"))

val battery = FunctionDeclaration(
    name = "get_device_battery",
    description = "Returns the phone's battery level in percent.",
    parameters = Schema(type = Type.OBJECT, properties = mapOf()),
    behavior = Behavior.NON_BLOCKING,
)

fun baseConfig(handle: String? = null, thinking: ThinkingLevel? = null) = LiveConnectConfig(
    responseModalities = listOf(Modality.AUDIO),
    inputAudioTranscription = AudioTranscriptionConfig(),
    outputAudioTranscription = AudioTranscriptionConfig(),
    tools = listOf(Tool(functionDeclarations = listOf(battery))),
    sessionResumption = SessionResumptionConfig(handle = handle),
    contextWindowCompression = ContextWindowCompressionConfig(slidingWindow = SlidingWindow()),
    thinkingConfig = thinking?.let { ThinkingConfig(thinkingLevel = it) },
)

class Turn(val msgs: List<LiveServerMessage>) {
    val out get() = msgs.mapNotNull { it.serverContent?.outputTranscription?.text }.joinToString("")
    val input get() = msgs.mapNotNull { it.serverContent?.inputTranscription?.text }.joinToString("")
    val audioBytes get() = msgs.sumOf { it.data?.size ?: 0 }
    val handles get() = msgs.mapNotNull { m -> m.sessionResumptionUpdate?.takeIf { it.resumable == true }?.newHandle }.filter { it.isNotEmpty() }
}

/** Collects messages until turnComplete (inclusive), answering tool calls on the way. */
suspend fun LiveSession.collectTurn(onTool: suspend (LiveServerMessage) -> Unit = {}): Turn {
    val msgs = mutableListOf<LiveServerMessage>()
    withTimeout(60_000) {
        receive().takeWhile { m ->
            msgs += m
            if (m.toolCall != null) onTool(m)
            m.serverContent?.turnComplete != true
        }.toList()
    }
    return Turn(msgs)
}

fun main() = runBlocking {
    val results = linkedMapOf<String, Any?>()
    Client(apiKey = apiKey, httpOptions = HttpOptions(apiVersion = "v1beta")).use { client ->
        // 1. connect + text turn + NON_BLOCKING tool with scheduling
        val t0 = TimeSource.Monotonic.markNow()
        var handle: String?
        var speech: ByteArray
        client.live.connect(model, baseConfig()).use { s ->
            val setup = withTimeout(20_000) { s.receive().first() }
            results["connect"] = mapOf("setupComplete" to (setup.setupComplete != null), "ms" to t0.elapsedNow().inWholeMilliseconds)
            log("connect: ${results["connect"]}")
            s.sendRealtimeInput(text = "Check my phone battery with your tool and tell me the level.")
            var toolSeen = false
            val turn = s.collectTurn { m ->
                toolSeen = true
                val calls = m.toolCall!!.functionCalls.orEmpty()
                log("toolCall: ${calls.map { it.name to it.id }}")
                s.sendToolResponse(calls.map {
                    FunctionResponse(id = it.id, name = it.name, response = mapOf("battery_percent" to JsonPrimitive(73)),
                        scheduling = FunctionResponseScheduling.WHEN_IDLE)
                })
            }
            // NON_BLOCKING: the result may arrive in a second turn.
            val turn2 = if (!turn.out.contains("73")) s.collectTurn() else Turn(emptyList())
            results["toolCall"] = mapOf("called" to toolSeen, "transcript" to (turn.out + " | " + turn2.out),
                "usesResult" to (turn.out + turn2.out).contains("73"), "audioBytes" to turn.audioBytes + turn2.audioBytes,
                "interactionStatus" to (turn.msgs + turn2.msgs).mapNotNull { it.serverContent?.interactionStatus?.value },
                "usageMetadataSeen" to (turn.msgs + turn2.msgs).any { it.usageMetadata != null })
            log("toolCall: ${results["toolCall"]}")

            // 2. contextUpdate (system instruction) via the SDK
            s.sendContextUpdate(LiveClientContextUpdate(systemInstruction = Content(parts = listOf(Part(text = "End every answer with the word 'over'.")))))
            s.sendRealtimeInput(text = "Please say: what is two plus two?")
            val t3 = s.collectTurn()
            results["contextUpdate"] = mapOf("transcript" to t3.out, "applied" to t3.out.lowercase().contains("over"))
            log("contextUpdate: ${results["contextUpdate"]}")
            speech = (turn.msgs + turn2.msgs + t3.msgs).mapNotNull { it.data }.fold(ByteArray(0)) { a, b -> a + b }
            handle = (turn.handles + turn2.handles + t3.handles).lastOrNull()
            results["resumptionHandle"] = handle != null
        }

        // 3. audio streaming: feed the model's own 24 kHz speech back, resampled to 16 kHz, in 40 ms chunks
        client.live.connect(model, baseConfig()).use { s ->
            withTimeout(20_000) { s.receive().first() }
            val pcm16k = resample24to16(speech.copyOf(minOf(speech.size, 24000 * 2 * 6)))
            val chunk = 16000 * 2 / 25
            var off = 0
            while (off < pcm16k.size) {
                val end = minOf(off + chunk, pcm16k.size)
                s.sendRealtimeInput(audio = Blob(data = pcm16k.copyOfRange(off, end), mimeType = "audio/pcm;rate=16000"))
                off = end
                kotlinx.coroutines.delay(40)
            }
            // trailing silence so VAD ends the turn
            repeat(40) { s.sendRealtimeInput(audio = Blob(data = ByteArray(chunk), mimeType = "audio/pcm;rate=16000")); kotlinx.coroutines.delay(40) }
            val t = s.collectTurn()
            results["audioIn"] = mapOf("inputTranscription" to t.input, "reply" to t.out, "replyAudioBytes" to t.audioBytes)
            log("audioIn: ${results["audioIn"]}")
        }

        // 4. resume with the handle
        if (handle != null) {
            client.live.connect(model, baseConfig(handle = handle)).use { s ->
                withTimeout(20_000) { s.receive().first() }
                s.sendRealtimeInput(text = "What battery level did your tool report earlier?")
                val t = s.collectTurn()
                results["resume"] = mapOf("transcript" to t.out, "remembers" to t.out.contains("73"))
                log("resume: ${results["resume"]}")
            }
        }

        // 5. thinking LOW session via SDK
        client.live.connect(model, baseConfig(thinking = ThinkingLevel.LOW)).use { s ->
            withTimeout(20_000) { s.receive().first() }
            s.sendRealtimeInput(text = "How many r's are in strawberry? Number only.")
            val t = s.collectTurn()
            results["thinkingLow"] = mapOf("transcript" to t.out,
                "thoughtsTokens" to t.msgs.sumOf { it.usageMetadata?.thoughtsTokenCount ?: 0 },
                "interactionStatus" to t.msgs.mapNotNull { it.serverContent?.interactionStatus?.value })
            log("thinkingLow: ${results["thinkingLow"]}")
        }
    }
    File("../out/d_kotlin_genai.txt").writeText(results.toString())
    log("RESULT $results")
}

/** Linear-interpolation resample of 16-bit LE mono PCM from 24 kHz to 16 kHz. */
fun resample24to16(src: ByteArray): ByteArray {
    val n = src.size / 2
    val outN = n * 2 / 3
    val out = ByteArray(outN * 2)
    fun s(i: Int): Int = (src[2 * i].toInt() and 0xff) or (src[2 * i + 1].toInt() shl 8)
    for (j in 0 until outN) {
        val pos = j * 1.5
        val i = pos.toInt()
        val frac = pos - i
        val v = if (i + 1 < n) (s(i) * (1 - frac) + s(i + 1) * frac).toInt() else s(i)
        out[2 * j] = v.toByte(); out[2 * j + 1] = (v shr 8).toByte()
    }
    return out
}
