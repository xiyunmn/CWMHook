package com.xiyunmn.cwmhook.host.library

import android.app.Activity
import android.content.Intent
import android.net.Uri
import com.xiyunmn.cwmhook.host.CiweiMaoPackages

internal object LibraryActionsHost {
    private const val NOVEL = CiweiMaoPackages.NOVEL
    const val TAG_DETAIL = "$NOVEL.activity.search.tag.TagDetailActivity"
    const val TAG_RANK = "$NOVEL.activity.rank.TagBookActivity1"
    const val SEARCH_BL = "$NOVEL.activity.search.SearchBLActivity"
    const val SEARCH_RESULT = "$NOVEL.activity.search.SearchResultActivity"
    const val PICTURES = "$NOVEL.widgets.popupwindow.ShowPicsActivity"
    const val PICTURES_LANDSCAPE = "${PICTURES}_LANDSCAPE"
    const val IMAGE_VALUES = "getImageContentValues"

    const val TITLE = "titleTv"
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
}
