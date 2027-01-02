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
import pk.aidesk.app.core.Engine
import pk.aidesk.app.core.ScalpBot

/** Foreground service: scans just after every minute closes, trades when Auto is on, and looks after open trades. */
class TraderService : Service() {
    companion object {
        const val ACTION_START = "pk.aidesk.scalp.START"
        /** Bumped after every check so the screens reload. */
        val ticks = MutableStateFlow(0L)
        val running = MutableStateFlow(false)
        val lastOk = MutableStateFlow(0L)
        val error = MutableStateFlow<String?>(null)
        val coins = MutableStateFlow(0)
        val watch = MutableStateFlow<List<Triple<String, Double, Double>>>(emptyList())

        fun start(ctx: Context) {
            // Android can refuse a start from the background; the next alarm or app open starts it again
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, TraderService::class.java).setAction(ACTION_START)) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var engine: Engine
    private val bot by lazy { ScalpBot(engine.store) }
    private val pub = Binance()
    private var job: Job? = null
    private var wl: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        engine = Engine(this)
        Notifier.channels(this)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifier.STATUS_ID, Notifier.status(this, engine), type)
        running.value = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        schedule()
        Notifier.updateStatus(this, engine)
        if (job?.isActive != true) job = scope.launch { loop() }
        return START_STICKY
    }

    private fun why(e: Exception) = (e as? BinanceException)?.msg ?: e.message ?: e.javaClass.simpleName

    private suspend fun loop() {
        val lock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aidesk:scalp").apply { setReferenceCounted(false) }
        wl = lock
        var synced = 0L; var minute = 0L; var errs = 0; var lastErr: String? = null
        while (scope.isActive) {
            lock.acquire(10 * 60_000L)                                   // renewed every round
            try {
                if (System.currentTimeMillis() - synced > 300_000) { pub.syncTime(); synced = System.currentTimeMillis() }
                val mode = engine.store.mode; val m = pub.nowMs() / 60_000
                val api = clientFor(mode)
                val ev = if (m != minute) bot.step(mode, api, pub) else bot.watchLive(api, pub)
                minute = m
                ev.forEach { Notifier.event(this, it) }
                if (ev.isNotEmpty()) Notifier.updateStatus(this, engine)
                coins.value = bot.coins; watch.value = bot.watch
                lastOk.value = System.currentTimeMillis(); error.value = null; lastErr = null; errs = 0
            } catch (e: Exception) {
                val w = why(e); errs++
                if (w != lastErr) engine.store.log("ERROR", w)
                if (errs == 20) Notifier.problem(this, "The scanner has been failing for a while: $w")
                lastErr = w; error.value = w
            }
            ticks.value = System.currentTimeMillis()
            val next = 60_000 - pub.nowMs() % 60_000 + 1_200             // just after the next minute closes
            val fast = bot.liveTrades().isNotEmpty() || errs > 0
            delay(if (fast) minOf(next, 10_000L) else next)
        }
    }

    private var client: Triple<String, Long, Binance>? = null
    /** Uses the key whenever there is one: a live trade may still need closing or its final P&L after a switch to paper. Paper never sends orders. */
    private fun clientFor(mode: String): Binance {
        val id = mode + (engine.store.keyHint("live") ?: "")
        client?.let { (k, at, b) -> if (k == id && System.currentTimeMillis() - at < 3_600_000L) return b }
        return runCatching { engine.client("live") }.getOrElse { Binance() }.also { client = Triple(id, System.currentTimeMillis(), it) }
    }

    /** Wake-up every 15 minutes in case Android stopped the service. */
    private fun schedule() {
        val am = getSystemService(ALARM_SERVICE) as AlarmManager
        val at = System.currentTimeMillis() + 15 * 60_000L
        val pi = PendingIntent.getBroadcast(this, 1, Intent(this, AlarmReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    override fun onDestroy() {
        wl?.let { if (it.isHeld) it.release() }
        running.value = false
        scope.cancel()
        super.onDestroy()
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = TraderService.start(context)
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { if (Engine(context).store.setupDone) TraderService.start(context) }
}