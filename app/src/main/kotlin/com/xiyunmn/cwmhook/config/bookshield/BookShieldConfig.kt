package com.xiyunmn.cwmhook.config.bookshield

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

internal enum class ShieldArea(val title: String, val recommended: Boolean = false) {
    STORE("书城推荐", true),
    DETAIL("详情与催更推荐", true),
    SUGGEST("搜索页猜你喜欢", true),
    SHELF("书架向你推荐", true),
    REWARD("签到推荐", true),
    LOOKPOINT("看点页推荐"),
    BANNER("书城轮播与小喇叭"),
    DISCOUNT("折扣与会员推荐"),
    COMIC("漫画频道与关联漫画"),
    CATEGORY("分类与书库"),
    MORE("新书、更新与更多推荐"),
    RANK("小说排行榜"),
    COMIC_RANK("漫画排行榜"),
    BOOKLIST("书单封面预览"),
    SEARCH("作品搜索"),
    TAG("标签作品"),
    ADVANCED("高级搜索"),
}

internal enum class RuleKind(val title: String) {
    ID("书号"), AUTHOR("作者名"), TITLE("完整书名"), KEYWORD("书名关键词"),
    CATEGORY("小说分类"), TAG("普通标签"), ATTRIBUTE("属性标签"), IP("IP 标签"),
    HONOR("荣誉标签"), IMPRESSION("作品印象"),
}

internal data class ShieldMatch(
    val kind: RuleKind?,
    val value: String,
    val upper: Boolean = false,
    val categoryName: String? = null,
) {
    val label get() = kind?.let { it.title + " · " + (categoryName ?: value) }
        ?: if (upper) "字数 ≥ $value" else "字数 ≤ $value"
}

internal enum class PrefetchBudget(
    val parallel: Int,
    val tagIntervalMs: Long,
    val changeIntervalMs: Long,
    val reserve: Int,
    val extraPages: Int,
) {
    LOW(4, 95, 550, 1, 4),
    BALANCED(6, 65, 380, 2, 6),
    HIGH(8, 50, 280, 3, 8),
}

internal data class BookShieldConfig(
    val enabled: Boolean = false,
    val quick: Boolean = false,
    val areas: Set<ShieldArea> = ShieldArea.entries.filterTo(linkedSetOf()) { it.recommended },
    val rules: Map<RuleKind, Set<String>> = emptyMap(),
    val categoryNames: Map<String, String> = emptyMap(),
    val low: Long? = null,
    val high: Long? = null,
    val version: Int = 0,
    val prefetch: PrefetchBudget = PrefetchBudget.BALANCED,
) {
    val count = rules.values.sumOf { it.size } + listOfNotNull(low, high).size
    val active get() = enabled && count > 0 && areas.isNotEmpty()

    operator fun get(kind: RuleKind) = rules[kind].orEmpty()

    fun replacing(kind: RuleKind, values: Set<String>): BookShieldConfig = copy(
        rules = if (values.isEmpty()) rules - kind else rules + (kind to values),
        categoryNames = if (kind == RuleKind.CATEGORY) categoryNames.filterKeys(values::contains) else categoryNames,
    )

    fun remove(hit: ShieldMatch) = when {
        hit.kind != null -> replacing(hit.kind, this[hit.kind] - hit.value)
        hit.upper && high?.toString() == hit.value -> copy(high = null)
        !hit.upper && low?.toString() == hit.value -> copy(low = null)
        else -> this
    }

    fun toJson() = JSONObject().apply {
        put("enabled", enabled)
        put("quick", quick)
        put("prefetch", prefetch.name)
        put("areas", JSONArray(areas.map { it.name }))
        for (kind in RuleKind.entries) put(kind.name, JSONArray(this@BookShieldConfig[kind]))
        put("categoryNames", JSONObject(categoryNames))
        put("low", low ?: 0)
        put("high", high ?: 0)
    }

    companion object {
        private val spaces = Regex("[\\s\\p{Z}]+")
        fun normalized(text: String) = spaces.replace(text.trim(), " ").lowercase(Locale.ROOT)

        fun validId(text: String) = text.isNotEmpty() && text.all { it in '0'..'9' } && text.any { it != '0' }

        fun parse(kind: RuleKind, text: String): String? {
            val value = normalized(text)
            if (value.isEmpty() || value.length > 256 || value.any(Char::isISOControl)) return null
            if ((kind == RuleKind.ID || kind == RuleKind.CATEGORY) && !validId(value)) return null
            return value
        }

        fun fromJson(data: JSONObject, base: BookShieldConfig): BookShieldConfig {
            fun flag(key: String, fallback: Boolean) = if (data.has(key)) data.get(key) as Boolean else fallback
            fun limit(key: String, fallback: Long?): Long? {
                if (!data.has(key)) return fallback
                val number = data.get(key)
                require(number is Int || number is Long)
                return (number as Number).toLong().also { require(it >= 0) }.takeIf { it > 0 }
            }
            fun strings(key: String): List<String> {
                val array = data.getJSONArray(key)
                return List(array.length()) { array.get(it) as String }
            }
            val areas = if (data.has("areas")) strings("areas").mapTo(linkedSetOf(), ShieldArea::valueOf) else base.areas
            val rules = base.rules.toMutableMap()
            for (kind in RuleKind.entries) {
                if (!data.has(kind.name)) continue
                val values = strings(kind.name).mapTo(linkedSetOf()) { requireNotNull(parse(kind, it)) }
                if (values.isEmpty()) rules.remove(kind) else rules[kind] = values
            }
            val categories = rules[RuleKind.CATEGORY].orEmpty()
            val names = if (data.has("categoryNames")) {
                val labels = data.getJSONObject("categoryNames")
                labels.keys().asSequence().associateWith { id ->
                    require(id in categories)
                    (labels.get(id) as String).also { require(it.isNotBlank() && it.length <= 128) }
                }
            } else base.categoryNames.filterKeys(categories::contains)
            val low = limit("low", base.low)
            val high = limit("high", base.high)
            require(low == null || high == null || low < high)
            val prefetch = if (data.has("prefetch")) PrefetchBudget.valueOf(data.get("prefetch") as String)
                else base.prefetch
            return BookShieldConfig(flag("enabled", base.enabled), flag("quick", base.quick), areas,
                rules, names, low, high, base.version, prefetch)
        }
    }
}

