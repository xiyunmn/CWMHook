package com.xiyunmn.cwmhook.ui.settings

import com.xiyunmn.cwmhook.config.glassbar.GlassBarDimensions
import com.xiyunmn.cwmhook.config.bookshield.BookShieldConfig
import com.xiyunmn.cwmhook.config.bookshield.PrefetchBudget
import com.xiyunmn.cwmhook.config.bookshield.RuleKind
import com.xiyunmn.cwmhook.config.bookshield.ShieldArea
import com.xiyunmn.cwmhook.config.startuptab.StartupTabConfigStore
import com.xiyunmn.cwmhook.ui.bottomtab.BottomTabPanelState
import com.xiyunmn.cwmhook.config.performance.PerformanceRule
import com.xiyunmn.cwmhook.config.popup.ContinueCard
import com.xiyunmn.cwmhook.config.popup.PopupRule
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgPreset
import com.xiyunmn.cwmhook.config.readerbg.ReaderBgType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupTest {
    private val original = ModuleSettingsDraft()

    private fun read(bytes: ByteArray, local: ModuleSettingsDraft = original) =
        SettingsBackup.read(bytes.inputStream(), local)

    @Test fun oldBackupsKeepLocalShieldRulesAndOnlyExplicitArraysReplaceThem() {
        val shield = BookShieldConfig(
            enabled = true, quick = true, areas = setOf(ShieldArea.DETAIL, ShieldArea.ADVANCED),
            rules = mapOf(RuleKind.ID to setOf("00123"), RuleKind.TITLE to setOf("一, 二"),
                RuleKind.CATEGORY to setOf("3"), RuleKind.IP to setOf("作品")),
            categoryNames = mapOf("3" to "分类"), low = 10_000, high = 5_000_000,
            prefetch = PrefetchBudget.LOW,
        )
        val local = original.copy(shield = shield)
        val backup = SettingsBackup.export(local)
        assertEquals(local, read(backup).settings)
        val document = JSONObject(backup.decodeToString())
        val settings = document.getJSONObject("settings")
        settings.remove("bookShield")
        assertEquals(local, read(document.toString().toByteArray(), local).settings)
        val group = JSONObject().put("ID", org.json.JSONArray())
        settings.put("bookShield", group)
        assertEquals(shield.replacing(RuleKind.ID, emptySet()), read(document.toString().toByteArray(), local).settings.shield)
        group.put("prefetch", "UNLIMITED")
        assertThrows(IllegalArgumentException::class.java) { read(document.toString().toByteArray(), local) }
        group.remove("prefetch")
        group.put("high", 9999)
        assertThrows(IllegalArgumentException::class.java) { read(document.toString().toByteArray(), local) }
    }

    @Test fun roundTripRestoresSettingsWithoutMovingPermissionsOrAccountState() {
        val source = original.copy(
            broadcastEnabled = true,
            performance = original.performance.copy(
                startup = original.performance.startup.copy(enabled = true, delayAuxiliaryStartupTasks = true),
                rules = setOf(PerformanceRule.SEARCH_PAGING, PerformanceRule.CATALOG, PerformanceRule.PARAGRAPH_COUNTS),
            ),
            popups = original.popups.copy(
                enabled = true, hidden = setOf(PopupRule.CATALOG_UPDATED), continueCard = ContinueCard.HIDE_ALL,
            ),
            autoSignIn = original.autoSignIn.copy(enabled = true),
            bottomTab = original.bottomTab.copy(enabled = true, order = original.bottomTab.order.reversed(), hidden = setOf("mine")),
            glassBars = original.glassBars.copy(mainEnabled = true, main = GlassBarDimensions(52, 0, -1)),
            chapterBackup = original.chapterBackup.copy(
                enabled = true, unlocked = true, includeIllustrations = false, exportTreeUri = "content://source/private",
            ),
            libraryTools = original.libraryTools.copy(
                advancedSearch = true, listening = true, fullTextSearch = true, searchAutoDownload = true,
                readTime = true, activeReadTime = true,
                textInteraction = true, readerCopy = true, paragraphCopy = true, reviewCopy = false, introCopy = true,
            ),
        )
        val target = original.copy(
            broadcastEnabled = false,
            chapterBackup = original.chapterBackup.copy(version = 7, unlocked = true, exportTreeUri = "content://target/local"),
        )
        val bytes = SettingsBackup.export(source)
        assertFalse(bytes.decodeToString().contains("content://"))
        assertFalse(bytes.decodeToString().contains("unlocked"))
        val locked = read(bytes)
        assertEquals(original.chapterBackup, locked.settings.chapterBackup)
        assertFalse(locked.settings.libraryTools.readTime)
        assertFalse(locked.settings.libraryTools.activeReadTime)
        val lockedExport = SettingsBackup.export(locked.settings).decodeToString()
        assertFalse(lockedExport.contains("readTime"))
        assertFalse(lockedExport.contains("activeReadTime"))
        assertEquals(4, locked.skipped)
        val preview = read(bytes, target)
        val chapters = target.chapterBackup.copy(enabled = true, includeIllustrations = false)
        assertEquals(source.copy(broadcastEnabled = false, chapterBackup = chapters), preview.settings)
        assertTrue(preview.restart)
        assertEquals(0, preview.skipped)
        assertTrue(read(bytes, preview.settings).changes.isEmpty())
    }

    @Test fun disabledGroupsKeepChoicesAndLegacyBackupsKeepOnlyPreviouslyActiveOptions() {
        val disabled = original.copy(
            libraryTools = original.libraryTools.copy(readerCopy = true, reviewCopy = true, introCopy = true),
            performance = original.performance.copy(
                startup = original.performance.startup.copy(skipSelfSplash = true),
                rules = setOf(PerformanceRule.SEARCH_PAGING, PerformanceRule.CATALOG, PerformanceRule.PARAGRAPH_COUNTS),
            ),
            popups = original.popups.copy(hidden = setOf(PopupRule.STORE_NOTICE), continueCard = ContinueCard.HIDE_ALL),
        )
        val bytes = SettingsBackup.export(disabled)
        val restored = read(bytes)
        assertEquals(disabled, restored.settings)
        assertFalse(restored.restart)
        assertTrue(restored.settings.performance.activeRules.isEmpty())
        assertTrue(restored.settings.popups.effective().hidden.isEmpty())
        val tools = restored.settings.libraryTools
        assertFalse(tools.canSelectBody)
        assertFalse(tools.canCopyReview)
        assertFalse(tools.canCopyIntro)
        val searchOnly = tools.copy(fullTextSearch = true)
        assertTrue(searchOnly.canSelectBody)
        assertFalse(searchOnly.canCopyBody)
        val copyEnabled = tools.copy(textInteraction = true)
        assertTrue(copyEnabled.canSelectBody)
        assertTrue(copyEnabled.canCopyReview)
        assertFalse(copyEnabled.canCopyParagraph)
        assertEquals(ContinueCard.FOLLOW_HOST, restored.settings.popups.effective().continueCard)
        val enabled = disabled.copy(performance = disabled.performance.withEnabled(true))
        assertTrue(enabled.requiresRestartFrom(disabled))
        assertTrue(enabled.performance.startup.skipSelfSplash)
        assertEquals(disabled.performance.rules, enabled.performance.activeRules)

        val legacy = JSONObject(bytes.decodeToString())
        legacy.getJSONObject("settings").apply {
            remove("performanceEnabled")
            remove("popupsEnabled")
            remove("textInteraction")
            remove("paragraphCopy")
            put("commentCopy", remove("reviewCopy"))
            put("readerSelection", remove("readerCopy"))
            put("startup", false)
        }
        val migrated = read(legacy.toString().toByteArray())
        assertFalse(migrated.restart)
        assertTrue(migrated.settings.performance.enabled)
        assertFalse(migrated.settings.performance.startup.skipSelfSplash)
        assertEquals(disabled.performance.rules, migrated.settings.performance.activeRules)
        assertEquals(disabled.popups.copy(enabled = true), migrated.settings.popups.effective())
        assertEquals(copyEnabled.copy(paragraphCopy = true), migrated.settings.libraryTools)
    }

    @Test fun mergeColorsPreservesLocalImagesAndIndependentNightStyles() {
        val image = ReaderBgPreset("photo", "本机图片", ReaderBgType.IMAGE, 1, 2, 3, "/private/cover.jpg")
        val color = ReaderBgPreset("custom_color", "新配色", ReaderBgType.COLOR, 4, 5, 6)
        val dark = color.style().copy(textColor = 7)
        val source = original.copy(readerBackground = original.readerBackground.copy(
            enabled = true, dayActiveId = image.id, nightActiveId = color.id, customItems = listOf(image, color),
            nightStyles = mapOf(color.id to dark),
        ))
        val target = original.copy(readerBackground = original.readerBackground.copy(
            customItems = listOf(image), dayActiveId = image.id, nightStyles = mapOf(image.id to image.style().copy(zoom = 180)),
        ))
        val bytes = SettingsBackup.export(source)
        assertFalse(bytes.decodeToString().contains("cover.jpg"))
        assertFalse(bytes.decodeToString().contains(image.id))
        val restored = read(bytes, target).settings
        assertEquals(image, restored.readerBackground.dayPreset())
        assertEquals(180, restored.readerBackground.nightStyles[image.id]?.zoom)
        assertEquals(dark, restored.readerBackground.nightPreset().style())
        assertEquals(restored, read(bytes, restored).settings)
        val hostile = JSONObject(bytes.decodeToString())
        hostile.getJSONObject("settings").getJSONArray("backgroundColors").getJSONObject(0).put("img", "/private/injected")
        assertThrows(Exception::class.java) { read(hostile.toString().toByteArray(), target) }
    }

    @Test fun onlyAppliesPresentAndAvailableOptions() {
        val config = original.copy(
            autoSignIn = original.autoSignIn.copy(enabled = true),
            chapterBackup = original.chapterBackup.copy(unlocked = true, includeIllustrations = false),
            performance = original.performance.copy(rules = setOf(PerformanceRule.CATALOG)),
        )
        val file = JSONObject(SettingsBackup.export(original).decodeToString()).put(
            "settings", JSONObject().put("weeklyChest", true).put("chapterExport", true)
                .put("future", "unknown").put("performance", org.json.JSONArray()),
        )
        val bytes = file.toString().toByteArray()
        val locked = read(bytes)
        assertTrue(locked.settings.rewardAdSkip.enabled)
        assertEquals(original.chapterBackup, locked.settings.chapterBackup)
        assertEquals(2, locked.skipped)
        assertFalse(SettingsBackup.export(locked.settings).decodeToString().contains("chapterExport"))
        val preview = read(bytes, config)
        assertEquals(
            config.copy(
                performance = original.performance,
                rewardAdSkip = config.rewardAdSkip.copy(enabled = true),
                chapterBackup = config.chapterBackup.copy(enabled = true),
            ),
            preview.settings,
        )
        assertTrue(preview.restart)
        assertEquals(1, preview.skipped)
    }

    @Test fun bottomTabsAllowHidingShelfAndMineWhileKeepingAnyVisibleTab() {
        val tabs = original.bottomTab
        val state = BottomTabPanelState.from(tabs)
        for ((first, other) in listOf("shelf" to "mine", "mine" to "shelf")) {
            state.reset()
            assertTrue(state.setVisible(first, false))
            assertTrue(state.setVisible(other, false))
            assertEquals(setOf("shelf", "mine"), state.toConfig(tabs).hidden)
        }
        assertTrue(state.setVisible("store", false))
        assertTrue(state.setVisible("find", false))
        assertFalse(state.setVisible("rank", false))
        val edited = state.toConfig(tabs)
        assertEquals(setOf("shelf", "mine", "store", "find"), edited.activeHidden)
        val start = original.startupTab.copy(enabled = true, tabKey = "shelf")
        assertEquals("rank", StartupTabConfigStore.effectiveTabKey(start, edited))
        val backup = SettingsBackup.export(original.copy(bottomTab = edited))
        val restored = read(backup).settings.bottomTab
        assertEquals(edited.hidden, restored.hidden)
        assertEquals(edited.hidden, BottomTabPanelState.from(restored).toConfig(restored).hidden)
        val file = JSONObject(backup.decodeToString())
        file.getJSONObject("settings").put("hiddenTabs", org.json.JSONArray(tabs.order))
        assertThrows(IllegalArgumentException::class.java) { read(file.toString().toByteArray()) }
    }

    @Test fun malformedOrUnrelatedInputCannotResetSettings() {
        val file = JSONObject(SettingsBackup.export(original).decodeToString())
        val invalid = listOf(
            file.toString() + "trailing",
            file.put("settings", JSONObject().put("autoSignIn", "true")).toString(),
            file.put("settings", JSONObject().put("tabOrder", org.json.JSONArray(listOf("mine", "mine")))).toString(),
            file.put("settings", JSONObject().put("unknown", true)).toString(),
            file.put("settings", JSONObject().put("speed", 999)).toString(),
            file.put("settings", JSONObject().put("autoSignIn", true)).put("format", "other").toString(),
        )
        invalid.forEach { text -> assertThrows(Exception::class.java) { read(text.toByteArray()) } }
        assertThrows(IllegalArgumentException::class.java) { read(ByteArray(1024 * 1024 + 1)) }
    }
}
