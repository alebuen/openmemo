package com.openmemo.glasses.miniapps

/** User-defined mini-apps: JSON pages, HTTP live feeds, or HTML/JS WebView apps. */
data class CustomMiniApp(
    val id: String,
    val name: String,
    val description: String,
    /** Either "json_pages", "http_feed", or "html_js" */
    val kind: String,
    /** For json_pages: newline-separated pages; for http_feed: endpoint URL; for html_js: HTML/JS code */
    val payload: String
)
