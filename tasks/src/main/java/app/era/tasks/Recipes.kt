package app.era.tasks

/**
 * Task recipes (PLAN.md R6.6): fixed step graphs for common jobs. The text model only picks one and fills its blanks;
 * code checks every blank. A goal no recipe fits becomes a checklist plus a reminder.
 *
 * Templates use {blank} for a filled blank and {goal} for the goal. Time expressions (remind/schedule args):
 * `<base>[+|-Nd]@HH:MM`, where base is a date blank, `now`, or `next:<days blank>`; `@{time}` takes a time blank.
 */
data class Blank(
    val key: String, val type: String, val ask: String,
    val required: Boolean = true, val critical: Boolean = false,
    val options: List<String> = emptyList(), val default: String? = null,
    /** Only needed when another blank has this value (the biller's UPI ID only when paying by UPI ID). */
    val askIf: Pair<String, String>? = null,
    /** May appear in a search the person can see before it is sent: never a number, amount, date or contact. */
    val public: Boolean = false,
    /** Set by a step, never asked. */
    val internal: Boolean = false,
)

data class StepT(
    val id: String, val kind: String, val title: String, val tool: String,
    /** Waits for these steps to be over (done, skipped or failed). */
    val after: List<String> = emptyList(),
    /** Only makes sense if these steps were done: skipped with them. */
    val follows: List<String> = emptyList(),
    val needs: List<String> = emptyList(),
    val args: Map<String, String> = emptyMap(),
)

data class Recipe(
    val id: String, val name: String, val about: String,
    /** Words and phrases in a goal that point to this recipe, with their weight (1 unless written "word:3"). */
    val words: List<String>,
    val blanks: List<Blank>, val steps: List<StepT>,
    val cardTypes: Set<String> = emptySet(), val fromTree: Boolean = false,
) {
    fun blank(key: String) = blanks.firstOrNull { it.key == key }
}

object Recipes {
    /** Step kinds and the effect each has on the world (laptop KINDS, without `watch`). */
    val EFFECT = mapOf("research" to "none", "decide" to "none", "check" to "none", "write" to "reversible",
        "remind" to "reversible", "schedule" to "reversible", "operate" to "commit", "message" to "commit", "pay" to "pay")

    const val UPI_ID = "With a UPI ID I'll give"
    const val IN_APP = "In my UPI app's bill payments, myself"
    val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    val PAY_BILL = Recipe("pay_bill", "Pay a bill", "pay an electricity, water, gas, phone, broadband or other bill before it is due",
        listOf("bill:3", "pay:2", "electricity:2", "water bill", "gas bill", "broadband", "wifi", "internet bill", "phone bill", "mobile bill",
            "postpaid", "recharge:2", "dth", "due", "maintenance", "emi:2", "बिल:3", "बिजली:2"),
        listOf(
            Blank("biller", "text", "Who is the bill from?", public = true),
            Blank("amount", "amount", "How much is the bill, in rupees?", critical = true),
            Blank("due", "date", "When is it due?", required = false),
            Blank("how", "choice", "How will you pay it?", options = listOf(UPI_ID, IN_APP), default = IN_APP),
            Blank("payee", "vpa", "What is the biller's UPI ID (it looks like name@bank)?", critical = true, askIf = "how" to UPI_ID),
        ),
        listOf(
            StepT("read", "check", "Read the bill", "check.card"),
            StepT("remind", "remind", "Remind you two days before it's due", "remind", after = listOf("read"), needs = listOf("due", "biller", "amount"),
                args = mapOf("at" to "due-2d@09:00", "text" to "Your {biller} bill of ₹{amount} is due {due}.", "unless" to "pay")),
            StepT("pay", "pay", "Pay ₹{amount} to {biller}", "upi", after = listOf("read"), needs = listOf("amount", "how", "payee", "biller")),
            StepT("paid", "check", "Mark the bill paid", "check.paid", follows = listOf("pay")),
        ), cardTypes = setOf("subscription", "loan"))

