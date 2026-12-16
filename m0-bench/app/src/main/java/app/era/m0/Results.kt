package app.era.m0

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Append-only JSON-lines result files under
 * /sdcard/Android/data/app.era.m0/files/m0/ (pull with scripts/m0/pull-results.ps1).
 */
object Results {
    private val lock = Any()

    fun dir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null), "m0").apply { mkdirs() }

    fun append(ctx: Context, file: String, obj: JSONObject) {
        obj.put("ts", System.currentTimeMillis())
        synchronized(lock) { File(dir(ctx), file).appendText(obj.toString() + "\n") }
    }

    fun prefs(ctx: Context) = ctx.getSharedPreferences("m0", Context.MODE_PRIVATE)
}
