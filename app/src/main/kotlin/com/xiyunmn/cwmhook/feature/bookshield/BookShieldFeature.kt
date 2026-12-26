package com.xiyunmn.cwmhook.feature.bookshield

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.config.bookshield.BookShieldStore
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.core.FeatureHooks
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.core.runtime.HookDiagnostics
import com.xiyunmn.cwmhook.core.runtime.HostProcessInspector
import com.xiyunmn.cwmhook.core.runtime.ModuleLifetime
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.advancedsearch.SearchAccount
import com.xiyunmn.cwmhook.host.bookshield.ShieldHost
import com.xiyunmn.cwmhook.host.bookshield.ShieldPage
import io.github.libxposed.api.XposedModule

internal object BookShieldFeature {
    const val ID = "bookshield"
    const val LABEL = "书籍屏蔽"
    private const val TAG = "CWMHook.BookShield"
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var hooks: ShieldHooks? = null
    @Volatile var rules = ShieldRules(BookShieldConfig())
        private set
    @Volatile var showSearch = false
        private set

    fun install(module: XposedModule, loader: ClassLoader) {
        val app = checkNotNull(HostProcessInspector.currentApplication())
        val next = ShieldHooks(module, loader)
        hooks = next
        background({
            val config = BookShieldStore.read(app)
            if (config.active || config.quick) next.host
            config
        }) { result ->
            if (hooks !== next) return@background
            result.onSuccess { apply(it, force = true) }.onFailure {
                HookDiagnostics.begin(ID, LABEL)
                try {
                    HookDiagnostics.unavailable("读取本地屏蔽规则", it.javaClass.simpleName)
                } finally {
                    HookDiagnostics.end()
                }
            }
        }
    }

    fun retry(module: XposedModule, loader: ClassLoader, reason: String) = install(module, loader)

    fun apply(config: BookShieldConfig, force: Boolean = false) {
        if (XposedCompat.isRetiring() || !BookShieldStore.current(config)) return
        val previous = rules.config
        if (!force && config == previous) return
        rules = ShieldRules(config)
        if (previous.active && (!config.active || previous.areas != config.areas)) ShieldDelivery.restoreViews()
        if (!config.quick) ShieldQuick.clear()
        if (!config.active) showSearch = false
        val installer = hooks ?: return
        if (!config.active && !config.quick) return
        HookDiagnostics.begin(ID, LABEL)
        try {
            installer.target("宿主书籍模型") { installer.install(config) }
        } finally {
            HookDiagnostics.end()
        }
    }

    fun revealSearch(show: Boolean) {
        showSearch = show
    }

    fun resetSession() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { if (!XposedCompat.isRetiring()) resetSession() }
            return
        }
        showSearch = false
        rules = ShieldRules(rules.config)
        ShieldHistory.clear()
        ShieldQuick.clear()
        ShieldDelivery.restoreViews()
        ShieldPaging.clear()
        ShieldRanking.clear()
    }

    fun prepareForHotReload() {
        hooks = null
        rules = ShieldRules(BookShieldConfig())
        resetSession()
    }

    fun <T> background(work: () -> T, done: (Result<T>) -> Unit) {
        if (!ModuleLifetime.beginTask()) return
        try {
            Thread({
                val result = runCatching(work)
                val posted = main.post {
                    try {
                        if (!XposedCompat.isRetiring()) done(result)
                    } finally {
                        ModuleLifetime.finishTask()
                    }
                }
                if (!posted) ModuleLifetime.finishTask()
            }, "CWMHook-Shield").start()
        } catch (error: Throwable) {
            ModuleLifetime.finishTask()
            done(Result.failure(error))
        }
    }

    fun failed(area: String, error: Throwable) {
        ModuleFileLogger.w(TAG, "$area: ${error.javaClass.simpleName}")
    }
}

internal class ShieldHooks(module: XposedModule, loader: ClassLoader) : FeatureHooks(module, "CWMHook.BookShield") {
    val host by lazy { ShieldHost(loader) }
    val footer by lazy { ShieldPage.Footer(host) }
    val change by lazy { ShieldHost.Change(host) }
    private val account by lazy { SearchAccount(loader) }
    private var reader: String? = null
    private var accountKnown = false
    private val installed = mutableSetOf<ShieldArea>()
    private var quickInstalled = false
    private var offlineInstalled = false

    fun ensureOffline() {
        if (offlineInstalled) return
        ShieldPaging.watchOffline(this, ShieldPage.Offline(host))
        offlineInstalled = true
    }

    fun install(config: BookShieldConfig) {
        val api = host
        if (!accountKnown) target("切换账号") {
            reader = account.current()
            after(api.method(CiweiMaoClasses.LOGINED_USER, "clearLoginedUser", Context::class.java), "logout") {
                BookShieldFeature.resetSession()
                reader = null
            }
            after(api.method(CiweiMaoClasses.LOGINED_USER, "setLoginToken", String::class.java), "login") { checkAccount() }
            accountKnown = true
        }
        if (config.quick && !quickInstalled) target("长按详情书名") {
            ShieldQuick.install(this)
            quickInstalled = true
        }
        if (!config.active) return
        for (area in config.areas) {
            if (area in installed) continue
            target(area.title) {
                when (area) {
                    ShieldArea.RANK, ShieldArea.COMIC_RANK -> ShieldRanking.install(this, area)
                    ShieldArea.ADVANCED -> Unit
                    else -> ShieldDelivery.install(this, area)
                }
                installed += area
            }
        }
    }

    private fun checkAccount() {
        if (!accountKnown) return
        val current = account.current()
        if (reader != current) {
            reader = current
            BookShieldFeature.resetSession()
        }
    }

    fun batch(area: ShieldArea): ShieldBatch? {
        if (!BookShieldFeature.rules.applies(area)) return null
        checkAccount()
        if (BookShieldFeature.showSearch && (area == ShieldArea.SEARCH || area == ShieldArea.TAG)) return null
        return ShieldBatch(host, BookShieldFeature.rules, area)
    }
}
