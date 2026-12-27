package com.xiyunmn.cwmhook.config.popup

import android.content.Context

internal enum class ContinueCard { FOLLOW_HOST, PROMOTIONS_ONLY, HIDE_ALL }

// 按宿主入口组织安装范围。各项保存稳定名称，不依赖设置页排布或枚举序号。
internal enum class PopupArea { HOME, SHELF, READING, CHAPTER_LAYOUT, LAST_CHAPTER, PLAYER, BROADCAST, REWARD }

internal enum class PopupRule(val area: PopupArea) {
    READING_ADD(PopupArea.READING),
    AUTO_RECHARGE(PopupArea.READING),
    EXIT_FEEDBACK(PopupArea.READING),
    EXIT_ADD(PopupArea.READING),
    SCREENSHOT_REPORT(PopupArea.READING),
    CATALOG_UPDATED(PopupArea.READING),
    NOVEL_GUIDE(PopupArea.READING),
    COMIC_GUIDE(PopupArea.READING),

    CHAPTER_ADD(PopupArea.CHAPTER_LAYOUT),
    KEEP_LAST_CHAPTER(PopupArea.LAST_CHAPTER),
    LISTENING_GUIDE(PopupArea.PLAYER),

    SHELF_POSTER(PopupArea.SHELF),
    SHELF_ACTIVITY(PopupArea.SHELF),
    SHELF_DOT(PopupArea.SHELF),
    SHELF_NEWBIE(PopupArea.SHELF),
    SHELF_GUIDE(PopupArea.SHELF),
    NEW_USER_SELECTION(PopupArea.SHELF),
    STORE_NOTICE(PopupArea.SHELF),
    STORE_ACTIVITY(PopupArea.SHELF),

    PUSH_PROMPT(PopupArea.HOME),
    AUTO_UPDATE(PopupArea.HOME),
    TEEN_INTRO(PopupArea.HOME),
    OPTIONAL_BIND(PopupArea.HOME),
    PROFILE_TASK_DOT(PopupArea.HOME),
    PROFILE_SETTINGS_DOT(PopupArea.HOME),
    BETA_INVITE(PopupArea.HOME),
    REGISTRATION_PROMO(PopupArea.HOME),

    SIGNIN_EXTRAS(PopupArea.REWARD),
    BLADE_TIP(PopupArea.REWARD),
    REMINDER_PROMO(PopupArea.REWARD),
    RECHARGE_PROMO(PopupArea.REWARD),
    PAYMENT_ANIMATION(PopupArea.REWARD),

    READING_BROADCAST(PopupArea.BROADCAST),
    BROADCAST_GUIDE(PopupArea.BROADCAST),
    CHEST_GUIDE(PopupArea.BROADCAST),
}

internal data class PopupConfig(
    val hidden: Set<PopupRule> = emptySet(),
    val continueCard: ContinueCard = ContinueCard.FOLLOW_HOST,
    val version: Int = 0,
    val enabled: Boolean = false,
) {
    fun effective() = if (enabled) this else copy(hidden = emptySet(), continueCard = ContinueCard.FOLLOW_HOST)

    fun withRule(rule: PopupRule, checked: Boolean): PopupConfig =
        copy(hidden = if (checked) hidden + rule else hidden - rule)
}

internal object PopupConfigStore {
    // 沿用原续读卡片的偏好文件，同一次事务内完成三态迁移和规则保存。
    private const val PREF = "cwmhook_bookshelf"
    private const val LEGACY_HIDE_CARD = "hide_continue_reading_card"
    private const val CONTINUE_CARD = "continue_card"
    private const val HIDDEN = "hidden_prompts"
    private const val ENABLED = "popup_enabled"
    private const val VERSION = "version"

    fun readLocal(context: Context): PopupConfig {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val names = prefs.getStringSet(HIDDEN, null).orEmpty()
        val mode = prefs.getString(CONTINUE_CARD, null)
        val card = ContinueCard.entries.firstOrNull { it.name == mode }
            ?: if (prefs.getBoolean(LEGACY_HIDE_CARD, false)) ContinueCard.HIDE_ALL else ContinueCard.FOLLOW_HOST
        val hidden = PopupRule.entries.filterTo(mutableSetOf()) { it.name in names }
        return PopupConfig(
            hidden = hidden,
            continueCard = card,
            version = prefs.getInt(VERSION, 0).coerceAtLeast(0),
            enabled = prefs.getBoolean(ENABLED, hidden.isNotEmpty() || card != ContinueCard.FOLLOW_HOST),
        )
    }

    fun writeLocal(context: Context, config: PopupConfig): Boolean {
        return context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(ENABLED, config.enabled)
            .putStringSet(HIDDEN, config.hidden.mapTo(mutableSetOf()) { it.name })
            .putString(CONTINUE_CARD, config.continueCard.name)
            .remove(LEGACY_HIDE_CARD)
            .putInt(VERSION, config.version)
            .commit()
    }
}
