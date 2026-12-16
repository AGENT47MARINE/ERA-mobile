package app.era.consent

/**
 * The plain notice shown at setup and in the consent centre (PLAN.md §8D), in English and Hindi.
 * Bump [VERSION] whenever any text changes: the consent log records which version you agreed to.
 * The Hindi text needs a check by a native speaker before anyone other than the builder installs ERA.
 */
object Notice {
    const val VERSION = 5

    enum class Lang { EN, HI }

    data class Item(val title: String, val collects: String, val why: String, val kept: String)

    val intro = mapOf(
        Lang.EN to "ERA runs only on this phone. Nothing personal is sent to any server, and there is no account. " +
            "Each purpose below has its own switch. Nothing runs until you turn it on, and turning it off deletes its data. " +
            "You can export or erase everything at any time from You → Consent centre. ERA is for people aged 18 or over.",
        Lang.HI to "ERA केवल इसी फ़ोन पर चलता है। आपकी कोई भी निजी जानकारी किसी सर्वर पर नहीं भेजी जाती, और कोई खाता नहीं बनता। " +
            "नीचे दिए हर उद्देश्य का अपना स्विच है। जब तक आप उसे चालू नहीं करते, वह काम नहीं करता, और उसे बंद करने पर उसका डेटा मिटा दिया जाता है। " +
            "आप You → Consent centre से कभी भी सारा डेटा निर्यात कर सकते हैं या मिटा सकते हैं। ERA केवल 18 वर्ष या उससे अधिक आयु के लोगों के लिए है।",
    )

    val grievance = mapOf(
        Lang.EN to "Questions or complaints about your data: contact the builder of this copy of ERA (shown in You → About).",
        Lang.HI to "अपने डेटा के बारे में प्रश्न या शिकायत के लिए: ERA की इस प्रति के निर्माता से संपर्क करें (You → About में दिखाया गया है)।",
    )

    fun item(p: Purpose, lang: Lang): Item = (if (lang == Lang.EN) en else hi).getValue(p)

    private val en = mapOf(
        Purpose.SAVES to Item("Saves", "Links, text and images you share to ERA", "To turn them into cards you can find again", "Until you delete them"),
        Purpose.MEDIA to Item("Music and media", "The title, artist or channel of what is playing, and for how long", "To learn what you listen to and watch", "90 days"),
        Purpose.NOTIFICATIONS to Item("Notifications", "Topics and names in notifications from Instagram, Chrome and music apps only. Messaging apps are never read", "To notice what you follow", "90 days"),
        Purpose.APP_USAGE to Item("App usage", "How long you use each app", "For time-of-day profiles and your own wellbeing view", "90 days"),
        Purpose.IMPORTS to Item("Data imports", "The Instagram and Google Takeout files you choose to import", "To start with a profile on day one", "90 days for activity; saves until you delete them"),
        Purpose.SCAN to Item("Scan with ERA", "Only when you tap the ERA bubble in an app you chose (Instagram, YouTube, Chrome): the text on that screen and screenshots of it every 1.5 seconds for up to 20 seconds, read on the phone. Never password fields; screens marked secure can't be captured", "To save a reel or page with what it shows and says", "Screenshots are dropped at once, except up to 4 frames per saved reel, kept sealed until ERA reads them that night (3 days at most) and then deleted; the text is kept in the save until you delete it"),
        Purpose.SCAN_SOUND to Item("Scan sound", "Only when you long-press the ERA bubble: the sound the app is playing, for up to 20 seconds. Never the microphone. Android lists this as microphone access", "To understand what is said in a reel", "Sealed until ERA reads it that night (3 days at most), then deleted; what was said is kept in the save until you delete it"),
        Purpose.SCREENSHOTS to Item("Screenshots folder", "The text in new screenshots in the folder you pick", "To find a screenshot again by what it shows", "The text until you delete it; the pictures stay where they are"),
        Purpose.READ_LINKS to Item("Read links", "The title, description and main text of pages you saved, read by ERA's own browser. The site sees a visit, as when you open the link yourself", "To fill a save with its caption or article", "With the save"),
        Purpose.FILES to Item("Files", "The names and text of documents in folders you pick. ID cards, bank papers and card numbers are not indexed", "To find a document by what is in it", "Until you turn this off; the files themselves stay where they are"),
        Purpose.PHOTOS to Item("Photos", "The text in your photos (only the ones you allow), read on the phone while charging. Photos of ID cards and cards are not indexed", "To find a photo by what is in it", "Until you turn this off; the photos stay where they are"),
        Purpose.CONTEXT_WALLET to Item("Context Wallet", "A short summary of you: interests, goals, routines, people and places, keywords, dates that matter", "So Ask, trees and tasks know your context", "Rebuilt every night; lines you write stay until you delete them"),
        Purpose.VAULT to Item("Vault", "Documents and numbers you add: ID cards, policies, bills, addresses, account numbers", "To show what falls due, answer questions and fill forms you approve", "Until you delete them. Sealed with their own key; opened only after your fingerprint"),
        Purpose.TREES to Item("Context trees", "Groups of your saves, notes and stories about one aim, and what they add up to", "To show what scattered things add up to", "Until you delete them"),
        Purpose.TASKS to Item("Action tasks", "The jobs you give ERA, their steps, questions and a log of everything done outside ERA", "To do everyday jobs with your approval", "Tasks until you delete them; the outside log for 1 year"),
        Purpose.PAYMENTS to Item("Payments", "Payee, amount and note of bill payments you approve, and the result your UPI app reports. Never your PIN, CVV or OTP", "To hand payments to your own UPI app", "With the task"),
        Purpose.FEED to Item("News feed", "Public articles from a fixed list of news sites, the same for everyone", "For the For You feed", "14 days"),
        Purpose.AUTOMATIONS to Item("Automations", "The jobs you set up in your own words, when they ran, and the cards ERA's helpers write (morning brief, digests, follow-ups)", "To do things at a time or when something new arrives, without you asking each time", "Jobs until you delete them; their history 1 year; helper cards until they expire"),
        Purpose.ROUTINES to Item("Routines", "What you do again and again inside ERA: the kinds of things you save each week, tasks you repeat, and which suggestions you accept or decline", "To notice a repeat and offer to take it over. Nothing becomes a job until you say yes", "Suggestions up to 7 days; a pattern until 180 days pass without it"),
    )

