package pk.aidesk.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pk.aidesk.app.core.Binance
import pk.aidesk.app.core.Candles
import pk.aidesk.app.core.Engine
import pk.aidesk.app.core.LogLine
import pk.aidesk.app.core.ScalpBot
import pk.aidesk.app.core.ScalpCfg
import pk.aidesk.app.core.Sig
import pk.aidesk.app.core.UserError
import pk.aidesk.app.service.TraderService

/** Screen state for the whole app. */
class AppVM(app: Application) : AndroidViewModel(app) {
    val engine = Engine(app)
    private val store get() = engine.store
    private val pub = Binance()
    private val bot = ScalpBot(store)                  // reads, settings and manual close; the service runs the scanning one

    val tab = MutableStateFlow("signals")              // signals | results | settings
    val page = MutableStateFlow<String?>(null)         // settings sub-page: apikey | logs
    val setupDone = MutableStateFlow(store.setupDone)
    val mode = MutableStateFlow(store.mode)
    val cfg = MutableStateFlow(bot.cfg())
    val sigs = MutableStateFlow<List<Sig>>(emptyList())        // newest first
    val money = MutableStateFlow<Double?>(null)
    val marks = MutableStateFlow<Map<String, Double>>(emptyMap())
    val toast = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val logs = MutableStateFlow<List<LogLine>>(emptyList())

    init { viewModelScope.launch(Dispatchers.Main) { TraderService.ticks.collect { load() } } }

    private suspend fun <T> io(f: () -> T): T = withContext(Dispatchers.IO) { f() }
    fun load() = viewModelScope.launch {
        mode.value = store.mode; cfg.value = bot.cfg()
        sigs.value = io { bot.signals().reversed() }
        val m = mode.value
        val v = runCatching { io { if (m == "paper") bot.paperEquity() else engine.client(m).equity().first } }.getOrNull()
        if (m == store.mode) money.value = v
    }
    fun refreshMarks() = viewModelScope.launch { runCatching { io { pub.prices() } }.onSuccess { marks.value = it } }
    fun startService() = TraderService.start(getApplication())
    fun finishSetup() { store.setupDone = true; setupDone.value = true; startService() }
    fun loadLogs() = viewModelScope.launch { logs.value = io { store.logs() } }
    fun saveCfg(c: ScalpCfg) { bot.saveCfg(c); cfg.value = c; startService() }

    private fun act(block: suspend () -> String) = viewModelScope.launch {
        busy.value = true
        try { toast.value = block() } catch (e: Exception) { toast.value = e.message ?: e.javaClass.simpleName } finally { busy.value = false; load() }
    }
    fun saveKeys(key: String, secret: String) = act { store.saveKeys("live", key, secret); io { engine.testConnection() }.joinToString("\n") }
    fun testKeys() = act { io { engine.testConnection() }.joinToString("\n") }
    fun oneWay() = act { io { engine.setOneWay() } }
    fun resetPaper() = act { if (io { bot.resetPaper() }) "Paper account reset." else "Close the open paper trades first." }
    fun close(s: Sig) = act { io { val api = engine.client(s.mode); bot.close(s.id, api, pub.also { it.syncTime() }) } }

    /** Why the mode cannot change now (null = fine). */
    fun modeBlock(to: String): String? = when {
        bot.liveTrades().isNotEmpty() -> "Close your open LIVE trades first."
        to == "live" && store.keyHint("live") == null -> "Add your Binance API key first."
        else -> null
    }
    fun setMode(m: String) = act {
        io {
            if (m == "live") {
                val api = engine.client("live"); api.syncTime()
                if (api.isHedgeMode()) throw UserError("Your Binance account is in Hedge mode. Tap 'Switch account to One-way mode' first.")
                api.equity()
            }
            bot.saveCfg(bot.cfg().copy(auto = false))
            modeBlock(m)?.let { throw UserError(it) }
            store.mode = m
        }
        money.value = null
        "${m.uppercase()} mode. Auto trading is off: switch it on in the Signals tab."
    }

    // ------------------------------------------------------------------ chart of one signal
    val chart = MutableStateFlow<Sig?>(null)
    val tf = MutableStateFlow("1m")
    val candles = MutableStateFlow<Candles?>(null)
    val chartErr = MutableStateFlow<String?>(null)
    private var job: Job? = null

    fun openChart(s: Sig) { chart.value = s; candles.value = null; chartErr.value = null; startChart() }
    fun openChart(id: String) = viewModelScope.launch { io { bot.signals().lastOrNull { it.id == id } }?.let { openChart(it) } }
    fun closeChart() { stopChart(); chart.value = null }
    fun setTf(t: String) { if (t != tf.value) { tf.value = t; candles.value = null; startChart() } }
    fun startChart() {
        stopChart()
        job = viewModelScope.launch {
            while (isActive) {
                val s = chart.value ?: break; val t = tf.value
                try {
                    val k = io { pub.candles(s.sym, t, 600) }
                    if (chart.value?.id == s.id && tf.value == t) { candles.value = k; chartErr.value = null }
                    io { bot.signals().lastOrNull { it.id == s.id } }?.let { if (chart.value?.id == it.id) chart.value = it }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) { chartErr.value = "Could not load the chart: ${e.message ?: e.javaClass.simpleName}" }
                delay(4_000)
            }
        }
    }
    fun stopChart() { job?.cancel(); job = null }
    fun resume() { load(); if (chart.value != null) startChart(); if (setupDone.value) startService() }

    fun csv(): String = "time_utc,coin,side,price,entry,tp1,tp2,tp3,stop,targets_hit,signal_result_R,signal_end,traded,size_usdt,leverage,pnl_usdt,trade_end,note,setup\n" +
        sigs.value.take(800).joinToString("\n") { s ->
            fun q(t: String) = "\"" + t.replace("\"", "'") + "\""
            listOf(java.time.Instant.ofEpochMilli(s.ts + 60_000).toString(), s.sym, s.sideTxt, s.price, s.entry ?: "", s.tp(0), if (s.plan.all) "" else s.tp(1), if (s.plan.all) "" else s.tp(2), s.sl, s.hit,
                if (s.done) f2(s.r ?: 0.0) else "open", q(s.reason), s.mode.ifEmpty { "no" }, f2(s.usdt), s.lev, s.pnl?.let { f2(it) } ?: "", q(s.tradeEnd), q(s.note), q(s.plan.name)).joinToString(",")
        }
}