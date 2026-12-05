package com.okey101.assistant.ai

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import com.okey101.assistant.engine.RawTile
import com.okey101.assistant.engine.TileColor
import com.okey101.assistant.vision.PixelImage
import com.okey101.assistant.vision.PixelRect
import com.okey101.assistant.vision.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.ceil

/** Stores connection settings. API keys are encrypted with an Android Keystore key. */
data class AiSettings(
    val baseUrl: String = DEFAULT_BASE,
    val apiKey: String = "",
    val model: String = DEFAULT_MODEL,
    val keyReadFailed: Boolean = false,
) {
    companion object {
        const val DEFAULT_BASE = "https://api.openai.com/v1"
        const val DEFAULT_MODEL = "gpt-6-luna"

        private const val PREFS = "okey_settings"
        private const val PREVIOUS_DEFAULT_MODEL = "gpt-6.1-terra"
        private const val KEY_MODEL_EXPLICIT = "ai_model_explicit"
        private const val LEGACY_KEY = "ai_key"
        private const val ENCRYPTED_KEY = "ai_key_encrypted"

        @Synchronized
        fun load(context: Context): AiSettings {
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val baseUrl = sp.getString("ai_base", DEFAULT_BASE).orEmpty().ifBlank { DEFAULT_BASE }
            val stored = runCatching {
                val encrypted = sp.getString(ENCRYPTED_KEY, null)
                val legacy = sp.getString(LEGACY_KEY, null)
                val value = encrypted?.let(SecureApiKey::decrypt) ?: legacy.orEmpty()
                if (legacy != null) {
                    val edit = sp.edit().remove(LEGACY_KEY)
                    if (encrypted == null && value.isNotBlank()) edit.putString(ENCRYPTED_KEY, SecureApiKey.encrypt(value))
                    check(edit.commit())
                }
                value
            }
            return AiSettings(
                baseUrl = baseUrl,
                apiKey = stored.getOrDefault(""),
                model = resolveSavedModel(
                    baseUrl,
                    sp.getString("ai_model", null),
                    sp.getBoolean(KEY_MODEL_EXPLICIT, false),
                ),
                keyReadFailed = stored.isFailure,
            )
        }

        internal fun resolveSavedModel(baseUrl: String, savedModel: String?, explicitlySaved: Boolean): String {
            val model = savedModel?.takeUnless { it.isBlank() } ?: DEFAULT_MODEL
            // Eski sürüm ayarlar kaydedilirken varsayılan model adını da yazıyordu.
            if (!explicitlySaved && model == PREVIOUS_DEFAULT_MODEL &&
                chatCompletionUrl(baseUrl).equals(chatCompletionUrl(DEFAULT_BASE), ignoreCase = true)
            ) {
                return DEFAULT_MODEL
            }
            return model
        }

        @Synchronized
        fun save(context: Context, s: AiSettings) {
            val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("ai_base", s.baseUrl)
                .putString("ai_model", s.model)
                .putBoolean(KEY_MODEL_EXPLICIT, true)
                .remove(LEGACY_KEY)
            if (s.apiKey.isBlank()) {
                edit.remove(ENCRYPTED_KEY)
                SecureApiKey.clearCache()
            } else {
                edit.putString(ENCRYPTED_KEY, SecureApiKey.encrypt(s.apiKey))
            }
            check(edit.commit()) { "AI ayarları diske yazılamadı." }
        }
    }
}

private fun chatCompletionUrl(baseUrl: String): String {
    var base = baseUrl.trim().trimEnd('/')
    if (!base.startsWith("http://", ignoreCase = true) &&
        !base.startsWith("https://", ignoreCase = true)
    ) {
        base = "https://$base"
    }
    return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
}

/** AI çağrısı başarısız: kullanıcıya gösterilebilir, anlaşılır mesaj taşır. */
class AiException(message: String, val httpCode: Int = 0) : Exception(message)

