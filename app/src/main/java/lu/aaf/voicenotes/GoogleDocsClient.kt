package lu.aaf.voicenotes

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Talks to Google Drive and Docs on behalf of the account chosen on this phone.
 * Tokens come from Google Play services (GoogleAuthUtil), which refreshes them itself.
 */
class GoogleDocsClient(private val context: Context, private val email: String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()

    private fun token(): String =
        GoogleAuthUtil.getToken(context, Account(email, "com.google"), SCOPE)

    data class Doc(val id: String, val url: String)

    /** Finds (or creates) the session folder at the root of My Drive. Returns null for "root". */
    fun ensureFolder(name: String, cachedId: String): String? {
        if (name.isBlank()) return null
        if (cachedId.isNotEmpty()) {
            val ok = runCatching {
                val f = call("GET", "https://www.googleapis.com/drive/v3/files/$cachedId?fields=id,trashed")
                !f.optBoolean("trashed")
            }.getOrDefault(false)
            if (ok) return cachedId
        }
        val q = "mimeType='application/vnd.google-apps.folder' and name='${name.replace("'", "\\'")}' " +
            "and 'root' in parents and trashed=false"
        val url = "https://www.googleapis.com/drive/v3/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", q).addQueryParameter("fields", "files(id)")
            .build().toString()
        val found = call("GET", url).optJSONArray("files")
        if (found != null && found.length() > 0) return found.getJSONObject(0).getString("id")
        val created = call("POST", "https://www.googleapis.com/drive/v3/files?fields=id",
            JSONObject().put("name", name).put("mimeType", "application/vnd.google-apps.folder"))
        return created.getString("id")
    }

    /** Creates the session Doc: copy of the template if readable, otherwise a blank Doc. */
    fun createSessionDoc(title: String, templateId: String, folderId: String?): Doc {
        val meta = JSONObject().put("name", title)
        if (folderId != null) meta.put("parents", JSONArray().put(folderId))
        var fromTemplate = false
        val created = if (templateId.isNotEmpty()) {
            runCatching {
                call("POST", "https://www.googleapis.com/drive/v3/files/$templateId/copy?fields=id&supportsAllDrives=true", meta)
                    .also { fromTemplate = true }
            }.getOrNull()
        } else null
        val id = (created ?: call("POST", "https://www.googleapis.com/drive/v3/files?fields=id",
            JSONObject(meta.toString()).put("mimeType", "application/vnd.google-apps.document"))).getString("id")

        if (fromTemplate) runCatching { replaceTitlePlaceholder(id, title) }
        // Session heading in the body (Heading 1), followed by an empty Normal paragraph.
        val heading = "Transcription — démarrée à ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.FRANCE).format(java.util.Date())}\n"
        batchUpdate(id, JSONArray()
            .put(JSONObject().put("insertText", JSONObject().put("location", JSONObject().put("index", 1)).put("text", heading)))
            .put(JSONObject().put("updateParagraphStyle", JSONObject()
                .put("range", JSONObject().put("startIndex", 1).put("endIndex", heading.length))
                .put("paragraphStyle", JSONObject().put("namedStyleType", if (fromTemplate) "HEADING_1" else "HEADING_2"))
                .put("fields", "namedStyleType"))))
        if (!fromTemplate) {
            batchUpdate(id, JSONArray().put(JSONObject().put("insertText", JSONObject()
                .put("location", JSONObject().put("index", 1)).put("text", "$title\n"))))
            batchUpdate(id, JSONArray().put(JSONObject().put("updateParagraphStyle", JSONObject()
                .put("range", JSONObject().put("startIndex", 1).put("endIndex", title.length + 1))
                .put("paragraphStyle", JSONObject().put("namedStyleType", "TITLE"))
                .put("fields", "namedStyleType"))))
        }
        return Doc(id, "https://docs.google.com/document/d/$id/edit")
    }

    /** Replaces ___Title___ in the template headers (the AAF template keeps it in the first-page header). */
    private fun replaceTitlePlaceholder(docId: String, title: String) {
        batchUpdate(docId, JSONArray().put(JSONObject().put("replaceAllText", JSONObject()
            .put("containsText", JSONObject().put("text", PLACEHOLDER).put("matchCase", true))
            .put("replaceText", title))))
        // Safety net: replaceAllText may not reach headers; patch them directly if needed.
        val doc = call("GET", "https://docs.googleapis.com/v1/documents/$docId")
        val headers = doc.optJSONObject("headers") ?: return
        val reqs = JSONArray()
        for (hid in headers.keys()) {
            val content = headers.getJSONObject(hid).optJSONArray("content") ?: continue
            for (i in 0 until content.length()) {
                val els = content.getJSONObject(i).optJSONObject("paragraph")?.optJSONArray("elements") ?: continue
                for (j in 0 until els.length()) {
                    val el = els.getJSONObject(j)
                    val txt = el.optJSONObject("textRun")?.optString("content") ?: continue
                    val pos = txt.indexOf(PLACEHOLDER)
                    if (pos < 0) continue
                    val start = el.optInt("startIndex", 0) + pos
                    reqs.put(JSONObject().put("deleteContentRange", JSONObject().put("range", JSONObject()
                        .put("segmentId", hid).put("startIndex", start).put("endIndex", start + PLACEHOLDER.length))))
                    reqs.put(JSONObject().put("insertText", JSONObject()
                        .put("location", JSONObject().put("segmentId", hid).put("index", start)).put("text", title)))
                }
            }
        }
        if (reqs.length() > 0) batchUpdate(docId, reqs)
    }

    /**
     * Appends one paragraph "HH:mm:ss  text" at the end of the body, timestamp in bold.
     * If the user has typed into the last paragraph, a new paragraph is started rather than merged.
     * Uses the document revision as a guard so a concurrent edit on the phone never gets the
     * bold applied to the wrong characters; on conflict it falls back to a plain append.
     */
    fun appendParagraph(docId: String, timestamp: String, text: String) {
        val line = "$timestamp  $text"
        runCatching {
            val doc = call("GET", "https://docs.googleapis.com/v1/documents/$docId?fields=revisionId,body.content(startIndex,endIndex)")
            val content = doc.getJSONObject("body").getJSONArray("content")
            val last = content.getJSONObject(content.length() - 1)
            val end = last.getInt("endIndex")
            val lastIsEmpty = end - last.optInt("startIndex", 0) <= 1
            val prefix = if (lastIsEmpty) "" else "\n"
            val at = end - 1
            val s0 = at + prefix.length
            val reqs = JSONArray()
                .put(JSONObject().put("insertText", JSONObject().put("location", JSONObject().put("index", at)).put("text", prefix + line)))
                .put(JSONObject().put("updateParagraphStyle", JSONObject()
                    .put("range", JSONObject().put("startIndex", s0).put("endIndex", s0 + line.length))
                    .put("paragraphStyle", JSONObject().put("namedStyleType", "NORMAL_TEXT"))
                    .put("fields", "namedStyleType")))
                .put(JSONObject().put("updateTextStyle", JSONObject()
                    .put("range", JSONObject().put("startIndex", s0).put("endIndex", s0 + line.length))
                    .put("textStyle", JSONObject().put("bold", false)).put("fields", "bold")))
                .put(JSONObject().put("updateTextStyle", JSONObject()
                    .put("range", JSONObject().put("startIndex", s0).put("endIndex", s0 + timestamp.length))
                    .put("textStyle", JSONObject().put("bold", true)).put("fields", "bold")))
            batchUpdate(docId, reqs, JSONObject().put("requiredRevisionId", doc.getString("revisionId")))
        }.onFailure { e ->
            if (e is HttpException && e.code != 400) throw e
            if (e !is HttpException && e !is org.json.JSONException) throw e
            batchUpdate(docId, JSONArray().put(JSONObject().put("insertText", JSONObject()
                .put("endOfSegmentLocation", JSONObject()).put("text", "\n" + line))))
        }
    }

    private fun batchUpdate(docId: String, requests: JSONArray, writeControl: JSONObject? = null) {
        val body = JSONObject().put("requests", requests)
        if (writeControl != null) body.put("writeControl", writeControl)
        call("POST", "https://docs.googleapis.com/v1/documents/$docId:batchUpdate", body)
    }

    private fun call(method: String, url: String, body: JSONObject? = null, retried: Boolean = false): JSONObject {
        val tok = token()
        val req = Request.Builder().url(url).header("Authorization", "Bearer $tok")
            .method(method, body?.toString()?.toRequestBody(json) ?: if (method == "POST") "{}".toRequestBody(json) else null)
            .build()
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 401 && !retried) {
                GoogleAuthUtil.clearToken(context, tok)
                return call(method, url, body, true)
            }
            if (!r.isSuccessful) throw HttpException(r.code, text.take(300))
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    companion object {
        const val SCOPE = "oauth2:https://www.googleapis.com/auth/drive"
        private const val PLACEHOLDER = "___Title___"
    }
}
