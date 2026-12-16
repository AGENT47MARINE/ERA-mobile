package app.era.android

import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * A long-press on the scan bubble (reel pipeline design §5.1): shows Android's "Start recording or casting?" prompt, which an
 * accessibility service cannot show itself. Only after Allow does the scan start, with sound; on Cancel nothing starts.
 */
class SoundGrantActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val pkg = intent.getStringExtra(EXTRA_PKG)
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null && pkg != null) {
            SoundCaptureService.start(this, r.resultCode, data, pkg)
            ScanService.instance?.startWithSound(pkg)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) ask.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }

    companion object { const val EXTRA_PKG = "pkg" }
}
