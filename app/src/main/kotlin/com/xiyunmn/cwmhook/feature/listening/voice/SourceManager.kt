package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.CheckBox
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.nio.ByteBuffer

internal class SourceManager(private val manager: VoiceManager) {
    private val window = manager.window
    private val activity = window.activity
    private val sources get() = manager.sources

    fun manage(id: String, source: OnlineSource) {
        val menu = window.child(source.name)
        menu.note(source.domain)
        menu.actions(
            "编辑" to { menu.close(); edit(id, JSONObject(source.json)) },
            "复制" to { menu.close(); edit(null, JSONObject(source.json).put("name", copyName(source.name))) },
            "导出" to { menu.close(); export(listOf(source)) },
            "删除" to {
                menu.confirm("删除朗读源？", "使用此来源的设置将恢复默认或跟随全局。", "删除") {
                    manager.update(mapOf(id to null)) { menu.close() }
                }
            },
        )
        menu.open()
    }

    private fun copyName(name: String): String {
        val base = name.take(56)
        val names = sources.values.map { it.name }.toSet()
        return generateSequence(1) { it + 1 }.map { "$base 副本 $it" }.first { it !in names }
    }

    fun edit(id: String? = null, original: JSONObject = JSONObject(), repair: ((OnlineSource) -> Unit)? = null) {
        val form = window.child(if (id == null && repair == null) "新增朗读源" else "编辑朗读源")
        val extra = JSONObject(original.toString())
        val name = form.field(extra.remove("name")?.toString().orEmpty(), "名称")
        form.section("HTTPS 地址与请求选项")
        val url = form.field(extra.remove("url")?.toString().orEmpty(), "https://…?text={{speakText}}&speed={{speakSpeed}}", true)
        form.note("支持 GET 或在地址后追加逗号及 POST 选项。speakSpeed 正常为 10，除以 10 得倍率。")
        form.section("其他 Legado 字段 · JSON")
        val settings = form.field(
            if (extra.length() == 0) "" else extra.toString(2),
            """{"header":{},"concurrentRate":"500","contentType":"audio/mpeg"}""",
            true,
        )
        form.note("请求头和密钥保存在本机。导出时会隐藏敏感参数。")
        fun validate(action: (OnlineSource) -> Unit) {
            val details = settings.text.toString().ifBlank { "{}" }
            val address = url.text.toString().trim()
            val title = name.text.toString().trim()
            VoiceTasks.run({
                val obj = parseVoiceJson(details) as? JSONObject ?: invalid("其他字段需要 JSON 对象")
                OnlineSource.parse(obj.put("name", title).put("url", address))
            }) { result ->
                if (!form.alive) return@run
                result.onSuccess(action).onFailure { activity.notice(it.displayProblem()) }
            }
        }
        form.actions(
            "试听" to { validate(manager::sample) },
            (if (repair == null) "保存" else "返回预览") to {
                validate { source ->
                    if (repair != null) {
                        form.close()
                        repair(source)
                        return@validate
                    }
                    val existing = sources.entries.find { it.value.name == source.name }
                    when {
                        existing != null && existing.key != id && id != null -> activity.notice("名称已使用，请换一个名称")
                        existing != null && id == null -> form.confirm(
                            "覆盖同名朗读源？", existing.value.domain + "\n将替换为\n" + source.domain, "覆盖",
                        ) { manager.update(mapOf(existing.key to source)) { form.close() } }
                        else -> manager.update(mapOf((id ?: VoiceStore.newId()) to source)) { form.close() }
                    }
                }
            },
            footer = true,
        )
        form.open()
    }

