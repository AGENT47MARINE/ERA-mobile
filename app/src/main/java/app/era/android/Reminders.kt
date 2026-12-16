package app.era.android

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.era.wallet.CardView
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * "Remind me" on a card: one notification 30 days before its expiry or due date (never earlier than now), at 9 am.
 * WorkManager keeps it across restarts. Only the card id is stored with the work (WorkManager's own database is not
 * encrypted); the words are built from the encrypted card when it fires, and never include the number.
 */
object Reminders {
    private const val CHANNEL = "reminders"
    private const val TAG = "wallet-reminder"

    /** Withdrawing the vault: no reminder about a deleted card may fire. */
    fun cancelAll(context: Context) { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }
    private fun name(cardId: Long) = "remind-card-$cardId"

    /** When the reminder fires for this date: 30 days before, at 9 am, or in a minute if that has passed. */
    fun whenFor(date: LocalDate, now: java.time.ZonedDateTime): java.time.ZonedDateTime {
        val at = date.minusDays(30).atTime(LocalTime.of(9, 0)).atZone(now.zone)
        return if (at.isAfter(now)) at else now.plusMinutes(1)
    }

    fun set(context: Context, card: CardView): LocalDate? {
        val (_, date) = card.keyDate() ?: return null
        val now = java.time.ZonedDateTime.now(ZoneId.systemDefault())
        val at = whenFor(date, now)
        val req = OneTimeWorkRequestBuilder<ReminderWorker>()
            .setInitialDelay(java.time.Duration.between(now, at).toMillis(), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf("card" to card.id))
            .addTag(TAG)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(name(card.id), ExistingWorkPolicy.REPLACE, req)
        return at.toLocalDate()
    }

    fun cancel(context: Context, cardId: Long) { WorkManager.getInstance(context).cancelUniqueWork(name(cardId)) }

    /** Whether a reminder is waiting for this card. Call off the main thread. */
    fun isSet(context: Context, cardId: Long): Boolean = runCatching {
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name(cardId)).get().any { it.state == WorkInfo.State.ENQUEUED }
    }.getOrDefault(false)

    fun channel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Dates from your Wallet" })
    }

    fun canNotify(context: Context) =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val id = inputData.getLong("card", -1)
            val card = applicationContext.era.vault.card(id) ?: return Result.success()
            if (card.status == "rejected" || !canNotify(applicationContext)) return Result.success()
            val (verb, date) = card.keyDate() ?: return Result.success()
            channel(applicationContext)
            val text = "${card.title}${card.issuer?.let { " from $it" } ?: ""} $verb on ${CardView.show(date.toString())} (${CardView.inDays(date, LocalDate.now())})."
            val open = PendingIntent.getActivity(applicationContext, id.toInt(),
                Intent(applicationContext, MainActivity::class.java).putExtra("tab", "WALLET"), PendingIntent.FLAG_IMMUTABLE)
            val public = NotificationCompat.Builder(applicationContext, CHANNEL).setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("ERA reminder").setContentText("A date from your Wallet is coming up").build()
            val n = NotificationCompat.Builder(applicationContext, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("Coming up").setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(public)
                .setContentIntent(open).setAutoCancel(true).build()
            @Suppress("MissingPermission") NotificationManagerCompat.from(applicationContext).notify(id.toInt(), n)
            return Result.success()
        }
    }
}
