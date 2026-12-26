package com.xiyunmn.cwmhook.host.bookshield

import android.widget.AdapterView
import android.view.View
import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.feature.bookshield.ShieldBook
import com.xiyunmn.cwmhook.feature.bookshield.ShieldRules
import com.xiyunmn.cwmhook.feature.bookshield.shieldTags
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.HostCallbacks
import com.xiyunmn.cwmhook.host.HostSymbols
import com.xiyunmn.cwmhook.host.HostBookTasks
import com.xiyunmn.cwmhook.host.advancedsearch.SearchDetailSample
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
