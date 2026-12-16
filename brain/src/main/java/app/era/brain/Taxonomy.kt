package app.era.brain

/**
 * The 35 public interest categories (the laptop's `context/taxonomy.py`, ported as is). The same for everyone and
 * shipped with the app; what you like inside one lives only in your database. [sensitive] ones (health, belief) are
 * never named in a widget.
 */
data class Interest(val id: String, val name: String, val group: String, val sensitive: Boolean, val keywords: List<String>)

object Taxonomy {
    val ALL: List<Interest> = listOf(
        Interest("markets", "Stock markets", "money", false,
            listOf("stock market", "share market", "stocks", "stock", "shares", "trading", "trader", "swing trading", "intraday", "nifty", "sensex", "bank nifty", "ipo", "f&o", "options trading", "option chain", "futures", "candlestick", "technical analysis", "chart pattern", "breakout", "support and resistance", "portfolio", "dividend", "demat", "zerodha", "groww", "upstox", "angel one", "nse", "bse", "multibagger", "smallcap", "small cap", "midcap", "large cap", "largecap", "investing", "investor", "valuation", "quarterly results", "earnings", "market cap", "bull run", "bear market", "rsi", "moving average", "nasdaq", "s&p 500", "dow jones", "wall street", "stock pick", "share price")),
        Interest("crypto", "Crypto", "money", false,
            listOf("crypto", "cryptocurrency", "bitcoin", "btc", "ethereum", "eth", "blockchain", "web3", "altcoin", "defi", "nft", "solana", "binance", "coindcx", "wazirx", "memecoin", "meme coin", "dogecoin", "stablecoin", "token sale", "airdrop", "halving")),
        Interest("money", "Personal finance", "money", false,
            listOf("personal finance", "budget", "budgeting", "saving money", "savings", "sip", "mutual fund", "mutual funds", "index fund", "income tax", "tax saving", "itr", "credit card", "credit score", "cibil", "loan", "emi", "insurance", "term plan", "health insurance", "retirement", "fixed deposit", "ppf", "nps", "elss", "salary", "financial freedom", "emergency fund", "net worth", "compounding", "frugal")),
        Interest("business", "Business and startups", "work", false,
            listOf("startup", "startups", "founder", "entrepreneur", "entrepreneurship", "funding", "venture capital", "vc", "seed round", "series a", "saas", "side hustle", "business idea", "d2c", "marketing", "growth hacking", "unicorn", "shark tank", "bootstrapped", "pitch deck", "revenue", "b2b")),
        Interest("career", "Career and jobs", "work", false,
            listOf("job", "jobs", "hiring", "we're hiring", "interview", "resume", "cv", "internship", "intern", "salary", "linkedin", "promotion", "career", "placement", "job opening", "referral", "work from home", "remote job", "freelance", "notice period", "appraisal")),
        Interest("tech_ai", "Tech and AI", "work", false,
            listOf("ai", "artificial intelligence", "chatgpt", "llm", "gpt", "machine learning", "deep learning", "prompt", "ai tool", "ai tools", "coding", "programming", "python", "javascript", "developer", "software", "github", "open source", "automation", "agents", "nvidia", "openai", "gemini", "claude", "tech news", "app launch")),
        Interest("gadgets", "Gadgets", "work", false,
            listOf("gadget", "gadgets", "smartphone", "iphone", "android", "samsung", "pixel", "oneplus", "laptop", "macbook", "headphones", "earbuds", "smartwatch", "unboxing", "tech review", "specs", "camera phone", "tablet", "ipad")),
        Interest("learning", "Learning and skills", "mind", false,
            listOf("course", "tutorial", "how to", "explained", "explainer", "learn", "learning", "skill", "skills", "lesson", "masterclass", "study tips", "guide", "tips and tricks", "beginner", "roadmap", "certification", "upskill")),
        Interest("exams", "Exams and education", "mind", false,
            listOf("jee", "neet", "upsc", "cat exam", "gate", "gre", "gmat", "ielts", "board exam", "exam", "exams", "college", "admission", "university", "iit", "nit", "mock test", "syllabus", "cutoff", "scholarship")),
        Interest("books", "Books and reading", "mind", false,
            listOf("book", "books", "novel", "reading", "reading list", "author", "book summary", "bestseller", "kindle", "audiobook", "fiction", "non-fiction", "booktok", "bookstagram")),
        Interest("fitness", "Fitness", "body", false,
            listOf("workout", "workouts", "gym", "fitness", "exercise", "running", "run", "marathon", "strength training", "calisthenics", "home workout", "abs", "cardio", "hiit", "protein", "bulking", "cutting", "muscle", "weight loss", "fat loss", "steps", "stretching", "mobility", "pushups", "push-ups")),
        Interest("health", "Health and wellbeing", "body", true,
            listOf("health", "healthy", "nutrition", "diet", "sleep", "mental health", "anxiety", "stress", "wellbeing", "wellness", "gut health", "doctor", "symptoms", "immunity", "vitamin", "therapy")),
        Interest("mindful", "Mindfulness and spirituality", "body", true,
            listOf("meditation", "yoga", "spiritual", "spirituality", "mindfulness", "temple", "mantra", "bhagavad gita", "prayer", "breathwork", "pranayama", "manifestation", "gratitude")),
        Interest("food", "Food and eating out", "taste", false,
            listOf("restaurant", "cafe", "café", "street food", "food spot", "foodie", "must try", "dish", "biryani", "pizza", "burger", "dessert", "brunch", "breakfast", "dinner", "food tour", "eatery", "dhaba", "thali", "momos", "chaat", "coffee", "bakery", "hotpot", "ramen", "sushi")),
        Interest("cooking", "Cooking", "taste", false,
            listOf("recipe", "recipes", "cooking", "cook", "home cooking", "baking", "bake", "meal prep", "ingredients", "kitchen", "air fryer", "one pot", "easy recipe", "healthy recipe", "masala", "curry")),
        Interest("travel", "Travel", "taste", false,
            listOf("travel", "trip", "destination", "itinerary", "beach", "mountains", "trek", "trekking", "hotel", "resort", "homestay", "backpacking", "visa", "flight", "road trip", "hidden gem", "places to visit", "things to do", "weekend getaway", "tourist", "solo travel", "honeymoon")),
        Interest("going_out", "Going out", "taste", false,
            listOf("nightlife", "rooftop", "bar", "pub", "club", "hangout", "weekend plans", "things to do in", "flea market", "live music", "comedy show", "open mic", "date night", "brunch spot")),
        Interest("events", "Events and meetups", "fun", false,
            listOf("event", "events", "meetup", "conference", "workshop", "hackathon", "summit", "concert", "festival", "webinar", "register now", "registration", "tickets", "rsvp", "expo")),
        Interest("music", "Music", "fun", false,
            listOf("music", "song", "songs", "album", "playlist", "singer", "rapper", "band", "guitar", "piano", "spotify", "lyrics", "cover song", "bollywood songs", "indie music", "dj")),
        Interest("movies_tv", "Films and shows", "fun", false,
            listOf("movie", "movies", "film", "films", "series", "web series", "netflix", "prime video", "hotstar", "trailer", "box office", "review", "anime", "k-drama", "kdrama", "sitcom", "cinema", "ott")),
        Interest("gaming", "Gaming", "fun", false,
            listOf("gaming", "gamer", "video game", "playstation", "ps5", "xbox", "nintendo", "steam", "esports", "bgmi", "valorant", "minecraft", "gta", "fortnite", "free fire", "pc build", "gameplay")),
        Interest("sports", "Cricket and sport", "fun", false,
            listOf("cricket", "ipl", "world cup", "test match", "odi", "t20", "football", "premier league", "fifa", "f1", "formula 1", "kabaddi", "badminton", "tennis", "olympics", "match highlights", "virat", "dhoni")),
        Interest("fashion", "Fashion and style", "taste", false,
            listOf("fashion", "outfit", "outfits", "ootd", "style", "streetwear", "sneakers", "kurta", "saree", "lehenga", "menswear", "womenswear", "wardrobe", "styling", "thrift", "lookbook")),
        Interest("beauty", "Beauty and grooming", "body", false,
            listOf("skincare", "makeup", "haircare", "hair care", "grooming", "beard", "serum", "sunscreen", "moisturiser", "moisturizer", "lipstick", "glow", "acne", "skin routine")),
        Interest("home", "Home and living", "home", false,
            listOf("interior", "interiors", "home decor", "decor", "furniture", "room makeover", "organising", "organizing", "plants", "balcony", "apartment", "home tour", "minimalist", "diy")),
        Interest("property", "Property", "money", false,
            listOf("real estate", "property", "flat", "2bhk", "3bhk", "home loan", "rent", "rental", "buying a house", "plot", "builder", "possession", "carpet area")),
        Interest("cars", "Cars and bikes", "fun", false,
            listOf("car", "cars", "bike", "bikes", "motorcycle", "ev", "electric vehicle", "tesla", "mahindra", "tata motors", "royal enfield", "test drive", "mileage", "suv", "supercar", "f1 car")),
        Interest("design", "Design and art", "mind", false,
            listOf("design", "designer", "ui", "ux", "ui/ux", "figma", "illustration", "architecture", "typography", "art", "artist", "painting", "drawing", "sketch", "branding", "logo design", "graphic design", "3d")),
        Interest("photo_video", "Photography and video", "mind", false,
            listOf("photography", "photographer", "camera", "lens", "lightroom", "photo editing", "video editing", "premiere", "davinci", "cinematic", "drone", "filmmaking", "b-roll", "color grading", "reels editing")),
        Interest("creator", "Creating content", "work", false,
            listOf("content creator", "creator", "youtube growth", "instagram growth", "reels tips", "personal brand", "followers", "engagement", "algorithm", "viral", "hook", "thumbnail", "influencer", "ugc", "brand deal")),
        Interest("productivity", "Productivity", "mind", false,
            listOf("productivity", "habits", "habit", "focus", "time management", "notion", "deep work", "routine", "morning routine", "discipline", "to-do", "second brain", "pomodoro", "goal setting")),
        Interest("family", "Family and kids", "home", false,
            listOf("parenting", "kids", "toddler", "baby", "family", "children", "mom", "dad", "school", "kids activities")),
        Interest("pets", "Pets", "home", false,
            listOf("dog", "dogs", "puppy", "cat", "cats", "kitten", "pet", "pets", "pet care", "dog training", "vet")),
        Interest("news", "News and the world", "world", false,
            listOf("news", "breaking", "politics", "election", "government", "budget 2026", "geopolitics", "economy", "gdp", "inflation", "rbi", "policy", "world news", "war", "parliament")),
        Interest("science", "Science and space", "world", false,
            listOf("science", "space", "isro", "nasa", "physics", "biology", "chemistry", "astronomy", "planet", "rocket launch", "discovery", "research", "experiment", "quantum")),
    )

