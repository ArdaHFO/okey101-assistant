package com.okey101.assistant.calibration

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.okey101.assistant.ai.AiAdvisor
import com.okey101.assistant.ai.AiSettings
import com.okey101.assistant.engine.RawTile
import com.okey101.assistant.engine.TileColor
import com.okey101.assistant.model.Profile
import com.okey101.assistant.model.ProfileFiles
import com.okey101.assistant.model.ProfileStore
import com.okey101.assistant.model.RegionRect
import com.okey101.assistant.vision.DetectionConfig
import com.okey101.assistant.vision.AndroidTileNumbers
import com.okey101.assistant.vision.HandStripFinder
import com.okey101.assistant.vision.MlKitOcrGateway
import com.okey101.assistant.vision.PixelImage
import com.okey101.assistant.vision.PixelRect
import com.okey101.assistant.vision.TemplateLabel
import com.okey101.assistant.vision.TileClassifier
import com.okey101.assistant.vision.TileDetector
import com.okey101.assistant.vision.TileReading
import com.okey101.assistant.vision.TurnCue
import com.okey101.assistant.vision.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Kalibrasyon sihirbazı — her okey uygulaması için bir kez:
 *  1. El şeridini çerçevele → otomatik taş algılama
 *  2. Yanlış okunanlara dokunup düzelt (düzeltmeler şablon olur)
 *  3. Gösterge ve çöp bölgelerini tek kutuyla işaretle
 *  4. Kaydet → profil aktif olur, servis otomatik yükler
 */
class CalibrationActivity : AppCompatActivity() {

    companion object {
        /** Sihirbaz açıkken servis analizi duraklatır (yanlış ekran okunmasın). */
        @Volatile
        var isOpen: Boolean = false
            private set
    }

    private enum class Step { HAND, VERIFY, INDICATOR, DISCARD, TURN }

    private data class BoxItem(val rect: Rect, var raw: RawTile?, var reading: TileReading?) {
        var reviewed = false
            private set

        fun review(tile: RawTile?) {
            raw = tile
            reviewed = true
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var bitmap: Bitmap
    private lateinit var fullPixels: PixelImage
    private lateinit var calibView: CalibrationView
    private lateinit var instView: TextView
    private lateinit var primaryButton: Button

    private var step = Step.HAND
    private val boxes = ArrayList<BoxItem>()
    private var suggestedRack: HandStripFinder.Rack? = null
    private var handRect: Rect? = null
    private var indicatorRect: Rect? = null
    private var discardRect: Rect? = null
    private var turnRect: Rect? = null
    private var ocr: MlKitOcrGateway? = null
    private var readingJob: Job? = null

    // ------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val draft = CalibrationSession.take()
        if (draft == null) {
            Toast.makeText(
                this,
                "Kurulum karesi hazır değil. Oyun ekranından yeni bir kare al.",
                Toast.LENGTH_LONG,
            ).show()
            finish()
            return
        }
        isOpen = true
        fullPixels = draft.frame
        bitmap = fullPixels.toBitmap()
        suggestedRack = draft.rack
        handRect = suggestedRack?.bounds?.asRect()
        indicatorRect = draft.indicator?.asRect()
        discardRect = draft.discard?.asRect()
        ocr = MlKitOcrGateway()

        buildUi()
        updateStepUi()

        if (handRect == null) scope.launch {
            val found = withContext(Dispatchers.Default) { HandStripFinder.findRack(fullPixels) }
            if (found != null && handRect == null && step == Step.HAND) {
                suggestedRack = found
                handRect = found.bounds.asRect()
                updateStepUi()
            }
        }
    }

    override fun onDestroy() {
        if (::bitmap.isInitialized) isOpen = false
        scope.cancel()
        ocr?.close()
        if (::bitmap.isInitialized) bitmap.recycle()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ ui

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUi() {
        val root = FrameLayout(this)

        calibView = CalibrationView(this)
        root.addView(
            calibView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        instView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(24, 48, 24, 24)
            setBackgroundColor(0x99000000.toInt())
            text = ""
        }
        root.addView(
            instView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP,
            ),
        )

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0xDD10261B.toInt())
            val pad = (resources.displayMetrics.density * 8).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        )
        root.addView(bar, lp)

