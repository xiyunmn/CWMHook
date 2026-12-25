package com.xiyunmn.cwmhook.host.popup

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.xiyunmn.cwmhook.host.CiweiMaoClasses
import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal class HomePopupHost(private val host: PopupHost) {
    private companion object {
        const val BASE_DIALOG = "$NOVEL.widgets.dialog.MyBaseDialog"
        const val PROFILE_ITEM = "$NOVEL.widgets.bookcity.my.PersonInfoItem"
        const val RESULT = "$NOVEL.task.newtask.Result"
        const val UPDATE = "$NOVEL.task.data.my.Update"
        const val UPDATE_CALLBACK = "${CiweiMaoClasses.MAIN_FRAME_ACTIVITY}\$11"
        const val REGISTRATION_CALLBACK = "${CiweiMaoClasses.WELCOME_ACTIVITY}\$16"
    }

    fun noticeDue(): Method =
        host.method(CiweiMaoClasses.SETTINGS_MY, "isNotice", Context::class.java)
            .apply { check(returnType == Boolean::class.javaPrimitiveType) }

    fun isNoticeSource(context: Any?): Boolean = when (context?.javaClass?.name) {
        CiweiMaoClasses.MAIN_FRAME_ACTIVITY,
        "$NOVEL.activity.my.message.MessageActivity",
        "$NOVEL.activity.bookshelf.reader.ReadCompleteActivity" -> true
        else -> false
    }

    class AutomaticUpdate(host: PopupHost) {
        val callback = host.method(UPDATE_CALLBACK, "successCallback", host.type(RESULT))
        private val value = host.method(RESULT, "getValue")
        private val force = host.method(UPDATE, "getIs_force_update")

        fun isOptional(result: Any?): Boolean = runCatching {
            val flag = force.invoke(value.invoke(result)) as? String
            flag != null && flag != "1"
        }.getOrDefault(false)
    }

    fun teenIntro(): Method = host.method(CiweiMaoClasses.MINE_FRAGMENT, "showYoung")

    fun teenRestrictionNotice(): Method =
        host.method(BASE_DIALOG, "showYoungDialog", Context::class.java)

    fun novelBind(): Method = host.method(CiweiMaoClasses.READER_ACTIVITY, "showBind")

    fun comicBind(): Method = host.method("$NOVEL.activity.bookshelf.reader.comic.ComicReadActivity", "showBind")

    fun optionalBind(): Method =
        host.method(BASE_DIALOG, "showBindView2", Activity::class.java)

    fun profileInit(): Method = host.method(PROFILE_ITEM, "dgInit")

    fun profileBind(): Method = host.method(
        "$NOVEL.widgets.bookcity.my.PersonInfoLayout",
        "setPsonHomeDataToView",
        host.type("$NOVEL.task.data.my.PsonHomeData"),
    )

    fun profileItem(): Field = host.field(CiweiMaoClasses.MINE_FRAGMENT, "mTabMyItem").apply {
        check(Modifier.isStatic(modifiers) && type.name == PROFILE_ITEM)
    }

    // PersonInfoItem.dgInit 依次绑定任务红点 mRedView[0]、设置标记和内测邀请行 mItems[10]。
    fun taskDotId(): Int = profileId("item1_red_image")

    fun settingsDotId(): Int = profileId("item3_red_image")

    fun betaInviteId(): Int = profileId("item7")

    private fun profileId(name: String): Int =
        host.field("$NOVEL.R\$id", name).getInt(null).also { check(it != 0) }

    class Registration(host: PopupHost) {
        val callback = host.method(REGISTRATION_CALLBACK, "successCallback", host.type(RESULT))
        val welcome = host.field(REGISTRATION_CALLBACK, "this\$0").apply {
            check(type.name == CiweiMaoClasses.WELCOME_ACTIVITY)
        }
        val base = host.field(ContextWrapper::class.java.name, "mBase").apply {
            check(type == Context::class.java)
        }

        companion object {
            const val RECORD = "record"
            const val PROMO_ROUTE = "jump_book"
        }
    }
}
