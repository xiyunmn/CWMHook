package com.xiyunmn.cwmhook.host.bookshield

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.config.bookshield.RuleKind
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.feature.bookshield.ShieldBook
import com.xiyunmn.cwmhook.feature.bookshield.ShieldRules
import com.xiyunmn.cwmhook.feature.bookshield.shieldKind
import com.xiyunmn.cwmhook.feature.bookshield.shieldTags
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.host.HostSymbols
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.advancedsearch.SearchDetailSample
import com.xiyunmn.cwmhook.host.advancedsearch.SearchResponse
import java.lang.reflect.Modifier

// 仅复制指定交付入口的 DTO，写入的容器由调用方另建。保留 Result 的消息、状态与其余字段。
internal class DisplayModel(val type: Class<*>, vararg required: String) {
    private val enclosing = if (type.isMemberClass && !Modifier.isStatic(type.modifiers)) {
        type.getDeclaredField("this\$0").apply { isAccessible = true }
    } else null
    private val constructor = (if (enclosing == null) type.getDeclaredConstructor()
        else type.getDeclaredConstructor(enclosing.type)).apply { isAccessible = true }
    private val fields = generateSequence(type) { it.superclass }.takeWhile { it != Any::class.java }
        .flatMap { it.declaredFields.asSequence() }
        .filterNot { Modifier.isStatic(it.modifiers) }
        .onEach { it.isAccessible = true }.toList()
    private val named = required.associateWith { name -> fields.single { it.name == name } }

    fun copy(source: Any): Any {
        require(source.javaClass == type)
        val copy = if (enclosing == null) constructor.newInstance() else constructor.newInstance(enclosing.get(source))
        for (field in fields) field.set(copy, field.get(source))
        return copy
    }

    operator fun get(owner: Any, key: String): Any? = named.getValue(key).get(owner)
    operator fun set(owner: Any, key: String, value: Any?) = named.getValue(key).set(owner, value)
}

internal class ShieldHost(val loader: ClassLoader) : HostSymbols(loader) {
    val book = type("$NOVEL.task.data.common.BookInfo")
    val result = model("task.newtask.Result", "value")
    private val id = book.getMethod("getBook_id")
    private val author = book.getMethod("getAuthor_name")
    private val title = book.getMethod("getBook_name")
    private val cover = runCatching { book.getMethod("getCover") }.getOrNull()
    fun cover(item: Any) = if (book.isInstance(item)) cover?.invoke(item) as? String else null
    private val category = book.getMethod("getCategory_index")
    private val kind = book.getMethod("getBook_type")
    private val words = book.getMethod("getTotal_word_count")
    private val tags = runCatching { SearchDetailSample(loader) }.getOrNull()

    fun model(path: String, vararg keys: String) = DisplayModel(type("$NOVEL.$path"), *keys)

    fun delivery(path: ShieldTargets.Delivery): HostCallbacks.Binding = when (path) {
        ShieldTargets.RELATED -> {
            val source = callback(path.page, path.factory, "subscribeActual", type("io.reactivex.Observer"))
            success(source.type.name, "subscribeActual")
        }
        ShieldTargets.READER_SWAP, ShieldTargets.EDITOR_SWAP -> {
            val click = callback(path.page, path.factory, "onClick", View::class.java)
            success(click.type.name, "onClick")
        }
        else -> success(path.page, path.factory)
    }

    fun searchLongClick() = HostCallbacks.resolve(
        type(ShieldTargets.SEARCH_LONG), "getView", "onLongClick", View::class.java, returns = java.lang.Boolean.TYPE,
    )

    fun id(item: Any?) = if (book.isInstance(item)) (id.invoke(item) as? String)?.trim()
        ?.takeIf(BookShieldConfig::validId) else null

