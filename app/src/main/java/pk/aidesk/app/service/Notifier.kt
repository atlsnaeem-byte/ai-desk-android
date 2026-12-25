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
import java.time.Instant
import java.time.ZonedDateTime

object Notifier {
    const val STATUS_ID = 1
    private const val CH_STATUS = "status"
    private const val CH_LOUD = "alerts_sound"
    private const val CH_QUIET = "alerts_silent"
    private var nextId = (((System.currentTimeMillis() / 1000) % 500_000) * 4).toInt() + 100

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_STATUS, "Copy status", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Always-on notification that keeps copying running"
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(CH_LOUD, "Copy trades and alerts", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Copies opened and closed, errors"
            enableVibration(true)
            enableLights(true); lightColor = Color.GREEN
        })
        nm.createNotificationChannel(NotificationChannel(CH_QUIET, "Signals and trades (silent)", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "AI signals, skipped copies"
            setSound(null, null)
            enableVibration(false)
        })
    }

    private fun openApp(ctx: Context, req: Int, tab: String, symbol: String? = null): PendingIntent {
        val i = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("tab", tab); symbol?.let { putExtra("symbol", it) }
        }
        return PendingIntent.getActivity(ctx, req, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun status(ctx: Context, engine: Engine): Notification {
        val mode = engine.store.config().mode
        val bot = pk.aidesk.app.core.CopyBot(engine.store)
        val c = bot.cfg(); val open = bot.state(mode).copies.size
        val who = c.leaders.filter { it.enabled }.joinToString { it.name }
        return NotificationCompat.Builder(ctx, CH_STATUS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle((if (c.enabled) "Copying" else "Copying is off") + "  -  " + mode.uppercase())
            .setContentText((if (c.enabled) who.ifEmpty { "no trader selected" } + "  -  " else "") + "$open open")
            .setOngoing(true).setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(ctx, 1, "copy")).build()
    }

    fun updateStatus(ctx: Context, engine: Engine) {
        runCatching { NotificationManagerCompat.from(ctx).notify(STATUS_ID, status(ctx, engine)) }
    }

    private fun quietNow(engine: Engine): Boolean {
        val c = engine.store.config()
        if (c.quietStart < 0 || c.quietEnd < 0 || c.quietStart == c.quietEnd) return false
        val h = ZonedDateTime.ofInstant(Instant.now(), Engine.PKT).hour
        return if (c.quietStart < c.quietEnd) h in c.quietStart until c.quietEnd else h >= c.quietStart || h < c.quietEnd
    }

    /** Notification switches (Settings > Notifications). Errors always notify. */
    val CATS = linkedMapOf("copy" to "Copy trades", "signals" to "AI signals", "course" to "Course setups", "strats" to "Strategy signals")
    fun enabled(ctx: Context, cat: String): Boolean = ctx.getSharedPreferences("aidesk_notif", Context.MODE_PRIVATE).getBoolean(cat, true)
    fun setEnabled(ctx: Context, cat: String, on: Boolean) = ctx.getSharedPreferences("aidesk_notif", Context.MODE_PRIVATE).edit().putBoolean(cat, on).apply()

    fun event(ctx: Context, engine: Engine, e: Event, cat: String = "other") {
        if (cat != "other" && e.kind != "error" && !enabled(ctx, cat)) return
        val loud = e.loud && !quietNow(engine)
        val id = nextId++
        val sym = e.symbol
        val b = NotificationCompat.Builder(ctx, if (loud) CH_LOUD else CH_QUIET)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(e.title)
            .setContentText(e.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(e.text))
            .setAutoCancel(true)
            .setGroup("aidesk_events")
            .setPriority(if (loud) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setColor(when (e.kind) { "open", "botopen" -> 0xFF16C784.toInt(); "error" -> 0xFFEA3943.toInt(); else -> 0xFFF0B90B.toInt() })
        when (e.kind) {
            "signal", "tasignal", "strat" -> b.setContentIntent(openApp(ctx, id, "chart", sym))
            else -> b.setContentIntent(openApp(ctx, id, "copy"))
        }
        notify(ctx, id, b.build())
    }

    fun problem(ctx: Context, msg: String) = info(ctx, "AI Desk Copy needs attention", msg, loud = true)

    fun info(ctx: Context, title: String, text: String, loud: Boolean = false) {
        val id = nextId++
        val n = NotificationCompat.Builder(ctx, if (loud) CH_LOUD else CH_QUIET)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp(ctx, id, "copy"))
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
