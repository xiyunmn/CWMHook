package com.xiyunmn.cwmhook.feature.popup

import android.view.View
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.host.popup.RewardPopupHost

internal object RewardPopups {
    fun install(hooks: PopupHooks) {
        hooks.target("书架签到成功推荐") {
            hooks.signIn(RewardPopupHost.SHELF_SIGN, "reward.shelfSignIn")
        }
        hooks.target("轮播区签到成功推荐") {
            hooks.signIn(RewardPopupHost.CAROUSEL_SIGN, "reward.carouselSignIn")
        }
        hooks.target("萌新刀片二次教学") {
            hooks.intercept(RewardPopupHost.bladeTip(hooks.host), "reward.bladeTip") { chain ->
                if (hooks.enabled(PopupRule.BLADE_TIP)) null else chain.proceed()
            }
        }
        hooks.target("催更页活动图") {
            hooks.promo(RewardPopupHost.reminderPromo(hooks.host), PopupRule.REMINDER_PROMO, "reward.reminderPromo")
        }
        hooks.target("充值宣传图") {
            hooks.promo(RewardPopupHost.rechargePromo(hooks.host), PopupRule.RECHARGE_PROMO, "reward.rechargePromo")
        }
        hooks.target("支付成功动画") {
            val payment = RewardPopupHost.Payment(hooks.host)
            hooks.after(payment.initWidgets, "reward.paymentAnimation") { chain ->
                if (!hooks.enabled(PopupRule.PAYMENT_ANIMATION)) return@after
                // 结果页已绑定返回入口并发起余额刷新。宿主延迟关闭时仍会读取同一个 mDialog。
                runCatching {
                    val dialog = payment.successDialog(chain.thisObject)
                    if (dialog?.isShowing == true) dialog.dismiss()
                }
            }
        }
    }

    private fun PopupHooks.signIn(owner: String, id: String) {
        val sign = RewardPopupHost.SignIn(host, owner)
        intercept(sign.show, id) { chain ->
            if (!enabled(PopupRule.SIGNIN_EXTRAS)) return@intercept chain.proceed()
            val rewards = runCatching { sign.rewardsOnly(chain.getArg(0)) }.getOrNull()
            if (rewards == null) chain.proceed() else chain.proceed(arrayOf(rewards))
        }
    }

    private fun PopupHooks.promo(promo: RewardPopupHost.Promo, rule: PopupRule, id: String) {
        // 充值页在同一回调中填充渠道、档位和上次选择，等宿主绑定完成后只收起图片。
        after(promo.success, id) { chain ->
            if (enabled(rule)) runCatching { promo.image(chain.thisObject)?.visibility = View.GONE }
        }
    }
}
