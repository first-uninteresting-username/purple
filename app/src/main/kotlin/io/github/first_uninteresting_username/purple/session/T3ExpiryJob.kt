package io.github.first_uninteresting_username.purple.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import io.github.first_uninteresting_username.purple.MainActivity
import io.github.first_uninteresting_username.purple.PurpleApp
import io.github.first_uninteresting_username.purple.R
import io.github.first_uninteresting_username.purple.core.data.keys.ApiKeyKind
import io.github.first_uninteresting_username.purple.core.t3.T3Credentials
import io.github.first_uninteresting_username.purple.core.t3.T3Exception
import io.github.first_uninteresting_username.purple.core.t3.T3Expiry
import io.github.first_uninteresting_username.purple.core.t3.T3Failure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Daily T3 Code pairing check (tokens last 30 days, no refresh): notifies 3 days before expiry,
 * and when the token expired or the server stopped accepting it (revoked), so the user doesn't
 * find out mid-conversation. One notification per state and pairing. JobScheduler, no GMS.
 */
class T3ExpiryJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        job = scope.launch {
            runCatching { check(this@T3ExpiryJob) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }

    companion object {
        private const val JOB_ID = 3003
        private const val CHANNEL = "t3"
        private const val NOTIFICATION_ID = 3003
        private const val PREFS = "t3_expiry"
        private const val KEY_NOTIFIED = "notified"

        /** Called from Application.onCreate: a refused job must never stop the app from starting. */
        fun schedule(context: Context) {
            try {
                scheduleJob(context)
            } catch (e: RuntimeException) {
                android.util.Log.w("T3ExpiryJob", "Couldn't schedule the T3 expiry check", e)
            }
        }

        private fun scheduleJob(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java)
            if (js.getPendingJob(JOB_ID) != null) return
            js.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(context, T3ExpiryJob::class.java))
                    .setPeriodic(24L * 60 * 60 * 1000)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(false)
                    .build(),
            )
        }

        /** A new pairing: forget past notifications and clear a shown one. */
        fun paired(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_NOTIFIED).apply()
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            schedule(context)
        }

        internal suspend fun check(context: Context) {
            val container = (context.applicationContext as PurpleApp).container
            val creds = container.keys.get(ApiKeyKind.T3_CREDENTIAL)?.let(T3Credentials::decode) ?: return
            var state = T3Expiry.of(creds, System.currentTimeMillis())
            if (state != T3Expiry.Expired) {
                // Revoked tokens fail long before their date.
                val rejected = try {
                    container.t3Http.shell(creds); false
                } catch (e: T3Exception) {
                    e.failure == T3Failure.Unauthorized
                }
                if (rejected) state = T3Expiry.Expired
            }
            val key = state.notifyKey ?: return
            val stamp = "$key:${creds.expiresAtEpochMs}"
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getString(KEY_NOTIFIED, null) == stamp) return
            notify(context, state)
            prefs.edit().putString(KEY_NOTIFIED, stamp).apply()
        }

        private fun notify(context: Context, state: T3Expiry) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.t3_channel), NotificationManager.IMPORTANCE_DEFAULT))
            val text = when (state) {
                is T3Expiry.Soon -> context.getString(R.string.t3_expiring, T3Expiry.label(state))
                else -> context.getString(R.string.t3_expired)
            }
            val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            nm.notify(
                NOTIFICATION_ID,
                Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(context.getString(R.string.t3_title))
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }
}