internal object BookShieldStore {
    @Volatile private var cached: BookShieldConfig? = null

    fun current(value: BookShieldConfig) = value == cached

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "cwmhook/book-shield.json"))

    @Synchronized
    fun read(context: Context): BookShieldConfig {
        cached?.let { return it }
        val file = file(context)
        val data = try {
            JSONObject(file.readFully().toString(Charsets.UTF_8))
        } catch (missing: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw missing
            JSONObject()
        }
        return BookShieldConfig.fromJson(data, BookShieldConfig()).also { cached = it }
    }

    // 详情快捷操作与设置草稿可能交错。只把相对原稿明确增删的条目应用到最新版本。
    @Synchronized
    fun save(
        context: Context,
        base: BookShieldConfig,
        draft: BookShieldConfig,
        validate: (BookShieldConfig) -> Unit,
    ): BookShieldConfig {
        val latest = read(context)
        fun <T> merge(old: Set<T>, edited: Set<T>, current: Set<T>) = (current - (old - edited)) + (edited - old)
        var next = draft
        if (latest != base) {
            check(latest.low == base.low && latest.high == base.high || draft.low == base.low && draft.high == base.high)
            next = draft.copy(
                enabled = if (draft.enabled == base.enabled) latest.enabled else draft.enabled,
                quick = if (draft.quick == base.quick) latest.quick else draft.quick,
                prefetch = if (draft.prefetch == base.prefetch) latest.prefetch else draft.prefetch,
                areas = merge(base.areas, draft.areas, latest.areas),
                categoryNames = latest.categoryNames + draft.categoryNames,
                low = if (draft.low == base.low) latest.low else draft.low,
                high = if (draft.high == base.high) latest.high else draft.high,
            )
            for (kind in RuleKind.entries) next = next.replacing(kind, merge(base[kind], draft[kind], latest[kind]))
        }
        if (next.copy(version = latest.version) == latest) return latest
        validate(next)
        val file = file(context)
        val bytes = next.toJson().toString().toByteArray()
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (failure: Throwable) {
            file.failWrite(output)
            throw failure
        }
        val version = if (latest.version == Int.MAX_VALUE) 1 else latest.version + 1
        return next.copy(version = version).also { cached = it }
    }
}
