package com.xiyunmn.cwmhook.config.library

import android.content.Context

data class LibraryToolsConfig(
    val shelfSearch: Boolean = false,
    val tagSearch: Boolean = false,
    val saveReaderImage: Boolean = false,
    val bookDetailBlur: Boolean = false,
    val classicBookDetailTags: Boolean = false,
    val advancedSearch: Boolean = false,
    val fullTextSearch: Boolean = false,
    val searchAutoDownload: Boolean = false,
    val textInteraction: Boolean = false,
    val readerCopy: Boolean = false,
    val paragraphCopy: Boolean = false,
    val reviewCopy: Boolean = false,
    val introCopy: Boolean = false,
    val listening: Boolean = false,
    val originalCover: Boolean = false,
    val keepNightFollow: Boolean = true,
) {
    val canCopyBody get() = textInteraction && readerCopy
    val canCopyParagraph get() = textInteraction && paragraphCopy
    val canCopyReview get() = textInteraction && reviewCopy
    val canCopyIntro get() = textInteraction && introCopy
    val canSelectBody get() = canCopyBody || fullTextSearch
}

object LibraryToolsConfigStore {
    private const val PREF = "cwmhook_library_tools"
    private const val SHELF_SEARCH = "shelf_search"
    private const val TAG_SEARCH = "tag_search"
    private const val SAVE_READER_IMAGE = "save_reader_image"
    private const val BOOK_DETAIL_BLUR = "book_detail_blur"
    private const val CLASSIC_BOOK_DETAIL_TAGS = "classic_book_detail_tags"
    private const val ADVANCED_SEARCH = "advanced_search"
    private const val FULL_TEXT_SEARCH = "full_text_search"
    private const val SEARCH_AUTO_DOWNLOAD = "search_auto_download"
    private const val TEXT_INTERACTION = "text_interaction"
    private const val READER_COPY = "reader_selection"
    private const val PARAGRAPH_COPY = "paragraph_copy"
    private const val REVIEW_COPY = "comment_copy"
    private const val INTRO_COPY = "intro_copy"
    private const val LISTENING = "listening"
    private const val ORIGINAL_COVER = "original_cover"
    private const val KEEP_NIGHT_FOLLOW = "keep_night_follow"

    // SharedPreferences 在 commit 返回之前就会更新内存，失败时继续使用上一次确认的值。
    @Volatile private var previous: LibraryToolsConfig? = null

    fun readLocal(context: Context): LibraryToolsConfig {
        previous?.let { return it }
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val readerCopy = prefs.getBoolean(READER_COPY, false)
        val reviewCopy = prefs.getBoolean(REVIEW_COPY, false)
        val introCopy = prefs.getBoolean(INTRO_COPY, false)
        // 旧版的评论开关同时控制间帖与书评。首次保存后分别读取两项。
        val paragraphCopy = prefs.getBoolean(PARAGRAPH_COPY, reviewCopy)
        return LibraryToolsConfig(
            shelfSearch = prefs.getBoolean(SHELF_SEARCH, false),
            tagSearch = prefs.getBoolean(TAG_SEARCH, false),
            saveReaderImage = prefs.getBoolean(SAVE_READER_IMAGE, false),
            bookDetailBlur = prefs.getBoolean(BOOK_DETAIL_BLUR, false),
            classicBookDetailTags = prefs.getBoolean(CLASSIC_BOOK_DETAIL_TAGS, false),
            advancedSearch = prefs.getBoolean(ADVANCED_SEARCH, false),
            fullTextSearch = prefs.getBoolean(FULL_TEXT_SEARCH, false),
            searchAutoDownload = prefs.getBoolean(SEARCH_AUTO_DOWNLOAD, false),
            textInteraction = prefs.getBoolean(TEXT_INTERACTION, readerCopy || reviewCopy || paragraphCopy || introCopy),
            readerCopy = readerCopy,
            paragraphCopy = paragraphCopy,
            reviewCopy = reviewCopy,
            introCopy = introCopy,
            listening = prefs.getBoolean(LISTENING, false),
            originalCover = prefs.getBoolean(ORIGINAL_COVER, false),
            keepNightFollow = prefs.getBoolean(KEEP_NIGHT_FOLLOW, true),
        )
    }

    fun writeLocal(context: Context, config: LibraryToolsConfig): Boolean {
        previous = readLocal(context)
        val saved = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(SHELF_SEARCH, config.shelfSearch)
            .putBoolean(TAG_SEARCH, config.tagSearch)
            .putBoolean(SAVE_READER_IMAGE, config.saveReaderImage)
            .putBoolean(BOOK_DETAIL_BLUR, config.bookDetailBlur)
            .putBoolean(CLASSIC_BOOK_DETAIL_TAGS, config.classicBookDetailTags)
            .putBoolean(ADVANCED_SEARCH, config.advancedSearch)
            .putBoolean(FULL_TEXT_SEARCH, config.fullTextSearch)
            .putBoolean(SEARCH_AUTO_DOWNLOAD, config.searchAutoDownload)
            .putBoolean(TEXT_INTERACTION, config.textInteraction)
            .putBoolean(READER_COPY, config.readerCopy)
            .putBoolean(PARAGRAPH_COPY, config.paragraphCopy)
            .putBoolean(REVIEW_COPY, config.reviewCopy)
            .putBoolean(INTRO_COPY, config.introCopy)
            .putBoolean(LISTENING, config.listening)
            .putBoolean(ORIGINAL_COVER, config.originalCover)
            .putBoolean(KEEP_NIGHT_FOLLOW, config.keepNightFollow)
            .commit()
        if (saved) previous = null
        return saved
    }
}
