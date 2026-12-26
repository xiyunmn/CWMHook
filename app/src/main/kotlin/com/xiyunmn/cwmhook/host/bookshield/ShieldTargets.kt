package com.xiyunmn.cwmhook.host.bookshield

import com.xiyunmn.cwmhook.host.CiweiMaoPackages.NOVEL

internal object ShieldTargets {
    class Delivery(path: String, val factory: String) {
        val page = "$NOVEL.activity.$path"
        override fun toString() = "${page.substringAfterLast('.')}.$factory"
    }

    val DETAIL = Delivery("bookshelf.detail.BookDetailActivity", "getRecommentList")
    val COMPLETE = Delivery("bookshelf.reader.ReadCompleteActivity", "getRecommentList")
    val RELATED = Delivery("bookshelf.detail.BookDetailActivity", "getLongCommentList")
    val SUGGEST = Delivery("search.SearchActivity", "getRankBookList")
    const val SHELF = "$NOVEL.activity.bookshelf.newbookshelf.BookShelfFrgment1"
    val LOOKPOINT = Delivery("bookshelf.newbookshelf.lookpoint.LookpointActivity", "getLookPointDaguan")
    val LOOKPOINT_MAIN = Delivery("bookshelf.newbookshelf.lookpoint.LookpointActivity", "getLookPoint")
    val LOOKPOINT_PREVIEW = Delivery("bookshelf.newbookshelf.BookShelfFrgment1", "getLookPoint")
    const val LOOKPOINT_LIST = "task.data.bookshelf.LookpointList"
    const val LOOKPOINT_ITEM = "task.data.bookshelf.LookPointData"
    const val CHANNEL = "$NOVEL.activity.frame.recommendviews.fragment.FenleiFrag"
    val COMIC = Delivery("frame.recommendviews.fragment.ComicFrag1", "getData")
    val RELATED_MORE = Delivery("bookshelf.ShadiaoActivity", "getList")
    const val COMIC_DATA = "task.data.common.ComicRecomentData"
    const val COMIC_MODULE = "task.data.common.ComicModule"
    const val VIP_DATA = "activity.frame.recomwndData.VipData"
    const val DISCOUNT = "$NOVEL.activity.frame.recommendviews.fragment.DiscountFrag1"
    const val VIP = "$NOVEL.activity.frame.vip.VipActivity"
    const val STORE_DATA = "task.data.bookcity.GetRecommednBookData"
    const val MODULE = "$NOVEL.task.data.common.RecommendModuleInfo"
    val SEARCH_LIST = Delivery("search.SearchBListFrag", "getList")
    const val SEARCH_LIST_DATA = "task.data.bookcity.SearchBlistData"
    const val SEARCH_LONG = "$NOVEL.activity.search.ada.SearchRankAda"
    const val STORE = "$NOVEL.activity.frame.recommendviews.fragment.BookFrag1"
    const val SUBCATEGORY = "$NOVEL.activity.Found.fenlei.book.SortRecommentFragment2"
    val CATEGORY = Delivery("Found.fenlei.book.SortDetailFragment2", "getList")
    val OLD_CATEGORY = Delivery("rank.SortDetailFragment", "loadList")
    val MORE = Delivery("Filter.MoreBookActivity", "requestBookInfo")
    val SPECIAL = Delivery("bookshelf.BookListActivity", "getBookListById")
    val WORKS = Delivery("search.SearchBookFrag", "getList")
    val SEARCH = Delivery("search.SearchResultActivity", "getList")
    val TAG = Delivery("search.tag.TagDetailActivity", "getList")
    val OLD_TAG = Delivery("rank.TagBookActivity1", "getList")
    val TAG_RANK = Delivery("search.tag.TagDetailActivity", "getTagRankBook")
    val RANK = Delivery("frame.rank.FragmentRankBook", "getNetList")
    val COMIC_RANK = Delivery("frame.rank.FragmentRankComic", "getNetList")
    const val RANK_ADAPTER = "$NOVEL.activity.frame.RankAdapter"
    const val TAG_ADAPTER = "$NOVEL.activity.search.tag.TagRankbookAda"
    const val LIST_VIEW = "$NOVEL.view.Xlistview.XListView"
    val READER_SWAP = Delivery("bookshelf.reader.layouts.ShuHuangLay", "init")
    val GRID_SWAP = Delivery("frame.recommendviews.adaLay.BookGridLay3", "change")
    val EDITOR_SWAP = Delivery("frame.recommendviews.adaLay.ListLay3", "setData")
    const val DETAIL_LONG = "bookshelf.detail.BookDetailActivity"
    const val COMPLETE_LONG = "bookshelf.reader.ReadCompleteActivity"
    val previews = listOf(
        "booklist.blistlist.BListFrag1", "booklist.blistlist.BListFrag2",
        "booklist.blistlist.BListFrag3", "bookshelf.detail.DetailBListActivity",
    ).map { Delivery(it, "getList") }

    val all = previews + listOf(
        DETAIL, COMPLETE, RELATED, SUGGEST, LOOKPOINT, LOOKPOINT_MAIN, LOOKPOINT_PREVIEW,
        COMIC, RELATED_MORE, SEARCH_LIST, CATEGORY, OLD_CATEGORY, MORE, SPECIAL, WORKS, SEARCH,
        TAG, OLD_TAG, TAG_RANK, RANK, COMIC_RANK, READER_SWAP, GRID_SWAP, EDITOR_SWAP,
    )

    // 两份返回都叫 book_list，前者还有筛选标签。按实际回调限定模型。
    const val FILTER = "task.data.bookcity.GetFilterBookListData"
    const val FILTER_TAGS = "task.data.bookcity.GetFilterBookListData1"
    const val SEARCH_RANK = "task.data.Found.GetSearchRankListData"
    const val LOOKPOINT_DATA = "task.data.bookshelf.GetLookpointDaguanListData"
    const val CHANGE = "task.data.bookcity.ChangeBookData"
    const val DETAIL_DATA = "task.data.bookcity.GetBookRecommentData"
    const val REVIEWS = "task.data.Found.GetReviewListData"
    const val RELATED_DATA = "task.data.Found.RelatedData"
    const val REWARD = "task.data.my.MissionRewardData"
    const val BOOK_LISTS = "activity.frame.recomwndData.GetBookLists"
    const val BOOK_LIST = "activity.frame.recomwndData.BooklistsData"
}