    val BY_ID: Map<String, Interest> = ALL.associateBy { it.id }

    fun name(id: String): String = BY_ID[id]?.name ?: id

    private val patterns: List<Pair<String, List<Regex>>> = ALL.map { i ->
        i.id to i.keywords.map { k -> Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(k) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) }
    }

    /**
     * What a text is about: at most [max] categories with a relevance that sums to 1. A keyword counts once however
     * often it appears; a phrase ("swing trading") counts more than a single word ("trading").
     */
    fun match(text: String, max: Int = 3): List<Pair<String, Double>> {
        if (text.isBlank()) return emptyList()
        val hits = patterns.mapNotNull { (id, rs) ->
            val s = BY_ID.getValue(id).keywords.zip(rs).sumOf { (k, r) -> if (r.containsMatchIn(text)) 1.0 + 0.5 * k.count { it == ' ' } else 0.0 }
            if (s > 0) id to s else null
        }.sortedByDescending { it.second }.take(max)
        val total = hits.sumOf { it.second }
        return hits.map { it.first to it.second / total }
    }

    /** The category a rule or a slider names ("less cricket", "crypto"), by its name or one of its keywords. */
    fun named(words: String): Interest? {
        val w = words.lowercase().trim().trim('.', '!', ' ')
        if (w.isBlank()) return null
        return ALL.firstOrNull { it.id == w || it.name.lowercase() == w }
            ?: ALL.firstOrNull { i -> i.name.lowercase().split(" and ", ", ", " ").any { it.length > 3 && w.contains(it) } }
            ?: match(w, 1).firstOrNull()?.let { BY_ID[it.first] }
    }
}
