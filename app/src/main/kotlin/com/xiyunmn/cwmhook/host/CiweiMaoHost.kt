package com.xiyunmn.cwmhook.host

object CiweiMaoPackages {
    const val NOVEL = "com.kuangxiangciweimao.novel"
    const val SIGNING_CERT_SHA256 = "4b4dce168b2c442fa1ba9141b148eb0fee54cd918c85cffb9e18ff4a89608913"
    const val DEFAULT_PREF = "com.kuangxiangciweimao.novel_preferences"
}

object CiweiMaoPaths {
    const val MODULE_LOG_DIR = "/data/user/0/${CiweiMaoPackages.NOVEL}/files/cwmhook/logs"
}

object CiweiMaoClasses {
    const val SHELL_APP = "com.SecShell.SecShell.AW"
    const val APP = "com.kuangxiangciweimao.novel.App"
    const val SPLASH_ACTIVITY = "com.kuangxiangciweimao.novel.activity.SplashActivity"
    const val WELCOME_ACTIVITY = "com.kuangxiangciweimao.novel.activity.WelcomeActivity"
    const val WELCOME_ACTIVITY_HANDLER = "com.kuangxiangciweimao.novel.activity.WelcomeActivity\$1"
    const val ADVERTISEMENT_ACTIVITY = "com.kuangxiangciweimao.novel.activity.AdvertisementActivity"
    const val MAIN_FRAME_ACTIVITY = "com.kuangxiangciweimao.novel.activity.frame.MainFrameActivity"
    const val DG_FRAME_ACTIVITY = "com.kuangxiangciweimao.novel.activity.frame.call.DGFrameActivity"
    const val RECOMMEND_FRAGMENT = "com.kuangxiangciweimao.novel.activity.frame.FragRecommendNew"
    const val READER_ACTIVITY = "com.kuangxiangciweimao.novel.activity.bookshelf.reader.ReaderActivity4"
    const val READER_LANDSCAPE = "${READER_ACTIVITY}_LANDSCAPE"
    const val CATALOG_ACTIVITY = "com.kuangxiangciweimao.novel.activity.bookshelf.reader.catalog.CatalogActivity2"
    const val CATALOG_ACTIVITY_LANDSCAPE =
        "com.kuangxiangciweimao.novel.activity.bookshelf.reader.catalog.CatalogActivity2_LANDSCAPE"
    const val CATALOG_FRAGMENT = "com.kuangxiangciweimao.novel.activity.bookshelf.reader.catalog.FragmentCatalog3"
    const val BUY_DOWN_THREAD = "com.kuangxiangciweimao.novel.activity.bookshelf.reader.buy.BuyDownThread"
    const val READER_TEXT_TYPE_ACTIVITY =
        "com.kuangxiangciweimao.novel.activity.bookshelf.reader.setting.TextTypeActivity"
    const val READER_TEXT_SETTING_LAYOUT = "com.kuangxiangciweimao.novel.widgets.reader.ReaderTextSettingLayout"
    const val COUSTM_FONT = "com.kuangxiangciweimao.novel.utils.CoustmFont"
    const val READER_TITLE_BAR = "com.kuangxiangciweimao.novel.widgets.reader.ReaderTitleBar"
    const val READER_PAGE_UTIL = "com.kuangxiangciweimao.novel.activity.bookshelf.reader.page.PageUtil"
    const val LOGINED_USER = "com.kuangxiangciweimao.novel.entity.LoginedUser"
    const val DAO_FACTORY = "com.kuangxiangciweimao.novel.dao.DaoFactory"
    const val BASE64_HELPER = "com.kuangxiangciweimao.novel.activity.booklist.ada.b"
    const val BASE_TASK_NEW = "com.kuangxiangciweimao.novel.task.newtask.BaseTaskNew"
    const val NET_UTILS = "com.kuangxiangciweimao.novel.utils.NetUtils"
    const val URL_CONSTANTS = "com.kuangxiangciweimao.novel.common.UrlConstants"
    const val SENSORS_UTILS = "com.kuangxiangciweimao.novel.utils.SensorsUtils"
    const val CHECK_DOWN_TASK = "com.kuangxiangciweimao.novel.task.task.my.CheckDownTask"
    const val SIGN_TASK = "com.kuangxiangciweimao.novel.task.task.my.SignTask"
    const val CREATE_AD_TASK = "com.kuangxiangciweimao.novel.task.task.my.CreateAdTask"
    const val GET_WEEKBOX_TASK = "com.kuangxiangciweimao.novel.task.task.my.GetWeekboxTask"
    const val ALL_MISSION_LIST_TASK = "com.kuangxiangciweimao.novel.task.task.my.AllMissionListTask"
    const val PSON_HOME_PROP_TASK = "com.kuangxiangciweimao.novel.task.task.my.PsonHomePropTask"
    const val SETTINGS_MY = "com.kuangxiangciweimao.novel.common.Settings_My"
    const val MISSION_ACTIVITY = "com.kuangxiangciweimao.novel.activity.my.mission.MissionActivity"
    const val MISSION_DIALOG = "com.kuangxiangciweimao.novel.activity.my.mission.MissionDialog"
    const val MISSION_BOX_DATA = "com.kuangxiangciweimao.novel.task.data.my.task.MissionBoxData"
    const val PUSH_HELPER = "com.kuangxiangciweimao.novel.push.PushHelper"
    const val WEB_ACTIVITY = "com.kuangxiangciweimao.novel.activity.web.WebActivity"
    const val WM_REWARD_AD = "com.windmill.sdk.reward.WMRewardAd"
    const val WM_REWARD_INFO = "com.windmill.sdk.reward.WMRewardInfo"
    const val WM_AD_INFO = "com.windmill.sdk.models.AdInfo"
    const val SKIN_CHANGE_HELPER = "com.kuangxiangciweimao.skin.helper.SkinChangeHelper"
    const val SKIN_CHANGE_LISTENER = "com.kuangxiangciweimao.skin.helper.SkinChangeHelper\$OnSkinChangeListener"
    const val BOOK_SHELF_FRAGMENT = "com.kuangxiangciweimao.novel.activity.bookshelf.newbookshelf.BookShelfFrgment1"
    const val RANK_FRAGMENT = "com.kuangxiangciweimao.novel.activity.frame.FragmentRank"
    const val FIND_FRAGMENT = "com.kuangxiangciweimao.novel.activity.frame.find.FragmentFind"
    const val MINE_FRAGMENT = "com.kuangxiangciweimao.novel.activity.frame.Fragment5"
    const val BOOK_DETAIL_ACTIVITY = "com.kuangxiangciweimao.novel.activity.bookshelf.detail.BookDetailActivity"
    const val AUTHOR_MAIN_ACTIVITY = "com.kuangxiangciweimao.novel.activity.rank.AuthorMainActivity"
    const val BOOK_INFO_TOP_LAYOUT = "com.kuangxiangciweimao.novel.activity.bookshelf.detail.BookInfoTopLayout"
    const val RECHARGE_ACTIVITY = "com.kuangxiangciweimao.novel.activity.my.pay.PayMainActicvity"
    const val RECOMMEND_VIEW_FRAGMENT_PREFIX =
        "com.kuangxiangciweimao.novel.activity.frame.recommendviews.fragment."
}