    val RENEW_POLICY = Recipe("renew_policy", "Renew a policy", "renew an insurance policy before it lapses",
        listOf("renew:2", "renewal:2", "insurance:3", "policy:2", "premium:2", "lapse", "mediclaim:2", "term plan:2", "car insurance:2", "bike insurance:2"),
        listOf(
            Blank("insurer", "text", "Which company is the policy with?", public = true),
            Blank("expiry", "date", "When does it lapse?", required = false),
            Blank("site", "url", "The insurer's website, if you know it", required = false),
        ),
        listOf(
            StepT("read", "check", "Read the policy card", "check.card"),
            StepT("remind", "remind", "Remind you 15 days before it lapses", "remind", after = listOf("read"), needs = listOf("expiry", "insurer"),
                args = mapOf("at" to "expiry-15d@09:00", "text" to "Your {insurer} policy lapses {expiry}.", "unless" to "open")),
            StepT("open", "operate", "Open {insurer}'s renewal page", "browser", after = listOf("read"), needs = listOf("insurer", "site"),
                args = mapOf("url" to "{site}", "search" to "{insurer} policy renewal")),
            StepT("arrived", "remind", "Remind you to check the renewed policy arrived", "remind", follows = listOf("open"), needs = listOf("insurer"),
                args = mapOf("at" to "now+5d@19:00", "text" to "Did the renewed {insurer} policy arrive?")),
        ), cardTypes = setOf("insurance_policy", "health_insurance", "vehicle"))

    val RENEW_DOCUMENT = Recipe("renew_document", "Renew a document", "renew or update a passport, driving licence, Aadhaar, PAN, voter ID or visa",
        listOf("passport:3", "driving licence:3", "driving license:3", "licence:2", "license:2", "aadhaar:2", "pan card:2", "voter id:2",
            "visa:2", "renew:2", "renewal:2", "reissue", "update my"),
        listOf(
            Blank("doc", "text", "Which document?", public = true),
            Blank("expiry", "date", "When does it expire?", required = false),
            Blank("appointment", "date", "When is your appointment, if you have one?", required = false),
        ),
        listOf(
            StepT("read", "check", "Read the card in your Wallet", "check.card"),
            StepT("papers", "write", "List the papers to take", "write.doc", after = listOf("read"), needs = listOf("doc"), args = mapOf("kind" to "papers")),
            StepT("remind", "remind", "Remind you two months before it expires", "remind", after = listOf("read"), needs = listOf("expiry", "doc"),
                args = mapOf("at" to "expiry-60d@09:00", "text" to "Your {doc} expires {expiry}. Time to renew it.", "unless" to "open")),
            StepT("open", "operate", "Open the official site", "browser", after = listOf("papers"), needs = listOf("doc"),
                args = mapOf("official" to "{doc}", "search" to "{doc} renewal official site")),
            StepT("appt", "schedule", "Add your appointment to the calendar", "calendar", needs = listOf("appointment", "doc"),
                args = mapOf("title" to "{doc} appointment", "start" to "appointment@09:00", "minutes" to "120")),
        ), cardTypes = setOf("passport", "driving_licence", "visa", "aadhaar", "pan", "voter_id"))

    val BOOK_APPOINTMENT = Recipe("book_appointment", "Book an appointment", "book a doctor, dentist, salon, service or other appointment",
        listOf("appointment:3", "doctor:2", "dentist:2", "clinic:2", "checkup:2", "check-up:2", "consult", "salon:2", "haircut:2",
            "service centre", "physio", "slot", "book a"),
        listOf(
            Blank("who", "text", "Who is the appointment with?", public = true),
            Blank("date", "date", "Which day?", critical = true),
            Blank("time", "time", "What time?", default = "10:00"),
            Blank("how", "choice", "How do you book with them?", options = listOf("Call", "WhatsApp", "Website"), default = "Call"),
            Blank("phone", "phone", "Their phone number?", critical = true, askIf = "how" to "Call"),
            Blank("wa", "phone", "Their WhatsApp number?", critical = true, askIf = "how" to "WhatsApp"),
            Blank("site", "url", "Their booking website?", critical = true, askIf = "how" to "Website"),
        ),
        listOf(
            StepT("ask", "message", "Ask {who} for a slot", "contact", needs = listOf("who", "how", "phone", "wa", "site", "date", "time")),
            StepT("cal", "schedule", "Add {who} to your calendar", "calendar", needs = listOf("who", "date", "time"),
                args = mapOf("title" to "{who}", "start" to "date@{time}", "minutes" to "60")),
            StepT("remind", "remind", "Remind you the evening before", "remind", needs = listOf("who", "date", "time"),
                args = mapOf("at" to "date-1d@19:00", "text" to "{who} tomorrow at {time}.")),
        ))

