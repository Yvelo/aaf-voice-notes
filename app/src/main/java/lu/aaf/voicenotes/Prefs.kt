package lu.aaf.voicenotes

import android.content.Context

/** All user-adjustable settings, stored in private SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("voicenotes", Context.MODE_PRIVATE)

    var openRouterKey: String
        get() = sp.getString("openRouterKey", "") ?: ""
        set(v) = sp.edit().putString("openRouterKey", v.trim()).apply()

    var sttModel: String
        get() = sp.getString("sttModel", DEFAULT_STT_MODEL) ?: DEFAULT_STT_MODEL
        set(v) = sp.edit().putString("sttModel", v.trim().ifEmpty { DEFAULT_STT_MODEL }).apply()

    /** ISO-639-1 code, empty = auto-detect. */
    var language: String
        get() = sp.getString("language", "fr") ?: "fr"
        set(v) = sp.edit().putString("language", v.trim().lowercase()).apply()

    var segmentSeconds: Int
        get() = sp.getInt("segmentSeconds", 30)
        set(v) = sp.edit().putInt("segmentSeconds", v.coerceIn(5, 300)).apply()

    /** Cut at the first pause after the target length (up to +8 s) instead of mid-word. */
    var smartCut: Boolean
        get() = sp.getBoolean("smartCut", true)
        set(v) = sp.edit().putBoolean("smartCut", v).apply()

    /** Skip segments that are essentially silent (avoids Whisper "hallucinations"). */
    var skipSilence: Boolean
        get() = sp.getBoolean("skipSilence", true)
        set(v) = sp.edit().putBoolean("skipSilence", v).apply()

    /** Google account (email) chosen on this phone; Docs are created in its Drive. */
    var accountEmail: String
        get() = sp.getString("accountEmail", "") ?: ""
        set(v) = sp.edit().putString("accountEmail", v.trim()).apply()

    /** Google Doc copied for each session; empty or unreadable = blank document. */
    var templateId: String
        get() = sp.getString("templateId", DEFAULT_TEMPLATE_ID) ?: DEFAULT_TEMPLATE_ID
        set(v) = sp.edit().putString("templateId", v.trim()).apply()

    /** Drive folder (by name, at the root of My Drive) where session Docs go; created if missing. */
    var folderName: String
        get() = sp.getString("folderName", "Notes vocales") ?: "Notes vocales"
        set(v) = sp.edit().putString("folderName", v.trim()).apply()

    var folderIdCache: String
        get() = sp.getString("folderIdCache", "") ?: ""
        set(v) = sp.edit().putString("folderIdCache", v).apply()

    var docPrefix: String
        get() = sp.getString("docPrefix", "Notes vocales") ?: "Notes vocales"
        set(v) = sp.edit().putString("docPrefix", v.trim().ifEmpty { "Notes vocales" }).apply()

    // Off by default. New key so a value saved under the old default (on) is not carried over.
    var autoOpenDoc: Boolean
        get() = sp.getBoolean("autoOpenDocOnStart", false)
        set(v) = sp.edit().putBoolean("autoOpenDocOnStart", v).apply()

    var cleanupEnabled: Boolean
        get() = sp.getBoolean("cleanupEnabled", false)
        set(v) = sp.edit().putBoolean("cleanupEnabled", v).apply()

    var cleanupModel: String
        get() = sp.getString("cleanupModel", DEFAULT_CLEANUP_MODEL) ?: DEFAULT_CLEANUP_MODEL
        set(v) = sp.edit().putString("cleanupModel", v.trim().ifEmpty { DEFAULT_CLEANUP_MODEL }).apply()

    /** Keep the screen on while recording (app or bubble visible); recording itself never needs it. */
    var keepScreenOn: Boolean
        get() = sp.getBoolean("keepScreenOn", true)
        set(v) = sp.edit().putBoolean("keepScreenOn", v).apply()

    var showBubble: Boolean
        get() = sp.getBoolean("showBubble", false)
        set(v) = sp.edit().putBoolean("showBubble", v).apply()

    var bubbleX: Int
        get() = sp.getInt("bubbleX", 0)
        set(v) = sp.edit().putInt("bubbleX", v).apply()

    var bubbleY: Int
        get() = sp.getInt("bubbleY", 300)
        set(v) = sp.edit().putInt("bubbleY", v).apply()

    var lastDocUrl: String
        get() = sp.getString("lastDocUrl", "") ?: ""
        set(v) = sp.edit().putString("lastDocUrl", v).apply()

    fun isConfigured(): Boolean =
        openRouterKey.isNotEmpty() && accountEmail.isNotEmpty()

    companion object {
        const val DEFAULT_STT_MODEL = "openai/whisper-large-v3"
        const val DEFAULT_TEMPLATE_ID = "1ZygpzQoRVXMQe35a9_lB-kvKHtELEXDuTRGxCL0QKEk"
        const val DEFAULT_CLEANUP_MODEL = "anthropic/claude-haiku-5.5"
    }
}
