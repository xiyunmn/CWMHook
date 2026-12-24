package com.xiyunmn.cwmhook.config.library

import android.content.Context

data class LibraryToolsConfig(
    val shelfSearch: Boolean = false,
    val tagSearch: Boolean = false,
    val saveReaderImage: Boolean = false,
)

object LibraryToolsConfigStore {
    private const val PREF = "cwmhook_library_tools"
    private const val SHELF_SEARCH = "shelf_search"
    private const val TAG_SEARCH = "tag_search"
    private const val SAVE_READER_IMAGE = "save_reader_image"

    // SharedPreferences 在 commit 返回之前就会更新内存，失败时继续使用上一次确认的值。
    @Volatile private var previous: LibraryToolsConfig? = null

    fun readLocal(context: Context): LibraryToolsConfig {
        previous?.let { return it }
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return LibraryToolsConfig(
            shelfSearch = prefs.getBoolean(SHELF_SEARCH, false),
            tagSearch = prefs.getBoolean(TAG_SEARCH, false),
            saveReaderImage = prefs.getBoolean(SAVE_READER_IMAGE, false),
        )
    }

    fun writeLocal(context: Context, config: LibraryToolsConfig): Boolean {
        previous = readLocal(context)
        val saved = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(SHELF_SEARCH, config.shelfSearch)
            .putBoolean(TAG_SEARCH, config.tagSearch)
            .putBoolean(SAVE_READER_IMAGE, config.saveReaderImage)
            .commit()
        if (saved) previous = null
        return saved
    }
}
