package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.core.compose.ModuleActionRow
import com.xiyunmn.cwmhook.core.compose.RowAction
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.nio.ByteBuffer

internal class SourceManager(private val manager: VoiceManager, private val window: VoiceSheet = manager.window) {
    private val activity = window.activity
    private val sources get() = manager.sources

    fun manage(id: String) {
        val source = sources[id] ?: return
        edit(id, JSONObject(source.json))
    }

    private fun sample(source: OnlineSource) = manager.sample(source, window)

    private fun testConnection(source: OnlineSource) {
        val message = "将固定短句「连接测试。」发送至\n" + source.domain + "\n只检查返回的音频，可能产生费用。"
        window.confirm("测试连接", message, "发送测试") {
            val progress = window.child("正在测试连接")
            val request = OnlineSpeechRequest()
            progress.note(source.domain)
            progress.outline("取消测试") { progress.close() }
            progress.onClose = request::cancel
            if (!progress.open()) return@confirm
            VoiceTasks.fetch({ request.testConnection(source.json) }) { result ->
                if (!progress.alive) return@fetch
                progress.close()
                activity.notice(result.exceptionOrNull()?.displayProblem() ?: "连接成功，已收到音频")
            }
        }
    }

    private fun copyName(name: String): String {
        val base = name.take(56)
        val names = sources.values.map { it.name }.toSet()
        return generateSequence(1) { it + 1 }.map { "$base 副本 $it" }.first { it !in names }
    }

    fun edit(id: String? = null, original: JSONObject = JSONObject(), repair: ((OnlineSource) -> Unit)? = null) {
        val saved = id?.let { sources[it] }
        val form = window.page(when {
            saved?.isLocal == true || original.optString("url") == LOCAL_EXAMPLE -> "本机 HTTP 服务"
            saved != null -> "自定义朗读源"
            repair != null || id != null -> "修复朗读源"
            else -> "新增朗读源"
        })
        val child = SourceManager(manager, form)
        val editor = SourceEditor(form)
        var validating = false
        form.onBack = { validating || manager.saving }
        form.canPreviewBack = { !validating && !manager.saving }
        if (saved != null) {
            form.headerAction("删除", destructive = true) {
                if (!validating && !manager.saving) {
                    form.confirm("删除「${saved.name}」？", "使用此朗读源的书籍将恢复默认音色。", "删除", destructive = true) {
                        manager.update(mapOf(id to null)) { form.close() }
                    }
                }
            }
        }
        fun validate(action: (OnlineSource) -> Unit) {
            if (validating || manager.saving) return
            val obj = editor.read() ?: return
            validating = true
            VoiceTasks.run({ OnlineSource.parse(obj) }) { result ->
                validating = false
                if (!form.alive) return@run
                result.onSuccess(action).onFailure { activity.notice(it.displayProblem()) }
            }
        }
        form.actions(
            "测试连接" to { validate(child::testConnection) },
            "试听" to { validate(child::sample) },
            (if (repair == null) "保存" else "返回预览") to {
                validate { source ->
                    if (repair != null) {
                        form.close()
                        repair(source)
                        return@validate
                    }
                    if (saved?.json == source.json) {
                        form.close()
                        return@validate
                    }
                    val existing = sources.entries.find { it.value.name == source.name }
                    when {
                        existing != null && existing.key != id && id != null -> activity.notice("名称已使用，请换一个名称")
                        existing != null && id == null -> form.confirm(
                            "覆盖同名朗读源？", existing.value.domain + "\n将替换为\n" + source.domain, "覆盖", destructive = true,
                        ) { manager.update(mapOf(existing.key to source)) { form.close() } }
                        else -> manager.update(mapOf((id ?: VoiceStore.newId()) to source)) { form.close() }
                    }
                }
            },
            footer = true,
        )
        editor.open(original) {
            if (saved == null) return@open
            form.section("已保存的配置")
            form.rowContent {
                ModuleActionRow("创建副本", Lucide.drawable.lucide_ic_file_text, RowAction.COPY) {
                    validate { source ->
                        child.edit(original = JSONObject(source.json).put("name", copyName(source.name)))
                    }
                }
            }
            form.rowContent {
                ModuleActionRow("脱敏导出", Lucide.drawable.lucide_ic_file_braces, RowAction.EXPORT) {
                    child.export(listOf(saved))
                }
            }
        }
        form.open()
    }

    internal fun local() {
        edit(original = JSONObject().put("name", "本机朗读").put("url", LOCAL_EXAMPLE))
    }