/** AI strateji çağrısının tüm oyun durumu. */
data class StrategyContext(
    val handTiles: List<String>,
    val okeyTile: String?,
    val opened: Boolean,
    val discardTop: String?,
    val handSize: Int,
    val isMyTurn: Boolean,
    val localMove: String,
    val bestOpeningPoints: Int,
    val canOpen: Boolean,
    val openingPlanText: String?,
    val bestSetsText: String?,
    val potential: Int,
    val drawGain: Int,
    val discardHistory: List<String>,
    /** Ekrandaki ham kutu sayısı; okunamayan taş varsa handSize'dan büyük olabilir. */
    val handBoxCount: Int = 0,
    val readyToDraw: Boolean = false,
    val allowWrap131: Boolean = false,
    val maxJokersInGroup: Int = 1,
)

/**
 * AI katmanı:
 *  1. Taş tanımada ikinci görüş ([describeTiles])
 *  2. Oyun durumundan net hamle ([getStrategicMove])
 *  3. Otomatik kurulumda bölge bulma ([detectRegions])
 *  4. Bağlantı/model testi ([testConnection])
 *
 * Luna ile kısa metin istekleri ek akıl yürütme olmadan gönderilir.
 * Görsel isteklerde düşük akıl yürütme düzeyi kullanılır.
 */
class AiAdvisor(private val settings: AiSettings) {

    data class MoveRecommendation(
        val action: String,
        val reasoning: String,
        val confidence: Float,
    )

    // ------------------------------------------------------------ tile OCR

    suspend fun describeTiles(image: PixelImage): List<RawTile?> = withContext(Dispatchers.IO) {
        if (settings.apiKey.isBlank()) throw AiException("API anahtarı yok")
        val sent = upscaleForVision(image)
        val jpeg = toJpegBase64(sent, quality = 88) ?: throw AiException("Görüntü JPEG'e çevrilemedi")
        val prompt = "Bu görüntü bir okey 101 oyununun el şerididir. Önce üst, ardından varsa alt sırayı soldan sağa oku. " +
            "Her görünen taş kutusu için dizide bir öğe döndür. Okunamayan kutunun yerine null koy ve sırasını koru. " +
            "Renkler: K (kırmızı), S (siyah), M (mavi), Y (sarı). " +
            "Okey taşı için {\"joker\":true}, sahte okey için {\"false_okey\":true}. " +
            "SADECE şu formatta JSON dizisi döndür: [{\"color\":\"K\",\"number\":5},{\"joker\":true}]. " +
            "Başka hiçbir şey yazma."
        val content = chat(visionPayload(prompt, jpeg), withImage = true)
        val text = contentOf(content)
        parseTiles(text)
            ?: throw AiException("AI taş listesini çözümleyemedi: ${preview(text)}")
    }

    // ------------------------------------------------------------- strategy

    suspend fun getStrategicMove(ctx: StrategyContext): MoveRecommendation =
        withContext(Dispatchers.IO) {
            if (settings.apiKey.isBlank()) throw AiException("API anahtarı yok")
            val content = chat(
                JSONObject().put(
                    "messages",
                    JSONArray()
                        .put(
                            JSONObject().put("role", "system").put(
                                "content",
                                "Sen Okey 101 uzmanısın. Hamle önerilerin kısa, net ve kurallara uygun. " +
                                    "SADECE JSON döndür.",
                            )
                        )
                        .put(JSONObject().put("role", "user").put("content", strategyPrompt(ctx))),
                )
            )
            val text = contentOf(content)
            val obj = extractJsonObject(text)
                ?: throw AiException("AI yanıtı JSON değil: ${preview(text)}")
            val action = clean(obj.optString("action")).take(170)
            if (action.isBlank()) throw AiException("AI hamle döndürmedi: ${preview(text)}")
            val reasoning = clean(obj.optString("reasoning")).take(190)
            val confidence = when (val v = obj.opt("confidence")) {
                is Number -> v.toDouble()
                is String -> v.toDoubleOrNull() ?: 0.5
                else -> 0.5
            }.toFloat().coerceIn(0f, 1f)
            MoveRecommendation(action, reasoning, confidence)
        }