        val backBtn = Button(this).apply {
            text = "Geri"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { goBack() }
        }
        val aiBtn = Button(this).apply {
            text = "✨ AI"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { runAiRegionDetect() }
        }
        primaryButton = Button(this).apply {
            text = ""
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f)
            setOnClickListener { onPrimary() }
        }
        bar.addView(backBtn)
        bar.addView(aiBtn)
        bar.addView(primaryButton)

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
    }

    private fun updateStepUi() {
        when (step) {
            Step.HAND -> {
                instView.text = if (handRect != null) {
                    "El bölgesi · Yeşil çerçeve elini gösteriyor. Doğruysa 'Taşları Algıla'ya bas.\nYanlışsa parmağınla elinin olduğu yeri yeniden çiz."
                } else {
                    "El bölgesi · Taş çekince dolabilecek boş yerler dahil bütün ıstakayı çerçevele.\nSonra 'Taşları Algıla'ya bas — ya da '✨ AI'ya bas, ben bulayım."
                }
                primaryButton.text = "Taşları Algıla"
            }
            Step.VERIFY -> {
                instView.text = "Taşlar · Etiketi onaylamak veya düzeltmek için taşa dokun. Onayladığın taşlar şablon olarak kaydedilir. Sonra 'İleri → Gösterge'ye bas."
                primaryButton.text = "İleri → Gösterge"
            }
            Step.INDICATOR -> {
                instView.text = "Gösterge · Masanın üstünde açık duran gösterge taşını\ntek taşlık kutuyla çerçevele. Sonra 'İleri → Çöp'e bas."
                primaryButton.text = "İleri → Çöp"
            }
            Step.DISCARD -> {
                instView.text = "Yerdeki taş · Alabileceğin en üst taşı çerçevele. Yerde taş yoksa bu adımı atla."
                primaryButton.text = if (discardRect == null) "Çöpü atla → Sıra" else "Sıraya geç"
            }
            Step.TURN -> {
                instView.text = "Sıra işareti · Karede sıra sendeyse kendi avatarındaki sabit ışığı veya sıra simgesini çerçevele. " +
                    "Sıra rakibe geçince değişen küçük bir alan seç. Karede sıra sende değilse bu adımı atla."
                primaryButton.text = if (turnRect == null) "Atla ve kaydet" else "Profili kaydet"
            }
        }
        calibView.invalidate()
    }

    private fun goBack() {
        step = when (step) {
            Step.HAND -> Step.HAND
            Step.VERIFY -> { readingJob?.cancel(); boxes.clear(); Step.HAND }
            Step.INDICATOR -> Step.VERIFY
            Step.DISCARD -> { discardRect = null; Step.INDICATOR }
            Step.TURN -> { turnRect = null; Step.DISCARD }
        }
        updateStepUi()
    }

    private fun onPrimary() {
        when (step) {
            Step.HAND -> {
                val rect = handRect
                if (rect == null || rect.width() < 40) {
                    Toast.makeText(this, "Önce el bölgesini çerçeveleyin.", Toast.LENGTH_SHORT).show()
                    return
                }
                detectTiles(rect)
            }
            Step.VERIFY -> {
                if (readingJob?.isActive == true) {
                    Toast.makeText(this, "Taşlar hâlâ okunuyor — birkaç saniye bekle.", Toast.LENGTH_SHORT).show()
                    return
                }
                step = Step.INDICATOR
                updateStepUi()
            }
            Step.INDICATOR -> {
                if (indicatorRect == null) {
                    Toast.makeText(this, "Önce gösterge bölgesini çerçeveleyin.", Toast.LENGTH_SHORT).show()
                    return
                }
                step = Step.DISCARD
                updateStepUi()
            }
            Step.DISCARD -> {
                step = Step.TURN
                updateStepUi()
            }
            Step.TURN -> askNameAndSave()
        }
    }

    // ------------------------------------------------------------- detect

    private var aiBusy = false

    /** Alt bölgede taş kümesi arayarak el şeridini otomatik bulur (ücretsiz, kayan bantlı). */
    /** ✨ AI: tam ekranı modele yollar, bölgeleri otomatik doldurur. */
    private fun runAiRegionDetect() {
        if (aiBusy) return
        val settings = AiSettings.load(this)
        if (settings.apiKey.isBlank()) {
            Toast.makeText(this, "AI anahtarı yok — MainActivity > 'AI ayarları'ndan girin.", Toast.LENGTH_LONG).show()
            return
        }
        aiBusy = true
        val prevText = instView.text.toString()
        instView.text = "✨ AI bölgeleri arıyor (birkaç saniye)..."
        scope.launch(Dispatchers.Default) {
            var error: String? = null
            val proposal = try {
                AiAdvisor(settings).detectRegions(fullPixels)
            } catch (e: Exception) {
                error = e.message ?: "bilinmeyen hata"
                null
            }
            runOnUiThread {
                aiBusy = false
                applyAiProposal(proposal, prevText, error)
            }
        }
    }

    private fun applyAiProposal(p: AiAdvisor.RegionProposal?, prevText: String, error: String?) {
        if (p == null || (p.hand == null && p.indicator == null && p.discard == null)) {
            instView.text = prevText
            val msg = error?.let { "AI hatası: $it" } ?: "AI bölge bulamadı — elle çizebilirsin."
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            return
        }
        p.hand?.let { handRect = Rect(it.x, it.y, it.x + it.width, it.y + it.height) }
        p.indicator?.let { indicatorRect = Rect(it.x, it.y, it.x + it.width, it.y + it.height) }
        p.discard?.let { discardRect = Rect(it.x, it.y, it.x + it.width, it.y + it.height) }
        val hand = handRect
        if (hand != null && p.hand != null) {
            detectTiles(hand) // VERIFY adımına geçer + sınıflandırır
            Toast.makeText(this, "AI: el bölgesi bulundu ✓ — etiketleri kontrol edin", Toast.LENGTH_SHORT).show()
        } else {
            instView.text = prevText
            updateStepUi()
            Toast.makeText(this, "AI: el bölgesini bulamadı — elle çizin.", Toast.LENGTH_LONG).show()
        }
        calibView.invalidate()
    }

    private fun detectTiles(handRect: Rect) {
        val suggested = suggestedRack?.takeIf { handRect == it.bounds.asRect() }
        val detected = suggested?.boxes ?: run {
            val crop = fullPixels.crop(PixelRect(handRect.left, handRect.top, handRect.width(), handRect.height()))
            val regular = TileDetector().detect(crop)
            val local = regular.ifEmpty {
                val estimate = (crop.height * 0.62).toInt().coerceAtLeast(8)
                TileDetector(DetectionConfig(expectedTileWidth = estimate)).detect(crop)
            }
            local.map { it.copy(x = it.x + handRect.left, y = it.y + handRect.top) }
        }
        if (detected.isEmpty()) {
            Toast.makeText(this, "Bu bölgede taş algılanamadı — bölgeyi kontrol edip tekrar deneyin.", Toast.LENGTH_LONG).show()
            return
        }
        boxes.clear()
        boxes.addAll(detected.map { BoxItem(it.asRect(), raw = null, reading = null) })
        step = Step.VERIFY
        updateStepUi()
        classifyBoxes()
    }

    private fun classifyBoxes() {
        val gateway = ocr ?: return
        readingJob?.cancel()
        val pending = boxes.toList()
        instView.text = "Taşlar okunuyor. Bir etiketi onaylamak veya düzeltmek için taşa dokun."
        readingJob = scope.launch {
            try {
                val readings = withContext(Dispatchers.Default) {
                    val classifier = TileClassifier(gateway, localNumber = AndroidTileNumbers::read)
                    pending.map { item ->
                        classifier.classify(fullPixels.crop(
                            PixelRect(item.rect.left, item.rect.top, item.rect.width(), item.rect.height()),
                        ))
                    }
                }
                for ((index, item) in pending.withIndex()) {
                    if (item.reviewed) continue
                    item.reading = readings[index]
                    item.raw = readings[index].toRawTile()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message ?: "bilinmeyen hata"
                Toast.makeText(this@CalibrationActivity, "Taş okuma hatası · $msg", Toast.LENGTH_LONG).show()
            }
            if (step == Step.VERIFY) {
                updateStepUi()
            }
        }
    }

    // -------------------------------------------------------------- correct

    /** Taşa dokununca: sayı seç → renk seç (iki aşamalı düzeltme diyalogu). */
    private fun showCorrectionDialog(item: BoxItem) {
        val pad = (resources.displayMetrics.density * 8).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(content) }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Taş kimliği")
            .setView(scroll)
            .apply {
                item.raw?.let { label ->
                    setPositiveButton("Etiketi onayla · $label") { _, _ ->
                        item.review(label)
                        calibView.invalidate()
                    }
                }
            }
            .setNegativeButton("Vazgeç", null)
            .create()

        fun addChoice(text: String, action: () -> Unit) {
            content.addView(Button(this).apply {
                this.text = text
                setOnClickListener {
                    action()
                    dialog.dismiss()
                    calibView.invalidate()
                }
            })
        }

        content.addView(TextView(this).apply { text = "Sayı seçin (1-13):"; setTextColor(Color.WHITE) })
        for (n in 1..13) {
            addChoice("$n") {
                dialog.dismiss()
                showColorOnlyDialog(item, n)
            }
        }
        content.addView(TextView(this).apply { text = "Özel taşlar:"; setTextColor(Color.WHITE) })
        addChoice("★ Okey (joker)") { item.review(RawTile.OkeyFace) }
        addChoice("Sahte okey") { item.review(RawTile.FalseOkeyFace) }
        addChoice("Bu kutuyu sil") { item.review(null) }

        dialog.show()
    }

    /** Sayı seçildikten sonra renk seçim diyalogu. */
    private fun showColorOnlyDialog(item: BoxItem, number: Int) {
        val pad = (resources.displayMetrics.density * 8).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Renk — sayı $number")
            .setView(content)
            .setNegativeButton("Vazgeç", null)
            .create()

        fun add(text: String, action: () -> Unit) {
            content.addView(Button(this).apply {
                this.text = text
                setOnClickListener {
                    action()
                    dialog.dismiss()
                    calibView.invalidate()
                }
            })
        }

        for (color in TileColor.values()) {
            add("${color.label} $number") { item.review(RawTile.Concrete(color, number)) }
        }
        add("★ Okey (joker)") { item.review(RawTile.OkeyFace) }
        add("Sahte okey") { item.review(RawTile.FalseOkeyFace) }
        add("Bu kutuyu sil") { item.review(null) }

        dialog.show()
    }

    // --------------------------------------------------------------- save

    private fun askNameAndSave() {
        val input = EditText(this).apply { hint = "Profil adı (örn. 101 Okey Plus)" }
        val existing = ProfileStore.loadAll(this)
        input.setText("Profil ${existing.size + 1}")
        AlertDialog.Builder(this)
            .setTitle("Profil adı")
            .setView(input)
            .setPositiveButton("Kaydet") { _, _ ->
                val name = input.text.toString().trim().ifEmpty { "Profil 1" }
                val previous = existing.firstOrNull { it.name == name }
                if (previous == null) {
                    saveProfile(name)
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("$name profilini güncelle")
                        .setMessage("Bu adla kayıtlı profil var. Bölgeleri güncellemek için onayla veya yeni adla kaydet.")
                        .setPositiveButton("Güncelle") { _, _ -> saveProfile(name, previous) }
                        .setNegativeButton("Yeni ad") { _, _ -> askNameAndSave() }
                        .show()
                }
            }
            .setNegativeButton("Vazgeç", null)
            .show()
    }

    private fun saveProfile(name: String, previous: Profile? = null) {
        val templateFiles = ArrayList<String>()
        for (item in boxes) {
            if (!item.reviewed) continue
            val raw = item.raw ?: continue
            val label = when (raw) {
                is RawTile.Concrete -> TemplateLabel.NumberTile(raw.color, raw.number)
                RawTile.OkeyFace -> TemplateLabel.JokerFace
                RawTile.FalseOkeyFace -> TemplateLabel.FalseOkeyFace
            }
            val left = item.rect.left.coerceIn(0, bitmap.width - 1)
            val top = item.rect.top.coerceIn(0, bitmap.height - 1)
            val w = item.rect.width().coerceAtMost(bitmap.width - left)
            val h = item.rect.height().coerceAtMost(bitmap.height - top)
            if (w <= 0 || h <= 0) continue
            val crop = Bitmap.createBitmap(bitmap, left, top, w, h)
            // Disk dolu/izin hatası tüm kurulumu düşürmesin; şablonu atla.
            try {
                runCatching { ProfileStore.saveTemplate(this, name, label, crop) }
                    .getOrNull()?.let { templateFiles.add(it) }
            } finally {
                if (crop !== bitmap) crop.recycle()
            }
        }
        val widths = boxes.map { it.rect.width() }
        val medianW = widths.sorted().getOrNull(widths.size / 2)

        val profile = Profile(
            name = name,
            screenW = bitmap.width,
            screenH = bitmap.height,
            handRegion = handRect?.toRegionRect(),
            indicatorRegion = indicatorRect?.toRegionRect(),
            discardRegion = discardRect?.toRegionRect(),
            expectedTileWidth = medianW,
            allowWrap131 = previous?.allowWrap131 ?: false,
            maxJokersInGroup = previous?.maxJokersInGroup ?: 1,
            templates = templateFiles + previous?.templates.orEmpty().filter(ProfileFiles::isConfirmedTemplate),
            turnRegion = turnRect?.toRegionRect(),
            turnReference = turnRect?.let {
                TurnCue.sample(fullPixels.crop(PixelRect(it.left, it.top, it.width(), it.height())))
            }.orEmpty(),
        )
        try {
            ProfileStore.save(this, profile)
        } catch (e: Exception) {
            Toast.makeText(this, "Profil kaydedilemedi: ${e.message ?: "bilinmeyen hata"}", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Kaydedildi ✓ — oyun ayarı aktif: $name (${templateFiles.size} şablon)", Toast.LENGTH_LONG).show()
        finish()
    }

    private fun Rect.toRegionRect(): RegionRect = RegionRect(left, top, width(), height())
    private fun PixelRect.asRect(): Rect = Rect(x, y, right, bottom)

    // ------------------------------------------------------------- view

    private inner class CalibrationView(context: Context) : View(context) {

        private var scaleFactor = 1f
        private var offX = 0f
        private var offY = 0f
        private var dragging = false
        private var dragStart = PointF2(0f, 0f)
        private var dragCurrent = PointF2(0f, 0f)

        private val rectPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f
            color = 0xFFFFD54F.toInt()
        }
        private val fillPaint = Paint().apply { color = 0x33FFD54F }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 34f
            setShadowLayer(5f, 0f, 0f, Color.BLACK)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && bitmap.width > 0) {
                scaleFactor = minOf(w.toFloat() / bitmap.width, h.toFloat() / bitmap.height)
                offX = (w - bitmap.width * scaleFactor) / 2f
                offY = (h - bitmap.height * scaleFactor) / 2f
            }
        }

        fun toBitmapX(viewX: Float): Int = ((viewX - offX) / scaleFactor).toInt().coerceIn(0, bitmap.width - 1)
        fun toBitmapY(viewY: Float): Int = ((viewY - offY) / scaleFactor).toInt().coerceIn(0, bitmap.height - 1)
        fun toViewX(bitmapX: Int): Float = bitmapX * scaleFactor + offX
        fun toViewY(bitmapY: Int): Float = bitmapY * scaleFactor + offY

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // VERIFY adımında kutuya dokunma → düzeltme diyalogu
                    if (step == Step.VERIFY) {
                        val bx = toBitmapX(event.x)
                        val by = toBitmapY(event.y)
                        val hit = boxes.firstOrNull { it.rect.contains(bx, by) }
                        if (hit != null) {
                            showCorrectionDialog(hit)
                            return true
                        }
                    }
                    dragging = true
                    dragStart = PointF2(event.x, event.y)
                    dragCurrent = dragStart
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) {
                        dragCurrent = PointF2(event.x, event.y)
                        invalidate()
                        return true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        dragging = false
                        val r = Rect(
                            minOf(toBitmapX(dragStart.x), toBitmapX(dragCurrent.x)),
                            minOf(toBitmapY(dragStart.y), toBitmapY(dragCurrent.y)),
                            maxOf(toBitmapX(dragStart.x), toBitmapX(dragCurrent.x)),
                            maxOf(toBitmapY(dragStart.y), toBitmapY(dragCurrent.y)),
                        )
                        if (r.width() > 8 && r.height() > 8) {
                            when (step) {
                                Step.HAND -> handRect = r
                                Step.INDICATOR -> indicatorRect = r
                                Step.DISCARD -> {
                                    discardRect = r
                                    updateStepUi()
                                }
                                Step.TURN -> {
                                    turnRect = r
                                    updateStepUi()
                                }
                                Step.VERIFY -> {}
                            }
                        }
                        invalidate()
                        return true
                    }
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawColor(0xFF000000.toInt())
            canvas.save()
            canvas.translate(offX, offY)
            canvas.scale(scaleFactor, scaleFactor)
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            canvas.restore()

            // kalıcı bölgeler
            handRect?.let { drawRegion(canvas, it, 0xFF43A047.toInt()) }
            if (step >= Step.INDICATOR || indicatorRect != null) {
                indicatorRect?.let { drawRegion(canvas, it, 0xFF42A5F5.toInt()) }
            }
            if (discardRect != null) {
                drawRegion(canvas, discardRect!!, 0xFFFFCA28.toInt())
            }

            turnRect?.let { drawRegion(canvas, it, 0xFFE2A3F4.toInt()) }

            // VERIFY kutuları + etiketler
            if (step == Step.VERIFY) {
                for (item in boxes) {
                    val l = toViewX(item.rect.left)
                    val t = toViewY(item.rect.top)
                    val r = toViewX(item.rect.right)
                    val b = toViewY(item.rect.bottom)
                    canvas.drawRect(l, t, r, b, boxPaint)
                    val label = when {
                        item.reviewed && item.raw == null -> "×"
                        item.reviewed -> "✓ ${item.raw}"
                        else -> item.raw?.toString() ?: "?"
                    }
                    textPaint.color = when {
                        item.reviewed -> 0xFFB9F6CA.toInt()
                        item.raw == null -> 0xFFFF8A80.toInt()
                        else -> Color.WHITE
                    }
                    canvas.drawText(label, l + 6f, t + 38f, textPaint)
                }
            }

            // sürüklenen dikdörtgen
            if (dragging) {
                val l = minOf(dragStart.x, dragCurrent.x)
                val t = minOf(dragStart.y, dragCurrent.y)
                val r = maxOf(dragStart.x, dragCurrent.x)
                val b = maxOf(dragStart.y, dragCurrent.y)
                canvas.drawRect(l, t, r, b, fillPaint)
                rectPaint.color = 0xFFFFD54F.toInt()
                canvas.drawRect(l, t, r, b, rectPaint)
            }
        }

        private fun drawRegion(canvas: Canvas, r: Rect, color: Int) {
            rectPaint.color = color
            canvas.drawRect(
                toViewX(r.left), toViewY(r.top), toViewX(r.right), toViewY(r.bottom), rectPaint
            )
        }
    }

    /** Basit nokta (android.graphics.PointF import çakışmasını önlemek için yerel). */
    private data class PointF2(val x: Float, val y: Float)
}
