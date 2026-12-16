package app.era.android

import app.era.brain.Pauses
import app.era.brain.StepDown
import app.era.store.EraDb
import app.era.wallet.EraSql
import java.io.File

/** ERA measures itself (R9.11): storage once a day, and the step-down when load stays over its limit two days running. */
object Load {
    private const val NOTE = "watch.stepdown"
    private const val LAST_DAY = "watch.stepdown.day"
    private const val STEPPED = "watch.stepdown.rungs"
    private val LABEL = mapOf("ocr" to "the screenshots folder", "notification" to "notification topics", "media" to "music and media", "usage" to "app usage")

    fun dbBytes(app: EraApp): Long = listOf("", "-wal", "-shm").sumOf { app.getDatabasePath(EraDb.NAME + it).length() }
    fun modelBytes(app: EraApp): Long = File(app.filesDir, "models").listFiles()?.sumOf { it.length() } ?: 0L

    fun daily(app: EraApp, now: Long = System.currentTimeMillis()) {
        val sql = EraSql(app.db)
        val day = now / 86_400_000L
        sql.exec("INSERT OR REPLACE INTO health(day, key, value) VALUES (?, 'db.bytes', ?)", day, dbBytes(app).toDouble())
        sql.exec("INSERT OR REPLACE INTO health(day, key, value) VALUES (?, 'models.bytes', ?)", day, modelBytes(app).toDouble())
        fun v(d: Long, k: String) = (sql.one("SELECT value FROM health WHERE day = ? AND key = ?", d, k)?.get("value") as Number?)?.toDouble() ?: 0.0
        val days = listOf(day - 2, day - 1).map { StepDown.Load(v(it, "cpu.seconds"), v(it, "wake.count")) }
        fun state(name: String) = sql.one("SELECT metrics FROM model_state WHERE name = ?", name)?.get("metrics") as String?
        val stepped = state(STEPPED)?.split(',')?.filter { it.isNotBlank() }?.toSet().orEmpty()
        val rung = StepDown.decide(days, StepDown.LADDER.filter { Watch.allowed(app, it, now) }, stepped, state(LAST_DAY)?.toLongOrNull(), day) ?: return
        Pauses.pause(sql, rung, null)
        sql.exec("INSERT OR REPLACE INTO model_state(name, version, metrics) VALUES (?, 1, ?)", NOTE, rung)
        sql.exec("INSERT OR REPLACE INTO model_state(name, version, metrics) VALUES (?, 1, ?)", LAST_DAY, day.toString())
        sql.exec("INSERT OR REPLACE INTO model_state(name, version, metrics) VALUES (?, 1, ?)", STEPPED, (stepped + rung).joinToString(","))
        app.db.count("stepdown")
    }

    /** The step-down notice while that source is still paused. */
    fun stepDownNote(app: EraApp): String? {
        val sql = EraSql(app.db)
        val rung = sql.one("SELECT metrics FROM model_state WHERE name = ?", NOTE)?.get("metrics") as String? ?: return null
        if (Pauses.until(sql, rung, System.currentTimeMillis()) == null) { sql.exec("DELETE FROM model_state WHERE name = ?", NOTE); return null }
        return "ERA paused ${LABEL[rung] ?: rung} to save battery: it used more than its share two days running. Turn it back on below."
    }
}
