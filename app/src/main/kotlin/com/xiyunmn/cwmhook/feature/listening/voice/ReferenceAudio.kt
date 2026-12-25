package com.xiyunmn.cwmhook.feature.listening.voice

import android.content.Intent
import android.provider.OpenableColumns
import com.xiyunmn.cwmhook.core.runtime.ModuleFilePicker
import io.github.suqi8.coui.kmp.basic.BasicComponent
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference

/** 系统文件选择器只负责读取，预览上传目标并确认后才提交文件。 */
internal fun VoiceManager.chooseReference(source: ProviderProfile, parent: VoiceSheet, tones: ProviderTones? = null) {
    val owner = WeakReference(this)
    val panel = WeakReference(tones)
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
                    owner.get()?.confirmReference(page, source, name, extension, bytes, panel.get())
                }
            }
        } catch (failure: Exception) {
            ModuleFilePicker.Result((failure as? VoiceProblem)?.message ?: "无法读取参考音频")
        }
    }
}

private fun VoiceManager.confirmReference(
    parent: VoiceSheet, source: ProviderProfile, name: String, extension: String, bytes: ByteArray,
    tones: ProviderTones?,
) {
    if (!window.alive || store.profile(source.id) != source) return
    val mimo = source.kind == ProviderKind.MIMO
    val form = parent.page(if (mimo) "导入参考音频" else "上传参考音频")
    form.section(source.name)
    form.rowContent {
        BasicComponent(
            title = name.ifBlank { extension.uppercase() },
            summary = "${extension.uppercase()} · ${bytes.size / 1024} KB",
        )
    }
    val label = form.field(name.substringBeforeLast('.').take(64), "显示名称")
    if (mimo) form.note("音频保存在本机，合成时随文字发送给小米 MiMo。")
    var writing = false
    var request: ProviderHttp? = null
    form.onClose = { request?.cancel() }
    form.onBack = { writing }
    form.canPreviewBack = { !writing }
    fun finish(voice: ListeningVoice) {
        if (form.alive) {
            form.close()
            tones?.referenceAdded()
        }
        addedTone(voice)
    }
    fun submit() {
        if (writing || request != null || saving) return
        val title = label.text.trim()
        if (mimo) {
            writing = true
            val voice = MiMoSpeech.reference(source, title, extension)
            form.report("正在保存…")
            VoiceTasks.run({ store.saveReference(voice, bytes) }) { result ->
                writing = false
                result.onSuccess { finish(voice) }.onFailure { if (form.alive) form.report(it.displayProblem()) }
            }
            return
        }
        val http = ProviderHttp()
        request = http
        form.report("正在上传…")
        VoiceTasks.fetch({ IndexSpeech.upload(http, store.unlock(source), title, extension, bytes) }) { result ->
            if (!form.alive || request !== http) return@fetch
            request = null
            result.onSuccess { tone ->
                val voice = source.voice(tone)
                writing = true
                VoiceTasks.run({ store.saveTone(voice) }) { done ->
                    writing = false
                    if (done.isSuccess) finish(voice) else {
                        if (form.alive) {
                            form.close()
                            window.activity.notice("已上传，保存名称失败，请刷新音色目录")
                        }
                        if (activeProfile?.id == source.id) refreshSource()
                    }
                }
            }.onFailure { form.report(it.displayProblem()) }
        }
    }
    form.actions("取消" to { if (!writing) form.close() }, (if (mimo) "保存到音色库" else "上传") to ::submit, footer = true)
    form.open()
}
