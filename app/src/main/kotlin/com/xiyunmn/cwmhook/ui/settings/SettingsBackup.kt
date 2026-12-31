package com.xiyunmn.cwmhook.ui.settings

import com.xiyunmn.cwmhook.BuildConfig
import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.config.bookshield.RuleKind
import com.xiyunmn.cwmhook.config.bottomtab.BottomTabConfigStore
import com.xiyunmn.cwmhook.config.glassbar.GlassBarDimensions
import com.xiyunmn.cwmhook.config.glassbar.GlassBarsConfig
import com.xiyunmn.cwmhook.config.performance.PerformanceConfig
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.config.popup.ContinueCard
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfig
import com.xiyunmn.cwmhook.config.readerbg.ReaderBackgroundConfigStore
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgNightPolicy
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

/** 只交换设置页面中明确列出的可迁移项。宿主偏好、授权、版本和账号状态由本机管理。 */
internal object SettingsBackup {
    private const val FORMAT = "CWMHook.settings"
    private const val VERSION = 1
    private const val MAX_BYTES = 1024 * 1024

    data class Preview(
        val settings: ModuleSettingsDraft,
        val changes: List<String>,
        val skipped: Int,
        val restart: Boolean,
    )

    // 屏蔽规则与纯色背景共用整份备份的空间，按全部可迁移项的实际编码结果校验。
    fun checkShieldSize(settings: ModuleSettingsDraft, shield: BookShieldConfig) {
        export(settings.copy(shield = shield, chapterBackup = settings.chapterBackup.copy(unlocked = true)))
    }

