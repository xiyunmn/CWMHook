package com.xiyunmn.cwmhook.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.popup.ContinueCard
import com.xiyunmn.cwmhook.config.popup.PopupConfig
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.core.compose.ModuleChoice
import com.xiyunmn.cwmhook.core.compose.ModuleGroup
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.CardListGroupScope
import io.github.suqi8.coui.kmp.basic.SegmentButton

internal enum class PopupTab(val label: Int) {
    HOME(R.string.popup_tab_home),
    READING(R.string.popup_tab_reading),
    GUIDE(R.string.popup_tab_guide),
    NOTICE(R.string.popup_tab_notice),
}

internal class PopupPageState {
    var tab by mutableStateOf(PopupTab.HOME)
    var broadcastEditable by mutableStateOf(false)
    val scroll = PopupTab.entries.associateWith { ScrollState(0) }
}

@Composable
internal fun PopupControls(
    page: PopupPageState,
    settings: ModuleSettingsDraft,
    onResume: () -> Unit,
    onChange: (PopupConfig.() -> PopupConfig) -> Unit,
    onBroadcastChanged: (Boolean) -> Unit,
) {
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (focused) onResume()
    }
    val config = settings.popups
    fun CardListGroupScope.rule(rule: PopupRule, title: Int, summary: Int? = null, enabled: Boolean = true) {
        item {
            SettingsSwitchRow(
                title = stringResource(title),
                summary = summary?.let { stringResource(it) },
                checked = rule in config.hidden,
                enabled = enabled,
                onCheckedChange = { checked -> onChange { withRule(rule, checked) } },
            )
        }
    }

    SegmentButton(
        items = PopupTab.entries.map { stringResource(it.label) },
        selectedIndex = page.tab.ordinal,
        onSelectedIndexChange = { page.tab = PopupTab.entries[it] },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
    key(page.tab) {
        Column(Modifier.fillMaxWidth().verticalScroll(page.scroll.getValue(page.tab))) {
            when (page.tab) {
                PopupTab.HOME -> {
                    PopupGroup(R.string.popup_group_shelf) {
                        item {
                            ModuleChoice(
                                title = stringResource(R.string.popup_continue),
                                items = listOf(
                                    stringResource(R.string.popup_card_default),
                                    stringResource(R.string.popup_card_promotions),
                                    stringResource(R.string.popup_card_all),
                                ),
                                selectedIndex = config.continueCard.ordinal,
                                onSelectedIndexChange = { index ->
                                    onChange { copy(continueCard = ContinueCard.entries[index]) }
                                },
                            )
                        }
                        rule(PopupRule.SHELF_POSTER, R.string.popup_shelf_poster)
                        rule(
                            PopupRule.SHELF_ACTIVITY, R.string.popup_shelf_activity,
                            R.string.popup_shelf_activity_summary,
                        )
                        rule(
                            PopupRule.SHELF_DOT, R.string.popup_shelf_dot,
                            enabled = PopupRule.SHELF_ACTIVITY !in config.hidden,
                        )
                        rule(PopupRule.SHELF_NEWBIE, R.string.popup_shelf_newbie)
                    }
                    PopupGroup(R.string.popup_group_store) {
                        rule(PopupRule.STORE_NOTICE, R.string.popup_store_notice)
                        rule(PopupRule.STORE_ACTIVITY, R.string.popup_store_activity)
                    }
                    PopupGroup(R.string.popup_group_profile) {
                        rule(PopupRule.PROFILE_TASK_DOT, R.string.popup_profile_task_dot)
                        rule(PopupRule.PROFILE_SETTINGS_DOT, R.string.popup_profile_settings_dot)
                        rule(PopupRule.BETA_INVITE, R.string.popup_beta_invite)
                    }
                }
                PopupTab.READING -> {
                    PopupGroup(R.string.popup_group_add) {
                        rule(PopupRule.READING_ADD, R.string.popup_reading_add, R.string.popup_reading_add_summary)
                        rule(PopupRule.CHAPTER_ADD, R.string.popup_chapter_add)
                        rule(PopupRule.EXIT_ADD, R.string.popup_exit_add, R.string.popup_exit_add_summary)
                    }
                    PopupGroup(R.string.popup_group_exit) {
                        rule(PopupRule.EXIT_FEEDBACK, R.string.popup_exit_feedback)
                        rule(PopupRule.AUTO_RECHARGE, R.string.popup_auto_recharge, R.string.popup_auto_recharge_summary)
                        rule(PopupRule.SCREENSHOT_REPORT, R.string.popup_screenshot_report)
                        rule(PopupRule.CATALOG_UPDATED, R.string.popup_catalog_updated)
                        rule(
                            PopupRule.KEEP_LAST_CHAPTER, R.string.popup_keep_last_chapter,
                            R.string.popup_keep_last_chapter_summary,
                        )
                    }
                }
                PopupTab.GUIDE -> {
                    PopupGroup(R.string.popup_group_first) {
                        rule(PopupRule.TEEN_INTRO, R.string.popup_teen_intro, R.string.popup_teen_intro_summary)
                        rule(
                            PopupRule.NEW_USER_SELECTION, R.string.popup_new_user_selection,
                            R.string.popup_new_user_selection_summary,
                        )
                        rule(PopupRule.SHELF_GUIDE, R.string.popup_shelf_guide)
                    }
                    PopupGroup(R.string.popup_group_reader) {
                        rule(PopupRule.NOVEL_GUIDE, R.string.popup_novel_guide)
                        rule(PopupRule.COMIC_GUIDE, R.string.popup_comic_guide)
                        rule(
                            PopupRule.LISTENING_GUIDE, R.string.popup_listening_guide,
                            R.string.popup_listening_guide_summary,
                        )
                    }
                    PopupGroup(R.string.popup_group_chest) {
                        rule(PopupRule.BROADCAST_GUIDE, R.string.popup_broadcast_guide)
                        rule(PopupRule.CHEST_GUIDE, R.string.popup_chest_guide, R.string.popup_chest_guide_summary)
                    }
                }
                PopupTab.NOTICE -> {
                    PopupGroup(R.string.popup_group_broadcast) {
                        item {
                            val summary = when {
                                settings.broadcastEnabled == null -> R.string.popup_broadcast_unavailable
                                !page.broadcastEditable -> R.string.popup_broadcast_locked
                                else -> R.string.popup_global_summary
                            }
                            SettingsSwitchRow(
                                title = stringResource(R.string.popup_global),
                                summary = stringResource(summary),
                                checked = settings.broadcastEnabled == false,
                                enabled = page.broadcastEditable && settings.broadcastEnabled != null,
                                onCheckedChange = { onBroadcastChanged(!it) },
                            )
                        }
                        rule(
                            PopupRule.READING_BROADCAST, R.string.popup_reading_broadcast,
                            R.string.popup_reading_broadcast_summary,
                            enabled = settings.broadcastEnabled != false,
                        )
                    }
                    PopupGroup(R.string.popup_group_account) {
                        rule(PopupRule.PUSH_PROMPT, R.string.popup_push_prompt, R.string.popup_push_prompt_summary)
                        rule(PopupRule.AUTO_UPDATE, R.string.popup_auto_update, R.string.popup_auto_update_summary)
                        rule(PopupRule.OPTIONAL_BIND, R.string.popup_optional_bind)
                        rule(
                            PopupRule.REGISTRATION_PROMO, R.string.popup_registration_promo,
                            R.string.popup_registration_promo_summary,
                        )
                    }
                    PopupGroup(R.string.popup_group_rewards) {
                        rule(PopupRule.SIGNIN_EXTRAS, R.string.popup_signin_extras, R.string.popup_signin_extras_summary)
                        rule(PopupRule.BLADE_TIP, R.string.popup_blade_tip, R.string.popup_blade_tip_summary)
                        rule(PopupRule.REMINDER_PROMO, R.string.popup_reminder_promo)
                        rule(PopupRule.RECHARGE_PROMO, R.string.popup_recharge_promo)
                        rule(PopupRule.PAYMENT_ANIMATION, R.string.popup_payment_animation)
                    }
                }
            }
        }
    }
}

@Composable
private fun PopupGroup(title: Int, rows: CardListGroupScope.() -> Unit) {
    ModuleGroup(stringResource(title)) {
        CardListGroup { rows() }
    }
}
