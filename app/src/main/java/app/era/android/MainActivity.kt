package app.era.android

import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    private var resumes by mutableIntStateOf(0)   // re-checks the lock screen after a trip to Settings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (era.setupDone) { ContextRefresh.schedule(this); NightShift.schedule(this); PhoneFiles.schedule(this); TaskEngine.kick(era); BrainEngine.schedule(this); AutomationEngine.schedule(this); MediaHousekeeping.schedule(this); UsageWork.schedule(this); Screenshots.schedule(this); Thread { MediaHousekeeping.now(era) }.start() }
        intent?.getStringExtra("task")?.let { Nav.openTask = it }
        VaultIntake.cleanUp(this)                 // a document copy left by a read that was cut short
        cacheDir.listFiles()?.filter { it.name.startsWith("mlkit_docscan") }?.forEach { it.deleteRecursively() }
        lifecycleScope.launch(Dispatchers.IO) {   // models pushed over USB since the last start
            if (era.setupDone) runCatching { era.takeInModels() }.onSuccess { r -> if (r.isNotEmpty()) era.lastInbox = r }
            era.meaning()      // opens the embedding table if it just arrived (R9.4)
            if (era.setupDone) { AutomationEngine.scanFolders(this@MainActivity); AutomationEngine.tick(this@MainActivity) }
        }
        setContent {
            EraTheme(this) {
                val dark = Era.colors.dark
                val view = LocalView.current
                LaunchedEffect(dark) { WindowCompat.getInsetsController(window, view).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } }
                EraSurface {
                    @Suppress("UNUSED_EXPRESSION") resumes
                    var setupDone by remember { mutableStateOf(era.setupDone) }
                    when {
                        !lockReady() -> LockRequired()
                        !setupDone -> Setup(onDone = { era.setupDone = true; setupDone = true })
                        else -> Home(onSecure = ::secure, startTab = when (intent?.getStringExtra("tab")) { "WALLET" -> Tab.WALLET; "TASKS" -> Tab.TASKS; else -> Tab.FOR_YOU })
                    }
                }
            }
        }
    }

    override fun onResume() { super.onResume(); resumes++ }

    /** Wallet and approval screens can't be screenshotted or shown in Recents (SYSTEM-DESIGN.md §5). */
    fun secure(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** ERA stores nothing until the phone has a secure lock screen and an enrolled strong biometric (PLAN.md §12). */
    private fun lockReady(): Boolean =
        getSystemService(KeyguardManager::class.java).isDeviceSecure &&
            (BuildConfig.DEBUG ||   // debug builds (emulator tests) accept the screen-lock PIN alone; the vault key allows it too
                BiometricManager.from(this).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS)

    @Composable
    private fun LockRequired() {
        Column(Modifier.safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Greeting()
            Text("Set up a screen lock and a fingerprint first", style = MaterialTheme.typography.headlineSmall)
            Text("ERA keeps everything encrypted on this phone, and your documents open only with your fingerprint " +
                "or face. Without a screen lock and an enrolled biometric it would have nothing to lock them with, so it stores nothing until both are set.")
            Button(onClick = { startActivity(Intent(Settings.ACTION_BIOMETRIC_ENROLL)) }) { Text("Open security settings") }
        }
    }
}
