package com.xiyunmn.cwmhook.feature.listening.voice

internal enum class ProviderKind(val label: String) {
    INDEXTTS("IndexTTS"), OPENAI("OpenAI 兼容"), AZURE("Azure Speech"),
    MIMO("小米 MiMo"), FISH("Fish Audio"), MINIMAX("MiniMax"),
    COSYVOICE("百炼 CosyVoice"), DOUBAO("豆包语音"),
}

internal enum class VoiceSourceKind { SYSTEM, ENGINE, PLATFORM, HTTP, DAMAGED_HTTP }

internal enum class VoiceSourceAction {
    PREVIEW, REFRESH, TEST, EDIT, DELETE, COPY, EXPORT, REPAIR,
    ADD_TONE, SEARCH_TONES, DESIGN_TONE, IMPORT_REFERENCE, UPLOAD_REFERENCE,
}

/** 实例 ID 用于操作和选择，供应商类型只决定能力。管理列表不携带密钥或原始 HTTP 配置。 */
internal data class VoiceSource(
    val id: String,
    val name: String,
    val kind: VoiceSourceKind,
    val actions: Set<VoiceSourceAction>,
    val providerKind: ProviderKind? = null,
    val detail: String = "",
) {
    fun supports(action: VoiceSourceAction): Boolean = action in actions
}

internal data class VoicePreference(val voice: ListeningVoice, val followsGlobal: Boolean) {
    val sourceId get() = voice.sourceId
}

/** 只在用户主动连接及语音合成时解封凭据。 */
internal data class ProviderProfile(
    val id: String,
    val name: String,
    val kind: ProviderKind,
    val model: String,
    val endpoint: String = "",
    val resource: String = "",
    val token: String = "",
    val revision: String = "",
    val protocol: String = "speech",
    val format: String = "mp3",
    val instructions: String = "",
    val systemFallback: Boolean = false,
) {
    val sourceId get() = id

    val fishAudio get() = kind == ProviderKind.FISH || kind == ProviderKind.OPENAI &&
        runCatching { java.net.URI(endpoint.trim()).host.equals("api.fish.audio", true) }.getOrDefault(false)

    val actions: Set<VoiceSourceAction> get() = buildSet {
        add(VoiceSourceAction.TEST)
        add(VoiceSourceAction.EDIT)
        add(VoiceSourceAction.DELETE)
        add(VoiceSourceAction.PREVIEW)
        if (!fishAudio) add(VoiceSourceAction.REFRESH)
        if (kind != ProviderKind.MIMO) add(VoiceSourceAction.ADD_TONE)
        when (kind) {
            ProviderKind.FISH -> add(VoiceSourceAction.SEARCH_TONES)
            ProviderKind.INDEXTTS -> add(VoiceSourceAction.UPLOAD_REFERENCE)
            ProviderKind.MIMO -> {
                add(VoiceSourceAction.DESIGN_TONE)
                add(VoiceSourceAction.IMPORT_REFERENCE)
            }
            else -> Unit
        }
    }

    val detail get() = when (kind) {
        ProviderKind.MIMO -> "MiMo v2.5"
        ProviderKind.INDEXTTS -> endpoint.substringAfter("://").substringBefore('/')
        ProviderKind.AZURE -> resource
        else -> model
    }

    override fun toString(): String = "ProviderProfile(kind=$kind)"
}

internal data class ProviderTone(
    val id: String,
    val name: String,
    val language: String = "",
    val sample: String = "",
    val gender: VoiceGender? = null,
) {
    override fun toString(): String = "ProviderTone(id=$id)"
}

internal data class ProviderPage(val tones: List<ProviderTone>, val more: Boolean = false)