object CiweiMaoIds {
    const val MAIN_TAB_GROUP = "tab"
    const val MAIN_TAB_CONTENT = "realtabcontent"
    const val BOOK_DETAIL_BOTTOM_BAR = "bottomlay"
    const val BOOK_DETAIL_SCROLL = "scroolview"
    const val BOOK_DETAIL_READ_ACTION = "bottomlay2"
    const val CATALOG_BOTTOM_BAR = "bottomlay1"
    const val CATALOG_DOWNLOAD_ACTION = "downlay"
    const val CATALOG_LIST = "list"
    const val CATALOG_BOTTOM_DIVIDER = "div2"
    const val FLOATING_ENTRY = "animation_view"
    const val READER_MORE_LAYOUT = "iv_more_layout"
    const val READER_CATALOG = "catalogLay"
    const val READER_CONTENT = "readViewLay"
    const val READER_FOOTER = "footerBar"
    const val READER_HEADER = "titleBar"
    const val READER_COMMENT = "tsukkomiRootLay"
    const val READER_ADD_BOOK = "addBookLay"
    const val CATALOG_STATUS_FILL = "liuhaiView"
    const val CATALOG_TITLE = "titleLayout"
    const val MAIN_VIEW_PAGER = "viewPage"
    const val VIEW_PAGER_ALT = "viewPager"
    const val VIEW_PAGER_LOWER = "viewpager"
    const val PAGER = "pager"
    const val PAGER_1 = "pager1"
}

object CiweiMaoMembers {
    const val DG_FRAME_INIT_WIDGETS = "initWidgets"
    const val DG_FRAME_START_POS = "pos"
}

object CiweiMaoViewClasses {
    const val RECYCLER_VIEW = "androidx.recyclerview.widget.RecyclerView"
    const val NESTED_SCROLL_VIEW = "androidx.core.widget.NestedScrollView"
    const val DRAWER_LAYOUT = "androidx.drawerlayout.widget.DrawerLayout"
}

object CiweiMaoIntentExtras {
    const val POS = "pos"
    const val FROM = "from"
}
