package pk.aidesk.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import pk.aidesk.app.MainActivity
import pk.aidesk.app.R
import pk.aidesk.app.core.Engine
import pk.aidesk.app.core.Event
import pk.aidesk.app.core.ScalpBot

object Notifier {
    const val STATUS_ID = 1
    private const val CH_STATUS = "status"
    private const val CH_LOUD = "alerts_sound"
    private const val CH_QUIET = "alerts_silent"
    private var nextId = (((System.currentTimeMillis() / 1000) % 500_000) * 4).toInt() + 100

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Scanner status", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Always-on notification that keeps the scanner running"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_LOUD, "Trades and errors", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Trades opened and closed, errors"
            enableVibration(true)
            enableLights(true); lightColor = Color.GREEN
        })
        nm.createNotificationChannel(NotificationChannel(CH_QUIET, "Signals not traded (silent)", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Signals that were not traded"
            setSound(null, null)
            enableVibration(false)
        })
    }

    private fun openApp(ctx: Context, req: Int, tab: String, sig: String? = null): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("tab", tab); sig?.let { putExtra("sig", it) }
        }
        return PendingIntent.getActivity(ctx, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun status(ctx: Context, engine: Engine): Notification {
        val mode = engine.store.mode; val bot = ScalpBot(engine.store)
        val sigs = bot.signals(); val open = sigs.count { it.tradeOpen }
        return NotificationCompat.Builder(ctx, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle((if (bot.cfg().auto) "Auto trading on" else "Signals only") + "  -  " + mode.uppercase())
            .setContentText("$open open trade${if (open == 1) "" else "s"}  -  ${sigs.size} signals recorded")
            .setOngoing(true).setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(ctx, 1, "signals")).build()
    }
    fun updateStatus(ctx: Context, engine: Engine) {
        runCatching { NotificationManagerCompat.from(ctx).notify(STATUS_ID, status(ctx, engine)) }
    }

    /** Settings > Notifications. Errors always notify. */
    val CATS = linkedMapOf("trades" to "Trades opened and closed", "signals" to "Signals that were not traded")
    fun enabled(ctx: Context, cat: String): Boolean = ctx.getSharedPreferences("aidesk_notif", Context.MODE_PRIVATE).getBoolean(cat, true)
    fun setEnabled(ctx: Context, cat: String, on: Boolean) = ctx.getSharedPreferences("aidesk_notif", Context.MODE_PRIVATE).edit().putBoolean(cat, on).apply()

    fun event(ctx: Context, e: Event) {
        if (e.kind != "error" && !enabled(ctx, if (e.kind == "signal") "signals" else "trades")) return
        val id = nextId++
        notify(ctx, id, NotificationCompat.Builder(ctx, if (e.loud) CH_LOUD else CH_QUIET)
            .setSmallIcon(R.drawable.ic_stat).setContentTitle(e.title).setContentText(e.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(e.text))
            .setAutoCancel(true).setGroup("aidesk_events")
            .setPriority(if (e.loud) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setColor(when (e.kind) { "open", "tp" -> 0xFF16C784.toInt(); "error" -> 0xFFEA3943.toInt(); else -> 0xFFF0B90B.toInt() })
            .setContentIntent(openApp(ctx, id, "chart", e.id)).build())
    }
    fun problem(ctx: Context, msg: String) = info(ctx, "AI Desk Scalp needs attention", msg, loud = true)

    fun info(ctx: Context, title: String, text: String, loud: Boolean = false) {
        val id = nextId++
        val n = NotificationCompat.Builder(ctx, if (loud) CH_LOUD else CH_QUIET)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx, id, "signals"))
            .build()
        notify(ctx, id, n)
    }

    private fun notify(ctx: Context, id: Int, n: Notification) {
        try {
            NotificationManagerCompat.from(ctx).notify(id, n)
        } catch (_: SecurityException) { // notification permission not granted
        }
    }
}
