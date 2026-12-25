package pk.aidesk.app.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import pk.aidesk.app.core.Binance
import pk.aidesk.app.core.BinanceException
import pk.aidesk.app.core.Breakouts
import pk.aidesk.app.core.Config
import pk.aidesk.app.core.CopyBot
import pk.aidesk.app.core.Engine
import pk.aidesk.app.core.StratBook
import pk.aidesk.app.core.TaScanner
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground service: follows the selected traders every few seconds, and refreshes the signal lists every 15 minutes
 * (woken by an exact alarm). Only the copy bot can place orders.
 */
class TraderService : Service() {
    companion object {
        const val ACTION_START = "pk.aidesk.copy.START"
        const val ACTION_CYCLE = "pk.aidesk.copy.CYCLE"
        const val ACTION_COPY = "pk.aidesk.copy.COPY"
        /** Bumped after every signal scan / copy poll so the UI can reload. */
        val ticks = MutableStateFlow(0L)
        val copyTicks = MutableStateFlow(0L)
        val running = MutableStateFlow(false)
        @Volatile var instance: TraderService? = null

        fun start(ctx: Context, action: String = ACTION_START) {
            // Android can refuse a start from the background; the next alarm or app open starts it again
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, TraderService::class.java).setAction(action)) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)
    private lateinit var engine: Engine
    private val copyBot by lazy { CopyBot(engine.store) }
    private val pub = Binance()
    private var copyJob: Job? = null
    private var copyWl: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        engine = Engine(this)
        Notifier.channels(this)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifier.STATUS_ID, Notifier.status(this, engine), type)
        instance = this
        running.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CYCLE -> runCycle()
            ACTION_COPY -> Notifier.updateStatus(this, engine)
            else -> {                               // start / restart: catch up if the last scan is from an earlier bar
                val bar = System.currentTimeMillis() / Config.BAR_MS * Config.BAR_MS
                if (engine.store.lastCycle < bar + 8_000) runCycle() else schedule()
            }
        }
        ensureCopyLoop()
        return START_STICKY
    }

    private fun lock(tag: String) = (getSystemService(POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply { setReferenceCounted(false) }

    private fun why(e: Exception) = (e as? BinanceException)?.msg ?: e.message ?: e.javaClass.simpleName

    // ------------------------------------------------------------------ copy loop
    private fun ensureCopyLoop() {
        if (copyJob?.isActive == true) return
        copyJob = scope.launch {
            var lastErr: String? = null; var errs = 0; var synced = 0L
            while (isActive) {
                val cc = copyBot.cfg()
                val c = engine.cfg()
                if (!cc.enabled && copyBot.state(c.mode).copies.isEmpty()) {
                    copyBot.resetBaseline()
                    copyWl?.let { if (it.isHeld) it.release() }
                    delay(3_000); continue
                }
                (copyWl ?: lock("aidesk:copy").also { copyWl = it }).acquire(10 * 60_000L)   // renewed every poll
                try {
                    val api = clientFor(c)
                    if (System.currentTimeMillis() - synced > 300_000) { api.syncTime(); synced = System.currentTimeMillis() }
                    val ev = copyBot.step(c.mode, api, pub)
                    ev.forEach { Notifier.event(this@TraderService, engine, it, cat = "copy") }
                    if (ev.isNotEmpty()) Notifier.updateStatus(this@TraderService, engine)
                    lastErr = null; errs = 0
                } catch (e: Exception) {
                    val m = why(e); errs++
                    if (m != lastErr) engine.store.log("ERROR", "Copy: $m")
                    if (errs == 30) Notifier.problem(this@TraderService, "Copying has been failing for a while: $m")
                    lastErr = m
                }
                copyTicks.value = System.currentTimeMillis()
                delay(cc.pollSec.coerceIn(5, 120) * 1000L)
            }
        }
    }

    /** One client per mode + key, so Binance's large symbol list is downloaded once an hour, not on every poll. */
    private var client: Triple<String, Long, Binance>? = null
    private fun clientFor(c: Config): Binance {
        val id = c.mode + (engine.store.keyHint(c.mode) ?: "")
        client?.let { (k, at, b) -> if (k == id && System.currentTimeMillis() - at < 3_600_000L) return b }
        return engine.client(c).also { client = Triple(id, System.currentTimeMillis(), it) }
    }

    // ------------------------------------------------------------------ signal scans (alerts only)
    fun runCycle() {
        if (!busy.compareAndSet(false, true)) return
        val wl = lock("aidesk:cycle").apply { acquire(4 * 60_000L) }
        schedule()                                  // first, so a crash in a scan never stops the timer
        scope.launch {
            try {
                for (attempt in 0 until 3) {
                    try { engine.cycle().forEach { Notifier.event(this@TraderService, engine, it, cat = "signals") }; break }
                    catch (e: Exception) {
                        engine.store.lastError = why(e)
                        if (attempt == 2) engine.store.log("ERROR", "AI scan: ${why(e)}") else delay(20_000L * (attempt + 1))
                    }
                }
                ticks.value = System.currentTimeMillis()
                val api = Binance().also { a -> runCatching { a.syncTime() } }
                part("Course scan") { TaScanner(engine.store).step(api, engine.cfg().symbols).events.forEach { Notifier.event(this@TraderService, engine, it, cat = "course") } }
                part("Strategy scan") { StratBook(engine.store).step(api).forEach { Notifier.event(this@TraderService, engine, it, cat = "strats") } }
                ticks.value = System.currentTimeMillis()
                part("Breakout scan") { Breakouts(engine.store).breakouts(api) }
            } finally {
                ticks.value = System.currentTimeMillis()
                Notifier.updateStatus(this@TraderService, engine)
                busy.set(false)
                if (wl.isHeld) wl.release()
            }
        }
    }

    private fun part(name: String, run: () -> Unit) {
        try { run() } catch (e: Exception) { engine.store.log("ERROR", "$name: ${why(e)}") }
    }

    private fun schedule() {
        val am = getSystemService(ALARM_SERVICE) as AlarmManager
        val at = (System.currentTimeMillis() / Config.BAR_MS + 1) * Config.BAR_MS + 8_000
        engine.store.nextCycle = at
        val pi = PendingIntent.getBroadcast(this, 1, Intent(this, AlarmReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    override fun onDestroy() {
        copyWl?.let { if (it.isHeld) it.release() }
        instance = null
        running.value = false
        scope.cancel()
        super.onDestroy()
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = TraderService.start(context, TraderService.ACTION_CYCLE)
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Engine(context).store.setupDone) TraderService.start(context)
    }
}