    val PLAN_OUTING = Recipe("plan_outing", "Plan a trip or outing", "plan a trip, holiday or day out, often from a tree of saves",
        listOf("trip:3", "travel:2", "outing:3", "weekend:2", "vacation:3", "holiday:2", "visit:2", "getaway:2", "tour:2", "itinerary:3",
            "beach", "trek:2", "goa"),
        listOf(
            Blank("place", "text", "Where to?", public = true),
            Blank("from", "date", "Which day do you leave?", critical = true),
            Blank("to", "date", "Which day do you come back?", required = false),
            Blank("people", "number", "How many people are going?", default = "1"),
            Blank("budget", "amount", "Budget in all, if you have one", required = false),
        ),
        listOf(
            StepT("plan", "write", "Write the plan", "write.doc", needs = listOf("place", "from", "to", "people", "budget"), args = mapOf("kind" to "plan")),
            StepT("cal", "schedule", "Add the trip to your calendar", "calendar", after = listOf("plan"), needs = listOf("place", "from", "to"),
                args = mapOf("title" to "Trip to {place}", "start" to "from", "end" to "to", "allday" to "1")),
            StepT("book", "remind", "Remind you to book travel", "remind", needs = listOf("place", "from"),
                args = mapOf("at" to "from-21d@19:00", "text" to "Book travel for {place} ({from}).")),
            StepT("pack", "remind", "Remind you to pack", "remind", needs = listOf("place", "from"),
                args = mapOf("at" to "from-1d@19:00", "text" to "Pack for {place}: you leave tomorrow.")),
        ), fromTree = true)

    val COMPARE_BUY = Recipe("compare_buy", "Compare and buy", "compare things you saved and buy one",
        listOf("buy:3", "purchase:3", "compare:3", "which one", "best:2", "order:2", "shop", "get a new:2", "upgrade", "deal"),
        listOf(
            Blank("thing", "text", "What are you buying?", public = true),
            Blank("budget", "amount", "Most you want to spend", required = false),
            Blank("pick_url", "url", "", required = false, internal = true),
        ),
        listOf(
            StepT("compare", "write", "Compare what you've saved", "write.doc", needs = listOf("thing", "budget"), args = mapOf("kind" to "comparison")),
            StepT("pick", "decide", "Pick one", "decide", after = listOf("compare")),
            StepT("open", "operate", "Open the store page for your pick", "browser", follows = listOf("pick"), needs = listOf("thing"),
                args = mapOf("url" to "{pick_url}", "search" to "{thing}")),
            StepT("arrived", "remind", "Remind you to check it arrived", "remind", follows = listOf("open"), needs = listOf("thing"),
                args = mapOf("at" to "now+5d@19:00", "text" to "Has the {thing} arrived?")),
        ), fromTree = true)

    val RESEARCH = Recipe("research", "Find something out", "look into a question and come back to it",
        listOf("find out:3", "look into:3", "research:3", "learn about:3", "read up:3", "figure out:2", "understand:2", "explore",
            "how do i:2", "what is:2"),
        listOf(Blank("topic", "text", "What do you want to find out?", public = true)),
        listOf(
            StepT("notes", "write", "Write what you know and what's still open", "write.doc", needs = listOf("topic"), args = mapOf("kind" to "open")),
            StepT("look", "research", "Search for {topic}", "search", after = listOf("notes"), needs = listOf("topic"), args = mapOf("q" to "{topic}")),
            StepT("back", "remind", "Remind you to come back to it", "remind", needs = listOf("topic"),
                args = mapOf("at" to "now+3d@19:00", "text" to "Come back to {topic}.")),
        ), fromTree = true)

