package com.xiyunmn.cwmhook.feature.bookshield

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.view.View
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.lucide.R as Lucide
import com.xiyunmn.cwmhook.R
import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.config.bookshield.BookShieldStore
import com.xiyunmn.cwmhook.config.bookshield.RuleKind
import com.xiyunmn.cwmhook.core.XposedCompat
import com.xiyunmn.cwmhook.core.compose.GuardOverlayExit
import com.xiyunmn.cwmhook.core.compose.ModuleIcon
import com.xiyunmn.cwmhook.core.compose.cancelMovedTaps
import com.xiyunmn.cwmhook.core.compose.setModuleOverlayContent
import com.xiyunmn.cwmhook.feature.settings.ModuleSettingsEntryResolver
import com.xiyunmn.cwmhook.host.bookshield.ShieldHost
import com.xiyunmn.cwmhook.host.bookshield.ShieldTargets as T
import com.xiyunmn.cwmhook.ui.settings.ModuleSettingsDraft
import com.xiyunmn.cwmhook.ui.settings.SettingsBackup
import io.github.suqi8.coui.kmp.basic.*
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal object ShieldQuick {
    private val titles = WeakHashMap<Activity, WeakReference<View>>()
    private var dialog: Dialog? = null

    fun install(hooks: ShieldHooks) = with(hooks) {
        val detail = ShieldHost.Detail(host)
        val resolver = ModuleSettingsEntryResolver()
        fun bind(activity: Activity) {
            if (!BookShieldFeature.rules.config.quick) return
            val header = detail.header.get(activity) ?: return
            val target = detail.name.get(header) as? View ?: return
            if (titles[activity]?.get() === target) return
            release(activity)
            if (target.isLongClickable) return
            titles[activity] = WeakReference(target)
            target.setOnLongClickListener {
                val current = detail.header.get(activity) ?: return@setOnLongClickListener false
                if (detail.name.get(current) !== it) return@setOnLongClickListener false
                val item = detail.info.get(current) ?: return@setOnLongClickListener false
                val id = host.id(item) ?: return@setOnLongClickListener false
                if (id != detail.bookId.get(activity)) return@setOnLongClickListener false
                show(activity, host.read(item, id))
            }
        }
        after(detail.bind, "quick.bind") { chain ->
            val header = chain.thisObject as? View ?: return@after
            val activity = resolver.findActivity(header.context) ?: return@after
            if (detail.header.declaringClass.isInstance(activity)) bind(activity)
        }
        after(detail.resume, "quick.resume") { chain -> bind(chain.thisObject as Activity) }
        after(detail.destroy, "quick.release") { chain -> release(chain.thisObject as Activity) }
        target("长按猜你喜欢") {
            val callback = host.method(T.SEARCH_LONG, "onLongClick", View::class.java)
            val adapter = host.field(T.SEARCH_LONG, "this\$0")
            val page = host.field(adapter.type.name, "act")
            val info = host.field(T.SEARCH_LONG, "val\$info")
            intercept(callback, "quick.suggest") { chain ->
                if (!BookShieldFeature.rules.config.quick) return@intercept chain.proceed()
                val item = info.get(chain.thisObject) ?: return@intercept chain.proceed()
                val id = host.id(item) ?: return@intercept chain.proceed()
                val owner = page.get(adapter.get(chain.thisObject)) as? Activity ?: return@intercept chain.proceed()
                if (show(owner, host.read(item, id))) true else chain.proceed()
            }
        }
        for (path in listOf(T.DETAIL_LONG, T.COMPLETE_LONG)) target("长按同类作品 · $path") {
            val api = ShieldHost.LongPress(host, path)
            intercept(api.method, "quick.$path") { chain ->
                if (!BookShieldFeature.rules.config.quick) return@intercept chain.proceed()
                val owner = api.activity.get(chain.thisObject) as? Activity ?: return@intercept chain.proceed()
                val rows = api.books.get(chain.thisObject) as? List<*> ?: return@intercept chain.proceed()
                val item = rows.getOrNull(chain.getArg(2) as Int) ?: return@intercept chain.proceed()
                val id = host.id(item) ?: return@intercept chain.proceed()
                if (show(owner, host.read(item, id))) true else chain.proceed()
            }
        }
    }

    private fun release(activity: Activity) {
        titles.remove(activity)?.get()?.let {
            it.setOnLongClickListener(null)
            it.isLongClickable = false
        }
        if (dialog?.ownerActivity === activity) dialog?.dismiss()
    }

    fun clear() {
        titles.keys.toList().forEach(::release)
        dialog?.dismiss()
        dialog = null
    }

    private fun show(activity: Activity, book: ShieldBook): Boolean {
        if (activity.isDestroyed || activity.isFinishing || XposedCompat.isRetiring()) return false
        var config by mutableStateOf(BookShieldFeature.rules.config)
        if (!config.quick) return false
        if (dialog?.isShowing == true) return true
        val prompt = Dialog(activity, android.R.style.Theme_Material_NoActionBar)
        var open by mutableStateOf(true)
        var saving by mutableStateOf(false)
        val choices = listOf(RuleKind.TITLE to book.title, RuleKind.AUTHOR to book.author, RuleKind.ID to book.id)
            .mapNotNull { (kind, raw) -> BookShieldConfig.parse(kind, raw)?.let { Choice(kind, raw, it) } }
        if (choices.isEmpty()) return false

        fun copy(choice: Choice) {
            if (!open) return
            runCatching {
                val clipboard = checkNotNull(activity.getSystemService(ClipboardManager::class.java))
                clipboard.setPrimaryClip(ClipData.newPlainText(choice.kind.title, choice.raw))
            }.onFailure {
                Toast.makeText(activity, "复制失败", Toast.LENGTH_SHORT).show()
            }.onSuccess {
                if (Build.VERSION.SDK_INT < 33) Toast.makeText(activity, "已复制${choice.kind.title}", Toast.LENGTH_SHORT).show()
            }
        }

        fun save(kind: RuleKind, value: String) {
            if (saving || !open) return
            val before = config
            val old = before[kind]
            val removing = value in old
            val draft = before.replacing(kind, if (removing) old - value else old + value)
                .copy(enabled = before.enabled || !removing)
            val context = activity.applicationContext
            saving = true
            BookShieldFeature.background({
                val settings = ModuleSettingsDraft.readLocal(context)
                BookShieldStore.save(context, before, draft) { SettingsBackup.checkShieldSize(settings, it) }
            }) { result ->
                saving = false
                result.onSuccess { saved ->
                    BookShieldFeature.apply(saved)
                    if (prompt !== dialog || !open) return@onSuccess
                    config = BookShieldFeature.rules.config
                    val remaining = BookShieldFeature.rules.match(book)
                    val text = when {
                        removing && remaining != null -> "已移除，仍命中${remaining.label}"
                        !removing && saved.areas.isEmpty() -> "已加入，请在书籍屏蔽中选择生效位置"
                        else -> return@onSuccess
                    }
                    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, "保存失败，请检查规则数量和存储空间", Toast.LENGTH_SHORT).show()
                }
            }
        }
        return runCatching {
            prompt.setOwnerActivity(activity)
            prompt.setModuleOverlayContent(activity, onBack = { open = false }) {
                OverlayDialog(
                    show = open,
                    // COUI 的手机默认布局贴近底边，快速屏蔽在竖屏也使用居中动效。
                    largeScreen = true,
                    materialBlur = false,
                    onDismissRequest = { open = false },
                    onDismissFinished = prompt::dismiss,
                    customContent = {
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                                .padding(horizontal = 22.dp).padding(bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    stringResource(R.string.shield_quick_title), Modifier.weight(1f),
                                    style = COUITheme.textStyles.headlineS, fontWeight = FontWeight.SemiBold,
                                    color = COUITheme.colorScheme.labelPrimary,
                                )
                                TextButton(
                                    text = stringResource(R.string.shield_quick_close),
                                    onClick = { open = false },
                                    minWidth = 0.dp, minHeight = 44.dp,
                                    insideMargin = PaddingValues(horizontal = 6.dp),
                                    colors = ButtonDefaults.textButtonColorsBorderless(
                                        textColor = COUITheme.colorScheme.labelSecondary,
                                    ),
                                )
                            }
                            for (choice in choices) {
                                ChoiceRow(
                                    choice, config, open && !saving,
                                    copy = { copy(choice) },
                                    toggle = { save(choice.kind, choice.key) },
                                )
                            }
                        }
                    },
                ) {
                    GuardOverlayExit(open)
                }
            }
            prompt.setOnDismissListener { if (prompt === dialog) dialog = null }
            prompt.show()
            dialog = prompt
            true
        }.getOrElse {
            prompt.dismiss()
            BookShieldFeature.failed("quick", it)
            false
        }
    }

    private data class Choice(val kind: RuleKind, val raw: String, val key: String)

    @Composable
    private fun ChoiceRow(choice: Choice, config: BookShieldConfig, enabled: Boolean, copy: () -> Unit, toggle: () -> Unit) {
        val colors = COUITheme.colorScheme
        val joined = choice.key in config[choice.kind]
        val label = when {
            joined -> R.string.shield_quick_remove
            config.enabled -> R.string.shield_quick_add
            else -> R.string.shield_quick_enable
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    choice.kind.title, style = COUITheme.textStyles.bodyM,
                    color = colors.labelPrimary, fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action(
                        stringResource(R.string.shield_quick_copy), Lucide.drawable.lucide_ic_copy,
                        colors.container8, colors.labelPrimary, true, copy,
                    )
                    Action(
                        stringResource(label),
                        if (joined) Lucide.drawable.lucide_ic_minus else Lucide.drawable.lucide_ic_plus,
                        if (joined) colors.error.copy(alpha = .12f) else colors.secondary,
                        if (joined) colors.error else colors.primaryText,
                        enabled, toggle,
                    )
                }
            }
            Text(choice.raw, style = COUITheme.textStyles.bodyM, color = colors.labelSecondary)
        }
    }

    @Composable
    private fun Action(
        label: String, icon: Int, background: Color, ink: Color, enabled: Boolean, onClick: () -> Unit,
    ) {
        Button(
            onClick = onClick, enabled = enabled, modifier = Modifier.cancelMovedTaps(),
            minWidth = 0.dp, minHeight = 38.dp, cornerRadius = 19.dp,
            insideMargin = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
            colors = ButtonDefaults.buttonColors(color = background, contentColor = ink),
        ) {
            ModuleIcon(icon, Modifier.size(16.dp), tint = ink)
            Text(label, Modifier.padding(start = 5.dp), color = ink, style = COUITheme.textStyles.buttonM, fontSize = 14.sp)
        }
    }
}
