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
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

class MainActivity : AppCompatActivity() {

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
        prefs = Prefs(this)
        loadFields()

        btn(R.id.btnBubble).setOnClickListener { toggleBubble() }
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
        btn(R.id.btnPermOverlay).text = if (overlay) "✓ Affichage par-dessus les autres apps" else "Autoriser l'affichage par-dessus les autres apps"
        btn(R.id.btnPermBattery).text = if (battery) "✓ Pas de restriction de batterie" else "Ne pas restreindre en arrière-plan (recommandé)"
        findViewById<TextView>(R.id.txtAccount).text = prefs.accountEmail.ifEmpty { "Aucun compte choisi" }
        btn(R.id.btnAccount).text = if (prefs.accountEmail.isEmpty()) "Choisir le compte" else "Changer de compte"
        btn(R.id.btnBubble).text = if (BubbleService.running) "Fermer la bulle" else "Afficher la bulle"
        val missing = buildList {
            if (!mic) add("micro"); if (!overlay) add("affichage par-dessus")
            if (prefs.accountEmail.isEmpty()) add("compte Google"); if (prefs.openRouterKey.isEmpty()) add("clé OpenRouter")
        }
        findViewById<TextView>(R.id.txtStatus).text =
            if (missing.isEmpty()) "Prêt. Touchez la bulle pour Record On / Off, appui long pour ouvrir le Doc."
            else "À compléter : " + missing.joinToString(", ")
    }

    private fun loadFields() {
        edit(R.id.edtKey).setText(prefs.openRouterKey)
        edit(R.id.edtModel).setText(prefs.sttModel)
        edit(R.id.edtLang).setText(prefs.language)
        edit(R.id.edtSeconds).setText(prefs.segmentSeconds.toString())
        edit(R.id.edtCleanupModel).setText(prefs.cleanupModel)
        edit(R.id.edtFolder).setText(prefs.folderName)
        edit(R.id.edtPrefix).setText(prefs.docPrefix)
        edit(R.id.edtTemplate).setText(prefs.templateId)
        sw(R.id.swSmartCut).isChecked = prefs.smartCut
        sw(R.id.swSilence).isChecked = prefs.skipSilence
        sw(R.id.swCleanup).isChecked = prefs.cleanupEnabled
        sw(R.id.swAutoOpen).isChecked = prefs.autoOpenDoc
    }

    private fun saveFields() {
        prefs.openRouterKey = edit(R.id.edtKey).text.toString()
        prefs.sttModel = edit(R.id.edtModel).text.toString()
        prefs.language = edit(R.id.edtLang).text.toString()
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
        BubbleService.send(this, BubbleService.ACTION_KICK) // retry pending uploads with new settings
        refresh()
    }

    // ---------------------------------------------------------------- actions

    private fun toggleBubble() {
        saveFields()
        if (BubbleService.running) {
            BubbleService.send(this, BubbleService.ACTION_CLOSE)
            window.decorView.postDelayed({ refresh() }, 300)
            return
        }
        if (!has(Manifest.permission.RECORD_AUDIO)) { requestMic(); return }
        if (!Settings.canDrawOverlays(this)) {
            toast("Autorise d'abord l'affichage par-dessus les autres apps")
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        BubbleService.start(this)
        window.decorView.postDelayed({ refresh(); moveTaskToBack(true) }, 300)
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