    val ROUTINE = Recipe("routine", "Set up a routine", "make something a regular habit with a repeating calendar entry",
        listOf("every day:3", "daily:3", "weekly:3", "every morning:3", "every evening:3", "routine:3", "habit:3", "gym:2", "practice:2",
            "workout:2", "walk", "meditate:2", "every:2", "each morning:2"),
        listOf(
            Blank("what", "text", "What is the routine?", public = true),
            Blank("days", "multi", "Which days?", options = DAYS, default = "Mon,Tue,Wed,Thu,Fri"),
            Blank("time", "time", "What time?", default = "07:00"),
        ),
        listOf(
            StepT("cal", "schedule", "Add it to your calendar, repeating", "calendar", needs = listOf("what", "days", "time"),
                args = mapOf("title" to "{what}", "start" to "next:days@{time}", "minutes" to "30", "repeat" to "{days}")),
            StepT("first", "remind", "Remind you the first time", "remind", needs = listOf("what", "days", "time"),
                args = mapOf("at" to "next:days@{time}", "text" to "Time for: {what}.")),
        ))

    val PREPARE_APPLICATION = Recipe("prepare_application", "Prepare an application", "gather the papers for an application",
        listOf("apply:3", "application:3", "documents for:3", "papers for:3", "kyc:3", "admission:2", "loan:2", "form for:2", "submit"),
        listOf(
            Blank("for", "text", "What is the application for?", public = true),
            Blank("deadline", "date", "Is there a deadline?", required = false),
        ),
        listOf(
            StepT("papers", "write", "List the papers you'll need", "write.doc", needs = listOf("for", "deadline"), args = mapOf("kind" to "papers")),
            StepT("remind", "remind", "Remind you a week before the deadline", "remind", needs = listOf("for", "deadline"),
                args = mapOf("at" to "deadline-7d@09:00", "text" to "{for}: the deadline is {deadline}.")),
        ))

    val SEND_MESSAGE = Recipe("send_message", "Send a message", "write a message for you to send on WhatsApp, SMS or e-mail",
        listOf("tell:3", "message:3", "wish:3", "text:2", "email:2", "e-mail:2", "whatsapp:2", "inform:2", "let know:2", "write to:3",
            "congratulate:3", "thank:2", "ask"),
        listOf(
            Blank("to", "text", "Who is it to?"),
            Blank("about", "text", "What should it say?"),
            Blank("app", "choice", "Send it with?", options = listOf("WhatsApp", "SMS", "Email"), default = "WhatsApp"),
            Blank("when", "date", "When should it go?", required = false),
        ),
        listOf(
            StepT("draft", "write", "Write the message", "write.doc", needs = listOf("to", "about"), args = mapOf("kind" to "message")),
            StepT("send", "message", "Open the draft for you to send", "draft", after = listOf("draft"), needs = listOf("app", "to")),
            StepT("remind", "remind", "Remind you to send it", "remind", needs = listOf("when", "to"),
                args = mapOf("at" to "when@09:00", "text" to "Send your message to {to}.", "unless" to "send")),
        ))

    val CANCEL_SUBSCRIPTION = Recipe("cancel_subscription", "Cancel a subscription", "cancel a subscription or membership before it renews",
        listOf("cancel:3", "unsubscribe:3", "stop my:2", "end my:2", "membership:2", "auto-renew:2", "autopay:2", "opt out:2", "deactivate:2"),
        listOf(
            Blank("service", "text", "Which subscription?", public = true),
            Blank("site", "url", "Its website, if you know it", required = false),
            Blank("before", "date", "When does it renew?", required = false),
        ),
        listOf(
            StepT("read", "check", "Read the card in your Wallet", "check.card"),
            StepT("remind", "remind", "Remind you three days before it renews", "remind", after = listOf("read"), needs = listOf("before", "service"),
                args = mapOf("at" to "before-3d@09:00", "text" to "Cancel {service} before it renews {before}.", "unless" to "open")),
            StepT("open", "operate", "Open {service}'s page to cancel", "browser", after = listOf("read"), needs = listOf("service", "site"),
                args = mapOf("url" to "{site}", "search" to "{service} cancel subscription")),
            StepT("verify", "remind", "Remind you to check you weren't charged", "remind", follows = listOf("open"), needs = listOf("service"),
                args = mapOf("at" to "now+7d@19:00", "text" to "Check {service} didn't charge you again.")),
        ), cardTypes = setOf("subscription"))

