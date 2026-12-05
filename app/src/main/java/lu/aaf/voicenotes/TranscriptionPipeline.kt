package lu.aaf.voicenotes

import android.content.Context
import android.util.Log
import com.google.android.gms.auth.UserRecoverableAuthException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Single worker that drains recorded segments in order: creates the session Doc, transcribes
 * each WAV, optionally cleans it with Claude, appends it to the Doc, then deletes the WAV.
 * Everything waits on disk, so nothing is lost when the network drops or the app restarts.
 */
class TranscriptionPipeline(
    private val context: Context,
    private val scope: CoroutineScope,
    private val listener: Listener,
) {
    interface Listener {
        fun onStatus(pending: Int, error: String?)
        fun onDocReady(sessionDir: File, url: String)
        fun onText(line: String) {}
    }

    val root = File(context.filesDir, "sessions").apply { mkdirs() }
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    @Volatile var activeSession: File? = null

    fun start() {
        if (job != null) return
        job = scope.launch { loop() }
        kick()
    }

    fun kick() { kick.trySend(Unit) }

    fun newSession(prefs: Prefs): File {
        val now = Date()
        val dir = File(root, SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)).apply { mkdirs() }
        val title = SimpleDateFormat("yyyyMMdd HHmm", Locale.US).format(now) + " " + prefs.docPrefix
        writeMeta(dir, JSONObject().put("title", title).put("account", prefs.accountEmail))
        return dir
    }

    fun pendingCount(): Int = root.listFiles()?.sumOf { d -> d.listFiles { f -> f.name.endsWith(".wav") }?.size ?: 0 } ?: 0

    private suspend fun loop() {
        var backoff = 5_000L
        while (scope.isActive) {
            val error = runCatching { drain() }.exceptionOrNull()
            if (error == null) {
                backoff = 5_000L
                listener.onStatus(pendingCount(), null)
                kick.receive() // wait for new work
                continue
            }
            Log.w(TAG, "pipeline error", error)
            val (msg, wait) = describe(error, backoff)
            listener.onStatus(pendingCount(), msg)
            withTimeoutOrNull(wait) { kick.receive() } // retry on timer, or sooner if kicked (new segment / settings)
            backoff = (backoff * 2).coerceAtMost(60_000L)
        }
    }

    private fun describe(e: Throwable, backoff: Long): Pair<String, Long> = when {
        e is UserRecoverableAuthException -> "Compte Google à reconnecter : ouvre l'app" to 10 * 60_000L
        e is HttpException && e.code == 401 -> "Clé OpenRouter refusée : vérifie les réglages" to 10 * 60_000L
        e is HttpException && e.code == 402 -> "Crédit OpenRouter épuisé" to 10 * 60_000L
        e is HttpException && e.code == 403 -> "Accès Google refusé (403) : vérifie le compte" to 10 * 60_000L
        e is HttpException -> "Erreur ${e.code}, nouvel essai…" to backoff
        e is java.io.IOException -> "Hors ligne, envoi en attente…" to backoff
        else -> "Erreur : ${e.message?.take(80)}" to backoff
    }

    private fun drain() {
        val prefs = Prefs(context)
        val sessions = root.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return
        for (dir in sessions) {
            val wavs = dir.listFiles { f -> f.name.endsWith(".wav") }?.sortedBy { it.name } ?: emptyList()
            if (wavs.isEmpty()) {
                if (dir != activeSession && dir.listFiles { f -> f.name.endsWith(".part") }.isNullOrEmpty()) {
                    // Session finished and fully uploaded: keep only the local transcript backup.
                    File(dir, "transcript.txt").takeIf { it.exists() }
                        ?.renameTo(File(root.parentFile, "transcripts/${dir.name}.txt").apply { parentFile?.mkdirs() })
                    dir.deleteRecursively()
                }
                continue
            }
            val meta = readMeta(dir)
            val account = meta.optString("account").ifEmpty { prefs.accountEmail }
            require(account.isNotEmpty()) { "Aucun compte Google choisi" }
            require(prefs.openRouterKey.isNotEmpty()) { "Clé OpenRouter manquante" }
            val docs = GoogleDocsClient(context, account)
            val ai = OpenRouterClient(prefs.openRouterKey)

            var docId = meta.optString("docId")
            if (docId.isEmpty()) {
                val folder = runCatching { docs.ensureFolder(prefs.folderName, prefs.folderIdCache) }.getOrNull()
                    ?.also { prefs.folderIdCache = it }
                val doc = docs.createSessionDoc(meta.getString("title"), prefs.templateId, folder)
                docId = doc.id
                meta.put("docId", doc.id).put("docUrl", doc.url)
                writeMeta(dir, meta)
                prefs.lastDocUrl = doc.url
                listener.onDocReady(dir, doc.url)
            }

            var previous = meta.optString("lastText")
            for (wav in wavs) {
                listener.onStatus(pendingCount(), null)
                val parts = wav.nameWithoutExtension.split("_") // seg, index, startMs, voicedMs
                val startMs = parts.getOrNull(2)?.toLongOrNull() ?: wav.lastModified()
                val voicedMs = parts.getOrNull(3)?.toLongOrNull() ?: Long.MAX_VALUE
                if (prefs.skipSilence && voicedMs < SegmentRecorder.MIN_VOICED_MS) { wav.delete(); continue }

                var text = ai.transcribe(wav, prefs.sttModel, prefs.language)
                if (isHallucination(text)) text = ""
                if (text.isNotEmpty() && prefs.cleanupEnabled) {
                    text = runCatching { ai.cleanUp(text, previous, prefs.cleanupModel) }.getOrDefault(text)
                }
                if (text.isNotEmpty()) {
                    val ts = SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date(startMs))
                    docs.appendParagraph(docId, ts, text)
                    File(dir, "transcript.txt").appendText("$ts  $text\n")
                    listener.onText("$ts  $text")
                    previous = text
                    meta.put("lastText", text); writeMeta(dir, meta)
                }
                wav.delete()
            }
        }
    }

    private fun isHallucination(t: String): Boolean {
        val s = t.lowercase(Locale.ROOT).trim()
        if (s.isEmpty()) return true
        return HALLUCINATIONS.any { s.contains(it) } && s.length < 120
    }

    private fun readMeta(dir: File): JSONObject =
        runCatching { JSONObject(File(dir, "session.json").readText()) }.getOrDefault(JSONObject())

    private fun writeMeta(dir: File, meta: JSONObject) {
        val tmp = File(dir, "session.json.tmp")
        tmp.writeText(meta.toString())
        tmp.renameTo(File(dir, "session.json"))
    }

    fun docUrlOf(dir: File?): String? = dir?.let { readMeta(it).optString("docUrl").ifEmpty { null } }

    companion object {
        private const val TAG = "Pipeline"
        /** Classic Whisper outputs on silence/noise. */
        private val HALLUCINATIONS = listOf(
            "amara.org", "sous-titres réalisés", "sous-titrage", "merci d'avoir regardé",
            "thank you for watching", "thanks for watching", "abonnez-vous", "ondertiteld door",
            "sous-titres fait par", "please subscribe",
        )
    }
}
