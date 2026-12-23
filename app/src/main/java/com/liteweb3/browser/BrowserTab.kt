package com.liteweb3.browser

import org.mozilla.geckoview.GeckoSession

data class BrowserTab(
    val id: Long,
    val session: GeckoSession,
    var url: String = MainActivity.HOME_URL,
    var title: String = "New Tab",
    var canGoBack: Boolean = false,
    var canGoForward: Boolean = false,
    var progress: Int = 0,
    var isDesktopMode: Boolean = false
)
