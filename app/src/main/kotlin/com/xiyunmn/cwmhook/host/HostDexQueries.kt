package com.xiyunmn.cwmhook.host

import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics.ResolutionFailure
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.BASE_TASK_NEW
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.BOOK_DETAIL_ACTIVITY
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.BOOK_SHELF_FRAGMENT
import com.xiyunmn.cwmhook.host.CiweiMaoClasses.READER_ACTIVITY
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T
import com.xiyunmn.cwmhook.host.library.LibraryActionsHost
import com.xiyunmn.cwmhook.host.performance.ShelfRefreshHost
import com.xiyunmn.cwmhook.host.performance.StartupHost
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData

/** 从具名业务方法出发，只遍历其实际构造的监听器。所有 DexKit 对象在扫描结束时释放。 */
internal class HostDexQueries(private val bridge: DexKitBridge) {
    private val entries = linkedMapOf<String, List<String>>()
    private val workers = mutableListOf<MethodData>()
    // 同一接口还被其他页面调用。限定发起页面、确切任务，以及成功/失败交付链。
    private val tasks = buildMap {
        for (page in listOf(T.WORKS, T.SEARCH, T.TAG, T.CATEGORY)) {
            put(page.page + "#" + page.factory, LibraryActionsHost.CATEGORY_BOOK_LIST_TASK)
        }
        for (query in ShelfRefreshHost.Query.entries) {
            put("$BOOK_SHELF_FRAGMENT#${query.factory}", "$NOVEL.task.task.${query.task}")
        }
        put("$BOOK_SHELF_FRAGMENT#getLookPoint", "$NOVEL.task.task.bookshelf.GetLookPointTask")
        put("$BOOK_SHELF_FRAGMENT#loadAllShelfData", "$NOVEL.task.task.bookshelf.GetShelfListTask")
    }
    private var complete = true
    class Result(val entries: Map<String, List<String>>, val complete: Boolean)

    fun scan(): Result {
        val factories = factories()
        for ((owner, names) in factories) {
            runCatching { inspect(owner, names) }.onFailure {
                complete = false
                ModuleFileLogger.w("CWMHook.DexKit", "Failed to inspect $owner", it)
            }
        }
        runCatching { catalogQueries() }.onFailure {
            complete = false
            ModuleFileLogger.w("CWMHook.DexKit", "Failed to inspect catalog queries", it)
        }
        if (entries.isEmpty()) throw ResolutionFailure("未找到宿主业务方法体")
        if (workers.size == StartupHost.workers.size && StartupHost.workers.all { entries["worker.$it"]?.size == 1 }) {
            val shared = workers.map { method ->
                method.invokes.filter { it.descriptor.endsWith("(Ljava/lang/Object;)V") }
                    .map { "${it.className}|${it.name}" }.toSet()
            }.reduce { left, right -> left intersect right }
            if (shared.isNotEmpty()) entries["responseLog"] = shared.toList()
        }
        return Result(entries, complete && isComplete(entries))
    }

    // 具名 DAO 的签名无法体现筛选条件。宿主改变任一查询时，仅停用依赖该语义的路径。
    private fun catalogQueries() {
        val methods = bridge.getClassData("$NOVEL.dao.CatalogDao")?.methods ?: return
        fun verify(name: String, strings: Set<String>, operations: List<String>) {
            val query = methods.singleOrNull { it.name == name } ?: return
            val calls = query.invokes.map { it.name }
            if (query.usingStrings.toSet() == strings && calls == operations) record("catalog.verified", name)
        }
        val columns = setOf("catalog1", "book_id = ?", "division_id = ?", "chapter_index")
        verify("getChapterInfo_division", columns + setOf("is_valid = ?", "1"),
            listOf("from", "where", "and", "and", "orderByAsc", "<init>", "bpQuery"))
        verify("getChapterInfo_divisionDesc", columns,
            listOf("from", "where", "and", "orderByDesc", "<init>", "bpQuery"))
        verify("is_chapter_exists", setOf("catalog1", "chapter_id = ?"),
            listOf("from", "where", "<init>", "bpQuery", "isEmpty"))
    }