    val PAY_PERSON = Recipe("pay_person", "Pay someone", "send money to a person through your UPI app",
        listOf("pay:2", "send money:3", "transfer:2", "repay:3", "give back:2", "split:2", "owe:2", "upi:2", "₹:1", "rs:1"),
        listOf(
            Blank("to", "text", "Who are you paying?"),
            Blank("payee", "vpa", "Their UPI ID (it looks like name@bank)?", critical = true),
            Blank("amount", "amount", "How much, in rupees?", critical = true),
            Blank("note", "text", "A note for them, if any", required = false),
        ),
        listOf(StepT("pay", "pay", "Pay ₹{amount} to {to}", "upi", needs = listOf("to", "payee", "amount", "note"))))

    val ATTEND_EVENT = Recipe("attend_event", "Go to an event", "put an event in your calendar with a reminder and the way there",
        listOf("wedding:3", "concert:3", "meetup:3", "party:2", "function:2", "event:2", "interview:3", "exam:3", "ceremony:3", "show",
            "match", "conference:3", "reunion:3"),
        listOf(
            Blank("what", "text", "What is the event?", public = true),
            Blank("date", "date", "Which day?", critical = true),
            Blank("time", "time", "What time does it start?", required = false),
            Blank("place", "text", "Where is it?", required = false, public = true),
        ),
        listOf(
            StepT("cal", "schedule", "Add {what} to your calendar", "calendar", needs = listOf("what", "date", "time", "place"),
                args = mapOf("title" to "{what}", "start" to "date@{time}", "minutes" to "120", "where" to "{place}")),
            StepT("remind", "remind", "Remind you the evening before", "remind", needs = listOf("what", "date"),
                args = mapOf("at" to "date-1d@19:00", "text" to "{what} tomorrow.")),
            StepT("map", "research", "Find {place} on the map", "maps", needs = listOf("place"), args = mapOf("q" to "{place}")),
        ))

    val RETURN_ORDER = Recipe("return_order", "Return or get a refund", "return an order, ask for a refund or complain about it",
        listOf("return:3", "refund:3", "exchange:2", "replace:2", "replacement:2", "complaint:3", "damaged:2", "broken:2", "wrong item:3",
            "defective:3", "not delivered:3"),
        listOf(
            Blank("what", "text", "What are you returning?", public = true),
            Blank("seller", "text", "Who sold it?", public = true),
            Blank("site", "url", "Their website, if you know it", required = false),
            Blank("by", "date", "Last day to return it?", required = false),
        ),
        listOf(
            StepT("note", "write", "Write what to tell them", "write.doc", needs = listOf("what", "seller"), args = mapOf("kind" to "complaint")),
            StepT("open", "operate", "Open {seller}'s return page", "browser", after = listOf("note"), needs = listOf("seller", "site"),
                args = mapOf("url" to "{site}", "search" to "{seller} return request")),
            StepT("remind", "remind", "Remind you two days before the last day", "remind", needs = listOf("by", "what"),
                args = mapOf("at" to "by-2d@09:00", "text" to "Last day to return the {what} is {by}.", "unless" to "open")),
            StepT("refund", "remind", "Remind you to check the refund came", "remind", follows = listOf("open"), needs = listOf("what"),
                args = mapOf("at" to "now+7d@19:00", "text" to "Did the refund for the {what} come?")),
        ))

    val CHECKLIST = Recipe("checklist", "Checklist", "anything else: a checklist and a reminder", emptyList(), emptyList(),
        listOf(
            StepT("list", "write", "Write a checklist", "write.doc", args = mapOf("kind" to "checklist")),
            StepT("look", "remind", "Remind you to look at it tomorrow", "remind", args = mapOf("at" to "now+1d@09:00", "text" to "Your checklist: {goal}")),
        ))

    val ALL = listOf(PAY_BILL, RENEW_POLICY, RENEW_DOCUMENT, BOOK_APPOINTMENT, PLAN_OUTING, COMPARE_BUY, RESEARCH, ROUTINE,
        PREPARE_APPLICATION, SEND_MESSAGE, CANCEL_SUBSCRIPTION, PAY_PERSON, ATTEND_EVENT, RETURN_ORDER, CHECKLIST)

    fun byId(id: String?) = ALL.firstOrNull { it.id == id }

    const val MAX_STEPS = 20
    const val MAX_QUESTIONS = 8
}
