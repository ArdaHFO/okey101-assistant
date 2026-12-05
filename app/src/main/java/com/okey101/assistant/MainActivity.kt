package com.okey101.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.Spinner
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.okey101.assistant.ai.AiAdvisor
import com.okey101.assistant.ai.AiSettings
import com.okey101.assistant.calibration.CalibrationActivity
import com.okey101.assistant.calibration.CalibrationSession
import com.okey101.assistant.capture.AssistantService
import com.okey101.assistant.model.Profile
import com.okey101.assistant.model.ProfileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class MainActivity : AppCompatActivity() {

    companion object {
        /** Uygulama ekranı görünür mü? (kalibrasyon yakalamada yanlış kare olmasın) */
        @Volatile
        var isForeground: Boolean = false
            private set
    }

    private lateinit var statusView: TextView
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var statusJob: Job? = null
    private var startInFlight = false

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // İzin sonucu ne olursa olsun akışı sürdür (FGS bildirimi gizli kalabilir;
            // kalibrasyon butonu MainActivity'de ayrıca mevcut)
            if (startInFlight) launchProjection()
        }

    private val projectionConsent =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            startInFlight = false
            if (result.resultCode == RESULT_OK && result.data != null) {
                val svc = Intent(this, AssistantService::class.java)
                    .putExtra(AssistantService.EXTRA_RESULT_CODE, result.resultCode)
                    .putExtra(AssistantService.EXTRA_RESULT_DATA, result.data)
                ContextCompat.startForegroundService(this, svc)
            } else {
                Toast.makeText(this, "Ekran izleme onayı verilmedi.", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val root = findViewById<View>(R.id.main_scroll)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        statusView = findViewById(R.id.status)

        findViewById<Button>(R.id.btn_overlay).setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName"),
                )
            )
        }

        findViewById<Button>(R.id.btn_start).setOnClickListener { startAssistant() }

        findViewById<Button>(R.id.btn_stop).setOnClickListener {
            stopService(Intent(this, AssistantService::class.java))
        }

        findViewById<Button>(R.id.btn_ai).setOnClickListener { showAiDialog() }

        findViewById<Button>(R.id.btn_calibrate).setOnClickListener { startCalibrationCapture() }
        findViewById<Button>(R.id.btn_profiles).setOnClickListener { showProfiles() }
    }

    override fun onStart() {
        super.onStart()
        statusJob = uiScope.launch {
            combine(AssistantService.running, CalibrationSession.ready) { running, ready -> running to ready }
                .collect { refreshStatus() }
        }
    }

    override fun onStop() {
        statusJob?.cancel()
        statusJob = null
        super.onStop()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        refreshStatus()
    }

    override fun onPause() {
        isForeground = false
        super.onPause()
    }

    private fun refreshStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        val running = AssistantService.isRunning
        val profile = ProfileStore.activeProfile(this)
        val ai = AiSettings.load(this)
        findViewById<Button>(R.id.btn_start).isEnabled = !running
        findViewById<Button>(R.id.btn_stop).isEnabled = running
        findViewById<Button>(R.id.btn_calibrate).setText(
            if (CalibrationSession.ready.value) R.string.btn_calibration_ready else R.string.btn_calibration,
        )
        val sb = StringBuilder()
        sb.append("Ekranüstü izni: ").append(if (overlayOk) "✓ VERİLDİ" else "✗ EKSİK (üstteki butonla ver)")
            .append('\n')
        sb.append("Ekran izleme: ").append(if (running) "AÇIK" else "KAPALI")
            .append('\n')
        sb.append("AI: ")
            .append(when {
                ai.keyReadFailed -> "KAPALI · Anahtarı AI ayarlarında yeniden gir"
                ai.apiKey.isBlank() -> "KAPALI · Anahtar yok, yerel motor açık"
                else -> "AÇIK · ${ai.model}"
            })
            .append('\n')
        sb.append("Oyun ayarı: ").append(profile?.name ?: "Oyun kurulumu gerekli")
            .append('\n')
        sb.append("Bölgeler: el ").append(if (profile?.handRegion != null) "✓" else "✗")
            .append(" · gösterge ").append(if (profile?.indicatorRegion != null) "✓" else "✗")
            .append(" · yerdeki taş ").append(if (profile?.discardRegion != null) "✓" else "✗")
            .append('\n')
        sb.append("Sıra işareti: ")
            .append(if (profile?.turnReference?.isNotEmpty() == true) "Ayarlı" else "Elle oyun kurulumunda seçilebilir")
        statusView.text = sb.toString()
    }

    private fun startAssistant() {
        if (startInFlight) return
        if (AssistantService.isRunning) {
            Toast.makeText(this, "İzleme zaten çalışıyor. Durdurmak için 'Durdur'a bas.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, R.string.overlay_permission_needed, Toast.LENGTH_LONG).show()
            return
        }
        startInFlight = true
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // Önce bildirim izni (yanıtı gelince ekran onayına geçilir — diyaloglar üst üste binmez)
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        launchProjection()
    }

    private fun launchProjection() {
        if (!startInFlight) startInFlight = true
        runCatching {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projectionConsent.launch(mpm.createScreenCaptureIntent())
        }.onFailure {
            startInFlight = false
            Toast.makeText(this, "Ekran onayı açılamadı — tekrar deneyin.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startCalibrationCapture() {
        if (CalibrationSession.ready.value) {
            startActivity(Intent(this, CalibrationActivity::class.java))
            return
        }
        if (!AssistantService.isRunning) {
            Toast.makeText(this, "Kurulum için önce ekran izlemeyi başlat.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Oyun kurulumu")
            .setMessage(
                "Düğmeye dokunduktan sonra 8 saniye içinde oyuna geç. Sıra sendeyken elin ve oyun işaretleri görünür olsun. " +
                    "Kare hazır olduğunda panelden veya ana ekrandan devam edebilirsin. " +
                    "Otomatik kurulum bölgeleri önerir. Elle kurulumda bölgeleri sen seçersin."
            )
            .setPositiveButton("Otomatik kurulum") { _, _ -> requestSetup(automatic = true) }
            .setNeutralButton("Elle kurulum") { _, _ -> requestSetup(automatic = false) }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun requestSetup(automatic: Boolean) {
        startService(
            Intent(this, AssistantService::class.java)
                .setAction(AssistantService.ACTION_CAPTURE_CALIBRATION)
                .putExtra(AssistantService.EXTRA_COUNTDOWN_SECONDS, 8)
                .putExtra(AssistantService.EXTRA_AUTO_SETUP, automatic),
        )
        Toast.makeText(this, "Kareyi almak için şimdi oyuna geç.", Toast.LENGTH_LONG).show()
    }

    private fun showProfiles() {
        val inventory = ProfileStore.inventory(this)
        val active = ProfileStore.activeProfile(this)
        val description = when {
            inventory.unreadable > 0 -> "${inventory.unreadable} profil okunamadı."
            inventory.profiles.isEmpty() -> "İlk profili oyun kurulumunda oluştur."
            else -> null
        }
        val builder = AlertDialog.Builder(this).setTitle("Oyun profilleri")
            .setNegativeButton("Kapat", null)
        if (inventory.profiles.isEmpty()) {
            builder.setMessage(description)
        } else {
            val names = inventory.profiles.map { it.name }
            builder.setSingleChoiceItems(names.toTypedArray(), names.indexOf(active?.name)) { dialog, index ->
                if (ProfileStore.setActive(this, names[index])) {
                    refreshStatus()
                    dialog.dismiss()
                } else {
                    Toast.makeText(this, "Profil açılamadı.", Toast.LENGTH_SHORT).show()
                }
            }
            if (description != null) {
                val note = TextView(this).apply {
                    text = description
                    setPadding((resources.displayMetrics.density * 24).toInt(), 0, 0, 0)
                }
                builder.setView(note)
            }
        }
        if (active != null) builder.setNeutralButton("Etkin profilin kuralları") { _, _ -> showRules(active) }
        builder.show()
    }

    private fun showRules(profile: Profile) {
        val padding = (resources.displayMetrics.density * 24).toInt()
        val wrap = CheckBox(this).apply {
            text = "12–13–1 serisine izin ver"
            isChecked = profile.allowWrap131
        }
        val jokers = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, (0..3).toList())
            setSelection(profile.maxJokersInGroup.coerceIn(0, 3))
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, 0)
            addView(wrap)
            addView(TextView(this@MainActivity).apply { text = "Bir gruptaki en fazla joker sayısı" })
            addView(jokers)
        }
        AlertDialog.Builder(this)
            .setTitle("${profile.name} oyun kuralları")
            .setView(form)
            .setPositiveButton("Kaydet") { _, _ ->
                runCatching {
                    ProfileStore.save(this, profile.copy(
                        allowWrap131 = wrap.isChecked,
                        maxJokersInGroup = jokers.selectedItemPosition,
                    ))
                }.onSuccess {
                    refreshStatus()
                }.onFailure {
                    Toast.makeText(this, "Oyun kuralları kaydedilemedi.", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun showAiDialog() {
        val pad = (resources.displayMetrics.density * 12).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val current = AiSettings.load(this)

        fun field(hint: String, value: String, password: Boolean = false): EditText = EditText(this).apply {
            this.hint = hint
            setText(value)
            if (password) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSaveEnabled = false
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            }
        }

        val baseEdit = field("Base URL — örn. https://api.openai.com/v1", current.baseUrl)
        val keyEdit = field("API anahtarı (sk-...)", current.apiKey, password = true)
        val modelEdit = field("Model — varsayılan: ${AiSettings.DEFAULT_MODEL}", current.model)

        val info = TextView(this).apply {
            text = "AI şunlar için kullanılır:\n" +
                "• Strateji: panelde büyük hamle + gerekçe\n" +
                "• Taş tanımada ikinci görüş (AI ile doğrula)\n" +
                "• Otomatik kurulumda gösterge/çöp bölgesi\n" +
                "Anahtar cihazda şifreli saklanır. İnternet gerekir."
            textSize = 12f
            setPadding(0, 0, 0, pad)
        }
        val status = TextView(this).apply {
            text = when {
                current.keyReadFailed -> "Kayıtlı anahtar açılamadı. Anahtarı yeniden gir."
                current.apiKey.isBlank() -> "Model: ${current.model} · anahtar yok"
                else -> "Model: ${current.model} · anahtar kayıtlı"
            }
            textSize = 12f
            setPadding(0, pad, 0, pad)
        }
        val testBtn = Button(this).apply {
            text = "Bağlantıyı test et"
            setOnClickListener {
                val candidate = AiSettings(
                    baseUrl = baseEdit.text.toString().trim().ifEmpty { AiSettings.DEFAULT_BASE },
                    apiKey = keyEdit.text.toString().trim(),
                    model = modelEdit.text.toString().trim().ifEmpty { AiSettings.DEFAULT_MODEL },
                )
                if (candidate.apiKey.isBlank()) {
                    status.text = "✗ API anahtarı boş — önce anahtarı gir."
                    return@setOnClickListener
                }
                isEnabled = false
                status.text = "⏳ Bağlantı test ediliyor… (10-30 sn)"
                Thread {
                    val msg = try {
                        "✓ " + runBlocking { AiAdvisor(candidate).testConnection() }
                    } catch (e: Exception) {
                        "✗ ${e.message ?: "bilinmeyen hata"}"
                    }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        status.text = msg
                        isEnabled = true
                    }
                }.start()
            }
        }

        root.addView(info)
        root.addView(baseEdit)
        root.addView(keyEdit)
        root.addView(modelEdit)
        root.addView(testBtn)
        root.addView(status)

        val dialog = AlertDialog.Builder(this)
            .setTitle("AI Ayarları")
            .setMessage("OpenAI uyumlu bir sağlayıcı kullanabilirsin. Kaydetmeden önce 'Bağlantıyı test et' ile anahtar/model/URL'yi doğrula.")
            .setView(root)
            .setPositiveButton("Kaydet", null)
            .setNegativeButton("Vazgeç", null)
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val settings = AiSettings(
                baseUrl = baseEdit.text.toString().trim().ifEmpty { AiSettings.DEFAULT_BASE },
                apiKey = keyEdit.text.toString().trim(),
                model = modelEdit.text.toString().trim().ifEmpty { AiSettings.DEFAULT_MODEL },
            )
            runCatching { AiSettings.save(this, settings) }.onSuccess {
                refreshStatus()
                dialog.dismiss()
            }.onFailure {
                status.text = "AI ayarları güvenli biçimde kaydedilemedi. Tekrar dene."
            }
        }
    }
}
