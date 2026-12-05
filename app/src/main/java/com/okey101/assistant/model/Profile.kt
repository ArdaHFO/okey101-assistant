package com.okey101.assistant.model

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.okey101.assistant.engine.RuleConfig
import com.okey101.assistant.engine.TileColor
import com.okey101.assistant.vision.PixelImage
import com.okey101.assistant.vision.TemplateLabel
import com.okey101.assistant.vision.TemplateMatcher
import com.okey101.assistant.vision.TileTemplate
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Ekran koordinatlarında bölge (servis yakalama karesiyle aynı uzay). */
data class RegionRect(val x: Int, val y: Int, val w: Int, val h: Int) {
    fun toJson(): JSONObject = JSONObject()
        .put("x", x).put("y", y).put("w", w).put("h", h)

    companion object {
        fun fromJson(o: JSONObject): RegionRect =
            RegionRect(o.getInt("x"), o.getInt("y"), o.getInt("w"), o.getInt("h"))
    }
}

/** Kalibrasyon sihirbazının ürettiği uygulama-agnostik profil. */
data class Profile(
    val name: String,
    val screenW: Int = 0,
    val screenH: Int = 0,
    val handRegion: RegionRect? = null,
    val indicatorRegion: RegionRect? = null,
    val discardRegion: RegionRect? = null,
    val allowWrap131: Boolean = false,
    val maxJokersInGroup: Int = 1,
    val expectedTileWidth: Int? = null,
    /** Şablon PNG dosya adları. */
    val templates: List<String> = emptyList(),
    val turnRegion: RegionRect? = null,
    val turnReference: List<Int> = emptyList(),
) {
    fun ruleConfig(): RuleConfig = RuleConfig(
        allowWrap131 = allowWrap131,
        // Bozuk/eski profilde 4 gelebilir; RuleConfig 0..3 kabul eder → çökmesin.
        maxJokersInGroup = maxJokersInGroup.coerceIn(0, 3),
    )

    companion object {
        fun fromJson(o: JSONObject, templateFiles: List<String>): Profile = Profile(
            name = o.getString("name"),
            screenW = o.optInt("screenW"),
            screenH = o.optInt("screenH"),
            handRegion = o.optJSONObject("hand")?.let { RegionRect.fromJson(it) },
            indicatorRegion = o.optJSONObject("indicator")?.let { RegionRect.fromJson(it) },
            discardRegion = o.optJSONObject("discard")?.let { RegionRect.fromJson(it) },
            allowWrap131 = o.optBoolean("wrap131", false),
            maxJokersInGroup = o.optInt("jokersInGroup", 1),
            expectedTileWidth = if (o.has("tileW")) o.getInt("tileW") else null,
            templates = templateFiles,
            turnRegion = o.optJSONObject("turn")?.let { RegionRect.fromJson(it) },
            turnReference = o.optJSONArray("turnReference")?.takeIf { it.length() == 64 }?.let { colors ->
                List(colors.length()) { colors.getInt(it) }
            }.orEmpty(),
        )
    }
}

/**
 * Profiles use distinct on-disk keys. Older directories remain readable.
 * Aktiv profil + revizyon sayacı SharedPreferences'te.
 */
object ProfileStore {

    private const val PREFS = "okey_settings"
    private const val KEY_ACTIVE = "active_profile"
    private const val KEY_REV = "profile_rev"
    data class Inventory(val profiles: List<Profile>, val unreadable: Int)

    private fun root(context: Context): File = File(context.filesDir, "profiles").apply { mkdirs() }

    private fun profileDir(context: Context, name: String): File = File(root(context), ProfileFiles.key(name))

    @Synchronized
    fun save(context: Context, profile: Profile): File {
        val dir = profileDir(context, profile.name).apply { mkdirs() }
        val json = JSONObject()
            .put("name", profile.name)
            .put("screenW", profile.screenW)
            .put("screenH", profile.screenH)
        profile.handRegion?.let { json.put("hand", it.toJson()) }
        profile.indicatorRegion?.let { json.put("indicator", it.toJson()) }
        profile.discardRegion?.let { json.put("discard", it.toJson()) }
        profile.turnRegion?.let { json.put("turn", it.toJson()) }
        if (profile.turnReference.isNotEmpty()) json.put("turnReference", JSONArray(profile.turnReference))
        json.put("wrap131", profile.allowWrap131)
        json.put("jokersInGroup", profile.maxJokersInGroup)
        profile.expectedTileWidth?.let { json.put("tileW", it) }
        json.put("templates", JSONArray(profile.templates))
        ProfileFiles.writeAtomically(File(dir, "profile.json")) { it.write(json.toString().toByteArray(Charsets.UTF_8)) }

        // Artık profile ait olmayan şablon dosyalarını temizle (yeniden kayıt artıkları)
        val keep = profile.templates.toHashSet()
        dir.listFiles()?.forEach { f ->
            if (f.name.startsWith("tpl_") && f.name !in keep) {
                runCatching { f.delete() }
            }
        }

        activate(context, profile.name)
        return dir
    }

