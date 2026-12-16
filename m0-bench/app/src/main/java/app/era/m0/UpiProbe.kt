package app.era.m0

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import org.json.JSONObject

/**
 * M0c UPI handoff test (PLAN.md R6.8, SYSTEM-DESIGN.md §8 assumption 9).
 *
 * Starts a ₹1 `upi://pay` intent in the UPI app you pick and records what the app sends back
 * (SUCCESS / FAILURE / SUBMITTED / cancelled). You cancel in the UPI app before entering your PIN,
 * so no money moves. ERA never sees the PIN: the UPI app owns that screen.
 *
 * upi.jsonl records the UPI app's package, the result and the raw response string, never the payee
 * in full (only its first two characters and its bank handle).
 */
object UpiProbe {
    const val REQUEST = 7301
    private var pendingApp: String? = null

    fun upiApps(a: Activity): List<Pair<String, String>> {
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay"))
        return a.packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
            .map { it.activityInfo.packageName to it.loadLabel(a.packageManager).toString() }
            .distinctBy { it.first }
    }

    fun masked(vpa: String): String {
        val at = vpa.indexOf('@')
        if (at <= 0) return "??"
        return vpa.take(minOf(2, at)) + "…" + vpa.substring(at)
    }

    fun start(a: Activity, vpa: String, log: (String) -> Unit) {
        if (!Regex("^[A-Za-z0-9._-]{2,256}@[A-Za-z][A-Za-z0-9.-]{1,63}$").matches(vpa)) {
            log("Enter a payee UPI ID first (name@bank).")
            return
        }
        val apps = upiApps(a)
        Results.append(a, "upi.jsonl", JSONObject().put("ev", "apps").put("apps", apps.joinToString { it.first }))
        if (apps.isEmpty()) {
            log("No app on this phone handles upi:// links.")
            return
        }
        AlertDialog.Builder(a)
            .setTitle("Pay ₹1 with… (cancel before your PIN)")
            .setItems(apps.map { it.second }.toTypedArray()) { _, i ->
                val pkg = apps[i].first
                val uri = Uri.Builder().scheme("upi").authority("pay")
                    .appendQueryParameter("pa", vpa)
                    .appendQueryParameter("pn", "ERA M0 test")
                    .appendQueryParameter("am", "1.00")
                    .appendQueryParameter("cu", "INR")
                    .appendQueryParameter("tn", "ERA M0 test - cancel before PIN")
                    .appendQueryParameter("tr", "ERAM0" + System.currentTimeMillis())
                    .build()
                pendingApp = pkg
                try {
                    a.startActivityForResult(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg), REQUEST)
                    log("Opened ${apps[i].second}. Check that payee, ₹1.00 and the note are filled in, then CANCEL before the PIN.")
                } catch (e: Exception) {
                    Results.append(a, "upi.jsonl", JSONObject().put("app", pkg).put("payee", masked(vpa))
                        .put("status", "launch_failed").put("response", e.javaClass.simpleName))
                    log("Could not open $pkg: ${e.javaClass.simpleName}")
                }
            }
            .show()
    }

    /** Called from onActivityResult. UPI apps return e.g. "txnId=…&responseCode=…&Status=FAILURE&txnRef=…". */
    fun result(a: Activity, vpa: String, resultCode: Int, data: Intent?, log: (String) -> Unit) {
        val response = data?.getStringExtra("response") ?: data?.extras?.keySet()?.joinToString { k ->
            "$k=${data.extras?.get(k)}"
        }
        val status = response?.split('&')?.map { it.split('=', limit = 2) }
            ?.firstOrNull { it.size == 2 && it[0].equals("status", ignoreCase = true) }?.get(1)
            ?: if (resultCode == Activity.RESULT_CANCELED) "cancelled (no response)" else "no status (resultCode $resultCode)"
        Results.append(a, "upi.jsonl", JSONObject().put("app", pendingApp).put("payee", masked(vpa))
            .put("status", status).put("result_code", resultCode).put("response", response ?: JSONObject.NULL))
        log("UPI result from $pendingApp: $status\nraw: ${response ?: "none"}")
        pendingApp = null
    }
}
