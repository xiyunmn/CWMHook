package com.xiyunmn.cwmhook.host.library

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.TextView
import com.xiyunmn.cwmhook.host.CiweiMaoPackages
import java.lang.reflect.Field
import java.lang.reflect.Method

internal object LibraryActionsHost {
    private const val NOVEL = CiweiMaoPackages.NOVEL
    const val TAG_DETAIL = "$NOVEL.activity.search.tag.TagDetailActivity"
    const val TAG_RANK = "$NOVEL.activity.rank.TagBookActivity1"
    const val SEARCH_BL = "$NOVEL.activity.search.SearchBLActivity"
    const val SEARCH_RESULT = "$NOVEL.activity.search.SearchResultActivity"
    const val CATEGORY_BOOK_LIST_TASK = "$NOVEL.task.task.bookcity.GetCategoryBookListTask1"
    const val PICTURES = "$NOVEL.widgets.popupwindow.ShowPicsActivity"
    const val PICTURES_LANDSCAPE = "${PICTURES}_LANDSCAPE"
    const val IMAGE_VALUES = "getImageContentValues"
    const val EXTRA_MODULE_TAG_SEARCH = "cwmhook_tag_search"

    const val TITLE = "titleTv"
    const val BACK = "backIv"
    const val SEARCH_BAR = "linearLayout1"
    const val SEARCH_INPUT = "searchEt"
    const val SAVE = "save"

    fun tagName(activity: Activity): String? {
        val intent = activity.intent ?: return null
        val extra = when (activity.javaClass.name) {
            TAG_DETAIL -> if (intent.getStringExtra("from") == "icon") return null else "name"
            TAG_RANK -> "tag"
            // SearchBL keeps the original tag in the launch intent even after editing the keyword.
            SEARCH_BL -> if (intent.getStringExtra("type") == "3") "key" else return null
            else -> return null
        }
        return intent.getCharSequenceExtra(extra)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun searchIntent(activity: Activity, tag: String, keyword: String): Intent =
        Intent().setClassName(activity, SEARCH_RESULT)
            .putExtra("tag", tag)
            .putExtra("key", keyword)
            .putExtra(EXTRA_MODULE_TAG_SEARCH, true)

    fun isReaderImage(activity: Activity): Boolean {
        val intent = activity.intent ?: return false
        if (intent.getIntExtra("type", 0) != 1 || intent.getStringExtra("from") != "正文图片") return false
        if (intent.getIntExtra("position", -1) != 0) return false
        // PageView and both scrolling reader holders send a single ImgItem. The save path uses HTTP.
        val url = intent.getStringArrayExtra("list")?.singleOrNull() ?: return false
        val uri = Uri.parse(url)
        return (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank()
    }

    fun id(activity: Activity, name: String): Int =
        activity.resources.getIdentifier(name, "id", activity.packageName)

    /** 2.9.371 TagDetailActivity 原位直搜反射入口：直接写入 key 并调用 doPullDownRefresh()（已含 tag_and=1）。 */
    class TagDetailInPageBridge(tagDetailClass: Class<*>) {
        private val keyField: Field = tagDetailClass.getDeclaredField("key").apply { isAccessible = true }
        private val fromPullField: Field? = runCatching {
            tagDetailClass.getDeclaredField("isfromPull").apply { isAccessible = true }
        }.getOrNull()
        private val refreshMethod: Method = tagDetailClass.getDeclaredMethod("doPullDownRefresh").apply {
            isAccessible = true
        }

        fun currentKeyword(activity: Activity): String =
            (runCatching { keyField.get(activity) as? String }.getOrNull()).orEmpty()

        fun applyKeyword(activity: Activity, keyword: String, scrollToList: Boolean): Boolean = runCatching {
            keyField.set(activity, keyword)
            fromPullField?.setBoolean(activity, !scrollToList)
            refreshMethod.invoke(activity)
            true
        }.getOrDefault(false)
    }

    /** 2.9.371 SearchResultActivity 标签状态访问器，用于在筛选栏展示并保护传入标签不被 addView 清除。 */
    class SearchResultTagBridge(searchResultClass: Class<*>) {
        private val tagField: Field? = declaredField(searchResultClass, "tag")
        private val tagListField: Field? = declaredField(searchResultClass, "tagList")
        private val tagsJsonField: Field? = declaredField(searchResultClass, "tags")
        private val tagLabelField: Field? = declaredField(searchResultClass, "shaixuan_tv1")

        fun pinnedTag(activity: Activity): String? {
            val fromField = runCatching { tagField?.get(activity) as? String }.getOrNull()?.trim()
            if (!fromField.isNullOrEmpty() && fromField != "[]") return fromField
            return activity.intent?.getCharSequenceExtra("tag")?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "[]" }
        }

        @Suppress("UNCHECKED_CAST")
        fun ensureTagPreserved(activity: Activity, pinnedTag: String) {
            runCatching {
                val list = tagListField?.get(activity) as? MutableList<Any?> ?: return@runCatching
                if (pinnedTag !in list) list.add(0, pinnedTag)
            }
            runCatching {
                val current = tagsJsonField?.get(activity) as? String
                if (current.isNullOrBlank() || current == "[]") {
                    val escaped = pinnedTag.replace("\\", "\\\\").replace("\"", "\\\"")
                    tagsJsonField?.set(activity, """[{"filter":"1","tag":"$escaped"}]""")
                }
            }
        }

        fun activeTags(activity: Activity): List<String> = runCatching {
            val list = tagListField?.get(activity) as? List<*>
            list?.mapNotNull { it?.toString()?.trim()?.takeIf { name -> name.isNotEmpty() && name != "[]" } }.orEmpty()
        }.getOrDefault(emptyList())

        fun tagFilterLabel(activity: Activity): TextView? =
            runCatching { tagLabelField?.get(activity) as? TextView }.getOrNull()

        private fun declaredField(type: Class<*>, name: String): Field? =
            runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
    }
}
