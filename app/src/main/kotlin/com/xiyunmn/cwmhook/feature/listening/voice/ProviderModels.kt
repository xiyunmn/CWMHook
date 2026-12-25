package com.xiyunmn.cwmhook.feature.listening.voice

internal enum class ProviderKind(val label: String) {
    INDEXTTS("IndexTTS"), OPENAI("OpenAI 兼容"), AZURE("Azure Speech"),
    MIMO("小米 MiMo"), FISH("Fish Audio"), MINIMAX("MiniMax"),
    COSYVOICE("百炼 CosyVoice"), DOUBAO("豆包语音"),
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
    val fishAudio get() = kind == ProviderKind.FISH || kind == ProviderKind.OPENAI &&
        runCatching { java.net.URI(endpoint.trim()).host.equals("api.fish.audio", true) }.getOrDefault(false)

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
) {
    override fun toString(): String = "ProviderTone(id=$id)"
}

internal data class ProviderPage(val tones: List<ProviderTone>, val more: Boolean = false)