    internal fun localDirectory() {
        val panel = window.page("tts-server-android")
        val address = panel.field("http://127.0.0.1:1221", "本机地址与端口", limit = 256)
        var active: OnlineSpeechRequest? = null
        var selected: LocalTtsDirectory.Entry? = null
        var entries = emptyList<LocalTtsDirectory.Entry>()
        var engines = emptyList<LocalTtsDirectory.Entry>()
        val engineSearch = VoiceField("", 64, false)
        var engineOffset = 0
        var engineQuery = ""
        lateinit var directory: LocalTtsDirectory
        val child = SourceManager(manager, panel)
        val start = panel.rowCount

        fun cancel() {
            active?.cancel()
            active = null
        }
        panel.onClose = ::cancel
        lateinit var read: (LocalTtsDirectory.Entry?) -> Unit
        fun showResults() {
            panel.clearAfter(start)
            val engine = selected
            fun choose(voice: LocalTtsDirectory.Entry?) {
                val obj = directory.source(engine ?: return, voice)
                child.preview(importVoices(obj.toString()))
            }
            if (engine != null) {
                panel.section(engine.label)
                panel.row("引擎默认音色", "预览" to { choose(null) }, leading = { LocalServiceIcon() })
            } else panel.section("本机引擎")
            if (entries.isEmpty()) {
                panel.note(if (engine == null) "未找到引擎" else "此引擎未提供其他音色")
                return
            }
            val search = if (entries.size <= 30) null else if (engine == null) {
                panel.rowContent { engineSearch.Input("筛选名称或语言") }
                engineSearch
            } else panel.field("", "筛选名称或语言")
            val first = panel.rowCount
            fun filter(query: String) = entries.filter {
                it.name.contains(query, true) || it.label.contains(query, true) || it.locale.contains(query, true)
            }
            fun show(items: List<LocalTtsDirectory.Entry>, offset: Int) {
                if (engine == null) engineOffset = offset
                panel.clearAfter(first)
                if (search != null) panel.actions("筛选" to {
                    val query = search.text.trim()
                    if (engine == null) engineQuery = query
                    show(filter(query), 0)
                }, "清空" to {
                    search.replace("")
                    if (engine == null) engineQuery = ""
                    show(entries, 0)
                }, destructiveLast = true)
                if (items.isEmpty()) panel.note("没有匹配项")
                if (offset > 0) panel.outline("上一页") { show(items, offset - 30) }
                for (item in items.drop(offset).take(30)) {
                    if (engine == null) {
                        panel.item(item.label, leading = { LocalServiceIcon() }) {
                            read(item)
                        }
                    } else {
                        val label = listOfNotNull(item.label, item.gender?.label).joinToString(" · ")
                        panel.row("$label\n${item.name}", "预览" to { choose(item) }, leading = { LocalServiceIcon() })
                    }
                }
                if (offset + 30 < items.size) panel.outline("下一页") { show(items, offset + 30) }
            }
            val filtered = if (engine == null && engineQuery.isNotBlank()) filter(engineQuery) else entries
            show(filtered, if (engine == null) engineOffset else 0)
        }
        read = load@{ engine ->
            if (engine == null) {
                directory = runCatching { LocalTtsDirectory(address.text) }.getOrElse {
                    activity.notice(it.displayProblem())
                    return@load
                }
            }
            cancel()
            selected = engine
            panel.clearAfter(start)
            val request = OnlineSpeechRequest()
            active = request
            val target = directory
            panel.report(if (engine == null) "正在读取引擎…" else "正在读取音色…")
            VoiceTasks.fetch({
                val raw = request.readDirectory(target, engine?.name)
                target.entries(raw, voices = engine != null)
            }) { result ->
                if (!panel.alive || active !== request) return@fetch
                active = null
                panel.report("")
                result.onSuccess {
                    entries = it
                    if (engine == null) {
                        engines = it
                        engineSearch.replace("")
                        engineQuery = ""
                        engineOffset = 0
                    }
                    showResults()
                }.onFailure { panel.report(it.displayProblem()) }
            }
        }
        panel.canPreviewBack = { selected == null }
        panel.onBack = {
            if (selected == null) false else {
                cancel()
                selected = null
                entries = engines
                panel.report("")
                showResults()
                true
            }
        }
        panel.headerAction("读取引擎") { read(null) }
        panel.open()
    }