    companion object {
        private fun factories(): Map<String, Set<String>> {
            val factories = linkedMapOf<String, MutableSet<String>>()
            fun add(owner: String, vararg methods: String) {
                factories.getOrPut(owner) { linkedSetOf() }.addAll(methods)
            }
            for (delivery in T.all) add(delivery.page, delivery.factory)
            add(BASE_TASK_NEW, "<init>", "getC", "getCS", "uploadC", "getAuthor", "uploadAuthorC", "getGzip")
            add(CiweiMaoClasses.WELCOME_ACTIVITY, "regIn")
            add(CiweiMaoClasses.MAIN_FRAME_ACTIVITY, "checkVersion")
            add(BOOK_SHELF_FRAGMENT, "getNew", "getSign", "loadAllShelfData", "onCreateView",
                "refreshShelfList", "updateShelfBookList", "showBookPop", "onDelete", "moveTo")
            add(BOOK_DETAIL_ACTIVITY, "getBookData", "getData", "getModuleView")
            add(READER_ACTIVITY, "<init>", "exit", "findView", "getmarkList", "onCreate",
                "parserSpecificChapter", "setReadProgress", "setTypeFace", "updateParagraphJianTie", "reloadJiantie")
            add("$NOVEL.activity.bookshelf.reader.ReadCompleteActivity", "getActivity", "getModuleView")
            add("$NOVEL.activity.bookshelf.reader.catalog.FragmentBookmark", "getNetList")
            add("$NOVEL.activity.bookshelf.reader.comic.ComicReadActivity", "initView")
            add("$NOVEL.activity.bookshelf.reader.page2.views.PageScrollView", "init")
            add("$NOVEL.activity.my.pay.PayView", "getAllCouponList")
            add("$NOVEL.activity.search.SearchActivity", "<init>", "getSearchBlist", "getSearchBook", "init")
            add("$NOVEL.activity.search.SearchBookFrag", "getBlist")
            add(T.SEARCH_LONG, "getView")
            return factories
        }

        // 按同一规则检查扫描结果和持久化数据，缺少某组或某组只有部分成员均需重建。
        fun isComplete(entries: Map<String, List<String>>): Boolean {
            for ((owner, names) in factories()) {
                if (names.any { entries["$owner#$it"].isNullOrEmpty() }) return false
            }
            val roles = listOf(
                "shelf.move", "shelf.top", "shelf.detail", "shelf.delete", "reader.exit",
                "reader.retry", "dispatch", "responseLog", "scroll.leaving",
            )
            if (roles.any { entries[it]?.size != 1 }) return false
            if (StartupHost.workers.any { entries["worker.$it"]?.size != 1 }) return false
            val colors = entries["reader.color"] ?: return false
            return colors.distinct().size == ThemeColorHost.colorViews.size &&
                colors.all { it in entries["$READER_ACTIVITY#setTypeFace"].orEmpty() }
        }
    }

    private fun requests(method: MethodData, task: String): Boolean {
        if (method.returnTypeName != "void") return false
        val calls = method.invokes
        if (calls.none { it.isConstructor && it.className == task }) return false
        val base = calls.filter { it.className == BASE_TASK_NEW || it.className == task }.map { it.name }
        return "execute" in base && "setAsyncTaskSuccessCallback" in base && "setAsyncTaskFailCallback" in base
    }

    // 只有全量同步会在分组成功回调中接着创建各组的书籍任务。
    private fun loadsGroupBooks(method: MethodData): Boolean? {
        val callbacks = method.invokes.filter {
            it.isConstructor && it.className.startsWith("$BOOK_SHELF_FRAGMENT\$")
        }.map { it.className }.distinct()
        val success = callbacks.mapNotNull { name ->
            bridge.getClassData(name)?.methods?.singleOrNull { it.name == "successCallback" }
        }.singleOrNull() ?: return null
        if (success.opCodes.isEmpty()) return null
        return success.invokes.any { it.isConstructor && it.className == "$NOVEL.task.task.bookshelf.GetShelfBookListTask" }
    }

    private fun requestFactory(methods: List<MethodData>, task: String, factory: String): MethodData? {
        val args = if (factory == "updateShelfBookList") listOf("java.lang.String") else emptyList()
        return methods.filter { method ->
            method.isMethod && method.paramTypeNames == args && requests(method, task)
        }.filter { method ->
            when (factory) {
                "loadAllShelfData" -> loadsGroupBooks(method) == true
                "refreshShelfList" -> loadsGroupBooks(method) == false
                else -> true
            }
        }.singleOrNull()
    }

