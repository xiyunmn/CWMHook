package com.xiyunmn.cwmhook.core.compose

import android.app.Activity
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.findViewTreeLifecycleOwner
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.core.hostui.HostSkinPalette
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.Scaffold
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.LocalContentColor
import io.github.suqi8.coui.kmp.theme.darkColorScheme
import io.github.suqi8.coui.kmp.theme.lightColorScheme

internal val LocalHostSkin = staticCompositionLocalOf<HostSkinPalette> { error("Missing module window skin") }

internal fun moduleComposeView(
    activity: Activity,
    scaffold: Boolean = true,
    edgeToEdge: Boolean = false,
    content: @Composable () -> Unit,
): ComposeView = ComposeView(ModuleComposeContext.create(activity)).apply {
    id = View.generateViewId()
    setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
    setContent {
        val owner = LocalView.current.findViewTreeLifecycleOwner() as? ModuleCompositionOwner
        val skin = owner?.skin ?: remember(activity) { HostSkinPalette.from(activity) }
        val scheme = remember(skin) { skin.colors() }
        val typography = COUITheme.textStyles
        val styles = remember(typography) {
            typography.copy(
                headlineXS = typography.bodyXL.copy(fontWeight = FontWeight(450)),
                headlineS = typography.headlineS.copy(fontWeight = FontWeight.Medium),
            )
        }
        COUITheme(colors = scheme, textStyles = styles) {
            CompositionLocalProvider(
                LocalHostSkin provides skin,
                LocalModuleInputFocus provides remember { ModuleInputFocus() },
                LocalContentColor provides scheme.labelPrimary,
                LocalCOUIMaterialEffectEnabled provides false,
            ) {
                if (scaffold) {
                    // 让 COUI 的弹窗和遮罩共享整个窗口，安全区只约束页面内容。
                    Scaffold(
                        modifier = Modifier.guardOverlayInput().manageInputFocus(),
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        containerColor = Color.Transparent,
                    ) {
                        val bounds = Modifier.fillMaxSize()
                        Box(if (edgeToEdge) bounds else bounds.moduleSafeDrawing()) { content() }
                    }
                } else {
                    content()
                }
            }
        }
    }
}

/** 在页面的平移、裁切和背景之后应用安全区，系统栏下方也能参与同一次转场。 */
@Composable
internal fun Modifier.moduleSafeDrawing(includeIme: Boolean = true): Modifier {
    // 弹层由 COUI 自行避让输入法。被遮罩的页面保持原高度，避免保存栏先跳到键盘上沿。
    if (!includeIme) return windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
    val owner = LocalView.current.findViewTreeLifecycleOwner() as? ModuleCompositionOwner
    val area = owner?.frame?.contentInsets
    val safe = if (area == null) WindowInsets.safeDrawing
        else WindowInsets(area.left, area.top, area.right, area.bottom).union(WindowInsets.safeDrawing)
    return windowInsetsPadding(safe).consumeWindowInsets(WindowInsets.safeDrawing)
}

private fun HostSkinPalette.colors() = (if (night) darkColorScheme() else lightColorScheme()).let { base ->
    val brand = Color(accent)
    // 夜间皮肤的 text_base_color 是灰色，操作文字和选中标记跟随开关的强调色。
    val ink = if (night) brand else Color(accentText)
    val tint = brand.copy(alpha = if (night) .25f else .15f)
    base.copy(
        primary = brand,
        onPrimary = Color(buttonText),
        labelOnColor = Color(buttonText),
        primaryText = ink,
        primaryTextOnPopup = ink,
        labelTheme = ink,
        link = ink,
        disable = brand.copy(alpha = .38f),
        secondary = tint,
        containerTheme = brand,
        containerThemeHalftone = tint,
        textColorHighlight = tint,
        focus = tint,
        focusOutline = brand.copy(alpha = .4f),
        background = Color(rowBackground),
        backgroundWithCard = Color(mainBackground),
        backgroundElevatedWithCard = Color(mainBackground),
        surface = Color(rowBackground),
        cardBackground = Color(rowBackground),
        labelPrimary = Color(primaryText),
        labelSecondary = Color(secondaryText),
        labelSecondaryVariant = Color(secondaryText),
        labelTertiary = Color(tertiaryText),
        divider = Color(divider),
    )
}

@Composable
internal fun ModuleBackButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.size(44.dp), material = false) {
        ModuleIcon(
            Lucide.drawable.lucide_ic_arrow_left,
            description = stringResource(R.string.module_back),
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
internal fun ModuleHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModuleBackButton(onBack)
        Text(
            title,
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
            style = COUITheme.textStyles.headlineS,
            color = COUITheme.colorScheme.labelPrimary,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

@Composable
internal fun ModuleGroup(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) PreferenceCategory(title = title)
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp), content = content)
    }
}
