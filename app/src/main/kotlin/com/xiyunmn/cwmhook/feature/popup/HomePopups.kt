package com.xiyunmn.cwmhook.feature.popup

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.view.View
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.core.logging.ModuleFileLogger
import com.xiyunmn.cwmhook.host.popup.HomePopupHost
import com.xiyunmn.cwmhook.host.popup.HomePopupHost.Registration
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

internal object HomePopups {
    fun install(hooks: PopupHooks) {
        val home = HomePopupHost(hooks.host)
        hooks.target("首页、消息中心和催更页推送劝导") {
            // 三处共用提醒间隔判断。返回 false 时两个退出入口会自行 finish。
            hooks.intercept(home.noticeDue(), "home.pushPrompt") { chain ->
                if (hooks.enabled(PopupRule.PUSH_PROMPT) && home.isNoticeSource(chain.getArg(0))) {
                    false
                } else {
                    chain.proceed()
                }
            }
        }
        hooks.target("首页自动普通更新") {
            val update = HomePopupHost.AutomaticUpdate(hooks.host)
            hooks.intercept(update.callback, "home.autoUpdate") { chain ->
                if (hooks.enabled(PopupRule.AUTO_UPDATE) && update.isOptional(chain.getArg(0))) {
                    null
                } else {
                    chain.proceed()
                }
            }
        }
        hooks.target("青少年模式介绍") {
            hooks.skipPrompt(home.teenIntro(), "home.teenIntro", PopupRule.TEEN_INTRO)
        }
        hooks.target("青少年模式受限操作提示") {
            // 调用方已根据模式拒绝操作，弹窗只提供说明和前往关闭模式页的快捷入口。
            hooks.skipPrompt(home.teenRestrictionNotice(), "home.teenRestrictionNotice", PopupRule.TEEN_INTRO)
        }
        // 小说和漫画的外层方法还会写 49 天计时。购买、投票等成功回调直接调用内层“以后”提示。
        hooks.target("小说购买区可选绑定提醒") {
            hooks.skipPrompt(home.novelBind(), "home.novelBind", PopupRule.OPTIONAL_BIND)
        }
        hooks.target("漫画购买区可选绑定提醒") {
            hooks.skipPrompt(home.comicBind(), "home.comicBind", PopupRule.OPTIONAL_BIND)
        }
        hooks.target("可选账号绑定提醒") {
            hooks.skipPrompt(home.optionalBind(), "home.optionalBind", PopupRule.OPTIONAL_BIND)
        }
        installProfile(hooks, home)
        hooks.target("注册后推广书跳转") {
            val registration = Registration(hooks.host)
            hooks.intercept(registration.callback, "home.registrationPromo") { chain ->
                if (hooks.enabled(PopupRule.REGISTRATION_PROMO)) {
                    registerWithoutPromo(registration, chain)
                } else {
                    chain.proceed()
                }
            }
        }
    }

    private fun PopupHooks.skipPrompt(method: Method, id: String, rule: PopupRule) {
        check(method.returnType == Void.TYPE)
        intercept(method, id) { chain -> if (enabled(rule)) null else chain.proceed() }
    }

    private fun installProfile(hooks: PopupHooks, home: HomePopupHost) {
        fun hideOnInit(id: String, rule: PopupRule, viewId: Int) {
            hooks.after(home.profileInit(), id) { chain ->
                if (hooks.enabled(rule)) {
                    (chain.thisObject as? View)?.findViewById<View>(viewId)?.visibility = View.GONE
                }
            }
        }

        // 布局默认显示任务红点，缓存和网络回填各自还会重设可见性。
        hooks.target("个人中心初始任务红点") {
            hideOnInit("home.initialTaskDot", PopupRule.PROFILE_TASK_DOT, home.taskDotId())
        }
        hooks.target("个人中心任务红点刷新") {
            val item = home.profileItem()
            val dotId = home.taskDotId()
            hooks.after(home.profileBind(), "home.profileTaskDot") {
                if (hooks.enabled(PopupRule.PROFILE_TASK_DOT)) {
                    (item.get(null) as? View)?.findViewById<View>(dotId)?.visibility = View.GONE
                }
            }
        }
        hooks.target("个人中心首次设置红点") {
            hideOnInit("home.profileSettingsDot", PopupRule.PROFILE_SETTINGS_DOT, home.settingsDotId())
        }
        hooks.target("个人中心内测邀请") {
            hideOnInit("home.betaInvite", PopupRule.BETA_INVITE, home.betaInviteId())
        }
    }

    // 371 在同一个成功回调里保存账号、同步青少年状态，再直接读取跳转键并导航。
    // 只让本次回调使用宿主的默认路由，避开推广点击上报及其对新人引导、续读状态的写入。
    private fun registerWithoutPromo(registration: Registration, chain: XposedInterface.Chain): Any? {
        val page = runCatching { registration.welcome.get(chain.thisObject) as? Activity }.getOrNull()
            ?: return chain.proceed()
        val original = page.baseContext ?: return chain.proceed()
        val scoped = RegistrationContext(original)
        if (!registration.setBase(page, scoped)) return chain.proceed()
        try {
            return chain.proceed()
        } finally {
            scoped.owner = null
            if (page.baseContext === scoped) registration.setBase(page, original)
        }
    }

    private fun Registration.setBase(page: Activity, context: Context): Boolean =
        runCatching { base.set(page, context) }.onFailure {
            ModuleFileLogger.w("CWMHook.Popups", "Cannot switch registration context", it)
        }.isSuccess

    private class RegistrationContext(base: Context) : ContextWrapper(base) {
        var owner: Thread? = Thread.currentThread()

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val prefs = super.getSharedPreferences(name, mode)
            if (name != Registration.RECORD || mode != Context.MODE_PRIVATE) return prefs
            return object : SharedPreferences by prefs {
                override fun getInt(key: String?, defValue: Int): Int {
                    if (key == Registration.PROMO_ROUTE && Thread.currentThread() === owner) return defValue
                    return prefs.getInt(key, defValue)
                }
            }
        }
    }
}
