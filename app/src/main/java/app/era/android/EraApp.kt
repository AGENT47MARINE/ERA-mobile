package app.era.android

import android.app.Application
import android.content.Context
import app.era.consent.Consent
import app.era.models.MlClient
import app.era.models.ModelInbox
import app.era.trees.CachedVectors
import app.era.trees.EmbeddingTable
import app.era.trees.VectorSource
import app.era.store.EraDb
import app.era.store.Keys
import app.era.wallet.BackupKeys
import app.era.wallet.ContextLines
import app.era.wallet.EraSql
import app.era.wallet.Vault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** App-wide objects, created lazily so the :ml process (same Application class) never opens the database. */
class EraApp : Application() {
    val db: EraDb by lazy { EraDb.get(this) }
    val keys: Keys by lazy { Keys(this) }
    val consent: Consent by lazy { Consent(db) }
    val ml: MlClient by lazy { MlClient(this) }
    /** Sealed frames and sound of tapped reels, read in the night shift (reel pipeline design §5). */
    val media: app.era.wallet.MediaQueue by lazy { app.era.wallet.MediaQueue(EraSql(db), java.io.File(noBackupFilesDir, "media"), keys::mediaWrapKey) }
    val backupKeys: BackupKeys by lazy { BackupKeys(EraSql(db)) }
    val vault: Vault by lazy { Vault(EraSql(db), keys::vaultPublicKey, keys::vaultIndex, backupSeal = backupKeys::seal) }
    /** The backup private key, only while a restore is re-sealing the vault; never stored. */
    @Volatile var restorePrivateKey: java.security.PrivateKey? = null
    val context: ContextLines by lazy { ContextLines(EraSql(db)) }
    val trees: app.era.trees.Trees by lazy { app.era.trees.Trees(EraSql(db)).also { it.vectors = meaning(); treesMade = true } }
    @Volatile private var treesMade = false
    @Volatile private var table: VectorSource? = null

    /**
     * The pinned embedding table (PLAN R9.4) once it has been pushed over USB and checked by [ModelInbox]; null
     * until then, and Ask, tastes and trees use word vectors. Opened once (memory-mapped, about 28 MB).
     */
    fun meaning(): VectorSource? {
        table?.let { return it }
        if (pinned.none { it.file == EmbeddingTable.FILE }) return null
        val f = File(filesDir, "models/${EmbeddingTable.FILE}")
        if (!f.isFile) return null
        return synchronized(this) {
            table ?: runCatching { CachedVectors(EmbeddingTable.open(f)) }.getOrNull()?.also { t ->
                table = t
                if (treesMade) trees.vectors = t
            }
        }
    }
    /** Work that should finish even if the screen that started it closes (reading a shared document). */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val pinned: List<ModelInbox.Pinned> by lazy { ModelInbox.parseLock(assets.open("models.lock.json").bufferedReader().readText()) }

    /** Models pushed over USB since the last start. Runs off the main thread. */
    fun takeInModels(): List<ModelInbox.Result> = ModelInbox.process(getExternalFilesDir("models"), filesDir, pinned)

    @Volatile var lastInbox: List<ModelInbox.Result> = emptyList()

    val prefs get() = getSharedPreferences("era", Context.MODE_PRIVATE)   // non-secret switches only
    var setupDone: Boolean
        get() = prefs.getBoolean("setup_done", false)
        set(v) = prefs.edit().putBoolean("setup_done", v).apply()
}

val Context.era: EraApp get() = applicationContext as EraApp