    fun chooseImport() {
        val menu = window.child("导入朗读源")
        menu.note("选择 JSON 对象或数组，预览后再决定导入哪些。")
        menu.actions("剪贴板" to {
            menu.close()
            val raw = runCatching {
                activity.getSystemService(ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.text?.toString()
            }.getOrNull()
            if (raw.isNullOrBlank()) activity.notice("剪贴板没有可读文本")
            else VoiceTasks.run({ importVoices(raw) }) { result ->
                if (!window.alive) return@run
                result.onSuccess { preview(it) }.onFailure { activity.notice(it.displayProblem()) }
            }
        }, "文件" to {
            menu.close()
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/*", "application/octet-stream"))
            }
            val target = WeakReference(this)
            ModuleFilePicker.launch(activity, ModuleFilePicker.Request.VOICE_IMPORT, intent) { context, data ->
                try {
                    val items = readSources(context, data?.data)
                    ModuleFilePicker.Result("已读取 " + items.size + " 项") { target.get()?.preview(items) }
                } catch (e: Exception) {
                    ModuleFilePicker.Result(e.displayProblem())
                }
            }
        })
        menu.open()
    }

    private fun preview(items: List<VoiceCandidate>, selection: Set<Int>? = null) {
        if (!window.alive) return
        val panel = window.child("预览导入 · " + items.size + " 项")
        val existing = sources.entries.associateBy { it.value.name }
        val checked = mutableMapOf<String, CheckBox>()
        val selected = linkedMapOf<String, OnlineSource>()
        for ((index, item) in items.withIndex()) {
            val source = item.source
            val prefix = (index + 1).toString() + ". "
            if (source == null) {
                val original = item.original
                val title = (original?.opt("name") as? String)?.take(64).orEmpty()
                val description = prefix + title + "\n" + item.error
                if (original == null) panel.note(description)
                else panel.row(description, "修正" to {
                    edit(null, original) { fixed ->
                        if (!panel.alive) return@edit
                        val updated = items.toMutableList()
                        updated[index] = VoiceCandidate(fixed, null, null)
                        val keep = items.indices.filter { items[it].source in selected.values }.toMutableSet()
                        if (fixed.name !in selected) keep.add(index)
                        panel.close()
                        preview(updated, keep)
                    }
                })
                continue
            }
            val name = source.name
            val old = existing[name]
            val check = CheckBox(activity).apply {
                setTextColor(panel.palette.primaryText)
                text = prefix + name + (if (old != null) " · 已有同名" else "")
                setOnCheckedChangeListener { _, enabled ->
                    if (enabled) {
                        checked[name]?.isChecked = false
                        checked[name] = this
                        selected[name] = source
                    } else {
                        checked.remove(name)
                        selected.remove(name)
                    }
                }
                isChecked = selection?.contains(index) ?: !checked.containsKey(name)
            }
            panel.body.addView(check)
            panel.row(source.domain, "试听" to { manager.sample(source) })
        }
        fun save(includeConflicts: Boolean) {
            val changes = selected.values.filter { includeConflicts || it.name !in existing }
                .associateBy { existing[it.name]?.key ?: VoiceStore.newId() }
            if (changes.isEmpty()) activity.notice("没有可导入的项目")
            else manager.update(changes) { panel.close() }
        }
        if (items.any { it.source != null }) panel.actions("导入所选" to {
            val conflicts = selected.keys.intersect(existing.keys)
            if (conflicts.isEmpty()) save(false)
            else {
                val prompt = panel.child("确认覆盖同名朗读源")
                conflicts.forEach { name ->
                    prompt.section(name)
                    prompt.note(existing.getValue(name).value.domain + " → " + selected.getValue(name).domain)
                }
                prompt.actions(
                    "跳过同名" to { prompt.close(); save(false) },
                    "覆盖并导入" to { prompt.close(); save(true) },
                    footer = true,
                )
                prompt.open()
            }
        }, footer = true)
        panel.open()
    }

    fun export(list: List<OnlineSource>) {
        if (list.isEmpty()) return activity.notice("暂无可导出的朗读源")
        val menu = window.child("脱敏导出 · " + list.size + " 项")
        menu.note("保留名称、域名和请求模板。请求头值、私有路径及非常用参数将替换为 __REDACTED__，再次使用前请补齐。")
        fun prepare(action: (String) -> Unit) {
            VoiceTasks.run({
                val array = JSONArray()
                list.forEach { array.put(it.exported()) }
                val value = if (list.size == 1) array.getJSONObject(0).toString() else array.toString()
                if (value.toByteArray().size > OnlineSource.MAX_BYTES) invalid("导出内容过大，请分开导出")
                value
            }) { result ->
                if (!menu.alive) return@run
                menu.close()
                result.onSuccess(action).onFailure { activity.notice(it.displayProblem()) }
            }
        }
        menu.actions("剪贴板" to {
            prepare { value ->
                runCatching {
                    val clipboard = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
                    clipboard.setPrimaryClip(ClipData.newPlainText("朗读源", value))
                }.onSuccess { activity.notice("已复制脱敏配置") }.onFailure { activity.notice("写入剪贴板失败") }
            }
        }, "文件" to {
            prepare { value ->
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "朗读源.json")
                }
                ModuleFilePicker.launch(activity, ModuleFilePicker.Request.VOICE_EXPORT, intent) { context, data ->
                    val message = runCatching {
                        val uri = checkNotNull(data?.data).also { require(it.scheme == "content") }
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(value.toByteArray()) }
                        "已导出脱敏配置"
                    }.getOrDefault("文件写入失败")
                    ModuleFilePicker.Result(message)
                }
            }
        })
        menu.open()
    }
}

private fun readSources(context: Context, uri: Uri?): List<VoiceCandidate> {
    if (uri?.scheme != "content") invalid("请选择可读取的文件")
    val bytes = ByteArrayOutputStream()
    val stream = context.contentResolver.openInputStream(uri) ?: invalid("无法打开文件")
    stream.use {
        val buffer = ByteArray(8192)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            if (bytes.size() + n > OnlineSource.MAX_BYTES) invalid("文件不能超过 512 KB")
            bytes.write(buffer, 0, n)
        }
    }
    return importVoices(Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString())
}