    /** Saves an explicitly confirmed template for a profile. */
    fun saveTemplate(context: Context, profileName: String, label: TemplateLabel, bitmap: Bitmap): String {
        val dir = profileDir(context, profileName).apply { mkdirs() }
        val fileName = "tpl_confirmed_${System.nanoTime()}_${labelKey(label)}.png"
        ProfileFiles.writeAtomically(File(dir, fileName)) { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        return fileName
    }

    private fun labelKey(label: TemplateLabel): String = when (label) {
        is TemplateLabel.NumberTile -> "${label.color.letter}${label.number}"
        TemplateLabel.JokerFace -> "OKEY"
        TemplateLabel.FalseOkeyFace -> "SAHTE"
    }

    @Synchronized
    fun inventory(context: Context): Inventory {
        val out = LinkedHashMap<String, Profile>()
        var unreadable = 0
        val dirs = root(context).listFiles().orEmpty().filter { it.isDirectory }
        for (dir in dirs) {
            val f = File(dir, "profile.json")
            if (!f.exists()) continue
            try {
                val json = JSONObject(f.readText())
                val templates = ArrayList<String>()
                val arr = json.optJSONArray("templates")
                if (arr != null) for (i in 0 until arr.length()) templates.add(arr.getString(i))
                val profile = Profile.fromJson(json, templates)
                if (dir.name == ProfileFiles.key(profile.name) || profile.name !in out) out[profile.name] = profile
            } catch (_: Exception) {
                unreadable++
            }
        }
        return Inventory(out.values.sortedBy { it.name }, unreadable)
    }

    fun loadAll(context: Context): List<Profile> = inventory(context).profiles

    @Synchronized
    fun activeProfile(context: Context): Profile? {
        val name = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ACTIVE, null) ?: return null
        return loadAll(context).firstOrNull { it.name == name }
    }

    @Synchronized
    fun setActive(context: Context, name: String): Boolean {
        if (loadAll(context).none { it.name == name }) return false
        activate(context, name)
        return true
    }

    private fun activate(context: Context, name: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ACTIVE, name)
            .putInt(KEY_REV, revision(context) + 1)
            .apply()
    }

    fun revision(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_REV, 0)

    /** Profilin şablonlarını yükle (runtime tanıma için). */
    fun loadTemplates(context: Context, profile: Profile): List<TileTemplate> {
        val dir = profileDir(context, profile.name)
        val out = ArrayList<TileTemplate>()
        for (file in profile.templates) {
            if (!ProfileFiles.isConfirmedTemplate(file)) continue
            val label = labelFromFile(file) ?: continue
            val f = File(dir, file)
            if (!f.exists()) continue
            val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: continue
            try {
                runCatching { TemplateMatcher.makeTemplate(label, bmp.toPixelImageCompat()) }.getOrNull()?.let(out::add)
            } finally {
                bmp.recycle()
            }
        }
        return out
    }

    private fun labelFromFile(fileName: String): TemplateLabel? {
        val base = fileName.substringAfterLast('_').removeSuffix(".png")
        return when {
            base == "OKEY" -> TemplateLabel.JokerFace
            base == "SAHTE" -> TemplateLabel.FalseOkeyFace
            base.length >= 2 -> {
                val color = TileColor.values().firstOrNull { it.letter == base[0].toString() }
                val number = base.substring(1).toIntOrNull()
                if (color != null && number != null && number in 1..13) {
                    TemplateLabel.NumberTile(color, number)
                } else null
            }
            else -> null
        }
    }
}

/** Bitmap → PixelImage (AndroidVision'daki toPixelImage ile aynı mantık, model katmanı için yerel kopya). */
private fun Bitmap.toPixelImageCompat(): PixelImage {
    val w = width
    val h = height
    val pixels = IntArray(w * h)
    getPixels(pixels, 0, w, 0, 0, w, h)
    return PixelImage(w, h, pixels)
}