    private fun strategyPrompt(c: StrategyContext): String = buildString {
        append("Okey 101 oynuyorsun. Durumu analiz et ve TEK net hamle söyle.\n")
        val wrap = if (c.allowWrap131) "geçerli" else "geçersiz"
        append("101 açılışı en az 101 puan ister. 12-13-1 serisi $wrap. ")
        append("Bir grupta en fazla ${c.maxJokersInGroup} joker olabilir. Elde olmayan taşı önerme.\n\n")
        val boxesInfo = if (c.handBoxCount > 0 && c.handBoxCount != c.handSize) {
            " · ekranda ${c.handBoxCount} kutu"
        } else ""
        append("EL (${c.handSize} taş$boxesInfo): ${c.handTiles.joinToString(" ")}\n")
        if (c.okeyTile != null) append("OKEY (joker): ${c.okeyTile}\n")
        append("AÇILMA: ${if (c.opened) "açıldı" else "henüz açılmadı"}\n")
        if (c.discardTop != null) append("ÇÖP ÜSTÜ: ${c.discardTop}\n")
        if (c.discardHistory.isNotEmpty()) {
            append("SON ÇÖP GEÇMİŞİ: ${c.discardHistory.joinToString(" ")}\n")
        }
        val turnText = when {
            c.isMyTurn -> "SENDE (${c.handSize} taş — elden oyna)"
            c.readyToDraw -> "SENDE (${c.handSize} taş — şimdi taş çek)"
            else -> "RAKİPTE (${c.handSize} taş — sıran gelince çekeceksin)"
        }
        append("SIRA: $turnText\n")
        append("\nYEREL MOTOR: ${c.localMove}\n")
        if (!c.opened) {
            append("YEREL 101: en iyi ${c.bestOpeningPoints}/101")
            append(if (c.canOpen) " · AÇILABİLİR ✓" else " · henüz yetersiz")
            append('\n')
        }
        if (c.openingPlanText != null) append("AÇILIŞ PLANI: ${c.openingPlanText}\n")
        if (c.bestSetsText != null) append("HAZIR PERLER: ${c.bestSetsText}\n")
        append("POTANSİYEL: ${c.potential}")
        if (c.drawGain != 0) append(" · çöp alma kazancı: ${c.drawGain}")
        append("\n\n")
        append("SADECE şu JSON'u döndür: {\"action\":\"...\",\"reasoning\":\"...\",\"confidence\":0.0}\n")
        if (c.isMyTurn) {
            append("action alanı tam olarak \"AT: <taş>\" veya \"101 AÇ\" olmalı.\n")
        } else {
            append("action alanı tam olarak \"YERDEN AL: <taş>\" veya \"DAĞDAN ÇEK\" olmalı.\n")
        }
        append("reasoning: en fazla 1 kısa cümle. Başka metin yazma.")
    }

    // --------------------------------------------------------------- regions

    data class RegionProposal(
        val hand: PixelRect?,
        val indicator: PixelRect?,
        val discard: PixelRect?,
    )

