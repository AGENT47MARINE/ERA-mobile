package app.era.m0

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Plain-View UI on purpose: M0 is throwaway, and this keeps the build small. */
class MainActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var out: TextView
    private lateinit var payee: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        fun button(label: String, action: () -> Unit) =
            col.addView(Button(this).apply { text = label; isAllCaps = false; setOnClickListener { action() } })

        button("1 · Device probe") {
            scope.launch {
                val o = withContext(Dispatchers.Default) { DeviceProbe.run(this@MainActivity) }
                Results.append(this@MainActivity, "device.jsonl", JSONObject(o.toString()))
                log(o.toString(2))
            }
        }
        button("2 · OCR bench (images in m0/ocr)") {
            scope.launch { OcrBench.run(this@MainActivity) { msg -> runOnUiThread { log(msg) } } }
        }
        button("3 · Open Accessibility settings (enable \"ERA M0 probe\")") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        col.addView(CheckBox(this).apply {
            text = "Record text samples (writes screen text to samples.jsonl — for adapter design only)"
            isChecked = Results.prefs(this@MainActivity).getBoolean("sample", false)
            setOnCheckedChangeListener { _, on -> Results.prefs(this@MainActivity).edit().putBoolean("sample", on).apply() }
        })
        button("4 · Overnight job test: 6 × 9-min slices (charging + idle)") {
            LongJobs.enqueueChain(this, slices = 6, constrained = true)
            log("Enqueued 6 constrained slices. Leave the phone charging overnight, screen off.")
        }
        button("5 · One 9-min slice now (no constraints)") {
            LongJobs.enqueueChain(this, slices = 1, constrained = false)
            log("Enqueued 1 unconstrained slice.")
        }
        button("Job status") { scope.launch { log(LongJobs.status(this@MainActivity)) } }

        // M0c: UPI handoff. The payee stays in this app's private settings, never in the result files
        payee = EditText(this).apply {
            hint = "Payee UPI ID for the ₹1 test (name@bank)"
            setSingleLine()
            setText(Results.prefs(this@MainActivity).getString("upi_payee", ""))
        }
        col.addView(payee)
        button("6 · UPI handoff test (₹1 — cancel before your PIN)") {
            val vpa = payee.text.toString().trim()
            Results.prefs(this).edit().putString("upi_payee", vpa).apply()
            UpiProbe.start(this, vpa) { log(it) }
        }

        // reel pipeline check 1: play a reel in Instagram, come back, tap, allow, switch to Instagram within 2 s
        button("7 · Sound capture probe (Instagram, 10 s; never the microphone)") {
            SoundProbe.onResult = { msg -> runOnUiThread { log("sound: $msg") } }
            SoundProbe.ask(this)
        }

        out = TextView(this).apply {
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            textSize = 11f
        }
        col.addView(out)
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(col) })

        log("Results: ${Results.dir(this)}")
        log("Accessibility probe enabled: ${DeviceProbe.a11yEnabled(this)}")
    }

    @Deprecated("Activity result API is not used in this throwaway app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SoundProbe.REQUEST) { SoundProbe.result(this, resultCode, data); return }
        if (requestCode == UpiProbe.REQUEST) {
            UpiProbe.result(this, payee.text.toString().trim(), resultCode, data) { log(it) }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun log(msg: String) {
        out.append(msg + "\n")
    }
}
