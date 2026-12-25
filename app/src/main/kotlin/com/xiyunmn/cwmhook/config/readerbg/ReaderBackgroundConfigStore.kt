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

enum class ReaderBgNightPolicy(val key: String, val label: String) {
    SEPARATE_NIGHT("separate_night", "单独选择"),
    AUTO_PAUSE("auto_pause", "刺猬猫默认背景"),
    ALWAYS("always", "与日间相同"),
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
    val overlayColor: Int = 0xFF0E151C.toInt(),
    val overlayAlpha: Int = 115,
    val blurRadius: Int = 0,
    val zoom: Int = 100,
    val offsetX: Int = 50,
    val offsetY: Int = 50,
    val builtIn: Boolean = false,
    val nightPreset: Boolean = false,
    val rotationDegrees: Int = 0,
    val mirrored: Boolean = false,
) {
    fun style() = ReaderBgStyle(
        backgroundColor = backgroundColor,
        textColor = textColor,
        secondaryTextColor = secondaryTextColor,
        overlayColor = overlayColor,
        overlayAlpha = overlayAlpha,
        blurRadius = blurRadius,
        zoom = zoom,
        offsetX = offsetX,
        offsetY = offsetY,
        rotationDegrees = normalizeRotation(rotationDegrees),
        mirrored = mirrored,
    )
}

private fun normalizeRotation(degrees: Int): Int = ((Math.floorMod(degrees, 360) + 45) / 90 % 4) * 90

/** 仅包含可分日夜调整的参数。素材身份、文件和名称由主列表持有。 */
data class ReaderBgStyle(
    val backgroundColor: Int,
    val textColor: Int,
    val secondaryTextColor: Int,
    val overlayColor: Int,
    val overlayAlpha: Int,
    val blurRadius: Int,
    val zoom: Int,
    val offsetX: Int,
    val offsetY: Int,
    val rotationDegrees: Int,
    val mirrored: Boolean,
) {
    fun applyTo(item: ReaderBgPreset) = item.copy(
        backgroundColor = backgroundColor,
        textColor = textColor,
        secondaryTextColor = secondaryTextColor,
        overlayColor = overlayColor,
        overlayAlpha = overlayAlpha,
        blurRadius = blurRadius,
        zoom = zoom,
        offsetX = offsetX,
        offsetY = offsetY,
        rotationDegrees = normalizeRotation(rotationDegrees),
        mirrored = mirrored,
    )
}

