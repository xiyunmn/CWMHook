package com.xiyunmn.cwmhook.config.readerbg

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

enum class ReaderBgType(val key: String) {
    COLOR("color"),
    IMAGE("image"),
    ;

    companion object {
        fun fromKey(key: String?): ReaderBgType = entries.firstOrNull { it.key == key } ?: COLOR
    }
}

enum class ReaderBgScaleMode(val key: String, val label: String) {
    CROP("crop", "等比填满"),
    TILE("tile", "纸纹平铺"),
    ;

    companion object {
        fun fromKey(key: String?): ReaderBgScaleMode = entries.firstOrNull { it.key == key } ?: CROP
    }
}

enum class ReaderBgNightPolicy(val key: String, val label: String) {
    SEPARATE_NIGHT("separate_night", "独立夜间背景"),
    AUTO_PAUSE("auto_pause", "跟随宿主夜间"),
    ALWAYS("always", "日夜共用当前"),
    ;

    companion object {
        fun fromKey(key: String?): ReaderBgNightPolicy = entries.firstOrNull { it.key == key } ?: SEPARATE_NIGHT
    }
}

data class ReaderBgPreset(
    val id: String,
    val name: String,
    val type: ReaderBgType,
    val backgroundColor: Int,
    val textColor: Int,
    val secondaryTextColor: Int,
    val imagePath: String? = null,
    val scaleMode: ReaderBgScaleMode = ReaderBgScaleMode.CROP,
    val overlayColor: Int = 0xFF0E151C.toInt(),
    val overlayAlpha: Int = 115,
    val blurRadius: Int = 0,
    val builtIn: Boolean = false,
    val nightPreset: Boolean = false,
)

data class ReaderBackgroundConfig(
    val enabled: Boolean = false,
    val nightPolicy: ReaderBgNightPolicy = ReaderBgNightPolicy.SEPARATE_NIGHT,
    val dayActiveId: String = BUILT_IN_DAY_PRESETS.first().id,
    val nightActiveId: String = BUILT_IN_NIGHT_PRESETS.first().id,
    val customItems: List<ReaderBgPreset> = emptyList(),
    val version: Int = 0,
) {
    fun allPresets(): List<ReaderBgPreset> = customItems + BUILT_IN_DAY_PRESETS + BUILT_IN_NIGHT_PRESETS

    fun dayPreset(): ReaderBgPreset =
        allPresets().firstOrNull { it.id == dayActiveId } ?: BUILT_IN_DAY_PRESETS.first()

    fun nightPreset(): ReaderBgPreset =
        allPresets().firstOrNull { it.id == nightActiveId } ?: BUILT_IN_NIGHT_PRESETS.first()

    fun activePresetFor(isNight: Boolean): ReaderBgPreset? {
        if (!enabled) return null
        if (!isNight) return dayPreset()
        return when (nightPolicy) {
            ReaderBgNightPolicy.SEPARATE_NIGHT -> nightPreset()
            ReaderBgNightPolicy.AUTO_PAUSE -> null
            ReaderBgNightPolicy.ALWAYS -> dayPreset()
        }
    }

    companion object {
        val BUILT_IN_DAY_PRESETS: List<ReaderBgPreset> = listOf(
            ReaderBgPreset(
                id = "builtin_parchment",
                name = "羊皮宣纸",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFFF4ECD8.toInt(),
                textColor = 0xFF3A2E1F.toInt(),
                secondaryTextColor = 0xFF7C6D58.toInt(),
                builtIn = true,
                nightPreset = false,
            ),
            ReaderBgPreset(
                id = "builtin_bamboo",
                name = "竹青护眼",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFFE3EFE4.toInt(),
                textColor = 0xFF233528.toInt(),
                secondaryTextColor = 0xFF5E7563.toInt(),
                builtIn = true,
                nightPreset = false,
            ),
            ReaderBgPreset(
                id = "builtin_apricot",
                name = "暖杏微光",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFFFBF5EA.toInt(),
                textColor = 0xFF332B23.toInt(),
                secondaryTextColor = 0xFF817568.toInt(),
                builtIn = true,
                nightPreset = false,
            ),
            ReaderBgPreset(
                id = "builtin_mist",
                name = "晨雾冷灰",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFFECEFF3.toInt(),
                textColor = 0xFF262C36.toInt(),
                secondaryTextColor = 0xFF6A7382.toInt(),
                builtIn = true,
                nightPreset = false,
            ),
        )

        val BUILT_IN_NIGHT_PRESETS: List<ReaderBgPreset> = listOf(
            ReaderBgPreset(
                id = "builtin_ink",
                name = "墨玉深蓝",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFF1A212B.toInt(),
                textColor = 0xFFC9D3DF.toInt(),
                secondaryTextColor = 0xFF7D8B9C.toInt(),
                builtIn = true,
                nightPreset = true,
            ),
            ReaderBgPreset(
                id = "builtin_oled",
                name = "静谧纯黑",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFF0F1114.toInt(),
                textColor = 0xFFBDC4CE.toInt(),
                secondaryTextColor = 0xFF6E7784.toInt(),
                builtIn = true,
                nightPreset = true,
            ),
            ReaderBgPreset(
                id = "builtin_charcoal",
                name = "暖炭护眼",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFF211E1B.toInt(),
                textColor = 0xFFCFC6BA.toInt(),
                secondaryTextColor = 0xFF867D72.toInt(),
                builtIn = true,
                nightPreset = true,
            ),
            ReaderBgPreset(
                id = "builtin_pine_night",
                name = "深松墨绿",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFF141F1A.toInt(),
                textColor = 0xFFBED0C5.toInt(),
                secondaryTextColor = 0xFF71877B.toInt(),
                builtIn = true,
                nightPreset = true,
            ),
        )
    }
}

