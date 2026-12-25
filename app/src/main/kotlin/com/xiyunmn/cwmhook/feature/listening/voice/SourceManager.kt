package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import com.xiyunmn.cwmhook.feature.listening.PlayerIcon
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.nio.ByteBuffer

internal class SourceManager(private val manager: VoiceManager, private val window: VoiceSheet = manager.window) {
    private val activity = window.activity
    private val sources get() = manager.sources

    fun manageAll() {
        val menu = window.page("管理朗读源")
        val child = SourceManager(manager, menu)
        menu.headerAction("＋ 添加") { child.edit() }
        menu.bindList {
            item(PlayerIcon.FILE, "导入朗读源", "文件或剪贴板") { child.chooseImport() }
            if (sources.isNotEmpty()) {
                item(PlayerIcon.FILE, "脱敏导出全部") { child.export(sources.values.toList()) }
                section("已有朗读源")
                for ((id, source) in sources) {
                    row(source.name + "\n" + source.domain,
                        "编辑" to { child.edit(id, JSONObject(source.json)) },
                        "删除" to { child.remove(id) },
                    ) { child.manage(id) }
                }
            }
        }
        menu.open()
    }

    fun manage(id: String) {
        val menu = window.page("朗读源详情")
        val child = SourceManager(manager, menu)
        menu.bindList {
            val source = sources[id] ?: return@bindList
            section(source.name)
            note(source.domain)
            actions("测试连接" to { child.testConnection(source) }, "试听" to { child.sample(source) })
            item(PlayerIcon.MANAGE, "编辑") { child.edit(id, JSONObject(source.json)) }
            item(PlayerIcon.ADD, "创建副本") {
                child.edit(null, JSONObject(source.json).put("name", copyName(source.name)))
            }
            item(PlayerIcon.FILE, "脱敏导出") { child.export(listOf(source)) }
            actions("删除" to { child.remove(id) { menu.close() } })
        }
        menu.open()
    }

    private fun remove(id: String, done: () -> Unit = {}) {
        val source = sources[id] ?: return
        window.confirm("删除「" + source.name + "」？", "使用此朗读源的书籍将恢复默认音色。", "删除") {
            manager.update(mapOf(id to null), done)
        }
    }

    fun sample(source: OnlineSource) = manager.sample(source, window)

