package com.xiyunmn.cwmhook.feature.listening.voice

import android.app.Activity
import android.app.Dialog
import android.view.MotionEvent
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.core.compose.ModuleOverlayDialog
import com.xiyunmn.cwmhook.core.compose.PageBackPreview
import com.xiyunmn.cwmhook.core.compose.moduleSafeDrawing
import com.xiyunmn.cwmhook.core.compose.setModuleOverlayContent
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.compose.ModuleBottomSheet
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.flow.first

/** One surface per Activity. Navigation removes logical owners immediately, but retains outgoing pixels. */
internal class VoiceHost private constructor(
    private val activity: Activity,
    private val settingsWindow: Window? = null,
) {
    private class Page(val sheet: VoiceSheet) {
        val visible = MutableTransitionState(false).apply { targetState = true }
        val backPreview = PageBackPreview { sheet.alive && sheet.canPreviewBack() }
        // 退场结束至移除图层之间也处于 idle，此时已经没有像素可以遮住父页。
        val coversParent get() = visible.targetState && visible.currentState && visible.isIdle && !backPreview.moving
    }

    private val stack = mutableStateListOf<VoiceSheet>()
    private val pages = mutableStateListOf<Page>()
    private var panel by mutableStateOf<VoiceSheet?>(null)
    private var panelVisible by mutableStateOf(false)
    private var panelMounted = false
    private val mounted = mutableSetOf<VoiceSheet>()
    private var disposed = false
    private val hostSecure = (settingsWindow ?: activity.window).attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
    private val dialog by lazy {
        object : Dialog(activity, android.R.style.Theme_Material_NoActionBar) {
            private var gesture: VoiceSheet? = null
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                val top = stack.lastOrNull()
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    gesture = top?.takeIf { it in mounted && !leaving() }
                }
                if (disposed || top == null || top !== gesture) return true
                return super.dispatchTouchEvent(event)
            }
        }
    }
    private val window get() = settingsWindow ?: dialog.window

    val showing get() = stack.isNotEmpty() || pages.isNotEmpty() || panel != null
    val coversSettings: Boolean get() = pages.any { it.coversParent }
    fun behindFirstPage() = pages.firstOrNull()?.backPreview?.behind() ?: Modifier

    fun handleBack(): Boolean {
        if (!showing) return false
        if (!leaving()) stack.lastOrNull()?.back()
        return true
    }

    private fun leaving() = panel != null && !panelVisible || pages.lastOrNull()?.visible?.targetState == false

    private fun attach() {
        dialog.setModuleOverlayContent(activity, onBack = { handleBack() }) { Content() }
        dialog.setOnDismissListener { release() }
        dialog.show()
    }

    fun push(sheet: VoiceSheet): Boolean {
        if (disposed || !sheet.alive || sheet in stack) return false
        stack.add(sheet)
        if (sheet.fullScreen) pages.add(Page(sheet))
        syncPanel()
        if (sheet.sensitive) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (settingsWindow == null && !dialog.isShowing) {
            try {
                attach()
            } catch (error: Exception) {
                ModuleFileLogger.w("CWMHook.Voices", "Cannot create voice window: " + error.javaClass.simpleName)
                release()
                return false
            }
        }
        return true
    }

    fun remove(sheet: VoiceSheet) {
        if (disposed || !stack.remove(sheet)) return
        pages.find { it.sheet === sheet }?.visible?.targetState = false
        syncPanel()
        checkEmpty()
    }

    private fun syncPanel() {
        val next = stack.lastOrNull()?.takeUnless { it.fullScreen }
        panelVisible = next != null
        if (next != null || !panelMounted) panel = next
    }

    private fun checkEmpty() {
        if (disposed || settingsWindow != null || showing) return
        // A callback can replace the last sheet in the same event (e.g. a confirmation dialog).
        dialog.window?.decorView?.post {
            if (panel == null && pages.isEmpty() && stack.isEmpty()) release()
        }
    }

    fun release() {
        if (disposed) return
        disposed = true
        stack.toList().asReversed().forEach { it.close() }
        stack.clear()
        if (settingsWindow == null) {
            hosts.remove(activity, this)
            dialog.setOnDismissListener(null)
            if (dialog.isShowing) dialog.dismiss()
        }
    }

    @Composable
    fun Content() {
        val focus = LocalFocusManager.current
        val top = stack.lastOrNull()
        LaunchedEffect(top) { focus.clearFocus(force = true) }
        Box(Modifier.fillMaxSize()) {
            for (page in pages) key(page) { PageLayer(page, top === page.sheet) }
            val target = panel ?: return@Box
            val dismiss = {
                if (panelVisible && target === stack.lastOrNull()) target.back()
            }
            val finished = {
                if (!panelVisible && panel === target) {
                    panelMounted = false
                    panel = null
                    checkEmpty()
                }
            }
            if (target.modal) {
                ModuleOverlayDialog(
                    show = panelVisible,
                    title = target.title,
                    handleInsets = true,
                    onDismissRequest = dismiss,
                    onDismissFinished = finished,
                    customContent = {
                        PanelLifetime()
                        Surface(target)
                    },
                ) { target.ModalFooter() }
                return@Box
            }
            ModuleBottomSheet(
                show = panelVisible,
                onDismissRequest = dismiss,
                onDismissFinished = finished,
            ) {
                PanelLifetime()
                AnimatedContent(
                    targetState = target,
                    transitionSpec = { fadeIn(tween(170)) togetherWith fadeOut(tween(120)) },
                    label = "听书面板切换",
                ) { current -> Surface(current) }
            }
        }
    }

    @Composable
    private fun PanelLifetime() {
        DisposableEffect(Unit) {
            panelMounted = true
            onDispose { panelMounted = false }
        }
    }

    @Composable
    private fun PageLayer(page: Page, foreground: Boolean) {
        LaunchedEffect(page) {
            snapshotFlow { page.visible.isIdle && !page.visible.targetState }.first { it }
            pages.remove(page)
            checkEmpty()
        }
        AnimatedVisibility(
            visibleState = page.visible,
            enter = slideInHorizontally(tween(180)) { it / 6 } + fadeIn(tween(115)),
            exit = page.backPreview.exit,
        ) {
            // A covered page keeps its scroll and editor state. Draw it again as soon as the top page exits.
            val mask = if (foreground) Modifier else Modifier.clearAndSetSemantics { }
            val next = pages.getOrNull(pages.indexOf(page) + 1)
            Box(
                mask.fillMaxSize()
                    .then(next?.backPreview?.behind() ?: Modifier)
                    .then(page.backPreview.layer(foreground && page.visible.isIdle && !leaving()))
                    .drawWithContent {
                        val index = pages.indexOf(page)
                        if (index >= 0 && (index + 1 until pages.size).none { pages[it].coversParent }) drawContent()
                    }.background(COUITheme.colorScheme.backgroundWithCard)
                    .then(if (settingsWindow != null) Modifier.moduleSafeDrawing() else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)),
            ) { Surface(page.sheet) }
        }
    }

    @Composable
    private fun Surface(sheet: VoiceSheet) {
        DisposableEffect(sheet) {
            if (sheet.sensitive) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            onDispose {
                mounted.remove(sheet)
                if (sheet.sensitive && !hostSecure && stack.none { it.sensitive } && mounted.none { it.sensitive }) {
                    window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }
        Box(
            Modifier.onGloballyPositioned { mounted.add(sheet) }
                .pointerInput(sheet) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            if (sheet !== stack.lastOrNull()) event.changes.forEach { it.consume() }
                        }
                    }
                },
        ) { sheet.Content() }
    }

    companion object {
        private val hosts = mutableMapOf<Activity, VoiceHost>()
        fun inSettings(activity: Activity, window: Window) = VoiceHost(activity, window)
        fun forActivity(activity: Activity) = hosts.getOrPut(activity) { VoiceHost(activity) }
        fun releaseAll() = hosts.values.toList().forEach { it.release() }
    }
}