object ReaderBackgroundConfigStore {
    private const val PREF = "cwmhook_reader_bg"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_NIGHT_POLICY = "night_policy"
    private const val KEY_DAY_ACTIVE_ID = "day_active_id"
    private const val KEY_NIGHT_ACTIVE_ID = "night_active_id"
    private const val KEY_LEGACY_ACTIVE_ID = "active_id"
    private const val KEY_CUSTOM_ITEMS = "custom_items_json"
    private const val KEY_VERSION = "version"

    @Volatile
    private var previous: ReaderBackgroundConfig? = null

    fun defaultConfig(): ReaderBackgroundConfig = ReaderBackgroundConfig()

    fun readLocal(context: Context): ReaderBackgroundConfig {
        previous?.let { return it }
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val items = parseItems(prefs.getString(KEY_CUSTOM_ITEMS, null))
        val dayActive = prefs.getString(KEY_DAY_ACTIVE_ID, null)?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_LEGACY_ACTIVE_ID, null)?.takeIf { it.isNotBlank() }
            ?: ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS.first().id
        val nightActive = prefs.getString(KEY_NIGHT_ACTIVE_ID, null)?.takeIf { it.isNotBlank() }
            ?: ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS.first().id
        return ReaderBackgroundConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            nightPolicy = ReaderBgNightPolicy.fromKey(prefs.getString(KEY_NIGHT_POLICY, null)),
            dayActiveId = dayActive,
            nightActiveId = nightActive,
            customItems = items,
            version = prefs.getInt(KEY_VERSION, 0),
        )
    }

    fun writeLocal(context: Context, config: ReaderBackgroundConfig): Boolean {
        previous = readLocal(context)
        val saved = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_NIGHT_POLICY, config.nightPolicy.key)
            .putString(KEY_DAY_ACTIVE_ID, config.dayActiveId)
            .putString(KEY_NIGHT_ACTIVE_ID, config.nightActiveId)
            .putString(KEY_CUSTOM_ITEMS, serializeItems(config.customItems))
            .putInt(KEY_VERSION, config.version)
            .commit()
        if (saved) previous = null
        return saved
    }

    fun recommendedTextColors(bgColor: Int): Pair<Int, Int> {
        val lum = Color.luminance(bgColor)
        return if (lum > 0.45f) {
            0xFF2B2620.toInt() to 0xFF736A5F.toInt()
        } else {
            0xFFD8DFE8.toInt() to 0xFF8B95A3.toInt()
        }
    }

    private fun serializeItems(items: List<ReaderBgPreset>): String {
        val array = JSONArray()
        for (item in items) {
            if (item.builtIn) continue
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("type", item.type.key)
                    put("bg", item.backgroundColor)
                    put("text", item.textColor)
                    put("sub", item.secondaryTextColor)
                    if (!item.imagePath.isNullOrBlank()) put("img", item.imagePath)
                    put("scale", item.scaleMode.key)
                    put("ovColor", item.overlayColor)
                    put("ovAlpha", item.overlayAlpha)
                    put("blur", item.blurRadius)
                    put("nightPreset", item.nightPreset)
                },
            )
        }
        return array.toString()
    }

    private fun parseItems(raw: String?): List<ReaderBgPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            val result = ArrayList<ReaderBgPreset>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val name = obj.optString("name").trim()
                if (id.isEmpty() || name.isEmpty()) continue
                result.add(
                    ReaderBgPreset(
                        id = id,
                        name = name,
                        type = ReaderBgType.fromKey(obj.optString("type")),
                        backgroundColor = obj.optInt("bg", 0xFFF4ECD8.toInt()),
                        textColor = obj.optInt("text", 0xFF2B2620.toInt()),
                        secondaryTextColor = obj.optInt("sub", 0xFF736A5F.toInt()),
                        imagePath = obj.optString("img").takeIf { it.isNotBlank() },
                        scaleMode = ReaderBgScaleMode.fromKey(obj.optString("scale")),
                        overlayColor = obj.optInt("ovColor", 0xFF0E151C.toInt()),
                        overlayAlpha = obj.optInt("ovAlpha", 115).coerceIn(0, 225),
                        blurRadius = obj.optInt("blur", 0).coerceIn(0, 18),
                        builtIn = false,
                        nightPreset = obj.optBoolean("nightPreset", false),
                    ),
                )
            }
            result
        }.getOrDefault(emptyList())
    }
}