    fun testConnection(source: OnlineSource) {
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
        val form = window.page(if (id == null && repair == null) "新增朗读源" else "编辑朗读源")
        val child = SourceManager(manager, form)
        val editor = SourceEditor(form)
        editor.open(original)
        var validating = false
        fun validate(action: (OnlineSource) -> Unit) {
            if (validating) return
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

    internal fun local() {
        edit(original = JSONObject().put("name", "本机朗读").put("url", LOCAL_EXAMPLE))
    }

    internal fun localDirectory() {
        val setup = window.page("tts-server-android")
        setup.note("请先开启系统 TTS 转发服务，填写本机地址和端口。")
        val address = setup.field("http://127.0.0.1:1221", "http://[::1]:1221", true)
        setup.primary("读取引擎目录") {
            val directory = runCatching { LocalTtsDirectory(address.text.toString()) }.getOrElse {
                activity.notice(it.displayProblem())
                return@primary
            }
            directoryPage(setup, directory, null)
        }
        setup.open()
    }

    private fun directoryPage(
        parent: VoiceSheet,
        directory: LocalTtsDirectory,
        engine: LocalTtsDirectory.Entry?,
    ) {
        val panel = parent.page(engine?.label ?: "选择本机引擎")
        val request = OnlineSpeechRequest()
        panel.note(if (engine == null) "正在读取引擎…" else "正在读取音色…")
        panel.onClose = request::cancel
        if (!panel.open()) return
        VoiceTasks.fetch({
            val raw = request.readDirectory(directory, engine?.name)
            directory.entries(raw, voices = engine != null)
        }) { result ->
            if (!panel.alive) return@fetch
            panel.body.removeAllViews()
            val entries = result.getOrElse {
                panel.note(it.displayProblem())
                panel.outline("返回") { panel.close() }
                return@fetch
            }
            fun choose(voice: LocalTtsDirectory.Entry?) {
                val selected = engine ?: return
                val obj = directory.source(selected, voice)
                SourceManager(manager, panel).preview(importVoices(obj.toString()))
            }
            if (engine != null) panel.row("引擎默认音色", "预览" to { choose(null) })
            if (entries.isEmpty()) {
                panel.note("此引擎未列出单独的音色。")
                return@fetch
            }
            val pageSize = 30
            val search = if (entries.size > pageSize) panel.field("", "筛选名称或语言") else null
            val first = panel.body.childCount
            fun show(items: List<LocalTtsDirectory.Entry>, start: Int) {
                panel.body.removeViews(first, panel.body.childCount - first)
                if (search != null) panel.actions("筛选" to {
                    val query = search.text.toString().trim()
                    val filtered = entries.filter {
                        it.name.contains(query, true) || it.label.contains(query, true) || it.locale.contains(query, true)
                    }
                    show(filtered, 0)
                }, "清空" to {
                    search.text.clear()
                    show(entries, 0)
                })
                if (items.isEmpty()) panel.note("没有匹配项")
                if (start > 0) panel.outline("上一页") { show(items, start - pageSize) }
                for (item in items.subList(start, minOf(start + pageSize, items.size))) {
                    if (engine == null) {
                        panel.row(item.label, "读取音色" to { directoryPage(panel, directory, item) })
                    } else {
                        panel.row(item.name + "\n" + item.label, "预览" to { choose(item) })
                    }
                }
                if (start + pageSize < items.size) panel.outline("下一页") { show(items, start + pageSize) }
            }
            show(entries, 0)
        }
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
        menu.tiles(listOf(
            SheetTile("选择文件", PlayerIcon.FILE, "JSON") { file() },
            SheetTile("从剪贴板导入", PlayerIcon.CLIPBOARD) { clipboard() },
        ))
        menu.item(PlayerIcon.ADD, "手动添加", "HTTPS") { child.edit() }
        menu.item(PlayerIcon.ADD, "本机 HTTP", "仅回环地址") { child.local() }
        menu.item(PlayerIcon.VOICE, "本机语音目录", "tts-server-android") { child.localDirectory() }
        menu.open()
    }

    private fun preview(
        items: List<VoiceCandidate>,
        selection: Set<Int>? = null,
    ) {
        if (!window.alive) return
        val panel = window.page("选择要导入的朗读源")
        val child = SourceManager(manager, panel)
        var submit: TextView? = null
        val existing = sources.entries.associateBy { it.value.name }
        val checked = mutableMapOf<String, CheckBox>()
        val selected = linkedMapOf<String, OnlineSource>()
        for ((index, item) in items.withIndex()) {
            val source = item.source
            fun revise(original: JSONObject) {
                child.edit(null, original) { fixed ->
                    if (!panel.alive) return@edit
                    val updated = items.toMutableList()
                    updated[index] = VoiceCandidate(fixed, null, JSONObject(fixed.json))
                    val keep = items.indices.filter { it != index && items[it].source in selected.values }.toMutableSet()
                    val wasSelected = source == null || source in selected.values
                    if (wasSelected && (fixed.name !in selected || selected[fixed.name] === source)) keep.add(index)
                    panel.close()
                    preview(updated, keep)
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
            val check = CheckBox(activity).apply {
                setTextColor(panel.colors.text)
                buttonTintList = ColorStateList.valueOf(panel.colors.link)
                text = name + (if (old != null) " · 已有同名" else "")
                setOnCheckedChangeListener { _, enabled ->
                    if (enabled) {
                        checked[name]?.isChecked = false
                        checked[name] = this
                        selected[name] = source
                    } else {
                        checked.remove(name)
                        selected.remove(name)
                    }
                    submit?.apply {
                        text = "导入所选（${selected.size}）"
                        isEnabled = selected.isNotEmpty()
                        alpha = if (isEnabled) 1f else .45f
                    }
                }
                isChecked = selection?.contains(index) ?: !checked.containsKey(name)
            }
            panel.body.addView(check)
            panel.row(
                source.domain,
                "编辑" to { revise(JSONObject(source.json)) },
                "测试连接" to { child.testConnection(source) },
                "试听" to { child.sample(source) },
            )
        }
        fun save(includeConflicts: Boolean) {
            val changes = selected.values.filter { includeConflicts || it.name !in existing }
                .associateBy { existing[it.name]?.key ?: VoiceStore.newId() }
            if (changes.isEmpty()) activity.notice("没有可导入的项目")
            else manager.update(changes) {
                panel.close()
            }
        }
        if (items.any { it.source != null }) submit = panel.primary("导入所选（${selected.size}）", footer = true) {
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
        }.apply {
            isEnabled = selected.isNotEmpty()
            alpha = if (isEnabled) 1f else .45f
        }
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

private const val LOCAL_EXAMPLE = "http://127.0.0.1:9880/tts?text={{speakText}}"

private class SourceEditor(private val sheet: VoiceSheet) {
    private val protectedFields = mutableListOf<EditText>()
    private var reveal = false
    private lateinit var collect: () -> JSONObject

    fun open(original: JSONObject) {
        reveal = original.length() == 0 || (original.optString("url") == LOCAL_EXAMPLE && original.length() == 2)
        val fields = runCatching { SourceForm(original) }.getOrNull()
        show(original, fields)
    }

    fun read(): JSONObject? = runCatching { collect() }
        .onFailure { sheet.activity.notice(it.displayProblem()) }.getOrNull()

    private fun show(original: JSONObject, fields: SourceForm?) {
        sheet.body.removeAllViews()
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
        sheet.body.addView(CheckBox(sheet.activity).apply {
            text = "显示完整配置（可能含密钥）"
            setTextColor(sheet.colors.sub)
            buttonTintList = ColorStateList.valueOf(sheet.colors.link)
            isChecked = reveal
            setOnCheckedChangeListener { _, checked ->
                reveal = checked
                protectedFields.forEach { mask(it) }
            }
        })
        if (fields == null) {
            sheet.section("完整朗读源 · JSON 对象")
            val value = original.toString(2).takeIf { it.length <= 65536 } ?: original.toString()
            val raw = privateField(value, """{"name":"朗读源","url":"https://…?text={{speakText}}"}""")
            collect = { parseVoiceJson(raw.text.toString()) as? JSONObject ?: invalid("请输入单个朗读源对象") }
        } else {
            basic(fields)
        }
    }

    private fun mask(field: EditText) {
        field.showContents(reveal)
    }

    private fun privateField(value: String, hint: String): EditText {
        val field = sheet.field("", hint, true)
        // 超长的待修复配置也不能被输入框静默截断。
        if (value.length > 65536) field.filters = emptyArray()
        mask(field)
        field.setText(value)
        protectedFields.add(field)
        return field
    }

    private fun basic(fields: SourceForm) {
        sheet.section("名称")
        val name = sheet.field(fields.name, "朗读源名称")
        sheet.section("服务地址")
        val url = privateField(fields.address, "https://…?text={{speakText}}")
        sheet.note("HTTP 仅支持 127.0.0.1 或 [::1]，须填写端口。")
        sheet.section("请求方式")
        val methods = RadioGroup(sheet.activity).apply { orientation = RadioGroup.HORIZONTAL }
        val getId = View.generateViewId()
        for (method in listOf("GET", "POST")) {
            methods.addView(RadioButton(sheet.activity).apply {
                id = if (method == "GET") getId else View.generateViewId()
                text = method
                setTextColor(sheet.colors.text)
                buttonTintList = ColorStateList.valueOf(sheet.colors.link)
                isChecked = method == fields.method
            }, RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        sheet.body.addView(methods)
        sheet.note("地址参数或正文模板需包含 {{speakText}}。{{speed}} 为倍率，{{speakSpeed}} 正常为 10。")
        val bodyLabel = sheet.label("POST 正文模板 · JSON 或表单", 13, sheet.colors.sub)
        sheet.body.addView(bodyLabel)
        val body = privateField(fields.body, """{"text":"{{speakText}}","speed":{{speed}}}""")
        fun showBody() {
            val visible = methods.checkedRadioButtonId != getId || body.text.isNotEmpty()
            bodyLabel.visibility = if (visible) View.VISIBLE else View.GONE
            body.visibility = bodyLabel.visibility
        }
        methods.setOnCheckedChangeListener { _, _ -> showBody() }
        showBody()
        val headers = fields.headers.map { field ->
            val location = if (field.inline) "地址选项" else "顶层"
            sheet.section(if (fields.headers.size == 1) "请求头 · JSON 对象" else "请求头 · $location " + field.key)
            privateField(field.text, """{"Content-Type":"application/json"}""")
        }
        sheet.section("返回类型")
        val response = sheet.field(fields.response, "留空自动识别，如 audio/mpeg 或 audio/wav", true)
        collect = {
            fields.assemble(
                name.text.toString(), url.text.toString(),
                if (methods.checkedRadioButtonId == getId) "GET" else "POST",
                body.text.toString(), headers.map { it.text.toString() }, response.text.toString(),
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
