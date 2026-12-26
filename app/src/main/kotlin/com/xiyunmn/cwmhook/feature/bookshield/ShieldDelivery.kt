package com.xiyunmn.cwmhook.feature.bookshield

import android.app.Activity
import android.view.View
import android.widget.BaseAdapter
import android.widget.Toast
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.feature.popup.PopupFeature
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.host.bookshield.ShieldHost
import com.xiyunmn.cwmhook.host.bookshield.ShieldPage
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost
import com.xiyunmn.cwmhook.host.popup.RewardPopupHost
import java.lang.reflect.Method
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object ShieldDelivery {
    private val hiddenViews = WeakHashMap<View, Int>()
    private val swaps = WeakHashMap<View, WeakReference<Any>>()
    private val sources = WeakHashMap<Any, ShieldRecommendations.Pool>()

    fun rememberSource(module: Any, pool: ShieldRecommendations.Pool) {
        sources[module] = pool
    }

    fun restoreViews() {
        hiddenViews.toMap().forEach { (view, visibility) ->
            if (view.visibility == View.GONE) view.visibility = visibility
        }
        hiddenViews.clear()
        ShieldRecommendations.clear()
        swaps.clear()
        sources.clear()
    }

    private fun hide(view: View) {
        hiddenViews.putIfAbsent(view, view.visibility)
        view.visibility = View.GONE
    }

    private fun restore(view: View) {
        val original = hiddenViews.remove(view) ?: return
        if (view.visibility == View.GONE) view.visibility = original
    }

    fun install(hooks: ShieldHooks, area: ShieldArea) = with(hooks) {
        when (area) {
            ShieldArea.DETAIL -> {
                for (path in listOf(T.DETAIL, T.COMPLETE)) target(path.toString()) {
                    val model = host.model(T.DETAIL_DATA, "related_list", "book_shortage_reommend_list")
                    response(area, path) { data ->
                        val related = flat(model, data, "related_list")
                        val key = "book_shortage_reommend_list"
                        val raw = model[related, key] as? List<*> ?: return@response related
                        val shown = filter(raw)
                        if (shown === raw) related else replace(model, related, key,
                            ShieldRecommendations.ReaderBooks(shown, raw, host))
                    }
                }
                target("详情关联作品") {
                    val reviews = host.model(T.REVIEWS, "related_other_info")
                    val related = host.model(T.RELATED_DATA, "list")
                    response(area, T.RELATED) { data ->
                        val original = reviews[data, "related_other_info"] ?: return@response data
                        val changed = flat(related, original, "list")
                        if (changed === original) data else reviews.copy(data).also {
                            reviews[it, "related_other_info"] = changed
                        }
                    }
                }
                swap(T.READER_SWAP)
            }
            ShieldArea.STORE -> {
                target("书城频道") {
                    val fields = ShieldHost.Store(host)
                    val method = host.method(T.STORE, "getOldView", fields.data.type)
                    direct(area, method) { store(fields, it) }
                }
                swap(T.GRID_SWAP)
                swap(T.EDITOR_SWAP)
            }
            ShieldArea.CATEGORY -> {
                swap(T.GRID_SWAP)
                swap(T.EDITOR_SWAP)
                paged(area, T.CATEGORY, T.FILTER_TAGS)
                paged(area, T.OLD_CATEGORY, T.FILTER)
                for (channel in listOf(T.SUBCATEGORY, T.CHANNEL)) target(channel) {
                    val fields = ShieldHost.Store(host)
                    val data = host.field(channel, "data")
                    val init = host.method(channel, "init")
                    intercept(init, "category.init") { chain ->
                        val batch = batch(area) ?: return@intercept chain.proceed()
                        val owner = chain.thisObject
                        val original = data.get(owner) ?: return@intercept chain.proceed()
                        val display = runCatching { batch.store(fields, original) }.getOrElse {
                            BookShieldFeature.failed(area.title, it)
                            return@intercept chain.proceed()
                        }
                        // init 同步读取频道数据，退出时只归还本次借用的副本。
                        data.set(owner, display)
                        try {
                            chain.proceed().also { batch.commit() }
                        } finally {
                            if (data.get(owner) === display) data.set(owner, original)
                        }
                    }
                }
            }
            ShieldArea.SUGGEST -> paged(area, T.SUGGEST, T.SEARCH_RANK)
            ShieldArea.LOOKPOINT -> {
                paged(area, T.LOOKPOINT, T.LOOKPOINT_DATA)
                target("看点推荐组") { lookpoint() }
            }
            ShieldArea.BANNER -> {
                val fields = ShieldHost.Banners(host)
                direct(area, host.method(T.STORE, "loadchoicelist", fields.data.type)) { banners(fields, it) }
            }
            ShieldArea.COMIC -> {
                paged(area, T.RELATED_MORE, T.RELATED_DATA)
                val data = host.model(T.COMIC_DATA, "module_list")
                val module = host.model(T.COMIC_MODULE, "comic_book_list")
                response(area, T.COMIC) { source ->
                    val rows = data[source, "module_list"] as? List<*> ?: return@response source
                    val shown = rows.mapNotNull { row ->
                        if (row == null) return@mapNotNull null
                        val copy = flat(module, row, "comic_book_list")
                        copy.takeUnless { copy !== row && (module[copy, "comic_book_list"] as List<*>).isEmpty() }
                    }
                    data.copy(source).also { data[it, "module_list"] = shown }
                }
            }
            ShieldArea.DISCOUNT -> {
                swap(T.GRID_SWAP)
                swap(T.EDITOR_SWAP)
                val fields = ShieldHost.Store(host)
                val model = host.model(T.VIP_DATA, "vip_list")
                for ((page, name) in listOf(T.DISCOUNT to "loadchoicelist", T.VIP to "getView")) target(page) {
                    direct(area, host.method(page, name, model.type)) { data ->
                        val rows = model[data, "vip_list"] as? List<*> ?: return@direct data
                        val shown = rows.mapNotNull { module ->
                            if (module == null) return@mapNotNull null
                            when (fields.module[module, "module_id"]) {
                                "1009", "1107" -> module // 横向组的标题与跳转
                                else -> storeModule(fields, module)
                            }
                        }
                        model.copy(data).also { model[it, "vip_list"] = shown }
                    }
                }
            }
            ShieldArea.MORE -> {
                paged(area, T.MORE, T.FILTER)
                paged(area, T.SPECIAL, T.FILTER)
            }
            ShieldArea.SEARCH -> {
                paged(area, T.WORKS, T.FILTER_TAGS)
                paged(area, T.SEARCH, T.FILTER_TAGS)
            }
            ShieldArea.TAG -> {
                paged(ShieldArea.SEARCH, T.WORKS, T.FILTER_TAGS)
                paged(ShieldArea.SEARCH, T.SEARCH, T.FILTER_TAGS)
                paged(area, T.OLD_TAG, T.FILTER)
                paged(area, T.TAG, T.FILTER_TAGS)
                target("标签头榜") { ShieldRanking.installTags(hooks) }
            }
            ShieldArea.SHELF -> shelf()
            ShieldArea.REWARD -> {
                val model = host.model(T.REWARD, "recommend_info")
                for (path in listOf(RewardPopupHost.SHELF_SIGN, RewardPopupHost.CAROUSEL_SIGN)) target(path) {
                    direct(area, host.method(path, "showPop", model.type)) { reward ->
                        if (PopupRule.SIGNIN_EXTRAS in PopupFeature.config.hidden) reward
                        else flat(model, reward, "recommend_info")
                    }
                }
            }
            ShieldArea.BOOKLIST -> {
                val entry = host.model(T.BOOK_LIST, "book_info_list")
                for (path in T.previews + T.SEARCH_LIST) target(path.toString()) {
                    val key = if (path == T.SEARCH_LIST) "list_info" else "booklists"
                    val outer = host.model(if (path == T.SEARCH_LIST) T.SEARCH_LIST_DATA else T.BOOK_LISTS, key)
                    response(area, path) { data ->
                        val lists = outer[data, key] as? List<*> ?: return@response data
                        val display = lists.map { row ->
                            row?.let { flat(entry, it, "book_info_list", preservePage = true) }
                        }
                        if (lists.indices.all { lists[it] === display[it] }) data
                        else outer.copy(data).also { outer[it, key] = display }
                    }
                }
            }
            else -> Unit
        }
    }

    private fun ShieldHooks.lookpoint() {
        val root = host.model(T.LOOKPOINT_LIST, "item_list", "first_book")
        val card = host.model(T.LOOKPOINT_ITEM, "point_type", "book_list", "item_info")
        val sub = host.model(T.LOOKPOINT_ITEM + "\$ItemInfo", "book_list")
        response(ShieldArea.LOOKPOINT, T.LOOKPOINT_MAIN) { source ->
            val items = root[source, "item_list"] as? List<*> ?: return@response source
            val shown = items.mapNotNull { row ->
                if (row == null) return@mapNotNull null
                when (card[row, "point_type"]) {
                    "1", "1000" -> {
                        val display = flat(card, row, "book_list")
                        display.takeUnless { display !== row && (card[display, "book_list"] as List<*>).isEmpty() }
                    }
                    "2" -> {
                        val info = card[row, "item_info"] ?: return@mapNotNull row
                        // 书单页首个分页不可为空，保留网页入口及其标题。
                        val display = flat(sub, info, "book_list", preservePage = true)
                        if (display === info) row else card.copy(row).also { card[it, "item_info"] = display }
                    }
                    else -> row
                }
            }
            root.copy(source).also { root[it, "item_list"] = shown }
        }
        val preview = host.delivery(T.LOOKPOINT_PREVIEW)
        val callback = preview.method
        val parent = preview.owner
        val layout = host.field(T.SHELF, "daoduLay")
        intercept(callback, "lookpoint.preview") { chain ->
            val row = layout.get(parent.get(chain.thisObject)) as? View ?: return@intercept chain.proceed()
            restore(row)
            val batch = batch(ShieldArea.LOOKPOINT) ?: return@intercept chain.proceed()
            val data = host.result[chain.getArg(0) ?: return@intercept chain.proceed(), "value"]
                ?: return@intercept chain.proceed()
            if (batch.hides(root[data, "first_book"])) {
                hide(row)
                batch.commit()
                null
            } else chain.proceed()
        }
    }

    private fun ShieldHooks.direct(area: ShieldArea, method: Method, transform: ShieldBatch.(Any) -> Any) {
        intercept(method, method.declaringClass.name + "." + method.name) { chain ->
            val batch = batch(area) ?: return@intercept chain.proceed()
            val original = chain.getArg(0) ?: return@intercept chain.proceed()
            val display = runCatching { batch.transform(original) }.getOrElse {
                BookShieldFeature.failed(area.title, it)
                return@intercept chain.proceed()
            }
            val result = if (display === original) chain.proceed() else chain.proceed(arrayOf(display))
            batch.commit()
            result
        }
    }

    private fun ShieldHooks.response(area: ShieldArea, path: T.Delivery, transform: ShieldBatch.(Any) -> Any) {
        direct(area, host.delivery(path).method) { response ->
            val model = host.result
            val source = model[response, "value"] ?: return@direct response
            val display = transform(source)
            if (source === display) response else model.copy(response).also { model[it, "value"] = display }
        }
    }

    private fun ShieldHooks.swap(path: T.Delivery) = target(path.toString()) {
        val delivery = host.delivery(path)
        val callback = delivery.method
        val model = host.model(T.CHANGE, "book_list")
        val nested = path != T.GRID_SWAP
        val parent = delivery.owner
        val layout = if (nested) HostCallbacks.outer(parent.type, host.type(path.page)) else null
        val list = host.field((layout ?: parent).type.name, "list")
        val source = when (path) {
            T.GRID_SWAP -> host.field(parent.type.name, "moduleinfo")
            T.EDITOR_SWAP -> host.field(parent.type.name, "val\$moduleinfo")
            else -> null
        }
        val bind = if (path == T.READER_SWAP) host.method(list.declaringClass.name, "setData", List::class.java)
            else host.method(list.declaringClass.name, "setData", host.type(T.MODULE), String::class.java)
        val create = callback.declaringClass.getDeclaredConstructor(parent.type)
        val adapter = if (path == T.READER_SWAP) null else host.field(list.declaringClass.name, "ada")
        var appending: View? = null
        fun fill(owner: View, pool: ShieldRecommendations.Pool) {
            @Suppress("UNCHECKED_CAST")
            val shown = list.get(owner) as? MutableList<Any?> ?: return
            val current = adapter?.get(owner) as? BaseAdapter
            if (adapter != null && current == null) return
            ShieldRecommendations.schedule(owner, pool, this) { additions ->
                if (list.get(owner) !== shown || adapter?.get(owner) !== current) return@schedule
                if (shown !== pool.books) pool.books.addAll(additions)
                shown.addAll(additions)
                if (current != null) {
                    current.notifyDataSetChanged()
                } else {
                    // 书荒区的 setData 逐项追加子 View，结束后让换批仍能读到完整展示列表。
                    appending = owner
                    try {
                        bind.invoke(owner, additions)
                    } finally {
                        list.set(owner, shown)
                        appending = null
                    }
                }
            }
        }
        fun view(callbackObject: Any?): View? {
            val holder = parent.get(callbackObject) ?: return null
            return (layout?.get(holder) ?: holder) as? View
        }
        // 同一网格可以被复用，新请求或重新绑定会使上一次的换批回调过期。
        check(XposedCompat.hookAfter(module, create, "CWMHook.BookShield.swap.$path") { chain ->
            if (!BookShieldFeature.rules.config.active) return@hookAfter
            val request = chain.thisObject ?: return@hookAfter
            val owner = view(request) ?: return@hookAfter
            ShieldRecommendations.cancel(owner)
            swaps[owner] = WeakReference(request)
        })
        check(after(bind, "swap.bind.$path") { chain ->
            val owner = chain.thisObject as? View ?: return@after
            if (appending === owner) return@after
            restore(owner)
            swaps.remove(owner)
            ShieldRecommendations.cancel(owner)
            val data = chain.getArg(0) ?: return@after
            val pool = if (source == null) (data as? ShieldRecommendations.ReaderBooks)?.pool else sources[data]
            if (pool != null) fill(owner, pool)
        })
        intercept(callback, path.toString()) { chain ->
            val module = source?.get(parent.get(chain.thisObject))
            val previous = module?.let(sources::get)
            val area = if (source == null) ShieldArea.DETAIL else previous?.area ?: return@intercept chain.proceed()
            val batch = batch(area) ?: return@intercept chain.proceed()
            val owner = view(chain.thisObject) ?: return@intercept chain.proceed()
            if (swaps[owner]?.get() !== chain.thisObject) return@intercept null
            swaps.remove(owner)
            val original = chain.getArg(0) ?: return@intercept chain.proceed()
            val data = host.result[original, "value"] ?: return@intercept chain.proceed()
            val raw = model[data, "book_list"] as? List<*> ?: return@intercept chain.proceed()
            if (raw.isEmpty()) return@intercept chain.proceed()
            val filtered = batch.filter(raw)
            if (filtered.isEmpty()) {
                // Grid 的空分支仍会回写数据。留住合规旧批，否则收起旧卡，避免留下可点击的旧书。
                val old = list.get(owner) as? List<*>
                val check = ShieldBatch(host, batch.rules, area)
                if (old != null && check.filter(old) !== old) hide(owner)
                Toast.makeText(owner.context, "本批作品均已屏蔽", Toast.LENGTH_SHORT).show()
                batch.commit()
                return@intercept null
            }
            // 换批会重用原来的展示容器，清除旧候选后再让宿主重新绑定。
            previous?.excluded?.clear()
            (list.get(owner) as? ShieldRecommendations.ReaderBooks)?.pool?.excluded?.clear()
            if (filtered === raw) return@intercept chain.proceed().also { batch.commit() }
            val books = ArrayList<Any?>(filtered)
            val display = model.copy(data).also { model[it, "book_list"] = books }
            val copy = host.result.copy(original).also { host.result[it, "value"] = display }
            val result = chain.proceed(arrayOf(copy))
            batch.commit()
            val pool = ShieldRecommendations.Pool(area, previous?.title ?: "书荒推荐", raw.size, books)
            pool.exclude(raw, host)
            if (module != null) sources[module] = pool
            fill(owner, pool)
            result
        }
    }

    // 宿主在网络回包、复用缓存和重新展开时都把推荐池追加到控制行后。只压缩这段尾部，
    // 原始缓存继续用于判断是否已加载，以及折叠时的 removeAll。
    private fun ShieldHooks.shelf() {
        val source = host.field(T.SHELF, "tuijianListCache")
        val books = host.field(T.SHELF, "bookList")
        val displayed = host.field(T.SHELF, "list")
        intercept(host.method(T.SHELF, "nofityAdaChange"), "shelf.recommend") { chain ->
            val batch = batch(ShieldArea.SHELF) ?: return@intercept chain.proceed()
            val owner = chain.thisObject
            val raw = source.get(owner) as? List<*> ?: return@intercept chain.proceed()
            @Suppress("UNCHECKED_CAST")
            val list = displayed.get(owner) as? MutableList<Any?> ?: return@intercept chain.proceed()
            val start = list.size - raw.size
            val count = (books.get(owner) as? List<*>)?.size ?: return@intercept chain.proceed()
            if (raw.isEmpty() || start != count + 1 || raw.indices.any { raw[it] !== list[start + it] }) {
                return@intercept chain.proceed()
            }
            val visible = batch.filter(raw)
            if (visible !== raw) {
                list.subList(start, list.size).clear()
                list.addAll(visible)
            }
            chain.proceed().also { batch.commit() }
        }
    }

    private fun ShieldHooks.paged(area: ShieldArea, path: T.Delivery, modelPath: String) = target(path.toString()) {
        val key = if (path == T.RELATED_MORE) "comic_list" else "book_list"
        val model = host.model(modelPath, key)
        val delivery = host.delivery(path)
        val callback = delivery.method
        val api = ShieldPage(host, path, delivery)
        val activity = if (path == T.WORKS) host.field(api.owner.type.name, "act") else null
        val pageFooter = footer
        ShieldPaging.watch(this, api)
        intercept(callback, path.toString()) { chain ->
            val page = api.owner.get(chain.thisObject) ?: return@intercept chain.proceed()
            if (ShieldPaging.obsolete(api, page, chain.thisObject)) return@intercept null
            val fromTag = when (path) {
                T.WORKS -> (activity?.get(page) as? Activity)?.let(LibraryActionsHost::tagName) != null
                T.SEARCH -> (page as? Activity)?.intent?.let {
                    it.getBooleanExtra(LibraryActionsHost.EXTRA_MODULE_TAG_SEARCH, false) ||
                        !it.getStringExtra("tag").isNullOrBlank() && it.getStringExtra("tag") != "[]"
                } == true
                else -> false
            }
            val batch = batch(if (fromTag) ShieldArea.TAG else area) ?: return@intercept chain.proceed()
            val original = chain.getArg(0) ?: return@intercept chain.proceed()
            val data = host.result[original, "value"] ?: return@intercept chain.proceed()
            if (data.javaClass != model.type) return@intercept chain.proceed()
            val raw = batch.rows(model[data, key]) ?: return@intercept chain.proceed()
            val visible = batch.filterPage(raw, chain.thisObject)
            val result = when {
                visible === raw -> chain.proceed()
                path == T.WORKS || path == T.OLD_TAG -> {
                    val value = chain.proceed()
                    if (!api.compactTail(page, raw, visible)) {
                        batch.protect()
                        batch.commit()
                        return@intercept value
                    }
                    value
                }
                else -> {
                    val copy = host.result.copy(original)
                    host.result[copy, "value"] = batch.replace(model, data, key, visible)
                    chain.proceed(arrayOf(copy))
                }
            }
            batch.commit()
            if (visible !== raw && api.supportsMore(page)) {
                val byCount = path == T.SEARCH || path == T.TAG || path == T.SPECIAL || path == T.RELATED_MORE
                if (!byCount || raw.size >= api.size(page)) {
                    api.view(page)?.let(pageFooter::restorePaging)
                    if (visible.isEmpty()) api.hideEmptyTip(page)
                }
            }
            ShieldPaging.delivered(api, pageFooter, page, chain.thisObject, batch, raw.size, visible.size)
            result
        }
    }
}
