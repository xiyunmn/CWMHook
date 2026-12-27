package com.xiyunmn.cwmhook.feature.bookshield

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.Toast
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.runtime.ModuleViewTaskRegistry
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
    private val tagSources = WeakHashMap<Any, List<Any>>()
    private val storeRules = WeakHashMap<Any, ShieldRules>()
    private val windows = mutableMapOf<ListView, StoreWindow>()

    fun clearAhead() = windows.values.toList().forEach { it.close() }

    // FragmentTabHost 离开书城时会拆下视图，回来只通知旧适配器。按上次交付的规则去重。
    fun refreshStore(refresh: ShieldHost.StoreRefresh, page: Any) {
        val applied = storeRules[page]
        val current = BookShieldFeature.rules
        if (applied === current || (applied == null && !current.applies(ShieldArea.STORE))) return
        refresh.refresh(page)
        if (!current.applies(ShieldArea.STORE)) storeRules.remove(page)
    }

    fun rememberSource(module: Any, pool: ShieldRecommendations.Pool) {
        sources[module] = pool
    }

    fun rememberTags(module: Any, missing: List<Any>) {
        if (missing.isNotEmpty() && module !in sources) tagSources[module] = missing
    }

    fun restoreViews() {
        hiddenViews.toMap().forEach { (view, visibility) ->
            if (view.visibility == View.GONE) view.visibility = visibility
        }
        hiddenViews.clear()
        ShieldRecommendations.clear()
        swaps.clear()
        sources.clear()
        tagSources.clear()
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
                        if (raw.isEmpty() || shown === raw && !rules.needsTags) related else replace(model, related, key,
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
                val rows = runCatching { ShieldHost.StoreRows(host) }
                target("书城频道") {
                    val fields = ShieldHost.Store(host)
                    val method = host.method(T.STORE, "getOldView", fields.data.type)
                    direct(area, method, onApplied = { page, rules ->
                        storeRules[page] = rules
                        val view = storeRefresh.view(page) as? ListView
                        val items = storeRefresh.items(page)
                        if (view != null && items != null && rows.isSuccess) {
                            windows[view]?.close()
                            track(view, items, rows.getOrThrow())
                        }
                    }) { store(fields, it) }
                }
                target("书城缓存重绑") {
                    val refresh = storeRefresh
                    check(after(refresh.resume, "store.resume") { chain ->
                        val page = chain.thisObject ?: return@after
                        refreshStore(refresh, page)
                        if (BookShieldFeature.rules.applies(ShieldArea.STORE) && rows.isSuccess) {
                            val view = refresh.view(page) as? ListView ?: return@after
                            val items = refresh.items(page) ?: return@after
                            track(view, items, rows.getOrThrow())
                        }
                    })
                }
                target("书城推荐标签") { watchStoreRows(rows.getOrThrow(), ShieldHost.Store(host)) }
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

    private fun ShieldHooks.track(view: ListView, list: List<*>, rows: ShieldHost.StoreRows) {
        if (!view.isAttachedToWindow) return
        val active = windows[view]
        if (active != null && active.list !== list) active.close()
        windows.getOrPut(view) { StoreWindow(view, list, rows, this) }.schedule()
    }

    // 根据宿主最终的列表顺序推进，跳过横幅、标题和其他不可换批行。
    private class StoreWindow(
        val view: ListView, val list: List<*>, val rows: ShieldHost.StoreRows, val hooks: ShieldHooks,
    ) : Runnable, View.OnAttachStateChangeListener, ViewTreeObserver.OnWindowFocusChangeListener {
        private val rules = BookShieldFeature.rules
        private val observer = view.viewTreeObserver
        private var queued = false
        private var lastEnd = -1
        private var extended = false
        private val extend = Runnable {
            extended = true
            schedule()
        }
        private var nearby = setOf<ShieldRecommendations.Pool>()
        private var fixed: Any? = null

        init {
            view.addOnAttachStateChangeListener(this)
            observer.addOnWindowFocusChangeListener(this)
        }

        fun schedule() {
            if (!queued) queued = view.post(this)
        }

        private fun active() = windows[view] === this && rules === BookShieldFeature.rules &&
            !XposedCompat.isRetiring() && view.isShown && view.hasWindowFocus() &&
            view.getGlobalVisibleRect(android.graphics.Rect())

        override fun run() {
            queued = false
            if (!active() || view.childCount == 0) return
            runCatching { advance() }.onFailure { BookShieldFeature.failed("书城提前加载", it) }
        }

        private fun advance() {
            val start = (view.lastVisiblePosition - view.headerViewsCount + 1).coerceAtLeast(0)
            val depth = rules.config.prefetch.reserve + 1
            // 先处理最近的推荐位。用户停留在首屏时也继续准备下一段，开始下滑则立即扩展。
            if (!extended && lastEnd < 0) view.postDelayed(extend, 450)
            if (!extended && lastEnd >= 0 && start > lastEnd) {
                view.removeCallbacks(extend)
                extended = true
            }
            lastEnd = start
            val limit = if (extended) depth + 3 else depth
            val next = linkedSetOf<ShieldRecommendations.Pool>()
            var firstFixed: Any? = null
            for (index in start until minOf(list.size, start + limit * 3 + 2)) {
                val item = list[index] ?: continue
                val pool = sources[item]
                if (pool != null) {
                    if (!pool.displayed && (rules.needsTags || pool.source.size < pool.target)) next += pool
                    if (next.size == limit) break
                } else if (firstFixed == null && rules.needsTags) {
                    val key = rows.recent(item) ?: item
                    if (key in tagSources) firstFixed = key
                }
            }
            for (pool in nearby - next) ShieldRecommendations.cancel(pool)
            for (pool in next - nearby) ShieldRecommendations.ahead(view, pool, hooks)
            next.firstOrNull()?.let(ShieldRecommendations::prioritize)
            nearby = next
            if (fixed === firstFixed) return
            ShieldTagLookup.cancel(this)
            fixed = firstFixed
            val missing = tagSources[firstFixed] ?: return
            ShieldTagLookup.resolve(view, hooks, rules, missing.take(depth * 2), ::active, {},
                ShieldTagLookup.Priority.AHEAD, this)
        }

        private fun reset() {
            view.removeCallbacks(this)
            view.removeCallbacks(extend)
            extended = false
            queued = false
            ShieldTagLookup.cancel(this)
            for (pool in nearby) ShieldRecommendations.cancel(pool)
            nearby = emptySet()
            fixed = null
            lastEnd = -1
        }

        fun close() {
            reset()
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(this)
            view.removeOnAttachStateChangeListener(this)
            windows.remove(view)
        }

        override fun onWindowFocusChanged(focused: Boolean) {
            if (focused) schedule() else reset()
        }

        override fun onViewDetachedFromWindow(v: View) = close()
        override fun onViewAttachedToWindow(v: View) = Unit
    }

    private fun ShieldHooks.watchStoreRows(rows: ShieldHost.StoreRows, fields: ShieldHost.Store) {
        check(intercept(rows.bind, "store.tags") { chain ->
            val view = chain.proceed() as? View ?: return@intercept null
            val rules = BookShieldFeature.rules
            if (!rules.applies(ShieldArea.STORE)) return@intercept view
            val adapter = chain.thisObject as? BaseAdapter ?: return@intercept view
            val list = rows.items(adapter) ?: return@intercept view
            val parent = chain.getArg(2) as? ListView ?: return@intercept view
            track(parent, list, rows)
            if (!rules.needsTags) return@intercept view
            val index = chain.getArg(0) as Int
            val item = list.getOrNull(index) ?: return@intercept view
            val recent = rows.recent(item)
            val key = recent ?: item
            val missing = tagSources[key] ?: return@intercept view
            fun valid() = rules === BookShieldFeature.rules && tagSources[key] === missing && list.getOrNull(index) === item &&
                view.parent === parent && view.isShown && view.windowVisibility == View.VISIBLE &&
                view.getGlobalVisibleRect(android.graphics.Rect())
            fun update() {
                val batch = batch(ShieldArea.STORE) ?: return
                if (!valid()) return
                val next = if (recent == null) batch.storeModule(fields, item) else {
                    val books = batch.flat(fields.recent, recent, "book_list")
                    if (batch.rows(fields.recent[books, "book_list"]).isNullOrEmpty()) null
                    else fields.module.copy(item).also { rows.replaceRecent(it, books) }
                }
                tagSources.remove(key)
                if (batch.hasHits) {
                    if (next == null) list.removeAt(index) else list[index] = next
                    adapter.notifyDataSetChanged()
                    batch.commit()
                }
            }
            ModuleViewTaskRegistry.post(parent) {
                if (!valid()) return@post
                runCatching {
                    ShieldTagLookup.resolve(view, this, rules, missing, ::valid, ::update)
                }.onFailure { BookShieldFeature.failed("书城推荐标签", it) }
            }
            view
        })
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

    private fun ShieldHooks.direct(
        area: ShieldArea, method: Method,
        onApplied: ((Any, ShieldRules) -> Unit)? = null,
        transform: ShieldBatch.(Any) -> Any,
    ) {
        intercept(method, method.declaringClass.name + "." + method.name) { chain ->
            val batch = batch(area) ?: return@intercept chain.proceed()
            val original = chain.getArg(0) ?: return@intercept chain.proceed()
            val display = runCatching { batch.transform(original) }.getOrElse {
                BookShieldFeature.failed(area.title, it)
                return@intercept chain.proceed()
            }
            val result = if (display === original) chain.proceed() else chain.proceed(arrayOf(display))
            if (onApplied != null) chain.thisObject?.let { onApplied(it, batch.rules) }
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
        val reader = path == T.READER_SWAP
        val children = if (reader) host.field(path.page, "booklLay") else null
        val exposure = if (reader) host.method(path.page, "setViewbook") else null
        var binding: View? = null
        var delivering: Any? = null

        fun view(callbackObject: Any?): View? {
            val holder = parent.get(callbackObject) ?: return null
            return (layout?.get(holder) ?: holder) as? View
        }

        if (path == T.GRID_SWAP) target("网格换批预取") {
            val pageName = host.field(path.page, "pageName")
            check(intercept(host.method(path.page, path.factory), "grid.ready") { chain ->
                val owner = chain.thisObject as? View ?: return@intercept chain.proceed()
                val model = source?.get(owner) ?: return@intercept chain.proceed()
                val previous = sources[model] ?: return@intercept chain.proceed()
                if (previous.candidates.size != previous.target || !previous.fresh()) return@intercept chain.proceed()
                val check = batch(previous.area) ?: return@intercept chain.proceed()
                if (sources[model] !== previous || previous.candidates.any {
                        ShieldTagLookup.missing(it, this, check.rules) != null || check.hides(it)
                    }) return@intercept chain.proceed()
                // 标题的点击统计仍由宿主处理，整批已就绪时直接使用原来的 setData。
                swaps.remove(owner)
                val next = previous.next(previous.candidates, host)
                ShieldRecommendations.prepare(owner, next, this) { selected ->
                    if (sources[model] !== previous || selected.size != next.target) return@prepare false
                    previous.books.clear()
                    previous.books.addAll(selected)
                    next.books = previous.books
                    sources[model] = next
                    binding = owner
                    try {
                        bind.invoke(owner, model, pageName.get(owner))
                    } finally {
                        binding = null
                    }
                    true
                }
                null
            })
        }
        // 新点击和复用都使上一批失效。异步阶段只持有已复制的数据，不持有 Xposed Chain。
        check(XposedCompat.hookAfter(module, create, "CWMHook.BookShield.swap.$path") { chain ->
            if (!BookShieldFeature.rules.config.active) return@hookAfter
            val request = chain.thisObject ?: return@hookAfter
            val owner = view(request) ?: return@hookAfter
            ShieldRecommendations.changing(owner)
            swaps[owner] = WeakReference(request)
        })
        check(intercept(bind, "swap.bind.$path") { chain ->
            val owner = chain.thisObject as? ViewGroup ?: return@intercept chain.proceed()
            if (binding === owner) return@intercept chain.proceed()
            restore(owner)
            swaps.remove(owner)
            ShieldRecommendations.cancel(owner)
            val data = chain.getArg(0) ?: return@intercept chain.proceed()
            val pool = (if (reader) (data as? ShieldRecommendations.ReaderBooks)?.pool else sources[data])
                ?: return@intercept chain.proceed()
            val rules = BookShieldFeature.rules
            if (!rules.applies(pool.area)) return@intercept chain.proceed()
            val prepared = ShieldRecommendations.consume(pool)
            if (prepared != null) return@intercept chain.proceed().also {
                pool.displayed = true
                prepared.commit()
            }
            val books = pool.source
            val needsCheck = rules.needsTags && books.any { ShieldTagLookup.missing(it, this, rules) != null }
            if (pool.staged == null && books.size >= pool.target && !needsCheck &&
                (!rules.needsTags || ShieldBatch(host, rules, pool.area).filter(books) === books)) {
                ShieldRecommendations.cancel(pool)
                return@intercept chain.proceed().also { pool.displayed = true }
            }

            // setData 内部会记曝光并装点击监听。先只绑定标题和空列表，留出该组原有高度。
            val page = if (reader) null else chain.getArg(1)
            val placeholder = ShieldPlaceholder(owner, path, pool.target)
            if (pool.staged == null) {
                pool.staged = books.toList()
                pool.books.clear()
            }
            fun release() {
                placeholder.release()
                pool.staged?.let { original ->
                    pool.books.clear()
                    pool.books.addAll(original)
                    pool.staged = null
                }
            }
            val result = try {
                chain.proceed()
            } catch (error: Throwable) {
                release()
                throw error
            }
            ShieldRecommendations.prepare(owner, pool, this, ::release) { selected ->
                pool.books.clear()
                pool.books.addAll(selected)
                pool.staged = null
                pool.displayed = true
                if (selected.isEmpty()) {
                    hide(owner)
                } else {
                    binding = owner
                    try {
                        if (reader) {
                            (children?.get(owner) as ViewGroup).removeAllViews()
                            bind.invoke(owner, data)
                            exposure?.invoke(owner)
                        } else bind.invoke(owner, data, page)
                    } finally {
                        binding = null
                    }
                }
                true
            }
            result
        })
        intercept(callback, path.toString()) { chain ->
            val receiver = chain.thisObject ?: return@intercept chain.proceed()
            if (delivering === receiver) return@intercept chain.proceed()
            val owner = view(receiver) ?: return@intercept chain.proceed()
            val module = source?.get(parent.get(receiver))
            val old = list.get(owner) as? MutableList<*> ?: return@intercept chain.proceed()
            val previous = if (reader) (old as? ShieldRecommendations.ReaderBooks)?.pool else sources[module]
            val area = if (reader) ShieldArea.DETAIL else previous?.area ?: return@intercept chain.proceed()
            val batch = batch(area) ?: return@intercept chain.proceed()
            if (swaps[owner]?.get() !== receiver) return@intercept null
            swaps.remove(owner)
            val original = chain.getArg(0) ?: return@intercept chain.proceed()
            val data = host.result[original, "value"] ?: return@intercept chain.proceed()
            val raw = model[data, "book_list"] as? List<*> ?: return@intercept chain.proceed()
            if (raw.isEmpty()) return@intercept chain.proceed()
            val pool = (previous ?: ShieldRecommendations.Pool(area, "书荒推荐", raw.size, ArrayList(old)))
                .next(raw, host)
            val copy = host.result.copy(original)
            val display = model.copy(data)
            host.result[copy, "value"] = display
            ShieldRecommendations.prepare(owner, pool, this) { selected ->
                if (list.get(owner) !== old) return@prepare false
                if (selected.isEmpty()) {
                    if (old.isEmpty() || batch.filter(old) !== old) hide(owner)
                    Toast.makeText(owner.context, "暂无可替换的作品", Toast.LENGTH_SHORT).show()
                    return@prepare false
                }
                val books = ArrayList(selected)
                model[display, "book_list"] = books
                binding = owner
                delivering = receiver
                try {
                    // 首次拦截没有执行原回调。确认当前代次后只交付一次，让宿主更新曝光、点击和缓存。
                    callback.invoke(receiver, copy)
                } finally {
                    delivering = null
                    binding = null
                }
                @Suppress("UNCHECKED_CAST")
                pool.books = if (path == T.GRID_SWAP) books else old as MutableList<Any?>
                if (module != null) sources[module] = pool
                if (old is ShieldRecommendations.ReaderBooks) old.pool = pool
                true
            }
            null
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
