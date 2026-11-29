package com.openmemo.plugins.news

enum class NewsCategory(val label: String) { AI("AI"), TECH("Tech"), FINANCE("Finance"), SOCIAL("Bluesky"), ISRAEL("Israel"), CUSTOM("My feeds") }

/** An RSS or Atom feed. [enabledByDefault] sources make up the default dashboard news. */
data class NewsSource(
    val id: String,
    val name: String,
    val url: String,
    val category: NewsCategory,
    val enabledByDefault: Boolean = false
)

/** Feeds checked to work without an account (X/Twitter has no free feed; Bluesky profiles do). */
object NewsSources {
    val BUILT_IN = listOf(
        NewsSource("techcrunch-ai", "TechCrunch AI", "https://techcrunch.com/category/artificial-intelligence/feed/", NewsCategory.AI, true),
        NewsSource("verge-ai", "The Verge AI", "https://www.theverge.com/rss/ai-artificial-intelligence/index.xml", NewsCategory.AI, true),
        NewsSource("openai", "OpenAI News", "https://openai.com/news/rss.xml", NewsCategory.AI, true),
        NewsSource("mit-ai", "MIT Technology Review AI", "https://www.technologyreview.com/topic/artificial-intelligence/feed", NewsCategory.AI),
        NewsSource("huggingface", "Hugging Face blog", "https://huggingface.co/blog/feed.xml", NewsCategory.AI),
        NewsSource("google-ai", "Google AI blog", "https://blog.google/technology/ai/rss/", NewsCategory.AI),
        NewsSource("hackernews", "Hacker News", "https://hnrss.org/frontpage", NewsCategory.TECH, true),
        NewsSource("ars", "Ars Technica", "https://feeds.arstechnica.com/arstechnica/index", NewsCategory.TECH, true),
        NewsSource("verge", "The Verge", "https://www.theverge.com/rss/index.xml", NewsCategory.TECH),
        NewsSource("techcrunch", "TechCrunch", "https://techcrunch.com/feed/", NewsCategory.TECH),
        NewsSource("bbc-tech", "BBC Technology", "https://feeds.bbci.co.uk/news/technology/rss.xml", NewsCategory.TECH),
        NewsSource("cnbc", "CNBC Top News", "https://www.cnbc.com/id/100003114/device/rss/rss.html", NewsCategory.FINANCE, true),
        NewsSource("bloomberg", "Bloomberg Markets", "https://feeds.bloomberg.com/markets/news.rss", NewsCategory.FINANCE, true),
        NewsSource("marketwatch", "MarketWatch", "https://feeds.content.dowjones.io/public/rss/mw_topstories", NewsCategory.FINANCE, true),
        NewsSource("ft-markets", "FT Markets", "https://www.ft.com/markets?format=rss", NewsCategory.FINANCE),
        NewsSource("bsky-techcrunch", "TechCrunch on Bluesky", "https://bsky.app/profile/techcrunch.com/rss", NewsCategory.SOCIAL),
        NewsSource("bsky-verge", "The Verge on Bluesky", "https://bsky.app/profile/theverge.com/rss", NewsCategory.SOCIAL),
        NewsSource("globes", "Globes", "https://www.globes.co.il/webservice/rss/rssfeeder.asmx/FeederNode?iID=2", NewsCategory.ISRAEL),
        NewsSource("geektime", "Geektime", "https://www.geektime.co.il/feed/", NewsCategory.ISRAEL)
    )
}
