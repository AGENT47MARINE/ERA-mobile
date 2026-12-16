package app.era.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Opening another app for a step that is the person's (PLAN.md R6.7): calendar insert, drafts, dial, maps, ERA's browser.
 * Only Android intents: ERA never drives another app. Each returns what was opened, for the outside log, or null.
 */
object TaskActions {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun start(ctx: Context, i: Intent, title: String): Boolean = try {
        ctx.startActivity(i); true
    } catch (e: ActivityNotFoundException) {
        runCatching { ctx.startActivity(Intent.createChooser(i, title)); true }.getOrDefault(false)
    }

    data class Opened(val kind: String, val target: String, val action: String, val what: String)

    fun open(ctx: Context, task: String, step: String, a: JSONObject): Opened? = when (a.optString("type")) {
        "calendar" -> {
            val i = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, a.optString("title"))
            if (a.optBoolean("allDay")) {
                val from = LocalDate.parse(a.getString("startDate")); val to = LocalDate.parse(a.optString("endDate", a.getString("startDate")))
                i.putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, from.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            } else i.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, a.getLong("begin")).putExtra(CalendarContract.EXTRA_EVENT_END_TIME, a.getLong("end"))
            a.optString("rrule").takeIf { it.isNotBlank() }?.let { i.putExtra(CalendarContract.Events.RRULE, it) }
            a.optString("where").takeIf { it.isNotBlank() }?.let { i.putExtra(CalendarContract.Events.EVENT_LOCATION, it) }
            if (start(ctx, i, "Add to calendar")) Opened("calendar", "Calendar", "calendar", "“${a.optString("title")}”") else null
        }
        "draft" -> {
            val text = a.optString("text"); val phone = a.optString("phone").filter { it.isDigit() }
            val ok = when (a.optString("app")) {
                "SMS" -> start(ctx, Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$phone")).putExtra("sms_body", text), "Send with")
                "Email" -> start(ctx, Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).putExtra(Intent.EXTRA_SUBJECT, a.optString("subject"))
                    .putExtra(Intent.EXTRA_TEXT, text), "Send with")
                else -> if (phone.isNotEmpty()) start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("whatsapp://send?phone=$phone&text=${enc(text)}")), "Send with")
                    else start(ctx, Intent(Intent.ACTION_SEND).setType("text/plain").setPackage("com.whatsapp").putExtra(Intent.EXTRA_TEXT, text), "Send with")
                        || start(ctx, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Send with")
            }
            if (ok) Opened("draft", a.optString("app", "WhatsApp"), "drafted", text.take(80)) else null
        }
        "dial" -> if (start(ctx, Intent(Intent.ACTION_DIAL, Uri.parse("tel:${a.optString("phone")}")), "Call with"))
            Opened("app", "Phone", "app", "the dialler, ready to call") else null
        "maps" -> if (start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${enc(a.optString("q"))}")), "Open with"))
            Opened("app", "Maps", "app", a.optString("q")) else null
        "browser" -> {
            ctx.startActivity(Intent(ctx, TaskBrowserActivity::class.java).putExtra("task", task).putExtra("step", step).putExtra("action", a.toString())
                .apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            null   // the browser writes its own entries, host by host
        }
        else -> null
    }

    /** The upi://pay handoff (R6.8). Android lists the UPI apps; the person picks one and enters their PIN there. */
    fun upiIntent(a: JSONObject): Intent {
        val uri = Uri.Builder().scheme("upi").authority("pay")
            .appendQueryParameter("pa", a.getString("pa")).appendQueryParameter("pn", a.optString("pn"))
            .appendQueryParameter("am", a.getString("am")).appendQueryParameter("tn", a.optString("tn"))
            .appendQueryParameter("tr", a.optString("tr")).appendQueryParameter("cu", "INR").build()
        return Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "Pay with")
    }

    /**
     * What the UPI app said: "success", "failure", or "unknown" (no answer, or an answer that doesn't say). Backing out
     * without an answer is "unknown" too: ERA then asks whether it went through, and never pays again by itself.
     */
    fun upiResult(resultCode: Int, data: Intent?): Pair<String, String?> {
        val raw = data?.getStringExtra("response") ?: data?.extras?.keySet()?.joinToString("&") { k -> "$k=${data.extras?.get(k)}" }
        val m = raw?.split('&')?.mapNotNull { kv -> kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim().lowercase() to it[1].trim() } }?.toMap().orEmpty()
        val status = m["status"]?.uppercase()
        val ref = m["approvalrefno"] ?: m["txnref"] ?: m["txnid"]
        return when {
            status == "SUCCESS" -> "success" to ref
            status == "FAILURE" || status == "FAILED" -> "failure" to ref
            else -> "unknown" to ref
        }
    }
}