    fun read(item: Any, bookId: String, rules: ShieldRules? = null, known: ShieldBook? = null): ShieldBook {
        val novel = (rules == null || rules.needsCategory || rules.needsWords) && kind.invoke(item) == "1"
        return ShieldBook(
            bookId,
            known?.title?.takeIf(String::isNotEmpty)
                ?: if (rules == null || rules.needsTitle) (title.invoke(item) as? String).orEmpty() else "",
            known?.author?.takeIf(String::isNotEmpty)
                ?: if (rules == null || rules.needsAuthor) (author.invoke(item) as? String).orEmpty() else "",
            known?.category ?: if (novel && (rules == null || rules.needsCategory)) category.invoke(item) as? String else null,
            known?.tags?.takeIf { it.isNotEmpty() }
                ?: if (rules == null || rules.needsTags) tags?.read(item)?.shieldTags().orEmpty() else emptySet(),
            known?.words ?: if (novel && (rules == null || rules.needsWords)) words.invoke(item) as? Long else null,
        )
    }

    class Detail(host: ShieldHost) {
        private val page = CiweiMaoClasses.BOOK_DETAIL_ACTIVITY
        private val top = CiweiMaoClasses.BOOK_INFO_TOP_LAYOUT
        val bind = host.method(top, "setBookInfo", host.book, String::class.java, String::class.java,
            host.type("$NOVEL.task.data.common.ReaderInfo"))
        val resume = host.method(page, "onResume")
        val destroy = host.method(page, "onDestroy")
        val header = host.field(page, "bookInfoTop")
        val name = host.field(top, "bookName")
        val info = host.field(top, "bookInfo")
        val bookId = host.field(page, "bookID")
    }

    class LongPress(host: ShieldHost, path: String) {
        private val owner = "$NOVEL.activity.$path"
        private val target = HostCallbacks.resolve(
            host.type(owner), "getModuleView", "onItemLongClick", AdapterView::class.java, View::class.java,
            Integer.TYPE, java.lang.Long.TYPE, returns = java.lang.Boolean.TYPE,
        )
        val method = target.method
        val activity = target.owner
        val books = host.field(target.type.name, "val\$book_list")
    }

    class Store(host: ShieldHost) {
        val news = listOf("ciweicat_new_book_list_ios_new", "ciweicat_new_book_list", "ciweicat_up_book_list")
        val data = host.model(ShieldTargets.STORE_DATA, "module_list", *news.toTypedArray())
        val module = host.model("task.data.common.RecommendModuleInfo", "module_type", "module_id",
            "pic_book_info", "pic_book_list", "txt_book_list", "des_book_list", "editor_module",
            "boss_module", "middle", "page", "module_title", "right_button_type")
        val recent = host.model("task.data.bookcity.NewbookList", "book_list")
        val editor = host.model("activity.frame.recomwndData.EditorData", "des_book_list", "change_button_type")
        val boss = host.model("activity.frame.recomwndData.BossData", "des_book_list", "change_button_type", "right_button_type")
    }

    class StoreRows(host: ShieldHost) {
        private val adapter = host.field(ShieldTargets.STORE, "ada").type
        val bind = host.method(adapter.name, "getView", Integer.TYPE, View::class.java, ViewGroup::class.java)
        private val list = host.field(adapter.name, "list")
        private val recent = host.field(ShieldTargets.MODULE, "newbook_List")

        init {
            check(BaseAdapter::class.java.isAssignableFrom(adapter) && bind.returnType == View::class.java)
        }

        @Suppress("UNCHECKED_CAST")
        fun items(owner: BaseAdapter) = list.get(owner) as? MutableList<Any?>
        fun recent(module: Any) = recent.get(module)
        fun replaceRecent(module: Any, books: Any) { recent.set(module, books) }
    }

    class BookTags(host: ShieldHost) {
        private val tasks = HostBookTasks(host.loader)
        private val task = host.type("$NOVEL.activity.booktag.task.GetTagListTask")
        private val list = host.method("$NOVEL.activity.booktag.task.TagListData", "getBook_tag_list")
        private val tag = host.type("$NOVEL.activity.booktag.task.TagNewData")
        private val name = tag.getMethod("getTag_name")
        private val type = tag.getMethod("getTag_type")

