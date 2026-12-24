package com.xiyunmn.cwmhook.ui.settings

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.xiyunmn.cwmhook.ui.common.PanelTheme
import com.xiyunmn.cwmhook.ui.common.blendColor
import com.xiyunmn.cwmhook.ui.common.dp
import com.xiyunmn.cwmhook.ui.common.edgeGlowBackground
import com.xiyunmn.cwmhook.ui.icons.IconType
import com.xiyunmn.cwmhook.ui.icons.InlineIconView

/**
 * 方向 1 修订版分组卡片行构建器：
 * - 15dp 圆角分组卡片承托同组条目，28dp 柔和浅底圆角图标徽章；
 * - 最右固定开关单列对齐（44dp 槽位），带二级页的开关行点击左侧整片直达子页并仅显示轻巧「> + 细竖线」标记；
 * - 额外动作（如自动签到手动触发）保持原有无底框主题色大尺寸图标风格。
 */
internal class ModuleSettingsRows(
    private val activity: Activity,
    private val theme: PanelTheme,
    private val content: LinearLayout,
) {
    private var activeCard: LinearLayout? = null

    fun resetGroups() {
        activeCard = null
    }

    fun endGroup() {
        activeCard = null
    }

    fun addSectionTitle(title: String) {
        activeCard = null
        content.addView(
            TextView(activity).apply {
                text = title
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(theme.subText)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(activity, 18), dp(activity, 16), dp(activity, 16), dp(activity, 8))
                includeFontPadding = false
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }

    fun addOverviewRow(
        title: String,
        subtitle: String,
        enabled: Boolean?,
        onToggle: (() -> Unit)?,
        onOpen: (() -> Unit)?,
        icon: IconType? = null,
        extraActionIcon: IconType? = null,
        onExtraAction: (() -> Unit)? = null,
        heightDp: Int? = null,
        subtitleMaxLines: Int = 2,
    ) {
        val card = ensureCard()
        if (card.childCount > 0) addCardDivider(card)
        val row = createBaseRow(title, subtitle, icon, subtitleMaxLines = subtitleMaxLines).apply {
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                when {
                    onOpen != null -> onOpen.invoke()
                    onToggle != null -> onToggle.invoke()
                }
            }
            addOverviewTrailingSlots(
                extraActionIcon = extraActionIcon,
                onExtraAction = onExtraAction,
                enabled = enabled,
                onToggle = onToggle,
                hasDisclosure = onOpen != null,
            )
        }
        card.addView(row, rowParams(subtitle.isNotBlank(), heightDp))
    }

    fun addActionRow(
        title: String,
        subtitle: String,
        icon: IconType? = null,
        hasDisclosure: Boolean = false,
        onClick: () -> Unit,
    ) {
        val card = ensureCard()
        if (card.childCount > 0) addCardDivider(card)
        val row = createBaseRow(title, subtitle, icon).apply {
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            }
            if (hasDisclosure) {
                addPureChevronRail()
            }
        }
        card.addView(row, rowParams(subtitle.isNotBlank()))
    }

    fun addChoiceRow(title: String, selected: Boolean, leadingIcon: View? = null, onClick: () -> Unit) {
        val card = ensureCard()
        if (card.childCount > 0) addCardDivider(card)
        val row = createBaseRow(title, "", leadingIcon = leadingIcon, highlighted = selected).apply {
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                onClick()
            }
            addView(
                FrameLayout(activity).apply {
                    if (selected) {
                        addView(
                            InlineIconView(activity, IconType.RADIO_SELECTED, theme.accent),
                            FrameLayout.LayoutParams(dp(activity, 28), dp(activity, 28), Gravity.CENTER),
                        )
                    }
                },
                LinearLayout.LayoutParams(dp(activity, 44), ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
        card.addView(row, rowParams(hasSubtitle = false))
    }

    fun addInfoRow(title: String, subtitle: String) {
        val card = ensureCard()
        if (card.childCount > 0) addCardDivider(card)
        val row = createBaseRow(title, subtitle).apply { isClickable = false }
        card.addView(row, rowParams(subtitle.isNotBlank()))
    }

    fun addCardContent(view: View) {
        val card = ensureCard()
        if (card.childCount > 0) addCardDivider(card)
        card.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun ensureCard(): LinearLayout {
        activeCard?.let { return it }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            clipToOutline = true
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(theme.rowBackground)
                cornerRadius = dp(activity, 15).toFloat()
                setStroke(dp(activity, 1).coerceAtLeast(1), theme.separator)
            }
        }
        content.addView(
            card,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(activity, 10)
                marginEnd = dp(activity, 10)
                bottomMargin = dp(activity, 4)
            },
        )
        activeCard = card
        return card
    }

    private fun addCardDivider(card: LinearLayout) {
        card.addView(
            View(activity).apply { setBackgroundColor(theme.separator) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                marginStart = dp(activity, 58)
                marginEnd = dp(activity, 14)
            },
        )
    }

    private fun createBaseRow(
        title: String,
        subtitle: String,
        icon: IconType? = null,
        leadingIcon: View? = null,
        subtitleMaxLines: Int = 2,
        highlighted: Boolean = false,
    ): LinearLayout {
        val rowBg = if (highlighted) {
            blendColor(theme.accent, theme.rowBackground, 0.09f)
        } else {
            theme.rowBackground
        }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            background = edgeGlowBackground(activity, rowBg, theme.accent)
            setPadding(dp(activity, 14), dp(activity, 13), dp(activity, 14), dp(activity, 13))
            val iconNode: View? = when {
                leadingIcon != null -> FrameLayout(activity).apply {
                    addView(leadingIcon, FrameLayout.LayoutParams(dp(activity, 26), dp(activity, 26), Gravity.CENTER))
                }
                icon != null -> {
                    val tint = theme.iconAccent(icon)
                    val badgeBg = blendColor(tint, theme.rowBackground, 0.13f)
                    FrameLayout(activity).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            setColor(badgeBg)
                            cornerRadius = dp(activity, 9).toFloat()
                        }
                        addView(
                            InlineIconView(activity, icon, tint),
                            FrameLayout.LayoutParams(dp(activity, 24), dp(activity, 24), Gravity.CENTER),
                        )
                    }
                }
                else -> null
            }
            if (iconNode != null) {
                addView(
                    iconNode,
                    LinearLayout.LayoutParams(dp(activity, 34), dp(activity, 34)).apply {
                        gravity = Gravity.CENTER_VERTICAL
                    },
                )
            }
            val texts = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(if (iconNode != null) dp(activity, 12) else 0, 0, dp(activity, 8), 0)
            }
            texts.addView(
                TextView(activity).apply {
                    text = title
                    textSize = 15.5f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER_VERTICAL
                    setTextColor(if (highlighted) theme.accent else theme.text)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    includeFontPadding = false
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
            if (subtitle.isNotBlank()) {
                texts.addView(
                    TextView(activity).apply {
                        text = subtitle
                        textSize = 12.5f
                        setTextColor(theme.subText)
                        maxLines = subtitleMaxLines
                        ellipsize = TextUtils.TruncateAt.END
                        includeFontPadding = false
                        setLineSpacing(0f, 1.18f)
                        setPadding(0, dp(activity, 4), 0, 0)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /**
     * 单列最右对齐：
     * - 有开关时，Switch 始终贴齐最右 44dp 槽位；
     * - 额外动作（如自动签到 ▶||）保持无底框主题色大图标，放在开关左侧 + 细竖线；
     * - 同时有子页与开关时，仅放轻巧「> + 细竖线」在开关左侧，点击左侧整片进入子页；
     * - 纯子页行无开关时，「>」居右对齐同一 44dp 槽位。
     */
    private fun LinearLayout.addOverviewTrailingSlots(
        extraActionIcon: IconType?,
        onExtraAction: (() -> Unit)?,
        enabled: Boolean?,
        onToggle: (() -> Unit)?,
        hasDisclosure: Boolean,
    ) {
        if (enabled != null) {
            if (extraActionIcon != null && onExtraAction != null) {
                addView(
                    FrameLayout(activity).apply {
                        isClickable = true
                        addView(
                            InlineIconView(activity, extraActionIcon, theme.iconAccent(extraActionIcon)),
                            FrameLayout.LayoutParams(dp(activity, 24), dp(activity, 24), Gravity.CENTER),
                        )
                        setOnClickListener {
                            performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            onExtraAction()
                        }
                    },
                    LinearLayout.LayoutParams(dp(activity, 38), dp(activity, 38)).apply {
                        gravity = Gravity.CENTER_VERTICAL
                    },
                )
                addVerticalHairline()
            } else if (hasDisclosure) {
                addView(
                    InlineIconView(activity, IconType.CHEVRON_RIGHT, theme.chevron),
                    LinearLayout.LayoutParams(dp(activity, 20), dp(activity, 20)).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        marginEnd = dp(activity, 5)
                    },
                )
                addVerticalHairline()
            }
            addView(
                FrameLayout(activity).apply {
                    addView(
                        ModuleSettingsToggleIconView(activity, theme, enabled).apply {
                            isClickable = onToggle != null
                            setOnClickListener {
                                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                onToggle?.invoke()
                            }
                        },
                        FrameLayout.LayoutParams(dp(activity, 48), dp(activity, 40), Gravity.CENTER),
                    )
                },
                LinearLayout.LayoutParams(dp(activity, 50), dp(activity, 42)).apply {
                    gravity = Gravity.CENTER_VERTICAL
                },
            )
        } else if (hasDisclosure) {
            addPureChevronRail()
        }
    }

    private fun LinearLayout.addVerticalHairline() {
        addView(
            View(activity).apply { setBackgroundColor(theme.separator) },
            LinearLayout.LayoutParams(dp(activity, 1).coerceAtLeast(1), dp(activity, 20)).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginEnd = dp(activity, 8)
            },
        )
    }

    private fun LinearLayout.addPureChevronRail() {
        addView(
            FrameLayout(activity).apply {
                addView(
                    InlineIconView(activity, IconType.CHEVRON_RIGHT, theme.chevron),
                    FrameLayout.LayoutParams(dp(activity, 22), dp(activity, 22), Gravity.END or Gravity.CENTER_VERTICAL),
                )
            },
            LinearLayout.LayoutParams(dp(activity, 50), dp(activity, 40)).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
        )
    }

    private fun rowParams(hasSubtitle: Boolean = true, heightDp: Int? = null): LinearLayout.LayoutParams {
        val minH = heightDp ?: if (hasSubtitle) 60 else 50
        return LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            // minHeight 通过 LinearLayout 参数配合 wrap_content 自适应两行说明
            height = if (heightDp != null) dp(activity, heightDp) else ViewGroup.LayoutParams.WRAP_CONTENT
        }.also {
            // 留白由 createBaseRow 的 padding(10dp) 与文字行高自然撑出 >= minH
            @Suppress("UNUSED_EXPRESSION")
            minH
        }
    }
}
