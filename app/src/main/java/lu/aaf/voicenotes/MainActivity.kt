package lu.aaf.voicenotes

import android.Manifest
import android.accounts.Account
import android.accounts.AccountManager
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

class MainActivity : AppCompatActivity() {

    companion object {
        /** ISO-639-1 code (empty = automatic detection) and label. */
        val LANGUAGES = listOf(
            "fr" to "🇫🇷  Français", "en" to "🇬🇧  English", "nl" to "🇳🇱  Nederlands",
            "de" to "🇩🇪  Deutsch", "es" to "🇪🇸  Español", "it" to "🇮🇹  Italiano",
            "" to "🌐  Détection automatique",
        )
    }

    private lateinit var prefs: Prefs
    private var pendingEmail: String? = null

    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    private val chooseAccount = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val email = res.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (res.resultCode == RESULT_OK && email != null) authorize(email)
    }

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val email = pendingEmail ?: return@registerForActivityResult
        if (res.resultCode == RESULT_OK) authorize(email) else toast("Autorisation Google refusée")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applySystemBarInsets()
        prefs = Prefs(this)
        loadFields()

        btn(R.id.btnRecord).setOnClickListener { toggleRecording() }
        btn(R.id.btnOpenDoc).setOnClickListener { openDoc() }
        btn(R.id.btnBlack).setOnClickListener { startActivity(Intent(this, BlackScreenActivity::class.java)) }
        btn(R.id.btnSettings).setOnClickListener { setSettingsVisible(!settingsVisible()) }
        btn(R.id.btnBubble).setOnClickListener { toggleBubble() }
        setSettingsVisible(!prefs.isConfigured())
        setupLanguage()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { RecState.flow.collect { render(it) } }
        }
        btn(R.id.btnAccount).setOnClickListener { pickAccount() }
        btn(R.id.btnTest).setOnClickListener { saveFields(); testSetup() }
        btn(R.id.btnSave).setOnClickListener { saveFields(); toast("Réglages enregistrés") }
        btn(R.id.btnPermMic).setOnClickListener { requestMic() }
        btn(R.id.btnPermOverlay).setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        btn(R.id.btnPermBattery).setOnClickListener { requestBatteryExemption() }
        findViewById<TextView>(R.id.txtVersion).text =
            "Version ${BuildConfig.VERSION_NAME} · github.com/Yvelo/aaf-voice-notes"
    }

    override fun onResume() { super.onResume(); refresh() }
    override fun onPause() { super.onPause(); saveFields() }

    // ---------------------------------------------------------------- UI state

    private fun refresh() {
        val mic = has(Manifest.permission.RECORD_AUDIO)
        val overlay = Settings.canDrawOverlays(this)
        val battery = (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
        btn(R.id.btnPermMic).text = if (mic) "✓ Micro et notifications autorisés" else "Autoriser le micro et les notifications"
        btn(R.id.btnPermOverlay).text = if (overlay) "✓ Affichage par-dessus les autres apps (bulle)" else "Bulle : autoriser l'affichage par-dessus (optionnel)"
        btn(R.id.btnPermBattery).text = if (battery) "✓ Pas de restriction de batterie" else "Ne pas restreindre en arrière-plan (recommandé)"
        findViewById<TextView>(R.id.txtAccount).text = prefs.accountEmail.ifEmpty { "Aucun compte choisi" }
        btn(R.id.btnAccount).text = if (prefs.accountEmail.isEmpty()) "Choisir le compte" else "Changer de compte"
        btn(R.id.btnBubble).text = if (RecState.flow.value.bubbleShown) "Masquer la bulle" else "Afficher la bulle"
        val missing = buildList {
            if (!mic) add("micro")
            if (prefs.accountEmail.isEmpty()) add("compte Google"); if (prefs.openRouterKey.isEmpty()) add("clé OpenRouter")
        }
        findViewById<TextView>(R.id.txtStatus).text =
            if (missing.isEmpty()) "Écran partagé conseillé : cette app en haut, le Google Doc en bas."
            else "À compléter dans les réglages : " + missing.joinToString(", ")
    }

    private fun loadFields() {
        edit(R.id.edtKey).setText(prefs.openRouterKey)
        edit(R.id.edtModel).setText(prefs.sttModel)
        edit(R.id.edtSeconds).setText(prefs.segmentSeconds.toString())
        edit(R.id.edtCleanupModel).setText(prefs.cleanupModel)
        edit(R.id.edtFolder).setText(prefs.folderName)
        edit(R.id.edtPrefix).setText(prefs.docPrefix)
        edit(R.id.edtTemplate).setText(prefs.templateId)
        sw(R.id.swSmartCut).isChecked = prefs.smartCut
        sw(R.id.swSilence).isChecked = prefs.skipSilence
        sw(R.id.swCleanup).isChecked = prefs.cleanupEnabled
        sw(R.id.swAutoOpen).isChecked = prefs.autoOpenDoc
        sw(R.id.swKeepScreen).isChecked = prefs.keepScreenOn
    }

    private fun saveFields() {
        prefs.openRouterKey = edit(R.id.edtKey).text.toString()
        prefs.sttModel = edit(R.id.edtModel).text.toString()
        prefs.segmentSeconds = edit(R.id.edtSeconds).text.toString().toIntOrNull() ?: 30
        prefs.cleanupModel = edit(R.id.edtCleanupModel).text.toString()
        val folder = edit(R.id.edtFolder).text.toString()
        if (folder.trim() != prefs.folderName) prefs.folderIdCache = ""
        prefs.folderName = folder
        prefs.docPrefix = edit(R.id.edtPrefix).text.toString()
        prefs.templateId = edit(R.id.edtTemplate).text.toString()
        prefs.smartCut = sw(R.id.swSmartCut).isChecked
        prefs.skipSilence = sw(R.id.swSilence).isChecked
        prefs.cleanupEnabled = sw(R.id.swCleanup).isChecked
        prefs.autoOpenDoc = sw(R.id.swAutoOpen).isChecked
        prefs.keepScreenOn = sw(R.id.swKeepScreen).isChecked
        BubbleService.send(this, BubbleService.ACTION_KICK) // retry pending uploads with new settings
        refresh()
    }

    // ---------------------------------------------------------------- actions

    private fun render(st: RecState.State) {
        // While recording, keep the screen on as long as this app is visible (also in split screen).
        if (st.recording && prefs.keepScreenOn) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val rec = btn(R.id.btnRecord)
        rec.text = if (st.recording) "STOP" else "REC"
        rec.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (st.recording) 0xFFD32F2F.toInt() else ContextCompat.getColor(this, R.color.aaf_dark_blue))
        val secs = if (st.recording) (System.currentTimeMillis() - st.startedAt) / 1000 else 0
        findViewById<TextView>(R.id.txtRecState).text =
            if (st.recording) "● Record On  %d:%02d".format(secs / 60, secs % 60) else "Record Off"
        findViewById<android.widget.ProgressBar>(R.id.barLevel).progress = (st.level * 100).toInt()
        val status = findViewById<TextView>(R.id.txtStatus)
        when {
            st.error != null -> status.text = "⚠ " + st.error
            st.pending > 0 -> status.text = "${st.pending} segment(s) en cours de transcription"
            st.recording && st.docUrl == null -> status.text = "Création du Google Doc…"
            st.recording -> status.text = "Transcription vers le Google Doc toutes les ${prefs.segmentSeconds} s environ"
            else -> refresh()
        }
        if (st.lastLines.isNotEmpty()) findViewById<TextView>(R.id.txtLast).text = st.lastLines.joinToString("\n")
        btn(R.id.btnBubble).text = if (st.bubbleShown) "Masquer la bulle" else "Afficher la bulle"
    }

    /**
     * Keeps the content clear of the status bar (time, network), the navigation bar, camera
     * cut-outs and the keyboard. Android 15 draws apps edge-to-edge, so this must be explicit.
     */
    private fun applySystemBarInsets() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        val root = findViewById<android.view.View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    /** Prominent language dropdown; a change applies from the next segment, even mid-recording. */
    private fun setupLanguage() {
        val spn = findViewById<android.widget.Spinner>(R.id.spnLang)
        val adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_spinner_item, LANGUAGES.map { it.second })
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spn.adapter = adapter
        spn.setSelection(LANGUAGES.indexOfFirst { it.first == prefs.language }.coerceAtLeast(0))
        spn.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                (v as? TextView)?.apply { textSize = 18f; setTextColor(ContextCompat.getColor(context, R.color.aaf_dark_blue)) }
                prefs.language = LANGUAGES[pos].first
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
    }

    private fun toggleRecording() {
        saveFields()
        if (!has(Manifest.permission.RECORD_AUDIO)) { requestMic(); return }
        if (!prefs.isConfigured()) { setSettingsVisible(true); toast("Choisis le compte Google et saisis la clé OpenRouter"); return }
        val st = RecState.flow.value
        if (st.recording) BubbleService.send(this, BubbleService.ACTION_STOP)
        else BubbleService.start(this, BubbleService.ACTION_START) // starts the service if needed
    }

    private fun openDoc() {
        val st = RecState.flow.value
        val url = st.docUrl ?: prefs.lastDocUrl.ifEmpty { null }
            ?: prefs.folderIdCache.ifEmpty { null }?.let { "https://drive.google.com/drive/folders/$it" }
        if (url == null) {
            showError("Pas encore de Google Doc", when {
                st.error != null -> "Le Doc n'a pas pu être créé :\n${st.error}\n\nVérifie le compte Google avec « Tester » dans les réglages."
                st.recording -> "Le Doc est en cours de création, réessaie dans quelques secondes."
                prefs.accountEmail.isEmpty() -> "Choisis d'abord ton compte Google dans les réglages, puis touche REC."
                else -> "Le Google Doc est créé au démarrage d'un enregistrement : touche REC."
            })
            return
        }
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))
    }

    private fun settingsVisible() = findViewById<android.view.View>(R.id.settingsGroup).visibility == android.view.View.VISIBLE

    private fun setSettingsVisible(v: Boolean) {
        findViewById<android.view.View>(R.id.settingsGroup).visibility = if (v) android.view.View.VISIBLE else android.view.View.GONE
        btn(R.id.btnSettings).text = if (v) "Réglages ▴" else "Réglages ▾"
    }

    private fun toggleBubble() {
        saveFields()
        if (RecState.flow.value.bubbleShown) { BubbleService.send(this, BubbleService.ACTION_HIDE_BUBBLE); return }
        if (!has(Manifest.permission.RECORD_AUDIO)) { requestMic(); return }
        if (!Settings.canDrawOverlays(this)) {
            showError("Affichage par-dessus les autres apps",
                "Android bloque souvent ce réglage pour les apps installées hors Play Store.\n\n" +
                "Pour le débloquer : Paramètres → Applications → Voice Notes → menu ⋮ en haut à droite → " +
                "« Autoriser les paramètres restreints », puis revenez ici.\n\n" +
                "Sinon, utilisez l'écran partagé : l'app fonctionne très bien sans bulle.")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        BubbleService.start(this, BubbleService.ACTION_SHOW_BUBBLE)
        // Once the bubble is up, send the app to the background (it keeps running, like a Home press)
        // so the bubble floats over whatever app was open before. Short delay: Android requires the
        // microphone service to be started while this screen is still visible.
        window.decorView.postDelayed({ moveTaskToBack(true) }, 400)
    }

    private fun requestMic() {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        micPerm.launch(perms.toTypedArray())
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    private fun pickAccount() {
        val current = prefs.accountEmail.takeIf { it.isNotEmpty() }?.let { Account(it, "com.google") }
        val intent = AccountManager.newChooseAccountIntent(
            current, null, arrayOf("com.google"), null, null, null, null,
        )
        chooseAccount.launch(intent)
    }

    /** Gets a Drive token for the account; shows Google's consent screen the first time. */
    private fun authorize(email: String) {
        pendingEmail = email
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { GoogleAuthUtil.getToken(this@MainActivity, Account(email, "com.google"), GoogleDocsClient.SCOPE) }
            }
            result.onSuccess {
                if (email != prefs.accountEmail) { prefs.folderIdCache = ""; prefs.lastDocUrl = "" }
                prefs.accountEmail = email
                toast("Compte connecté : $email")
                BubbleService.send(this@MainActivity, BubbleService.ACTION_KICK)
                refresh()
            }.onFailure { e ->
                if (e is UserRecoverableAuthException && e.intent != null) consent.launch(e.intent!!)
                else showError("Connexion Google impossible", (e.message ?: e.toString()) +
                    "\n\nVérifie que le client OAuth Android est configuré (voir README).")
            }
        }
    }

    private fun testSetup() {
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                val lines = mutableListOf<String>()
                // OpenRouter key
                lines += runCatching {
                    val req = Request.Builder().url("https://openrouter.ai/api/v1/key")
                        .header("Authorization", "Bearer ${prefs.openRouterKey}").build()
                    OkHttpClient().newCall(req).execute().use { r ->
                        if (r.isSuccessful) "✓ Clé OpenRouter valide" else "✗ Clé OpenRouter : HTTP ${r.code}"
                    }
                }.getOrElse { "✗ OpenRouter injoignable : ${it.message}" }
                // Google account + Drive folder + template
                if (prefs.accountEmail.isEmpty()) lines += "✗ Aucun compte Google choisi"
                else lines += runCatching {
                    val docs = GoogleDocsClient(this@MainActivity, prefs.accountEmail)
                    val folder = docs.ensureFolder(prefs.folderName, prefs.folderIdCache)
                    if (folder != null) prefs.folderIdCache = folder
                    "✓ Google Drive OK (${prefs.accountEmail}), dossier « ${prefs.folderName.ifEmpty { "Mon Drive" }} »"
                }.getOrElse { e ->
                    if (e is UserRecoverableAuthException) "✗ Google : autorisation à renouveler, rechoisis le compte"
                    else "✗ Google Drive : ${e.message}"
                }
                lines.joinToString("\n")
            }
            showError("Test de configuration", report)
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun has(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
    private fun btn(id: Int) = findViewById<Button>(id)
    private fun edit(id: Int) = findViewById<EditText>(id)
    private fun sw(id: Int) = findViewById<MaterialSwitch>(id)
    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
    private fun showError(title: String, msg: String) =
        AlertDialog.Builder(this).setTitle(title).setMessage(msg).setPositiveButton("OK", null).show()
}