    suspend fun detectRegions(image: PixelImage): RegionProposal = withContext(Dispatchers.IO) {
        if (settings.apiKey.isBlank()) throw AiException("API anahtarı yok")
        // Bölge tespiti için 900px yeterli; koordinatlar normalize edilir.
        val sent = if (image.width > 900) image.scaledTo(900) else image
        val jpeg = toJpegBase64(sent, quality = 86) ?: throw AiException("Görüntü JPEG'e çevrilemedi")
        val prompt = "Bu telefon ekranında bir okey 101 oyunu var. 0-1000 normalize koordinatlarla " +
            "SADECE şu JSON'u döndür:\n" +
            "{\"hand\":{\"x\":0,\"y\":0,\"w\":0,\"h\":0}," +
            "\"indicator\":{\"x\":0,\"y\":0,\"w\":0,\"h\":0}," +
            "\"discard\":{\"x\":0,\"y\":0,\"w\":0,\"h\":0}}\n" +
            "- hand: oyuncunun elindeki yatay taş şeridi (genelde ekranın ALT kısmında)\n" +
            "- indicator: masada açık duran GÖSTERGE taşı (tek taş)\n" +
            "- discard: ÇÖP yığınının EN ÜST taşı (tek taş civarı)\n" +
            "Bulamadığın alanı null yap. Başka hiçbir şey yazma."
        val content = chat(visionPayload(prompt, jpeg), withImage = true)
        val text = contentOf(content)
        val obj = extractJsonObject(text)
            ?: throw AiException("AI bölge yanıtı JSON değil: ${preview(text)}")
        val hand = toPixelRect(obj.optJSONObject("hand"), image)
        val indicator = toPixelRect(obj.optJSONObject("indicator"), image)
            ?.let { padRect(it, image, 0.08) }
        val discard = toPixelRect(obj.optJSONObject("discard"), image)
            ?.let { padRect(it, image, 0.08) }
        if (hand == null && indicator == null && discard == null) {
            throw AiException("AI ekranda bölge bulamadı")
        }
        RegionProposal(hand, indicator, discard)
    }

    private fun toPixelRect(o: JSONObject?, image: PixelImage): PixelRect? {
        if (o == null) return null
        val x = o.optInt("x", -1)
        val y = o.optInt("y", -1)
        val w = o.optInt("w", 0)
        val h = o.optInt("h", 0)
        if (x < 0 || y < 0 || w <= 0 || h <= 0) return null
        fun sx(v: Int): Int = v.coerceIn(0, 1000) * image.width / 1000
        fun sy(v: Int): Int = v.coerceIn(0, 1000) * image.height / 1000
        val left = sx(x)
        val top = sy(y)
        val right = sx(x + w)
        val bottom = sy(y + h)
        if (right - left < 8 || bottom - top < 8) return null
        return PixelRect(left, top, right - left, bottom - top)
    }

    private fun padRect(r: PixelRect, image: PixelImage, frac: Double): PixelRect {
        val px = (r.width * frac).toInt().coerceAtLeast(2)
        val py = (r.height * frac).toInt().coerceAtLeast(2)
        val left = (r.x - px).coerceAtLeast(0)
        val top = (r.y - py).coerceAtLeast(0)
        val right = (r.x + r.width + px).coerceAtMost(image.width)
        val bottom = (r.y + r.height + py).coerceAtMost(image.height)
        return PixelRect(left, top, right - left, bottom - top)
    }

    // ------------------------------------------------------------- test

