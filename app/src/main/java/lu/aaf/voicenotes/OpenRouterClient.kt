package lu.aaf.voicenotes

import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class HttpException(val code: Int, message: String) : IOException("HTTP $code: $message") {
    /** 4xx other than 408/429 will not get better by retrying. */
    val permanent get() = code in 400..499 && code != 408 && code != 429
}

/** Speech-to-text and optional Claude clean-up, both through OpenRouter. */
class OpenRouterClient(private val apiKey: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()

    fun transcribe(wav: File, model: String, language: String): String {
        val body = JSONObject()
            .put("model", model)
            .put("input_audio", JSONObject()
                .put("data", Base64.encodeToString(wav.readBytes(), Base64.NO_WRAP))
                .put("format", "wav"))
        if (language.isNotEmpty()) body.put("language", language)
        val res = post("https://openrouter.ai/api/v1/audio/transcriptions", body)
        return res.optString("text", "").trim()
    }

    /** Light clean-up with Claude: punctuation and obvious recognition errors only, no rewriting. */
    fun cleanUp(text: String, previous: String, model: String): String {
        val system = "Tu corriges des transcriptions vocales automatiques, segment par segment. " +
            "Corrige uniquement la ponctuation, les majuscules et les erreurs de reconnaissance évidentes " +
            "(noms propres, termes techniques, biotech, finance). Ne reformule pas, ne résume pas, n'ajoute rien. " +
            "Garde la langue d'origine. Réponds uniquement par le texte corrigé."
        val user = (if (previous.isNotBlank()) "Contexte (segment précédent, ne pas renvoyer) :\n$previous\n\n" else "") +
            "Segment à corriger :\n$text"
        val body = JSONObject()
            .put("model", model)
            .put("temperature", 0)
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", system))
                .put(JSONObject().put("role", "user").put("content", user)))
        val res = post("https://openrouter.ai/api/v1/chat/completions", body)
        val out = res.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "")
        return out?.trim().takeUnless { it.isNullOrEmpty() } ?: text
    }

    private fun post(url: String, body: JSONObject): JSONObject {
        val req = Request.Builder().url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("HTTP-Referer", "https://aaf.lu")
            .header("X-Title", "AAF Voice Notes")
            .post(body.toString().toRequestBody(json))
            .build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw HttpException(r.code, text.take(300))
            return JSONObject(text)
        }
    }
}
