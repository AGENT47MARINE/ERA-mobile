package app.era.android

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import app.era.brain.Pauses
import app.era.brain.SeenWriter
import app.era.consent.Purpose
import app.era.wallet.EraSql
import java.time.ZoneId

/** The cheap watching sources (M4A): each source's consent purpose, its pause, and the one writer they share. */
object Watch {
    val PURPOSE = linkedMapOf("media" to Purpose.MEDIA, "notification" to Purpose.NOTIFICATIONS, "usage" to Purpose.APP_USAGE,
        "ocr" to Purpose.SCREENSHOTS, "import" to Purpose.IMPORTS)

    /** Consent granted and not paused, checked on every write, so a pause or withdrawal takes effect at once. */
    fun allowed(app: EraApp, source: String, now: Long = System.currentTimeMillis()): Boolean =
        PURPOSE[source]?.let { app.consent.granted(it) } == true && !Pauses.paused(EraSql(app.db), source, now)

    fun writer(app: EraApp) = SeenWriter(EraSql(app.db), ZoneId.systemDefault()) { allowed(app, it) }

    fun notificationAccess(c: Context): Boolean =
        Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners").orEmpty()
            .split(':').mapNotNull { ComponentName.unflattenFromString(it) }.any { it.packageName == c.packageName }
}