    /** Ayarları (URL + anahtar + model) gerçek bir istekle doğrular. */
    suspend fun testConnection(): String = withContext(Dispatchers.IO) {
        if (settings.apiKey.isBlank()) throw AiException("API anahtarı boş")
        val content = chat(
            JSONObject().put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", "Kısa cevap ver."))
                    .put(JSONObject().put("role", "user").put("content", "Sadece OK yaz.")),
            )
        )
        val text = contentOf(content).trim()
        if (text.isBlank()) throw AiException("Model yanıt verdi ama içerik boş")
        "Bağlantı OK · ${settings.model} · yanıt: ${text.take(40)}"
    }

    // ------------------------------------------------------------- HTTP

    /**
     * Akıl yürütme parametresini reddeden OpenAI uyumlu sunucularda parametresiz tekrar dener.
     */
    private fun chat(payload: JSONObject, withImage: Boolean = false): String {
        val base = JSONObject(payload.toString())
        val model = settings.model.trim()
        base.put("model", model)
        val effort = when {
            model.equals(AiSettings.DEFAULT_MODEL, ignoreCase = true) && !withImage -> "none"
            supportsReasoningEffort(model) -> "low"
            else -> null
        }
        val efforts = if (effort == null) listOf(null) else listOf(effort, null)
        val url = chatCompletionUrl(settings.baseUrl)
        var last: AiException? = null
        for (attemptEffort in efforts) {
            val p = JSONObject(base.toString())
            if (attemptEffort != null) p.put("reasoning_effort", attemptEffort)
            try {
                return postJson(url, p.toString())
            } catch (e: AiException) {
                if (e.httpCode == 400 && attemptEffort != null) {
                    last = e
                    continue
                }
                throw e
            }
        }
        throw last ?: AiException("AI isteği gönderilemedi")
    }

    private fun postJson(url: String, body: String, attempt: Int = 0): String {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 60_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer ${settings.apiKey}")
                setRequestProperty("User-Agent", "Okey101Assistant/1.1")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val apiMsg = extractApiErrorMessage(text) ?: text.take(240).replace('\n', ' ')
                // 429 / geçici sunucu hatası: tek kısa tekrar
                if ((code == 429 || code in 500..599) && attempt < 1) {
                    Thread.sleep(800L)
                    return postJson(url, body, attempt + 1)
                }
                throw AiException(humanHttpError(code, apiMsg), code)
            }
            if (text.isBlank()) throw AiException("AI boş yanıt döndü")
            text
        } catch (e: AiException) {
            throw e
        } catch (e: Exception) {
            throw AiException("Bağlantı hatası: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun humanHttpError(code: Int, msg: String): String = when (code) {
        400 -> "İstek reddedildi (400): $msg"
        401 -> "API anahtarı geçersiz (401). AI Ayarları'nda anahtarı kontrol et."
        403 -> "Erişim yok (403). Hesabın bu modeli kullanma izni olmayabilir. $msg"
        404 -> "Model veya adres bulunamadı (404). Model adını ve Base URL'i kontrol et. $msg"
        413 -> "İstek çok büyük (413): $msg"
        429 -> "Hız limiti (429). Biraz bekleyip tekrar dene. $msg"
        in 500..599 -> "AI sunucu hatası ($code). Biraz sonra tekrar dene. $msg"
        else -> "AI hatası ($code): $msg"
    }

    private fun supportsReasoningEffort(model: String): Boolean {
        val m = model.trim().lowercase()
        return m.contains("gpt-6") || m.contains("gpt-5") ||
            Regex("(^|/)o[1-9]").containsMatchIn(m)
    }

    // ------------------------------------------------------- content parse

    private fun contentOf(response: String): String {
        val root = try {
            JSONObject(response)
        } catch (_: Exception) {
            throw AiException("AI yanıtı çözümlenemedi: ${preview(response)}")
        }
        root.optJSONObject("error")?.let {
            throw AiException(it.optString("message", "AI hata döndürdü"))
        }
        val choices = root.optJSONArray("choices")
            ?: throw AiException("AI yanıtında choices yok: ${preview(response)}")
        if (choices.length() == 0) throw AiException("AI boş seçenek döndürdü")
        val message = choices.optJSONObject(0)?.optJSONObject("message")
            ?: throw AiException("AI yanıtında message yok")
        val content = when (val v = message.opt("content")) {
            is String -> v
            is JSONArray -> buildString {
                for (i in 0 until v.length()) {
                    val part = v.optJSONObject(i)
                    if (part != null) {
                        if (part.optString("type") == "text") append(part.optString("text"))
                        else append(part.optString("text", ""))
                    } else {
                        append(v.optString(i, ""))
                    }
                }
            }
            else -> null
        }
        if (content.isNullOrBlank()) {
            throw AiException("AI boş içerik döndürdü (model reddetmiş olabilir)")
        }
        return content
    }

    private fun visionPayload(prompt: String, jpegBase64: String): JSONObject = JSONObject().put(
        "messages",
        JSONArray().put(
            JSONObject().put("role", "user").put(
                "content",
                JSONArray()
                    .put(JSONObject().put("type", "text").put("text", prompt))
                    .put(
                        JSONObject().put("type", "image_url").put(
                            "image_url",
                            JSONObject().put("url", "data:image/jpeg;base64,$jpegBase64"),
                        )
                    ),
            )
        ),
    )

    private fun upscaleForVision(image: PixelImage): PixelImage {
        if (image.width >= 1400) return image
        val factor = ceil(1400.0 / image.width).toInt().coerceIn(2, 3)
        val up = image.scaledUp(factor)
        return if (up.width > 2200) up.scaledTo(2200) else up
    }

    private fun toJpegBase64(image: PixelImage, quality: Int): String? {
        return try {
            val bmp: Bitmap = image.toBitmap()
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos)
            bmp.recycle()
            Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    private fun clean(s: String): String =
        s.replace("\r", " ").replace("\n", " ").replace("**", "").trim()

    private fun preview(s: String): String =
        s.replace('\n', ' ').replace('\r', ' ').trim().take(140)

    // --------------------------------------------------------- JSON helpers

    /** Strateji yanıtından dengeli ilk JSON nesnesini çıkarır. */
    internal fun extractJsonObject(text: String): JSONObject? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return try {
                                JSONObject(text.substring(start, i + 1))
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }
            }
        }
        return null
    }

    /** Yanıt metninden ilk [...] JSON dizisini çıkarıp taşlara çevirir. */
    internal fun parseTiles(content: String): List<RawTile?>? {
        val start = content.indexOf('[')
        val end = content.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        return try {
            val arr = JSONArray(content.substring(start, end + 1))
            (0 until arr.length()).map { i ->
                when (val item = arr.opt(i)) {
                    is String -> parseTileText(item)
                    is JSONObject -> parseTileObject(item)
                    else -> null
                }
            }.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseTileObject(tile: JSONObject): RawTile? {
        val joker = tile.optBoolean("joker", false)
        val falseOkey = tile.optBoolean("false_okey", false)
        if (joker && falseOkey) return null
        if (joker) return RawTile.OkeyFace
        if (falseOkey) return RawTile.FalseOkeyFace
        parseTileText(tile.optString("tile", ""))?.let { return it }
        val color = parseColor(tile.optString("color")) ?: return null
        val number = tile.opt("number")?.toString()?.toIntOrNull() ?: return null
        return if (number in 1..13) RawTile.Concrete(color, number) else null
    }

    private fun parseTileText(text: String): RawTile? {
        val t = text.trim().uppercase()
        if (t == "★" || t == "OKEY" || t == "JOKER") return RawTile.OkeyFace
        if (t == "SAHTE" || t == "FALSE") return RawTile.FalseOkeyFace
        val m = Regex("^([KSMY])\\s*-?\\s*(1[0-3]|[1-9])$").find(t) ?: return null
        val color = parseColor(m.groupValues[1]) ?: return null
        val number = m.groupValues[2].toIntOrNull() ?: return null
        return RawTile.Concrete(color, number)
    }

    private fun parseColor(s: String): TileColor? = when (s.trim().uppercase()) {
        "K", "RED", "KIRMIZI", "KIRMIZİ" -> TileColor.RED
        "S", "BLACK", "SIYAH", "SİYAH" -> TileColor.BLACK
        "M", "BLUE", "MAVI", "MAVİ" -> TileColor.BLUE
        "Y", "YELLOW", "SARI" -> TileColor.YELLOW
        else -> null
    }
}

/** HTTP hata gövdesinden `error.message` çıkarır (test edilebilir). */
internal fun extractApiErrorMessage(body: String): String? {
    if (body.isBlank()) return null
    return try {
        val o = JSONObject(body)
        val err = o.optJSONObject("error")
        val msg = err?.optString("message")?.takeIf { it.isNotBlank() }
            ?: o.optString("message").takeIf { it.isNotBlank() }
            ?: o.optString("detail").takeIf { it.isNotBlank() }
        msg?.replace('\n', ' ')?.take(240)
    } catch (_: Exception) {
        null
    }
}