    fun export(saved: ModuleSettingsDraft): ByteArray {
        val settings = JSONObject()
        transfer(saved, Fields(settings, reading = false))
        val document = JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("moduleVersion", BuildConfig.VERSION_NAME)
            .put("settings", settings)
        val formatted = document.toString(2).toByteArray(Charsets.UTF_8)
        if (formatted.size <= MAX_BYTES) return formatted
        val bytes = document.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES)
        return bytes
    }

    fun read(input: InputStream, current: ModuleSettingsDraft): Preview {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(n > 0 && bytes.size() + n <= MAX_BYTES)
            bytes.write(buffer, 0, n)
        }
        val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        require('\u0000' !in text)
        val parser = JSONTokener(text)
        val document = parser.nextValue() as? JSONObject ?: error("Invalid settings")
        require(parser.nextClean() == '\u0000' && document.get("format") == FORMAT && document.get("version") == VERSION)
        val settings = document.getJSONObject("settings")
        val fields = Fields(settings, reading = true)
        val next = transfer(current, fields)
        require(fields.recognized > 0)
        if (current.shield != next.shield) checkShieldSize(next, next.shield)
        val changes = buildList {
            if (current.statusBar != next.statusBar) add("状态栏")
            if (current.bottomTab != next.bottomTab || current.startupTab != next.startupTab) add("底栏与启动页")
            if (current.glassBars != next.glassBars) add("悬浮底栏")
            if (current.libraryTools.keepNightFollow != next.libraryTools.keepNightFollow) add("主题色切换解耦")
            if (current.libraryTools.copy(keepNightFollow = next.libraryTools.keepNightFollow) != next.libraryTools) {
                add("书库与阅读工具")
            }
            if (current.readerBackground != next.readerBackground) add("阅读背景")
            if (current.readerFont != next.readerFont) add("阅读字体")
            if (current.chapterBackup != next.chapterBackup) add("章节导出")
            if (current.performance != next.performance) add("性能优化")
            if (current.popups != next.popups) add("弹窗与引导")
            if (current.shield != next.shield) {
                val old = current.shield
                val new = next.shield
                val added = RuleKind.entries.sumOf { (new[it] - old[it]).size }
                val removed = RuleKind.entries.sumOf { (old[it] - new[it]).size }
                val ranges = if (old.low != new.low || old.high != new.high) "，调整字数范围" else ""
                val budget = if (old.prefetch != new.prefetch) "，调整预取预算" else ""
                add("书籍屏蔽（新增 $added、移除 $removed$ranges$budget，${new.areas.size} 个位置）")
            }
            if (current.autoSignIn != next.autoSignIn) add("自动签到")
            if (current.rewardAdSkip != next.rewardAdSkip) add("每周宝箱")
            if (current.debug != next.debug) add("详细日志")
        }
        return Preview(next, changes, settings.length() - fields.recognized, next.requiresRestartFrom(current))
    }

    // 读写共用字段表。文件缺少的选项沿用本机值，完整的规则集合允许用空数组清空。
    private fun transfer(current: ModuleSettingsDraft, fields: Fields) = current.copy().apply {
        statusBar = statusBar.copy(enabled = fields.flag("statusBar", statusBar.enabled))
        val localRules = shield.toJson()
        val incomingRules = fields.value("bookShield", localRules)
        if (fields.reading && incomingRules !== localRules) {
            shield = BookShieldConfig.fromJson(incomingRules as JSONObject, shield)
        }
        readerFont = readerFont.copy(enabled = fields.flag("readerFont", readerFont.enabled))
        autoSignIn = autoSignIn.copy(enabled = fields.flag("autoSignIn", autoSignIn.enabled))
        debug = debug.copy(detailedFileLogEnabled = fields.flag("detailedLog", debug.detailedFileLogEnabled))
        rewardAdSkip = rewardAdSkip.copy(enabled = fields.flag("weeklyChest", rewardAdSkip.enabled))
        if (chapterBackup.unlocked) {
            libraryTools = libraryTools.copy(
                readTime = fields.flag("readTime", libraryTools.readTime),
                activeReadTime = fields.flag("activeReadTime", libraryTools.activeReadTime),
            )
            chapterBackup = chapterBackup.copy(
                enabled = fields.flag("chapterExport", chapterBackup.enabled),
                includeIllustrations = fields.flag("chapterExportIllustrations", chapterBackup.includeIllustrations),
            )
        }

        val tabs = BottomTabConfigStore.DEFAULT_ORDER
        bottomTab = bottomTab.copy(
            enabled = fields.flag("bottomTab", bottomTab.enabled),
            scrollToTop = fields.flag("tabScrollToTop", bottomTab.scrollToTop),
            order = fields.names("tabOrder", bottomTab.order, tabs).also { require(it.size == tabs.size) },
            hidden = fields.names("hiddenTabs", bottomTab.hidden, tabs).also { require(it.size < tabs.size) }.toSet(),
        )
        startupTab = startupTab.copy(
            enabled = fields.flag("startupTab", startupTab.enabled),
            tabKey = fields.text("startupKey", startupTab.tabKey).also { require(it in tabs) },
        )
        val hidden = fields.rules<PopupRule>("hiddenPrompts", popups.hidden)
        val card = ContinueCard.valueOf(fields.text("continueCard", popups.continueCard.name))
        val legacyPrompts = fields.has("hiddenPrompts") && fields.has("continueCard") && !fields.has("popupsEnabled")
        popups = popups.copy(
            enabled = if (legacyPrompts) hidden.isNotEmpty() || card != ContinueCard.FOLLOW_HOST
                else fields.flag("popupsEnabled", popups.enabled),
            hidden = hidden, continueCard = card,
        )
        val rules = fields.rules<PerformanceRule>("performance", performance.rules)
        val startup = with(performance.startup) {
            copy(
                enabled = if (fields.has("startup")) fields.flag("startup", enabled) else enabled,
                skipSelfSplash = fields.flag("skipSelfSplash", skipSelfSplash),
                skipThirdPartySplash = fields.flag("skipThirdPartySplash", skipThirdPartySplash),
                disableStartPagePrefetch = fields.flag("disableStartPagePrefetch", disableStartPagePrefetch),
                skipAdvertisementActivity = fields.flag("skipAdvertisementActivity", skipAdvertisementActivity),
                disableNativeNetworkLog = fields.flag("disableNativeNetworkLog", disableNativeNetworkLog),
                delayAuxiliaryStartupTasks = fields.flag("delayAuxiliaryStartupTasks", delayAuxiliaryStartupTasks),
            )
        }
        performance = if (fields.has("startup") && !fields.has("performanceEnabled")) {
            PerformanceConfig.fromLegacy(startup, rules)
        } else {
            PerformanceConfig(startup.copy(enabled = fields.flag("performanceEnabled", startup.enabled)), rules)
        }
        libraryTools = with(libraryTools) {
            val legacyComments = if (fields.has("commentCopy")) fields.flag("commentCopy", false) else null
            val body = if (fields.has("readerSelection")) fields.flag("readerSelection", readerCopy)
                else fields.flag("readerCopy", readerCopy)
            val intro = fields.flag("introCopy", introCopy)
            val legacy = fields.has("readerSelection") || legacyComments != null
            val enabled = if (legacy && !fields.has("textInteraction")) body || legacyComments == true || intro
                else fields.flag("textInteraction", textInteraction)
            copy(
                shelfSearch = fields.flag("shelfSearch", shelfSearch),
                tagSearch = fields.flag("tagSearch", tagSearch),
                saveReaderImage = fields.flag("saveReaderImage", saveReaderImage),
                bookDetailBlur = fields.flag("bookDetailBlur", bookDetailBlur),
                classicBookDetailTags = fields.flag("classicBookDetailTags", classicBookDetailTags),
                advancedSearch = fields.flag("advancedSearch", advancedSearch),
                fullTextSearch = fields.flag("fullTextSearch", fullTextSearch),
                searchAutoDownload = fields.flag("searchAutoDownload", searchAutoDownload),
                textInteraction = enabled,
                readerCopy = body,
                paragraphCopy = fields.flag("paragraphCopy", legacyComments ?: paragraphCopy),
                reviewCopy = fields.flag("reviewCopy", legacyComments ?: reviewCopy),
                introCopy = intro,
                listening = fields.flag("listening", listening),
                originalCover = fields.flag("originalCover", originalCover),
                keepNightFollow = fields.flag("keepNightFollow", keepNightFollow),
            )
        }
        glassBars = fields.glass(glassBars)
        readerBackground = fields.background(readerBackground)
    }

    private class Fields(private val values: JSONObject, val reading: Boolean) {
        var recognized = 0
            private set

        fun has(key: String) = reading && values.has(key)

        fun value(key: String, current: Any): Any {
            if (!reading) {
                values.put(key, current)
                return current
            }
            if (!values.has(key)) return current
            recognized++
            return values.get(key)
        }

        fun flag(key: String, current: Boolean) = value(key, current) as Boolean
        fun text(key: String, current: String) = value(key, current) as String

        fun number(key: String, current: Int, range: IntRange): Int {
            val number = value(key, current) as Int
            require(number in range)
            return number
        }

        fun names(key: String, current: Collection<String>, allowed: Collection<String>): List<String> {
            val array = value(key, JSONArray(current)) as JSONArray
            require(array.length() <= allowed.size)
            val names = List(array.length()) { array.get(it) as String }
            require(names.distinct().size == names.size && allowed.containsAll(names))
            return names
        }

        inline fun <reified T : Enum<T>> rules(key: String, rules: Set<T>): Set<T> {
            val names = names(key, rules.map { it.name }.sorted(), enumValues<T>().map { it.name })
            return names.mapTo(linkedSetOf()) { enumValueOf<T>(it) }
        }
    }

    private fun Fields.dimensions(key: String, size: GlassBarDimensions): GlassBarDimensions {
        val next = GlassBarDimensions(
            heightDp = number("${key}Height", size.heightDp, GlassBarDimensions.MIN_HEIGHT..GlassBarDimensions.MAX_HEIGHT),
            widthPercent = number("${key}Width", size.widthPercent, 0..GlassBarDimensions.MAX_WIDTH),
            bottomGapDp = number("${key}Gap", size.bottomGapDp, -1..GlassBarDimensions.MAX_GAP),
        )
        require(next == next.normalized())
        return next
    }

    private fun Fields.glass(g: GlassBarsConfig) = g.copy(
        enabled = flag("glass", g.enabled),
        mainEnabled = flag("glassMain", g.mainEnabled),
        detailEnabled = flag("glassDetail", g.detailEnabled),
        catalogEnabled = flag("glassCatalog", g.catalogEnabled),
        main = dimensions("main", g.main),
        detail = dimensions("detail", g.detail),
        catalog = dimensions("catalog", g.catalog),
        blurRadiusDp = number("blurRadius", g.blurRadiusDp, 0..14),
        refractionPercent = number("refraction", g.refractionPercent, 0..200),
        surfacePercent = number("surface", g.surfacePercent, 0..100),
        highlightPercent = number("highlight", g.highlightPercent, 0..200),
        shadowPercent = number("shadow", g.shadowPercent, 0..200),
        dragPercent = number("drag", g.dragPercent, 0..200),
        capsulePercent = number("capsule", g.capsulePercent, 75..125),
        speedPercent = number("speed", g.speedPercent, 25..175),
        tilt = flag("tilt", g.tilt),
        press = flag("press", g.press),
        haptics = flag("haptics", g.haptics),
    )

    private fun Fields.background(local: ReaderBackgroundConfig): ReaderBackgroundConfig {
        val enabled = flag("readerBackground", local.enabled)
        val night = text("nightPolicy", local.nightPolicy.key)
        val policy = ReaderBgNightPolicy.entries.first { it.key == night }
        val colors = local.customItems.filter { it.type == ReaderBgType.COLOR && it.imagePath == null }
        val presets = ReaderBackgroundConfig.orderedColors(false).mapTo(mutableSetOf()) { it.id }
        colors.mapTo(presets) { it.id }
        if (!reading) {
            value("backgroundColors", ReaderBackgroundConfigStore.itemsJson(local.copy(customItems = colors)))
            if (local.dayActiveId in presets) text("dayColor", local.dayActiveId)
            if (local.nightActiveId in presets) text("nightColor", local.nightActiveId)
            return local
        }
        val incoming = readColors(value("backgroundColors", JSONArray()) as JSONArray, local)
        val byId = incoming.customItems.associateBy { it.id }
        val merged = local.customItems.map { byId[it.id] ?: it } + incoming.customItems.filterNot { it.id in presets }
        presets.addAll(byId.keys)
        val styles = (local.nightStyles - byId.keys) + incoming.nightStyles
        fun selection(key: String, id: String): String {
            val selected = text(key, id)
            require(selected == id || selected in presets)
            return selected
        }
        return local.copy(
            enabled = enabled,
            nightPolicy = policy,
            customItems = merged,
            nightStyles = styles,
            dayActiveId = selection("dayColor", local.dayActiveId),
            nightActiveId = selection("nightColor", local.nightActiveId),
        )
    }

    private fun readColors(array: JSONArray, local: ReaderBackgroundConfig): ReaderBackgroundConfig {
        val reserved = ReaderBackgroundConfig.orderedColors(false).mapTo(mutableSetOf()) { it.id }
        local.customItems.filter { it.type != ReaderBgType.COLOR || it.imagePath != null }.mapTo(reserved) { it.id }
        for (index in 0 until array.length()) {
            val item = array.getJSONObject(index)
            require(item.get("type") == ReaderBgType.COLOR.key && !item.has("img"))
            val id = item.get("id") as String
            require(id.isNotBlank() && id == id.trim() && id.length <= 128 && reserved.add(id))
            val name = item.get("name") as String
            require(name.isNotBlank() && name.length <= 64 && item.get("nightPreset") is Boolean)
            validateStyle(item)
            if (item.has("nightStyle")) validateStyle(item.getJSONObject("nightStyle"))
        }
        return ReaderBackgroundConfigStore.readItems(array).also { require(it.customItems.size == array.length()) }
    }

    private fun validateStyle(style: JSONObject) {
        for (key in listOf("bg", "text", "sub", "ovColor", "ovAlpha", "blur", "zoom", "offsetX", "offsetY", "rotationDegrees")) {
            require(style.get(key) is Int)
        }
        require(style.get("mirrored") is Boolean)
    }
}
