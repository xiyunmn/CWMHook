package com.xiyunmn.cwmhook.feature.bookshield

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import com.xiyunmn.cwmhook.host.bookshield.ShieldPage
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object ShieldRanking {
    private class Numbers {
        var last = WeakReference<Any>(null)
        var rawCount = 0
        val positions = ArrayList<Int>()
    }

    private class Delivery(val adapter: Any, val batch: ShieldBatch?, val first: Boolean, val callback: Any?) {
        var received = 0
        var visible = 0
    }
    private val current = ThreadLocal<Delivery>()
    private val indexes = WeakHashMap<Any, Numbers>()

    fun clear() = indexes.clear()

    fun install(hooks: ShieldHooks, area: ShieldArea) = with(hooks) {
        val comic = area == ShieldArea.COMIC_RANK
        val page = if (comic) T.COMIC_RANK else T.RANK
        val adapter = host.field(page, "ada")
        val target = if (comic) "$page\$10" else "$page\$12"
        val callback = host.method(target, "successCallback", host.result.type)
        val api = ShieldPage(host, page, callback)
        val pageFooter = footer
        ShieldPaging.watch(this, api)
        val books = host.field(T.RANK_ADAPTER, "list")
        check(adapter.type == books.declaringClass)
        rankText(T.RANK_ADAPTER, "nameTV", tag = false)
        // 网络、当日缓存、失败后的缓存读取都在 addAll 后设置榜型，再通知适配器。
        // 只压缩页面 list，序列化缓存和原页长仍来自原始 Result。
        check(intercept(host.method(T.RANK_ADAPTER, "setType", String::class.java), "rank.append") { chain ->
            val pending = current.get()
            if (pending != null && pending.adapter === chain.thisObject) {
                @Suppress("UNCHECKED_CAST")
                val list = books.get(pending.adapter) as MutableList<Any>
                compact(pending, list)
            }
            chain.proceed()
        })
        val getList = host.method(page, "getList")
        for (method in listOf(callback, host.method(page, "getCacheList"), getList)) {
            intercept(method, "rank.${area.name}.${method.name}") { chain ->
                val request = chain.thisObject.takeIf { method == callback }
                val fragment = (if (request != null) api.owner.get(request) else chain.thisObject)
                    ?: return@intercept chain.proceed()
                if (request != null && ShieldPaging.obsolete(api, fragment, request)) return@intercept null
                val ada = adapter.get(fragment) ?: return@intercept chain.proceed()
                val batch = batch(area)
                if (batch == null && ada !in indexes) return@intercept chain.proceed()
                val previous = current.get()
                val delivery = Delivery(ada, batch, api.index(fragment) == 0, request)
                current.set(delivery)
                try {
                    val result = chain.proceed()
                    if (batch != null && delivery.received > 0) {
                        batch.commit()
                        if (method == callback || method == getList) {
                            ShieldPaging.delivered(api, pageFooter, fragment, request, batch, delivery.received, delivery.visible)
                        }
                    }
                    result
                } finally {
                    if (previous == null) current.remove() else current.set(previous)
                }
            }
        }
    }

    private fun compact(delivery: Delivery, list: MutableList<Any>) {
        val adapter = delivery.adapter
        val old = indexes[adapter]
        val numbers = if (!delivery.first && old != null && (old.positions.isEmpty() ||
            list.getOrNull(old.positions.lastIndex) === old.last.get())) old else Numbers()
        val start = numbers.positions.size
        val size = list.size - start
        if (size <= 0) {
            if (delivery.first) indexes.remove(adapter)
            return
        }
        val tail = list.subList(start, list.size)
        val positions = ArrayList<Int>(size)
        val visible = delivery.batch?.filterPage(tail, delivery.callback, positions) ?: tail
        delivery.received = size
        delivery.visible = visible.size
        if (delivery.batch == null) for (index in 1..size) positions += index
        if (visible !== tail) {
            tail.clear()
            list.addAll(visible.filterNotNull())
        }
        positions.forEach { numbers.positions += numbers.rawCount + it }
        numbers.rawCount += size
        numbers.last = WeakReference(list.lastOrNull())
        indexes[adapter] = numbers
    }

    fun installTags(hooks: ShieldHooks) = with(hooks) {
        val callback = host.callback(T.TAG_RANK)
        val parent = host.field(callback.declaringClass.name, "this\$0")
        val adapter = host.field(parent.type.name, "rankbookAda")
        val model = host.model(T.SEARCH_RANK, "book_list")
        rankText(T.TAG_ADAPTER, "posTv", tag = true)
        intercept(callback, "tag.rank") { chain ->
            val ada = adapter.get(parent.get(chain.thisObject)) ?: return@intercept chain.proceed()
            indexes.remove(ada)
            val batch = batch(ShieldArea.TAG) ?: return@intercept chain.proceed()
            val result = chain.getArg(0) ?: return@intercept chain.proceed()
            val data = host.result[result, "value"] ?: return@intercept chain.proceed()
            val source = model[data, "book_list"] as? List<*> ?: return@intercept chain.proceed()
            val numbers = Numbers()
            val visible = batch.filter(source, preservePage = true, numbers.positions)
            if (visible === source) return@intercept chain.proceed().also { batch.commit() }
            val copy = host.result.copy(result)
            host.result[copy, "value"] = model.copy(data).also { model[it, "book_list"] = visible }
            indexes[ada] = numbers
            chain.proceed(arrayOf(copy)).also { batch.commit() }
        }
    }

    // 绑定阶段只查预先生成的原名次。点击与曝光沿用可见位置，票数等其他指标照常显示。
    private fun ShieldHooks.rankText(owner: String, name: String, tag: Boolean) {
        val id = checkNotNull(HostProcessInspector.currentApplication()).resources.getIdentifier(name, "id", NOVEL)
        check(id != 0)
        val bind = host.method(owner, "getView", Integer.TYPE, View::class.java, ViewGroup::class.java)
        check(intercept(bind, "rank.label.$name") { chain ->
            val view = chain.proceed() as? View ?: return@intercept null
            val index = chain.getArg(0) as Int
            val rank = indexes[chain.thisObject]?.positions?.getOrNull(index) ?: return@intercept view
            if (rank == index + 1) return@intercept view
            val label = view.findViewById<TextView>(id) ?: return@intercept view
            val value = label.text.toString()
            if (tag) {
                if (value == (index + 1).toString()) label.text = rank.toString()
            } else {
                val old = "第${index + 1}名"
                if (value.endsWith(old)) label.text = value.dropLast(old.length) + "第${rank}名"
            }
            view
        })
    }
}