    private fun inspect(owner: String, names: Set<String>) {
        val methods = bridge.getClassData(owner)?.methods ?: return
        for (factory in names) {
            val key = "$owner#$factory"
            val task = tasks[key]
            val named = methods.filter { it.name == factory }
            val methodsForRole = if (task == null) named else {
                val method = requestFactory(methods, task, factory) ?: continue
                if (method.name != factory) entries["alias:$key"] = listOf(method.name)
                listOf(method)
            }
            val callbacks = methodsForRole.flatMap { it.invokes }
                .filter { it.isConstructor && it.className.startsWith("$owner\$") }
                .map { it.className }.distinct()
            if (callbacks.isEmpty()) continue
            entries[key] = callbacks
            val nested = when (factory) {
                "getBookData", "getLongCommentList" -> "subscribeActual"
                "getSearchBook", "loadAllShelfData" -> "successCallback"
                "moveTo" -> "onItemClick"
                "setData", "init" -> if (owner == T.EDITOR_SWAP.page || owner == T.READER_SWAP.page) "onClick" else null
                "parserSpecificChapter", "getC" -> "run"
                "<init>" -> if (owner == BASE_TASK_NEW) "resultNullCallback" else null
                else -> null
            }
            if (nested != null) {
                for (type in callbacks) inspect(type, setOf(nested))
                if (callbacks.none { "$it#$nested" in entries }) complete = false
            }
            for (type in callbacks) {
                when {
                    owner == BASE_TASK_NEW -> network(type, factory)
                    factory == "showBookPop" || factory == "findView" || factory == "exit" ||
                        factory == "setTypeFace" -> clicks(type, factory)
                    owner.endsWith(".PageScrollView") -> scroll(type, owner)
                    factory == "run" && owner.startsWith("$BASE_TASK_NEW\$") -> {
                        val run = bridge.getClassData(type)?.methods?.singleOrNull { it.name == "run" } ?: continue
                        if (run.invokes.any { it.className == BASE_TASK_NEW && it.name == "getData" }) {
                            record("dispatch", type)
                        }
                    }
                }
            }
        }
    }

    private fun record(role: String, value: String) {
        entries[role] = (entries[role].orEmpty() + value).distinct()
    }

    private fun network(type: String, factory: String) {
        val run = bridge.getClassData(type)?.methods?.singleOrNull { it.name == "run" } ?: return
        if ("====>" !in run.usingStrings) return
        workers.add(run)
        record("worker.$factory", type)
    }

    private fun clicks(type: String, factory: String) {
        val click = bridge.getClassData(type)?.methods?.singleOrNull {
            it.name == "onClick" || it.name == "onMultiClick"
        } ?: return
        val calls = click.invokes.map { it.name }.toSet()
        val role = when (factory) {
            "showBookPop" -> when {
                "onDelete" in calls -> "shelf.delete"
                "setTop" in calls && "getTop_time" in calls -> "shelf.top"
                "startActivity" in calls && "getBook_Id" in calls -> "shelf.detail"
                "getShelfInfoList" in calls -> "shelf.move"
                else -> null
            }
            "setTypeFace" -> if ("setColorStyle" in calls && "switchSkinMode" in calls) "reader.color" else null
            "exit" -> if ("recordHistory" in calls && "finish" in calls && "addShelf" !in calls) "reader.exit" else null
            "findView" -> if ("checkAuth" in calls && "isNetworkAvailable" in calls) "reader.retry" else null
            else -> null
        }
        if (role != null) record(role, type)
    }

    private fun scroll(type: String, page: String) {
        val scroll = bridge.getClassData(type)?.methods?.singleOrNull { it.name == "onScroll" } ?: return
        for (call in scroll.invokes) {
            if (call.className != page || call.returnTypeName != "boolean" || call.paramTypeNames != listOf(page)) continue
            if (call.usingFields.any { it.field.className == page && it.field.name == "isGO" }) {
                record("scroll.leaving", call.name)
            }
        }
    }
}
