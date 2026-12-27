package com.xiyunmn.cwmhook.feature.popup

import android.view.View
import com.xiyunmn.cwmhook.config.popup.ContinueCard
import com.xiyunmn.cwmhook.config.popup.PopupArea
import com.xiyunmn.cwmhook.config.popup.PopupConfig
import com.xiyunmn.cwmhook.config.popup.PopupConfigStore
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import io.github.libxposed.api.XposedModule

internal object PopupFeature {
    const val ID = "popups"
    const val LABEL = "弹窗与引导"

    @Volatile
    var config = PopupConfig()
        private set
    private lateinit var hooks: PopupHooks

    fun install(module: XposedModule, classLoader: ClassLoader) {
        hooks = PopupHooks(module, classLoader)
        val app = checkNotNull(HostProcessInspector.currentApplication())
        config = PopupConfigStore.readLocal(app).effective()
        installEnabled(config)
    }

    fun retryDeferredHooks(module: XposedModule, classLoader: ClassLoader, reason: String) {
        install(module, classLoader)
    }

    fun applyRuntimeConfig(next: PopupConfig) {
        val previous = config
        config = next.effective()
        HookDiagnostics.begin(ID, LABEL)
        try {
            installEnabled(config, previous)
        } finally {
            HookDiagnostics.end()
        }
    }

    // 首次使用一组规则时才解析对应的宿主类，后续切换由回调读取已保存的快照。
    private fun installEnabled(next: PopupConfig, previous: PopupConfig = PopupConfig()) {
        if (next.continueCard != ContinueCard.FOLLOW_HOST && previous.continueCard == ContinueCard.FOLLOW_HOST) {
            hooks.target("续读卡片") {
                hooks.intercept(hooks.host.continueCard(), "continueCard") { chain ->
                    val hide = when (config.continueCard) {
                        ContinueCard.FOLLOW_HOST -> false
                        ContinueCard.HIDE_ALL -> true
                        ContinueCard.PROMOTIONS_ONLY -> {
                            val view = chain.getArg(0) as? View
                            view != null && hooks.host.isPromotion(view.context)
                        }
                    }
                    if (hide) null else chain.proceed()
                }
            }
        }
        val active = next.hidden.mapTo(mutableSetOf()) { it.area }
        previous.hidden.forEach { active.remove(it.area) }
        for (area in active) {
            hooks.target(area.name) {
                when (area) {
                    PopupArea.HOME -> HomePopups.install(hooks)
                    PopupArea.SHELF -> ShelfPopups.install(hooks)
                    PopupArea.READING -> ReadingPopups.install(hooks)
                    PopupArea.CHAPTER_LAYOUT -> ChapterPopups.installLayout(hooks)
                    PopupArea.LAST_CHAPTER -> ChapterPopups.installLastChapter(hooks)
                    PopupArea.PLAYER -> ChapterPopups.installPlayer(hooks)
                    PopupArea.BROADCAST -> BroadcastPopups.install(hooks)
                    PopupArea.REWARD -> RewardPopups.install(hooks)
                }
            }
        }
    }
}
