package com.xiyunmn.cwmhook.host.popup

import android.app.Dialog
import android.widget.ImageView
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.lang.reflect.Method

internal object RewardPopupHost {
    private const val NOVEL = CiweiMaoPackages.NOVEL
    private const val REWARD = "$NOVEL.task.data.my.MissionRewardData"
    private const val PAY_SUCCESS = "$NOVEL.activity.my.pay.PaySuccessActivity"

    const val SHELF_SIGN = "$NOVEL.activity.bookshelf.newbookshelf.SignLay"
    const val CAROUSEL_SIGN = "$NOVEL.view.SignLayout"

    class SignIn(host: PopupHost, owner: String) {
        val show = host.method(owner, "showPop", host.type(REWARD)).apply { check(returnType == Void.TYPE) }
        private val create = host.type(REWARD).getDeclaredConstructor()
        private val bonus = host.field(REWARD, "bonus")
        private val recommendations = host.field(REWARD, "recommend_info")

        // 371 的普通签到模板只读取 bonus。给展示方法一份独立参数，保留成功回调中的完整回包。
        fun rewardsOnly(reward: Any?): Any? {
            val books = recommendations.get(reward) as? List<*> ?: return null
            if (books.isEmpty()) return null
            val earned = bonus.get(reward) ?: return null
            return create.newInstance().also { copy ->
                bonus.set(copy, earned)
                recommendations.set(copy, emptyList<Any>())
            }
        }
    }

    fun bladeTip(host: PopupHost): Method = host.method(
        "$NOVEL.activity.my.mission.MissionViewNew",
        "showDaopianBouns",
        String::class.java,
        String::class.java,
    ).apply { check(returnType == Void.TYPE) }

    fun reminderPromo(host: PopupHost) =
        Promo(host, "$NOVEL.activity.bookshelf.reader.ReadCompleteActivity", "getActivity", "activityImg")

    fun rechargePromo(host: PopupHost) =
        Promo(host, "$NOVEL.activity.my.pay.PayView", "getAllCouponList", "picImg")

    class Promo(host: PopupHost, page: String, factory: String, imageName: String) {
        private val callback = host.success(page, factory)
        val success = callback.method
        private val owner = callback.owner
        private val image = host.field(owner.type.name, imageName).apply { check(type == ImageView::class.java) }

        fun image(receiver: Any?): ImageView? = image.get(owner.get(receiver)) as? ImageView
    }

    class Payment(host: PopupHost) {
        val initWidgets = host.method(PAY_SUCCESS, "initWidgets")
        private val dialog = host.field(PAY_SUCCESS, "mDialog").apply {
            check(type == host.type("$NOVEL.widgets.dialog.MyPaySuccDialog"))
        }

        fun successDialog(activity: Any?): Dialog? = dialog.get(activity) as? Dialog
    }
}
