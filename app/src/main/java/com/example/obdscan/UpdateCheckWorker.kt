package com.example.obdscan

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.obdscan.obd.UpdateCheck
import java.util.concurrent.TimeUnit

/**
 * Runs once a day in the background (scheduled by [schedule]) and checks GitHub for a newer
 * release than the one currently installed. If there is one, shows a local notification - this is
 * the closest a sideloaded app can get to "push": Android only lets apps installed from the Play
 * Store auto-update silently, so every path here still ends with you tapping to install.
 */
class UpdateCheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val update = UpdateCheck.latest() ?: return Result.success()
        if (UpdateCheck.isNewer(update.tag, BuildConfig.VERSION_NAME)) {
            notify(applicationContext, update)
        }
        return Result.success()
    }

    private fun notify(ctx: Context, update: UpdateCheck.Update) {
        ensureChannel(ctx)
        val uri = Uri.parse(update.apkUrl ?: update.htmlUrl)
        val intent = Intent(Intent.ACTION_VIEW, uri)
        val pending = PendingIntent.getActivity(
            ctx, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("ObdScan ${update.tag} is available")
            .setContentText("Tap to download and install the update.")
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        if (Build.VERSION.SDK_INT < 33 ||
            ActivityCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "obdscan_updates"
        private const val NOTIFICATION_ID = 1001
        private const val WORK_NAME = "obdscan-update-check"

        private fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mgr = ctx.getSystemService(NotificationManager::class.java)
                if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                    mgr.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_DEFAULT),
                    )
                }
            }
        }

        /** Call once (e.g. from MainActivity.onCreate) - safe to call every launch, it won't duplicate. */
        fun schedule(ctx: Context) {
            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(1, TimeUnit.DAYS).build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
