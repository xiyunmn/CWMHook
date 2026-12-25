package com.xiyunmn.cwmhook.feature.listening.voice

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun PlatformIcon(kind: ProviderKind, modifier: Modifier = Modifier, size: Dp = 26.dp) {
    val resource = when (kind) {
        ProviderKind.INDEXTTS -> R.drawable.ic_voice_index
        ProviderKind.OPENAI -> R.drawable.ic_voice_openai
        ProviderKind.AZURE -> R.drawable.ic_voice_azure
        ProviderKind.MIMO -> R.drawable.ic_voice_mimo
        ProviderKind.FISH -> R.drawable.ic_voice_fish
        ProviderKind.MINIMAX -> R.drawable.ic_voice_minimax
        ProviderKind.COSYVOICE -> R.drawable.ic_voice_bailian
        ProviderKind.DOUBAO -> R.drawable.ic_voice_doubao
    }
    val tint = when (kind) {
        ProviderKind.MIMO, ProviderKind.FISH, ProviderKind.OPENAI, ProviderKind.INDEXTTS ->
            COUITheme.colorScheme.labelPrimary
        else -> Color.Unspecified
    }
    // 两个横向标识留白较多，按视觉高度补偿，保持图标列中心一致。
    val width = if (kind == ProviderKind.MIMO || kind == ProviderKind.FISH) size * (30f / 26f) else size
    Box(modifier.size(size * (30f / 26f)), contentAlignment = Alignment.Center) {
        ModuleIcon(resource, Modifier.size(width), tint = tint)
    }
}

@Composable
internal fun VoiceManager.SourceIcon(id: String, modifier: Modifier = Modifier, size: Dp = 26.dp) {
    val profile = profiles.firstOrNull { it.id == id }
    val application = engineIcons[id]
    when {
        profile != null -> PlatformIcon(if (profile.fishAudio) ProviderKind.FISH else profile.kind, modifier, size)
        id == DeviceEngine.ACCESSIBILITY_SOURCE -> ModuleIcon(R.drawable.ic_voice_wheelchair, modifier.size(size))
        application != null -> Image(application, contentDescription = null, modifier = modifier.size(size))
        else -> {
            val icon = when {
                id.isEmpty() -> Lucide.drawable.lucide_ic_layout_grid
                id == "system" -> Lucide.drawable.lucide_ic_audio_lines
                id.startsWith("engine:") -> Lucide.drawable.lucide_ic_smartphone
                sources[id]?.isLocal == true -> Lucide.drawable.lucide_ic_server
                else -> Lucide.drawable.lucide_ic_globe
            }
            ModuleIcon(icon, modifier.size(size), tint = COUITheme.colorScheme.labelSecondary)
        }
    }
}

@Composable
internal fun LocalServiceIcon() {
    ModuleIcon(Lucide.drawable.lucide_ic_server, Modifier.size(26.dp), tint = COUITheme.colorScheme.labelSecondary)
}

@Composable
internal fun GenderMark(gender: VoiceGender?, modifier: Modifier = Modifier) {
    if (gender == null) return
    val colors = COUITheme.colorScheme
    val male = gender == VoiceGender.MALE
    ModuleIcon(
        if (male) Lucide.drawable.lucide_ic_mars else Lucide.drawable.lucide_ic_venus,
        modifier.size(16.dp),
        description = gender.label,
        tint = if (male) colors.blue else lerp(colors.red, colors.blue, .24f),
    )
}
