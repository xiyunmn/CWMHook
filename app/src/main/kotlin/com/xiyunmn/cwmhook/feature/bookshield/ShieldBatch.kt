package com.xiyunmn.cwmhook.feature.bookshield

import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.host.bookshield.DisplayModel
import com.xiyunmn.cwmhook.host.bookshield.ShieldHost
import java.lang.reflect.Array as JavaArray

/** 一个交付回调一份快照。原缓存和分页用的数组仍由宿主持有，原回调成功返回后再记账。 */
internal class ShieldBatch(
    private val host: ShieldHost,
    val rules: ShieldRules,
    val area: ShieldArea,
    private val record: Boolean = true,
) {
    private val hits = mutableListOf<ShieldHit>()
    private var missingTags: MutableList<Any>? = null
    val hasHits get() = hits.isNotEmpty()
    private var incomplete = 0
    private var protected = 0
    var pageIds: MutableSet<String>? = null
        private set
    var repeatedPage = false
        private set

    fun commit() {
        if (BookShieldFeature.rules === rules) ShieldHistory.record(area, hits, protected, incomplete)
    }

    fun protect() {
        hits.clear()
        protected++
    }

    fun hides(item: Any?, id: String? = host.id(item)): Boolean {
        if (id == null || item == null) {
            incomplete++
            return false
        }
        val fields = if (rules.onlyIds) null else {
            val book = host.read(item, id, rules)
            val extra = if (rules.needsTags) ShieldTagLookup.cached(id) else null
            if (extra.isNullOrEmpty()) book else book.copy(tags = book.tags + extra)
        }
        val match = if (fields == null) rules.matchId(id) else rules.match(fields)
        if (match == null) {
            if (fields != null && rules.missingEvidence(fields)) incomplete++
            if (missingTags != null && fields != null && rules.needsTagLookup(fields) && ShieldTagLookup.cached(id) == null) {
                missingTags?.add(item)
            }
            return false
        }
        if (record) hits += ShieldHit(host.read(item, id, known = fields), match)
        return true
    }

    // 相邻动态页可能重复返回同一本。只在一次补齐范围内按书号去重，保留同名的不同作品。
    fun filterPage(items: List<*>, callback: Any?, positions: MutableList<Int>? = null): List<*> {
        val ids = ShieldPaging.previousIds(callback)
        if (ids == null) {
            val shown = filter(items, positions = positions)
            if (shown !== items) pageIds = items.mapNotNullTo(hashSetOf(), host::id)
            return shown
        }
        val before = ids.size
        pageIds = ids
        val shown = filter(items, positions = positions, seen = ids)
        repeatedPage = ids.size == before
        return shown
    }

    fun filter(
        items: List<*>,
        preservePage: Boolean = false,
        positions: MutableList<Int>? = null,
        seen: MutableSet<String>? = null,
    ): List<*> {
        var out: ArrayList<Any?>? = null
        val start = hits.size
        for ((index, item) in items.withIndex()) {
            val id = host.id(item)
            val duplicate = seen != null && id != null && !seen.add(id)
            if (duplicate || hides(item, id)) {
                if (out == null) {
                    out = ArrayList(items.size - 1)
                    out.addAll(items.subList(0, index))
                }
            } else {
                positions?.add(index + 1)
                out?.add(item)
            }
        }
        if (out == null) return items
        if (out.isEmpty() && preservePage) {
            hits.subList(start, hits.size).clear()
            protected++
            positions?.let { for (i in items.indices) it += i + 1 }
            return items
        }
        return out
    }

    fun rows(value: Any?): List<*>? = when (value) {
        is List<*> -> value
        is Array<*> -> value.asList()
        else -> null
    }

    fun replace(model: DisplayModel, source: Any, key: String, filtered: List<*>): Any {
        val original = model[source, key]
        val value = if (original is Array<*>) {
            val array = JavaArray.newInstance(original.javaClass.componentType!!, filtered.size)
            filtered.forEachIndexed { index, item -> JavaArray.set(array, index, item) }
            array
        } else filtered
        return model.copy(source).also { model[it, key] = value }
    }

    fun flat(model: DisplayModel, source: Any, key: String, preservePage: Boolean = false): Any {
        val raw = rows(model[source, key]) ?: return source
        val filtered = filter(raw, preservePage)
        return if (filtered === raw) source else replace(model, source, key, filtered)
    }

    fun store(target: ShieldHost.Store, source: Any): Any {
        val data = target.data
        val original = data[source, "module_list"] as List<*>
        val modules = ArrayList<Any>(original.size)
        val collect = area == ShieldArea.STORE && rules.needsTags
        for (item in original) {
            if (item == null) continue
            if (collect) missingTags = mutableListOf()
            val shown = storeModule(target, item) ?: continue
            if (collect) ShieldDelivery.rememberTags(shown, missingTags.orEmpty())
            modules += shown
        }
        val copy = data.copy(source)
        data[copy, "module_list"] = modules
        // 两套新书列表有回退关系，首选池被全部屏蔽时也不能漏掉备用池。
        for (key in target.news) {
            val recent = data[source, key] ?: continue
            if (collect) missingTags = mutableListOf()
            val shown = flat(target.recent, recent, "book_list")
            if (collect) ShieldDelivery.rememberTags(shown, missingTags.orEmpty())
            data[copy, key] = shown
        }
        return copy
    }

    fun storeModule(target: ShieldHost.Store, item: Any): Any? {
        val model = target.module
        val type = model[item, "module_type"] as? String
        val id = model[item, "module_id"]
        val bossGrid = type == "1" && (id == "20004" || id == "20034")
        if (type == "8" || type == "9" || bossGrid) {
            val editor = type == "9"
            val key = if (editor) "editor_module" else "boss_module"
            val child = model[item, key] ?: return item
            val nested = if (editor) target.editor else target.boss
            val raw = nested[child, "des_book_list"] as? List<*> ?: return item
            val shown = filter(raw)
            if (raw.isEmpty()) return null
            // 编辑推荐会原地打乱候选并按 page * 3 取书，轮播和换批也会回写子容器。
            val copy = model.copy(item)
            val books = ArrayList<Any?>(shown)
            model[copy, key] = replace(nested, child, "des_book_list", books)
            val action = (nested[child, "change_button_type"] as? String).orEmpty()
            if ((editor || bossGrid) && (action == "new_change" ||
                    bossGrid && action.isEmpty() && nested[child, "right_button_type"] == "new_change")) {
                rememberPool(copy, model[item, "module_title"], raw, books, if (editor) 3 else 6)
            } else if (shown.isEmpty()) return null
            if (editor && (model[item, "page"] as Int) !in 0..shown.lastIndex / 3) model[copy, "page"] = 0
            return copy
        }
        return when (type) {
            "1", "7" -> {
                val key = if (type == "7") "middle" else "pic_book_list"
                val raw = model[item, key] as? List<*> ?: return item
                val shown = filter(raw)
                if (raw.isEmpty()) return null
                val books = ArrayList<Any?>(shown)
                val copy = replace(model, item, key, books)
                if (type == "1" && model[item, "right_button_type"] == "new_change") {
                    rememberPool(copy, model[item, "module_title"], raw, books, 6)
                } else if (shown.isEmpty()) return null
                copy
            }
            "2" -> {
                if (hides(model[item, "pic_book_info"])) null else flat(model, item, "txt_book_list")
            }
            "3" -> {
                val pic = flat(model, item, "pic_book_list")
                val copy = flat(model, pic, "des_book_list")
                if (rows(model[copy, "pic_book_list"]).isNullOrEmpty() &&
                    rows(model[copy, "des_book_list"]).isNullOrEmpty()) null else copy
            }
            else -> item
        }
    }

    private fun rememberPool(copy: Any, title: Any?, raw: List<*>, books: ArrayList<Any?>, limit: Int) {
        val pool = ShieldRecommendations.Pool(area, title as? String ?: "", minOf(limit, raw.size), books)
        pool.exclude(raw, host)
        ShieldDelivery.rememberSource(copy, pool)
    }

    fun banners(target: ShieldHost.Banners, data: Any): Any {
        var copy = data
        val carousel = rows(target.data[data, "carousel_list"]) ?: return data
        if (carousel.isEmpty()) return data
        val covers = carousel.filterNot { row ->
            row != null && target.carousel[row, "carousel_type"] == 0 &&
                single(target.carousel[row, "book_id"], target.carousel[row, "book_info"])
        }
        // 轮播第一张图由宿主直接解引用，公告依赖同一个头部。
        if (covers.isEmpty()) protect()
        else if (covers.size != carousel.size) copy = replace(target.data, data, "carousel_list", covers)
        val announcements = rows(target.data[data, "trumpet_list"]) ?: return copy
        val remaining = announcements.filterNot { row ->
            row != null && target.trumpet[row, "trumpet_type"] == 1 && single(target.trumpet[row, "book_id"], null)
        }
        if (remaining.size != announcements.size) copy = replace(target.data, copy, "trumpet_list", remaining)
        return copy
    }

    private fun single(rawId: Any?, info: Any?): Boolean {
        val id = rawId as? String ?: return false
        if (info != null && id == host.id(info)) return hides(info)
        val match = rules.matchId(id) ?: return false
        hits += ShieldHit(ShieldBook(id, "", ""), match)
        return true
    }
}
