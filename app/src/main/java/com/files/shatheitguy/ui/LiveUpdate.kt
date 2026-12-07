package com.files.shatheitguy.ui

// Shared by Phone, Messages, Files and Photos (copied into each app with its package name).

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import com.files.shatheitguy.R

/**
 * Android's own Live Updates: a job in progress (copying, moving, downloading an update) shows as
 * a chip in the status bar and at the top of the notifications, like the system apps do. Android 16
 * promotes it to a status bar chip; older versions show a normal progress notification.
 */
object LiveUpdate {
    private const val Ch = "live_updates"
    private const val JobId = 7101
    private const val UpdateId = 7102

    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    private fun channel(ctx: Context) {
        nm(ctx)?.createNotificationChannel(
            NotificationChannel(Ch, "Progress", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }

    /** Asks Android 16 to show this as a Live Update chip, with [chip] as its short text. */
    fun promote(b: Notification.Builder, chip: String?) {
        if (Build.VERSION.SDK_INT < 36) return
        runCatching { b.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType).invoke(b, true) }
        if (chip != null) runCatching { b.javaClass.getMethod("setShortCriticalText", String::class.java).invoke(b, chip) }
    }

    private fun open(ctx: Context): PendingIntent? =
        ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
            PendingIntent.getActivity(ctx, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

    private fun show(ctx: Context, id: Int, title: String, text: String?, chip: String?, progress: Float?) {
        val nm = nm(ctx) ?: return
        if (!nm.areNotificationsEnabled()) return
        channel(ctx)
        val b = Notification.Builder(ctx, Ch)
            .setSmallIcon(R.drawable.ic_stat_app)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_PROGRESS)
        text?.let { b.setContentText(it) }
        open(ctx)?.let { b.setContentIntent(it) }
        if (progress == null) b.setProgress(0, 0, true) else b.setProgress(100, (progress * 100).toInt().coerceIn(0, 100), false)
        promote(b, chip)
        runCatching { nm.notify(id, b.build()) }
    }

    /** A job started: [chip] is the short word for the status bar ("Copying"), [full] the whole line. */
    fun working(ctx: Context, chip: String, full: String, progress: Float? = null) =
        show(ctx, JobId, full, null, chip, progress)

    /** The job finished (the app says how it went itself). */
    fun done(ctx: Context) { nm(ctx)?.cancel(JobId) }

    /** An update downloading; null when it's over. */
    fun download(ctx: Context, app: String, progress: Float?) {
        if (progress == null) { nm(ctx)?.cancel(UpdateId); return }
        val pct = (progress * 100).toInt()
        show(ctx, UpdateId, "Updating $app", if (progress <= 0.01f) "Starting download…" else "$pct% downloaded", "$pct%", if (progress <= 0.01f) null else progress)
    }
}
