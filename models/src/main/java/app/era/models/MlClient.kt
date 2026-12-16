package app.era.models

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout

/** Main-process side of the binder. Binds on first use; a dead :ml process is rebound on the next call. */
class MlClient(private val context: Context) {
    @Volatile private var service: IMlService? = null
    private var pending: CompletableDeferred<IMlService>? = null

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            IMlService.Stub.asInterface(binder).also { service = it; pending?.complete(it) }
        }
        override fun onServiceDisconnected(name: ComponentName) { service = null }
        override fun onBindingDied(name: ComponentName) { service = null; runCatching { context.unbindService(this) } }
    }

    suspend fun get(): IMlService {
        service?.takeIf { it.asBinder().isBinderAlive }?.let { return it }
        val d = CompletableDeferred<IMlService>().also { pending = it }
        check(context.bindService(Intent(context, MlService::class.java), conn, Context.BIND_AUTO_CREATE)) { "Could not bind the ML process" }
        return withTimeout(10_000) { d.await() }
    }
}