    fun chooseImport() {
        val menu = window.page("导入朗读源")
        val child = SourceManager(manager, menu)
        fun clipboard() {
            val raw = runCatching {
                activity.getSystemService(ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.text?.toString()
            }.getOrNull()
            if (raw.isNullOrBlank()) activity.notice("剪贴板没有可读文本")
            else VoiceTasks.run({ importVoices(raw) }) { result ->
                if (!menu.alive) return@run
                result.onSuccess { child.preview(it) }.onFailure { activity.notice(it.displayProblem()) }
            }
        }
        fun file() {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).apply {
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/*", "application/octet-stream"))
            }
            val target = WeakReference(menu)
            val owner = WeakReference(manager)
            ModuleFilePicker.launch(activity, ModuleFilePicker.Request.VOICE_IMPORT, intent) { context, data ->
                try {
                    val items = readSources(context, data?.data)
                    ModuleFilePicker.Result("已读取 " + items.size + " 项") {
                        target.get()?.takeIf { it.alive }?.let { parent ->
                            owner.get()?.let { SourceManager(it, parent).preview(items) }
                        }
                    }
                } catch (e: Exception) {
                    ModuleFilePicker.Result(e.displayProblem())
                }
            }
        }
        menu.rowContent {
            ModuleActionRow("从文件导入", Lucide.drawable.lucide_ic_file_braces, RowAction.IMPORT, "JSON", onAction = ::file)
        }
        menu.rowContent {
            ModuleActionRow("从剪贴板导入", Lucide.drawable.lucide_ic_clipboard, RowAction.IMPORT, onAction = ::clipboard)
        }
        menu.open()
    }

    private fun preview(items: List<VoiceCandidate>) {
        if (!window.alive) return
        val panel = window.page("选择要导入的朗读源")
        val child = SourceManager(manager, panel)
        val candidates = items.toMutableList()
        var submit: SheetAction? = null
        val existing = sources.entries.associateBy { it.value.name }
        var selected by mutableStateOf(items.mapNotNull { it.source }.distinctBy { it.name }.associateBy { it.name })
        fun updateButton() {
            submit?.label = "导入所选（${selected.size}）"
            submit?.enabled = selected.isNotEmpty()
        }
        fun rows() {
            panel.clearRows()
            for ((index, item) in candidates.withIndex()) {
                val source = item.source
                fun revise(original: JSONObject) {
                    child.edit(null, original) { fixed ->
                        if (!panel.alive) return@edit
                        candidates[index] = VoiceCandidate(fixed, null, JSONObject(fixed.json))
                        val wasSelected = source == null || selected[source.name] === source
                        if (source != null && wasSelected) selected = selected - source.name
                        if (wasSelected && fixed.name !in selected) selected = selected + (fixed.name to fixed)
                        rows()
                        updateButton()
                    }
                }
                if (source == null) {
                    val original = item.original
                    val description = "第 ${index + 1} 项\n" + item.error
                    if (original == null) panel.note(description)
                    else panel.row(description, "修正" to { revise(original) })
                    continue
                }
                val name = source.name
                val old = existing[name]
                panel.section(name)
                panel.checkbox(
                    source.domain + (if (old != null) " · 已有同名" else ""),
                    checked = { selected[name] === source },
                ) { enabled ->
                    if (enabled) selected = selected + (name to source)
                    else if (selected[name] === source) selected = selected - name
                    updateButton()
                }
                panel.actions(
                    "编辑" to { revise(JSONObject(source.json)) },
                    "测试连接" to { child.testConnection(source) },
                    "试听" to { child.sample(source) },
                )
            }
        }
        rows()
        fun save(includeConflicts: Boolean) {
            val changes = selected.values.filter { includeConflicts || it.name !in existing }
                .associateBy { existing[it.name]?.key ?: VoiceStore.newId() }
            if (changes.isEmpty()) activity.notice("没有可导入的项目")
            else manager.update(changes) {
                panel.close()
            }
        }
        submit = panel.primary("导入所选（${selected.size}）", footer = true) {
            val conflicts = selected.keys.intersect(existing.keys)
            if (conflicts.isEmpty()) save(false)
            else {
                val prompt = panel.child("确认覆盖同名朗读源")
                conflicts.forEach { name ->
                    prompt.section(name)
                    prompt.note(existing.getValue(name).value.domain + " → " + selected.getValue(name).domain)
                }
                prompt.note("覆盖后需重新确认发送正文。")
                prompt.actions(
                    "跳过同名" to { prompt.close(); save(false) },
                    "覆盖并导入" to { prompt.close(); save(true) },
                    footer = true, destructiveLast = true,
                )
                prompt.open()
            }
        }
        updateButton()
        panel.open()
    }

    fun export(list: List<OnlineSource>) {
        if (list.isEmpty()) return activity.notice("暂无可导出的朗读源")
        val menu = window.page("脱敏导出 · " + list.size + " 项")
        menu.note("保留名称、服务地址的协议、主机和端口。密钥、私有参数和音色标识等需重新填写。")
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
        fun copyToClipboard() {
            prepare { value ->
                runCatching {
                    val clipboard = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
                    clipboard.setPrimaryClip(ClipData.newPlainText("朗读源", value))
                }.onSuccess { activity.notice("已复制脱敏配置") }.onFailure { activity.notice("写入剪贴板失败") }
            }
        }
        fun saveFile() {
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
        }
        menu.rowContent {
            ModuleActionRow("导出到剪贴板", Lucide.drawable.lucide_ic_clipboard, RowAction.EXPORT, onAction = ::copyToClipboard)
        }
        menu.rowContent {
            ModuleActionRow("导出到文件", Lucide.drawable.lucide_ic_file_braces, RowAction.EXPORT, onAction = ::saveFile)
        }
        menu.open()
    }
}

private const val LOCAL_EXAMPLE = "http://127.0.0.1:9880/tts?text={{speakText}}"

private class SourceEditor(private val sheet: VoiceSheet) {
    private val protectedFields = mutableListOf<VoiceField>()
    private var reveal = false
    private lateinit var collect: () -> JSONObject
    private lateinit var extras: () -> Unit

    fun open(original: JSONObject, extras: () -> Unit) {
        this.extras = extras
        val fields = runCatching { SourceForm(original) }.getOrNull()
        show(original, fields)
    }

    fun read(): JSONObject? = runCatching { collect() }
        .onFailure { sheet.activity.notice(it.displayProblem()) }.getOrNull()

    private fun show(original: JSONObject, fields: SourceForm?) {
        sheet.clearRows()
        protectedFields.clear()
        sheet.tabs("基本配置", "原始 JSON", fields != null) { basic ->
            val current = read() ?: return@tabs
            val next = if (basic) {
                runCatching { SourceForm(current) }.getOrElse {
                    sheet.activity.notice(it.displayProblem())
                    return@tabs
                }
            } else null
            show(current, next)
        }
        sheet.check("显示完整配置（可能含密钥）", reveal) { visible ->
            reveal = visible
            protectedFields.forEach { it.concealed = !visible }
        }
        if (fields == null) {
            val value = original.toString(2).takeIf { it.length <= 65536 } ?: original.toString()
            val raw = privateField(value, "朗读源 JSON 对象")
            collect = { parseVoiceJson(raw.text) as? JSONObject ?: invalid("请输入单个朗读源对象") }
        } else {
            basic(fields)
        }
        extras()
    }

    private fun privateField(
        value: String,
        hint: String,
        visible: (VoiceField) -> Boolean = { true },
        multi: Boolean = true,
        title: String? = null,
    ): VoiceField {
        // 超长的待修复配置也不能被输入框静默截断。
        val limit = if (value.length > 65536) Int.MAX_VALUE else 65536
        return sheet.field(value, hint, multi = multi, limit = limit, visible = visible, title = title, sensitive = true)
            .also {
                it.concealed = !reveal
                protectedFields.add(it)
            }
    }

    private fun basic(fields: SourceForm) {
        sheet.section("连接")
        val name = sheet.field(fields.name, "朗读源名称")
        val url = privateField(fields.address, "HTTPS 或本机 HTTP", multi = false, title = "服务地址")
        sheet.section("请求")
        var method by mutableStateOf(fields.method)
        sheet.choices(listOf("GET", "POST"), if (method == "GET") 0 else 1) {
            method = if (it == 0) "GET" else "POST"
        }
        val body = privateField(
            fields.body,
            "用 {{speakText}} 表示朗读内容",
            title = "POST 请求模板",
            visible = { method == "POST" || it.text.isNotEmpty() },
        )
        val headers = fields.headers.map { field ->
            val location = if (field.inline) "地址选项" else "顶层"
            val label = if (fields.headers.size == 1) "请求头 · JSON" else "请求头 · $location " + field.key
            privateField(field.text, label)
        }
        val response = sheet.field(fields.response, "留空自动识别", limit = 256, title = "返回类型")
        collect = {
            fields.assemble(
                name.text, url.text,
                method,
                body.text, headers.map { it.text }, response.text,
            )
        }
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