    private val hi = mapOf(
        Purpose.SAVES to Item("सेव", "लिंक, टेक्स्ट और तस्वीरें जो आप ERA में शेयर करते हैं", "उन्हें कार्ड में बदलने के लिए, ताकि आप उन्हें फिर से ढूँढ सकें", "जब तक आप उन्हें मिटा न दें"),
        Purpose.MEDIA to Item("संगीत और मीडिया", "जो चल रहा है उसका शीर्षक, कलाकार या चैनल, और कितनी देर", "यह जानने के लिए कि आप क्या सुनते और देखते हैं", "90 दिन"),
        Purpose.NOTIFICATIONS to Item("सूचनाएँ", "केवल Instagram, Chrome और संगीत ऐप की सूचनाओं के विषय और नाम। मैसेजिंग ऐप कभी नहीं पढ़े जाते", "यह जानने के लिए कि आप किसे फ़ॉलो करते हैं", "90 दिन"),
        Purpose.APP_USAGE to Item("ऐप का उपयोग", "आप हर ऐप कितनी देर इस्तेमाल करते हैं", "दिन के समय के अनुसार प्रोफ़ाइल और आपकी अपनी वेलबीइंग झलक के लिए", "90 दिन"),
        Purpose.IMPORTS to Item("डेटा इम्पोर्ट", "Instagram और Google Takeout की वे फ़ाइलें जिन्हें आप इम्पोर्ट करना चुनते हैं", "पहले दिन से ही एक प्रोफ़ाइल के साथ शुरू करने के लिए", "गतिविधि 90 दिन; सेव जब तक आप उन्हें मिटा न दें"),
        Purpose.SCAN to Item("ERA से स्कैन", "केवल जब आप अपने चुने ऐप (Instagram, YouTube, Chrome) में ERA बबल पर टैप करें: उस स्क्रीन का टेक्स्ट और 20 सेकंड तक हर 1.5 सेकंड पर उसके स्क्रीनशॉट, फ़ोन पर ही पढ़े जाते हैं। पासवर्ड फ़ील्ड कभी नहीं; सुरक्षित स्क्रीन कैप्चर नहीं हो सकतीं", "किसी रील या पेज को उसमें दिखी और कही बातों के साथ सेव करने के लिए", "स्क्रीनशॉट तुरंत हटा दिए जाते हैं, सिवाय हर सेव की गई रील के अधिकतम 4 फ़्रेम के, जो उसी रात ERA के पढ़ने तक (अधिकतम 3 दिन) सील रहते हैं और फिर मिटा दिए जाते हैं; टेक्स्ट सेव में तब तक रहता है जब तक आप उसे न मिटाएँ"),
        Purpose.SCAN_SOUND to Item("स्कैन की आवाज़", "केवल जब आप ERA बबल को देर तक दबाएँ: ऐप में चल रही आवाज़, 20 सेकंड तक। माइक्रोफ़ोन कभी नहीं। Android इसे माइक्रोफ़ोन की अनुमति के रूप में दिखाता है", "रील में कही गई बात समझने के लिए", "उसी रात ERA के पढ़ने तक (अधिकतम 3 दिन) सील रहती है, फिर मिटा दी जाती है; कही गई बात सेव में तब तक रहती है जब तक आप उसे न मिटाएँ"),
        Purpose.SCREENSHOTS to Item("स्क्रीनशॉट फ़ोल्डर", "आपके चुने फ़ोल्डर के नए स्क्रीनशॉट में लिखा टेक्स्ट", "किसी स्क्रीनशॉट को उसमें दिखी चीज़ से फिर ढूँढने के लिए", "टेक्स्ट जब तक आप न मिटाएँ; तस्वीरें अपनी जगह रहती हैं"),
        Purpose.READ_LINKS to Item("लिंक पढ़ना", "आपके सेव किए पेजों का शीर्षक, विवरण और मुख्य टेक्स्ट, ERA के अपने ब्राउज़र से पढ़ा गया। साइट को एक विज़िट दिखती है, जैसे आप ख़ुद लिंक खोलें", "सेव में उसका कैप्शन या लेख भरने के लिए", "सेव के साथ"),
        Purpose.FILES to Item("फ़ाइलें", "आपके चुने फ़ोल्डरों के दस्तावेज़ों के नाम और टेक्स्ट। पहचान पत्र, बैंक के कागज़ और कार्ड नंबर इंडेक्स नहीं होते", "किसी दस्तावेज़ को उसकी सामग्री से ढूँढने के लिए", "जब तक आप इसे बंद न करें; फ़ाइलें अपनी जगह रहती हैं"),
        Purpose.PHOTOS to Item("फ़ोटो", "आपकी फ़ोटो में लिखा टेक्स्ट (केवल जिनकी आप अनुमति दें), चार्जिंग के समय फ़ोन पर पढ़ा गया। पहचान पत्र और कार्ड की फ़ोटो इंडेक्स नहीं होतीं", "किसी फ़ोटो को उसमें लिखी चीज़ से ढूँढने के लिए", "जब तक आप इसे बंद न करें; फ़ोटो अपनी जगह रहती हैं"),
        Purpose.CONTEXT_WALLET to Item("कॉन्टेक्स्ट वॉलेट", "आपका छोटा सारांश: रुचियाँ, लक्ष्य, दिनचर्या, लोग और जगहें, मुख्य शब्द, ज़रूरी तारीख़ें", "ताकि Ask, ट्री और टास्क आपका संदर्भ जानें", "हर रात दोबारा बनता है; आपकी लिखी पंक्तियाँ तब तक रहती हैं जब तक आप उन्हें मिटा न दें"),
        Purpose.VAULT to Item("वॉल्ट", "आपके जोड़े गए दस्तावेज़ और नंबर: पहचान पत्र, पॉलिसी, बिल, पते, खाता नंबर", "यह दिखाने के लिए कि क्या देय है, सवालों के जवाब देने और आपकी मंज़ूरी से फ़ॉर्म भरने के लिए", "जब तक आप उन्हें मिटा न दें। अपनी अलग कुंजी से सील; केवल आपके फ़िंगरप्रिंट के बाद खुलते हैं"),
        Purpose.TREES to Item("कॉन्टेक्स्ट ट्री", "एक लक्ष्य से जुड़े आपके सेव, नोट और ख़बरों के समूह, और उनका निचोड़", "यह दिखाने के लिए कि बिखरी चीज़ें मिलकर क्या कहती हैं", "जब तक आप उन्हें मिटा न दें"),
        Purpose.TASKS to Item("एक्शन टास्क", "आपके दिए काम, उनके चरण, सवाल, और ERA के बाहर किए गए हर काम का लॉग", "आपकी मंज़ूरी से रोज़मर्रा के काम करने के लिए", "टास्क जब तक आप मिटा न दें; बाहरी लॉग 1 साल"),
        Purpose.PAYMENTS to Item("भुगतान", "आपके मंज़ूर किए गए बिल भुगतान का प्राप्तकर्ता, राशि और नोट, और आपका UPI ऐप जो नतीजा बताता है। आपका PIN, CVV या OTP कभी नहीं", "भुगतान आपके अपने UPI ऐप को सौंपने के लिए", "टास्क के साथ"),
        Purpose.FEED to Item("समाचार फ़ीड", "समाचार साइटों की एक तय सूची से सार्वजनिक लेख, सबके लिए एक जैसी", "For You फ़ीड के लिए", "14 दिन"),
        Purpose.AUTOMATIONS to Item("ऑटोमेशन", "आपके अपने शब्दों में बनाए गए काम, वे कब चले, और ERA के सहायकों के कार्ड (सुबह की जानकारी, सारांश, आगे के कदम)", "बिना हर बार कहे, तय समय पर या कुछ नया आने पर काम करने के लिए", "काम जब तक आप न मिटाएँ; उनका इतिहास 1 वर्ष; सहायक कार्ड उनकी अवधि तक"),
        Purpose.ROUTINES to Item("दिनचर्या", "ERA के भीतर आप जो बार-बार करते हैं: हर हफ़्ते सहेजी जाने वाली चीज़ों के प्रकार, दोहराए गए काम, और कौन से सुझाव आप मानते या ठुकराते हैं", "दोहराव को पहचानकर उसे सँभालने का सुझाव देने के लिए। आपकी हाँ के बिना कुछ भी काम नहीं बनता", "सुझाव 7 दिन तक; कोई पैटर्न तब तक, जब तक 180 दिन उसके बिना न बीत जाएँ"),
    )
}