data class ReaderBackgroundConfig(
    val enabled: Boolean = false,
    val nightPolicy: ReaderBgNightPolicy = ReaderBgNightPolicy.SEPARATE_NIGHT,
    val dayActiveId: String = BUILT_IN_DAY_PRESETS.first().id,
    val nightActiveId: String = BUILT_IN_NIGHT_PRESETS.first().id,
    val customItems: List<ReaderBgPreset> = emptyList(),
    val version: Int = 0,
    val nightStyles: Map<String, ReaderBgStyle> = emptyMap(),
) {
    fun allPresets(): List<ReaderBgPreset> = customItems + BUILT_IN_DAY_PRESETS + BUILT_IN_NIGHT_PRESETS

    fun dayPreset(): ReaderBgPreset =
        allPresets().firstOrNull { it.id == dayActiveId } ?: BUILT_IN_DAY_PRESETS.first()

    fun presetFor(item: ReaderBgPreset, night: Boolean): ReaderBgPreset {
        if (!night || item.builtIn) return item
        return nightStyles[item.id]?.applyTo(item) ?: item
    }

    fun nightPreset(): ReaderBgPreset {
        val item = if (nightPolicy == ReaderBgNightPolicy.ALWAYS) {
            dayPreset()
        } else {
            allPresets().firstOrNull { it.id == nightActiveId } ?: BUILT_IN_NIGHT_PRESETS.first()
        }
        return presetFor(item, night = true)
    }

    fun activePresetFor(isNight: Boolean): ReaderBgPreset? {
        if (!enabled) return null
        if (!isNight) return dayPreset()
        return if (nightPolicy == ReaderBgNightPolicy.AUTO_PAUSE) null else nightPreset()
    }

    fun select(item: ReaderBgPreset, night: Boolean): ReaderBackgroundConfig {
        if (!night) return copy(enabled = true, dayActiveId = item.id)
        if (nightPolicy == ReaderBgNightPolicy.ALWAYS && item.id == dayActiveId) return copy(enabled = true)
        return copy(enabled = true, nightActiveId = item.id, nightPolicy = ReaderBgNightPolicy.SEPARATE_NIGHT)
    }

    /** 新素材从创建时的另一套初值开始。旧素材在首次修改前先取出对侧样式。 */
    fun withPreset(
        edited: ReaderBgPreset,
        night: Boolean,
        otherForNew: ReaderBgStyle? = null,
    ): ReaderBackgroundConfig {
        val original = customItems.firstOrNull { it.id == edited.id }
        val other = original?.let { presetFor(it, !night).style() } ?: otherForNew ?: return this
        val dayStyle = if (night) other else edited.style()
        val nightStyle = if (night) edited.style() else other
        val item = dayStyle.applyTo(original?.copy(name = edited.name) ?: edited)
        val items = if (original == null) listOf(item) + customItems else customItems.map {
            if (it.id == item.id) item else it
        }
        // 两套样式相同时可省略夜间项。再次修改任一侧时会先保留另一侧的值。
        val styles = if (nightStyle == dayStyle) nightStyles - item.id else nightStyles + (item.id to nightStyle)
        val updated = copy(customItems = items, nightStyles = styles)
        return if (original == null) updated.select(item, night) else updated
    }

    companion object {
        fun orderedColors(night: Boolean) = if (night) {
            BUILT_IN_NIGHT_PRESETS + BUILT_IN_DAY_PRESETS
        } else {
            BUILT_IN_DAY_PRESETS + BUILT_IN_NIGHT_PRESETS
        }

        val BUILT_IN_DAY_PRESETS: List<ReaderBgPreset> = listOf(
            ReaderBgPreset(
                id = "builtin_parchment",
                name = "米白",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFFF4ECD8.toInt(),
                textColor = 0xFF3A2E1F.toInt(),
                secondaryTextColor = 0xFF7C6D58.toInt(),
                builtIn = true,
                nightPreset = false,
            ),
            ReaderBgPreset(
                id = "builtin_apricot",
                name = "杏白",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFFFBF5EA.toInt(),
                textColor = 0xFF332B23.toInt(),
                secondaryTextColor = 0xFF817568.toInt(),
                builtIn = true,
                nightPreset = false,
            ),
            ReaderBgPreset(
                id = "builtin_bamboo",
                name = "竹青",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFFE3EFE4.toInt(),
                textColor = 0xFF233528.toInt(),
                secondaryTextColor = 0xFF5E7563.toInt(),
                builtIn = true,
                nightPreset = false,
            ),
            ReaderBgPreset(
                id = "builtin_mist",
                name = "雾灰",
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
                name = "墨蓝",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFF1A212B.toInt(),
                textColor = 0xFFC9D3DF.toInt(),
                secondaryTextColor = 0xFF7D8B9C.toInt(),
                builtIn = true,
                nightPreset = true,
            ),
            ReaderBgPreset(
                id = "builtin_oled",
                name = "曜黑",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFF0F1114.toInt(),
                textColor = 0xFFBDC4CE.toInt(),
                secondaryTextColor = 0xFF6E7784.toInt(),
                builtIn = true,
                nightPreset = true,
            ),
            ReaderBgPreset(
                id = "builtin_charcoal",
                name = "暖灰",
                type = ReaderBgType.COLOR,
                backgroundColor = 0xFF211E1B.toInt(),
                textColor = 0xFFCFC6BA.toInt(),
                secondaryTextColor = 0xFF867D72.toInt(),
                builtIn = true,
                nightPreset = true,
            ),
            ReaderBgPreset(
                id = "builtin_pine_night",
                name = "松绿",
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
    private var current: ReaderBackgroundConfig? = null

    fun defaultConfig(): ReaderBackgroundConfig = ReaderBackgroundConfig()

    fun readLocal(context: Context): ReaderBackgroundConfig {
        current?.let { return it }
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val library = parseItems(prefs.getString(KEY_CUSTOM_ITEMS, null))
        val dayActive = prefs.getString(KEY_DAY_ACTIVE_ID, null)?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_LEGACY_ACTIVE_ID, null)?.takeIf { it.isNotBlank() }
            ?: ReaderBackgroundConfig.BUILT_IN_DAY_PRESETS.first().id
        val nightActive = prefs.getString(KEY_NIGHT_ACTIVE_ID, null)?.takeIf { it.isNotBlank() }
            ?: ReaderBackgroundConfig.BUILT_IN_NIGHT_PRESETS.first().id
        val loaded = library.copy(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            nightPolicy = ReaderBgNightPolicy.fromKey(prefs.getString(KEY_NIGHT_POLICY, null)),
            dayActiveId = dayActive,
            nightActiveId = nightActive,
            version = prefs.getInt(KEY_VERSION, 0),
        )
        return synchronized(this) { current ?: loaded.also { current = it } }
    }

    @Synchronized
    fun writeLocal(context: Context, config: ReaderBackgroundConfig): Boolean {
        if (current == null) current = readLocal(context)
        val saved = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_NIGHT_POLICY, config.nightPolicy.key)
            .putString(KEY_DAY_ACTIVE_ID, config.dayActiveId)
            .putString(KEY_NIGHT_ACTIVE_ID, config.nightActiveId)
            .putString(KEY_CUSTOM_ITEMS, serializeItems(config))
            .putInt(KEY_VERSION, config.version)
            .commit()
        if (saved) current = config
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

    private fun JSONObject.putStyle(style: ReaderBgStyle): JSONObject = apply {
        put("bg", style.backgroundColor)
        put("text", style.textColor)
        put("sub", style.secondaryTextColor)
        put("ovColor", style.overlayColor)
        put("ovAlpha", style.overlayAlpha)
        put("blur", style.blurRadius)
        put("zoom", style.zoom)
        put("offsetX", style.offsetX)
        put("offsetY", style.offsetY)
        put("rotationDegrees", normalizeRotation(style.rotationDegrees))
        put("mirrored", style.mirrored)
    }

    private fun serializeItems(config: ReaderBackgroundConfig): String = itemsJson(config).toString()

    internal fun itemsJson(config: ReaderBackgroundConfig): JSONArray {
        val array = JSONArray()
        for (item in config.customItems) {
            if (item.builtIn) continue
            val obj = JSONObject().putStyle(item.style())
            obj.put("id", item.id)
            obj.put("name", item.name)
            obj.put("type", item.type.key)
            if (!item.imagePath.isNullOrBlank()) obj.put("img", item.imagePath)
            obj.put("nightPreset", item.nightPreset)
            config.nightStyles[item.id]?.let { obj.put("nightStyle", JSONObject().putStyle(it)) }
            array.put(obj)
        }
        return array
    }

    private fun JSONObject.readStyle(base: ReaderBgStyle) = ReaderBgStyle(
        backgroundColor = optInt("bg", base.backgroundColor),
        textColor = optInt("text", base.textColor),
        secondaryTextColor = optInt("sub", base.secondaryTextColor),
        overlayColor = optInt("ovColor", base.overlayColor),
        overlayAlpha = optInt("ovAlpha", base.overlayAlpha).coerceIn(0, 225),
        blurRadius = optInt("blur", base.blurRadius).coerceIn(0, 18),
        zoom = optInt("zoom", base.zoom).coerceIn(100, 300),
        offsetX = optInt("offsetX", base.offsetX).coerceIn(0, 100),
        offsetY = optInt("offsetY", base.offsetY).coerceIn(0, 100),
        rotationDegrees = normalizeRotation(optInt("rotationDegrees", base.rotationDegrees)),
        mirrored = optBoolean("mirrored", base.mirrored),
    )

    private fun parseItems(raw: String?): ReaderBackgroundConfig {
        if (raw.isNullOrBlank()) return defaultConfig()
        return runCatching {
            readItems(JSONArray(raw))
        }.getOrElse { defaultConfig() }
    }

    internal fun readItems(array: JSONArray): ReaderBackgroundConfig {
        val items = ArrayList<ReaderBgPreset>(array.length())
        val nightStyles = mutableMapOf<String, ReaderBgStyle>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id").trim()
            val name = obj.optString("name").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val item = ReaderBgPreset(
                id = id,
                name = name,
                type = ReaderBgType.fromKey(obj.optString("type")),
                backgroundColor = 0xFFF4ECD8.toInt(),
                textColor = 0xFF2B2620.toInt(),
                secondaryTextColor = 0xFF736A5F.toInt(),
                imagePath = obj.optString("img").takeIf { it.isNotBlank() },
                nightPreset = obj.optBoolean("nightPreset", false),
            )
            val day = obj.readStyle(item.style())
            items.add(day.applyTo(item))
            // 旧数据只有一份视觉参数，日夜初始显示完全相同。
            val night = obj.optJSONObject("nightStyle")?.readStyle(day)
            if (night != null && night != day) nightStyles[id] = night
        }
        return ReaderBackgroundConfig(customItems = items, nightStyles = nightStyles)
    }
}
