package app.era.feed

/**
 * The fixed public feed list (PLAN.md §11 "Sources", R2.8): the laptop's `cloud/actionai_cloud/world.py`, fetched
 * straight from the phone. It is the same list for everyone, so fetching it says nothing about you: ERA fetches every
 * source, whatever your interests, and ranks what came back on the phone. [interest] is the For You category
 * (see brain's Taxonomy) a story from that source starts in.
 *
 * Left out from the laptop's list: the Google News search feed (it redirects to any site, so its host can't be
 * allow-listed). Added: BBC Hindi, the first Hindi outlet (§13).
 */
data class Source(val key: String, val name: String, val interest: String, val urls: List<String>)

object Sources {
    val ALL: List<Source> = listOf(
        Source("world", "World", "news", listOf("https://feeds.bbci.co.uk/news/world/rss.xml")),
        Source("india", "India", "news", listOf("https://www.thehindu.com/news/national/feeder/default.rss")),
        Source("business", "Business and economy", "business", listOf("https://feeds.bbci.co.uk/news/business/rss.xml",
            "https://www.thehindu.com/business/feeder/default.rss")),
        Source("markets", "Stock markets", "markets", listOf("https://economictimes.indiatimes.com/markets/rssfeeds/1977021501.cms",
            "https://www.livemint.com/rss/markets", "https://economictimes.indiatimes.com/markets/stocks/rssfeeds/2146842.cms")),
        Source("ipo", "IPOs and listings", "markets", listOf("https://economictimes.indiatimes.com/markets/ipos/fpos/rssfeeds/14655708.cms")),
        Source("money", "Personal money", "money", listOf("https://www.livemint.com/rss/money",
            "https://economictimes.indiatimes.com/mf/rssfeeds/359241701.cms", "https://economictimes.indiatimes.com/wealth/rssfeeds/837555174.cms")),
        Source("crypto", "Crypto", "crypto", listOf("https://www.coindesk.com/arc/outboundfeeds/rss/", "https://cointelegraph.com/rss",
            "https://decrypt.co/feed")),
        Source("technology", "Technology", "tech_ai", listOf("https://feeds.bbci.co.uk/news/technology/rss.xml",
            "https://www.thehindu.com/sci-tech/technology/feeder/default.rss", "https://www.theverge.com/rss/index.xml",
            "https://www.livemint.com/rss/technology")),
        Source("gadgets", "Phones and gadgets", "gadgets", listOf("https://www.gsmarena.com/rss-news-reviews.php3")),
        Source("startups", "Startups and the web", "business", listOf("https://techcrunch.com/category/startups/feed/",
            "https://hnrss.org/frontpage", "https://yourstory.com/feed", "https://inc42.com/feed/")),
        Source("ai", "AI research", "tech_ai", listOf("https://export.arxiv.org/rss/cs.CL", "https://export.arxiv.org/rss/cs.AI",
            "https://www.technologyreview.com/feed/")),
        Source("science", "Science and space", "science", listOf("https://feeds.bbci.co.uk/news/science_and_environment/rss.xml",
            "https://www.nasa.gov/news-release/feed/")),
        Source("health", "Health", "health", listOf("https://feeds.bbci.co.uk/news/health/rss.xml",
            "https://www.thehindu.com/sci-tech/health/feeder/default.rss")),
        Source("fitness", "Fitness", "fitness", listOf("https://www.thehindu.com/life-and-style/fitness/feeder/default.rss",
            "https://www.menshealth.com/rss/all.xml/", "https://www.womenshealthmag.com/rss/all.xml/", "https://www.runnersworld.com/rss/all.xml/")),
        Source("food", "Food", "food", listOf("https://www.thehindu.com/life-and-style/food/feeder/default.rss", "https://www.bonappetit.com/feed/rss",
            "https://www.hindustantimes.com/feeds/rss/lifestyle/recipe/rssfeed.xml", "https://indianexpress.com/section/lifestyle/food-wine/feed/")),
        Source("environment", "Environment and energy", "science", listOf("https://www.thehindu.com/sci-tech/energy-and-environment/feeder/default.rss")),
        Source("education", "Education and exams", "exams", listOf("https://www.thehindu.com/education/feeder/default.rss",
            "https://indianexpress.com/section/education/feed/")),
        Source("jobs", "Jobs and careers", "career", listOf("https://indianexpress.com/section/jobs/feed/",
            "https://economictimes.indiatimes.com/jobs/rssfeeds/107115.cms", "https://www.thehindu.com/education/careers/feeder/default.rss",
            "https://www.hindustantimes.com/feeds/rss/education/employment-news/rssfeed.xml")),
        Source("travel", "Travel", "travel", listOf("https://www.thehindu.com/life-and-style/travel/feeder/default.rss",
            "https://www.cntraveller.in/feed/rss", "https://www.bbc.com/travel/feed.rss")),
        Source("sport", "Sport", "sports", listOf("https://www.thehindu.com/sport/feeder/default.rss",
            "https://www.espncricinfo.com/rss/content/story/feeds/0.xml")),
        Source("entertainment", "Films, music and culture", "movies_tv", listOf("https://www.thehindu.com/entertainment/feeder/default.rss",
            "https://feeds.bbci.co.uk/news/entertainment_and_arts/rss.xml")),
        Source("gaming", "Gaming", "gaming", listOf("https://www.polygon.com/rss/index.xml", "https://feeds.feedburner.com/ign/all")),
        Source("fashion", "Fashion and style", "fashion", listOf("https://www.thehindu.com/life-and-style/fashion/feeder/default.rss",
            "https://www.vogue.in/feed/rss", "https://www.hindustantimes.com/feeds/rss/lifestyle/fashion/rssfeed.xml",
            "https://indianexpress.com/section/lifestyle/fashion/feed/")),
        Source("books", "Books", "books", listOf("https://www.thehindu.com/books/feeder/default.rss")),
        Source("autos", "Cars and bikes", "cars", listOf("https://www.thehindu.com/life-and-style/motoring/feeder/default.rss",
            "https://auto.economictimes.indiatimes.com/rss/topstories", "https://www.caranddriver.com/rss/all.xml/")),
        Source("realestate", "Homes and property", "property", listOf("https://economictimes.indiatimes.com/wealth/real-estate/rssfeeds/48997582.cms",
            "https://realty.economictimes.indiatimes.com/rss/topstories", "https://www.hindustantimes.com/feeds/rss/real-estate/rssfeed.xml",
            "https://www.magicbricks.com/blog/feed/")),
        Source("hindi", "हिंदी समाचार", "news", listOf("https://feeds.bbci.co.uk/hindi/rss.xml")),
    )

    /** Every host the feed may be fetched from (redirects to any other host are refused). */
    val HOSTS: Set<String> = ALL.flatMap { s -> s.urls.map { host(it) } }.toSet() +
        // where a few of these feeds redirect to (same publishers)
        setOf("www.bbc.co.uk", "www.bbc.com", "feeds.feedburner.com", "rss.arxiv.org", "export.arxiv.org", "arxiv.org")

    fun host(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()

    fun of(url: String): Source? = ALL.firstOrNull { url in it.urls }
}