        // 接口 180 仅传书号时返回该书的标签。宿主作品印象页另传 impression_only=1。
        fun request(context: Context, receive: (Set<Pair<RuleKind, String>>?) -> Unit) =
            tasks.Request(context.applicationContext, task) { result ->
                receive(runCatching {
                    val data = tasks.value(result) ?: return@runCatching null
                    val entries = list.invoke(data) as? List<*> ?: return@runCatching null
                    buildSet<Pair<RuleKind, String>> {
                        for (entry in entries) {
                            if (!tag.isInstance(entry)) continue
                            val label = SearchResponse.tagName(name.invoke(entry) as? String) ?: continue
                            val code = type.invoke(entry) as? String
                            val kind = if (code == "3") RuleKind.IMPRESSION else SearchResponse.tagType(code).shieldKind
                            add(kind to label)
                        }
                    }
                }.getOrNull())
            }
    }

    /** 书城可能在保存规则或热重载前就已加载。只重建正文展示列表，沿用宿主已取得的数据。 */
    class StoreRefresh(host: ShieldHost) {
        val resume = host.method(ShieldTargets.STORE, "onResume")
        private val pages = host.field(CiweiMaoClasses.RECOMMEND_FRAGMENT, "fragmentList")
        private val fragment = host.type(ShieldTargets.STORE)
        private val data = host.field(ShieldTargets.STORE, "data")
        private val rows = host.field(ShieldTargets.STORE, "list")
        private val adapter = host.field(ShieldTargets.STORE, "ada")
        private val list = host.field(ShieldTargets.STORE, "lv")
        private val bind = host.method(ShieldTargets.STORE, "getOldView", data.type)

        fun view(page: Any) = list.get(page) as? View
        fun items(page: Any) = rows.get(page) as? List<*>

        fun forEachPage(activity: Activity, action: (Any) -> Unit) {
            if (activity.javaClass.name != CiweiMaoClasses.MAIN_FRAME_ACTIVITY || activity.isDestroyed || activity.isFinishing) return
            val store = HostProcessInspector.attachedFragment(activity, pages.declaringClass.name) ?: return
            val children = pages.get(store) as? List<*> ?: return
            for (page in children) {
                if (page == null || !fragment.isInstance(page)) continue
                val view = list.get(page) as? View ?: continue
                if (!view.isAttachedToWindow) continue
                action(page)
            }
        }

        fun refresh(page: Any) {
            val source = data.get(page) ?: return
            val target = adapter.get(page) as? BaseAdapter ?: return
            @Suppress("UNCHECKED_CAST")
            val items = rows.get(page) as? MutableList<Any?> ?: return
            if (items.isEmpty() || target.count != items.size) return
            // getOldView 使用 addAll，重新绑定前要清除旧行。失败时恢复原位置对应的完整列表。
            val original = items.toList()
            items.clear()
            try {
                bind.invoke(page, source)
            } catch (error: Exception) {
                items.clear()
                items.addAll(original)
                target.notifyDataSetChanged()
                throw error
            }
        }
    }

    class Change(host: ShieldHost) {
        private val tasks = HostBookTasks(host.loader)
        private val task = host.type("$NOVEL.task.task.bookcity.GetchangeTask")
        private val data = host.model(ShieldTargets.CHANGE, "book_list")

        fun request(view: View, receive: (List<*>?) -> Unit) =
            tasks.Request(view.context.applicationContext, task) { result ->
                receive(runCatching { tasks.value(result)?.let { data[it, "book_list"] as? List<*> } }.getOrNull())
            }
    }

    class Banners(host: ShieldHost) {
        val data = host.model(ShieldTargets.STORE_DATA, "carousel_list", "trumpet_list")
        val carousel = host.model("task.data.common.CarouselInfo", "carousel_type", "book_id", "book_info")
        val trumpet = host.model("task.data.common.TrumpetInfo", "trumpet_type", "book_id")
    }
}
