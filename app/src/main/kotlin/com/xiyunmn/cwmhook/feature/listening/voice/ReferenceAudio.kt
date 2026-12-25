package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Intent
import android.provider.OpenableColumns
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference

/** 系统文件选择器只负责读取，预览上传目标并确认后才提交文件。 */
internal fun VoiceManager.chooseReference(source: ProviderProfile, parent: VoiceSheet) {
    val owner = WeakReference(this)
    val target = WeakReference(parent)
    val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "audio/*"
        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/mpeg", "audio/wav", "audio/x-wav"))
    }
    ModuleFilePicker.launch(window.activity, ModuleFilePicker.Request.VOICE_REFERENCE, picker) { context, intent ->
        try {
            val uri = intent?.data?.takeIf { it.scheme == "content" } ?: invalid("请选择音频文件")
            val resolver = context.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }.orEmpty()
            val mimo = source.kind == ProviderKind.MIMO
            val max = if (mimo) MiMoSpeech.MAX_REFERENCE else 20 * 1024 * 1024
            val bytes = resolver.openInputStream(uri)?.use { stream ->
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(16384)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (result.size() + count > max) invalid("参考音频过大，请选择 " + max / 1024 / 1024 + " MB 以内的文件")
                    result.write(buffer, 0, count)
                }
                result.toByteArray()
            } ?: invalid("无法读取参考音频")
            if (bytes.size < 12) invalid("参考音频不完整")
            val header = String(bytes, 0, 12, Charsets.ISO_8859_1)
            val extension = when {
                header.startsWith("RIFF") && header.startsWith("WAVE", 8) -> "wav"
                header.startsWith("ID3") || bytes[0].toInt() == -1 && bytes[1].toInt() and 0xe0 == 0xe0 -> "mp3"
                else -> invalid("参考音频仅支持 WAV 或 MP3")
            }
            ModuleFilePicker.Result("已读取参考音频") {
                target.get()?.takeIf { it.alive }?.let { page ->
                    owner.get()?.confirmReference(page, source, name, extension, bytes)
                }
            }
        } catch (failure: Exception) {
            ModuleFilePicker.Result((failure as? VoiceProblem)?.message ?: "无法读取参考音频")
        }
    }
}

private fun VoiceManager.confirmReference(
    parent: VoiceSheet, source: ProviderProfile, name: String, extension: String, bytes: ByteArray,
) {
    if (!window.alive || store.profile(source.id) != source) return
    val mimo = source.kind == ProviderKind.MIMO
    val form = parent.page(if (mimo) "导入参考音频" else "上传参考音频")
    form.section(source.name + " · " + source.detail)
    form.note(name.ifBlank { extension.uppercase() } + " · " + bytes.size / 1024 + " KB")
    if (mimo) form.note("音频保存在本机，每次合成时随文字发送给小米 MiMo。")
    form.section("显示名称")
    val label = form.field(name.substringBeforeLast('.'), "使用服务器返回的名称")
    if (mimo) {
        label.hint = "参考音色"
        var saving = false
        form.primary("保存到音色库", footer = true) {
            if (saving) return@primary
            saving = true
            val voice = MiMoSpeech.reference(source, label.text.toString().trim(), extension)
            VoiceTasks.run({ store.saveReference(voice, bytes) }) { result ->
                saving = false
                result.onSuccess {
                    form.close()
                    addedTone(voice)
                }.onFailure { window.activity.notice(it.displayProblem()) }
            }
        }
        form.open()
        return
    }
    var request: ProviderHttp? = null
    form.onClose = { request?.cancel() }
    val status = form.footerNote()
    fun upload() {
        if (request != null) return
        val http = ProviderHttp()
        request = http
        val title = label.text.toString().trim()
        status.visibility = android.view.View.VISIBLE
        status.text = "正在上传…"
        VoiceTasks.fetch({ IndexSpeech.upload(http, store.unlock(source), title, extension, bytes) }) { result ->
            if (!form.alive) return@fetch
            result.onSuccess { tone ->
                val voice = source.voice(tone)
                VoiceTasks.run({ store.saveTone(voice) }) { done ->
                    form.close()
                    if (!window.alive) return@run
                    if (done.isSuccess) addedTone(voice) else {
                        window.activity.notice("已上传，保存名称失败，请刷新音色目录")
                        if (activeProfile?.id == source.id) refreshSource()
                    }
                }
            }.onFailure {
                request = null
                status.text = it.displayProblem()
            }
        }
    }
    form.actions("取消" to { form.close() }, "上传" to ::upload, footer = true)
    form.open()
}
