package pk.aidesk.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pk.aidesk.app.core.Advisor
import pk.aidesk.app.core.Bapi
import pk.aidesk.app.core.Binance
import pk.aidesk.app.core.BreakoutScan
import pk.aidesk.app.core.Breakouts
import pk.aidesk.app.core.CoinRow
import pk.aidesk.app.core.CopyBot
import pk.aidesk.app.core.CopyCfg
import pk.aidesk.app.core.CopyDone
import pk.aidesk.app.core.CopyPos
import pk.aidesk.app.core.Engine
import pk.aidesk.app.core.LeadDetail
import pk.aidesk.app.core.LeadPos
import pk.aidesk.app.core.Leader
import pk.aidesk.app.core.LogLine
import pk.aidesk.app.core.Scan
import pk.aidesk.app.core.SigRec
import pk.aidesk.app.core.StratBook
import pk.aidesk.app.core.StratSig
import pk.aidesk.app.core.TaScanner
import pk.aidesk.app.core.TaSignal
import pk.aidesk.app.core.UserError
import pk.aidesk.app.service.TraderService

/** Screen state for the whole app. */
class AppVM(app: Application) : AndroidViewModel(app) {
    val engine = Engine(app)
    private val store get() = engine.store
    private val pub = Binance()

    val tab = MutableStateFlow("copy")                 // copy | signals | chart | settings
    val page = MutableStateFlow<String?>(null)         // settings sub-page: apikey | logs
    val setupDone = MutableStateFlow(store.setupDone)
    val config = MutableStateFlow(engine.cfg())
    val toast = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val logs = MutableStateFlow<List<LogLine>>(emptyList())
    val lastError = MutableStateFlow(store.lastError)

    init {
        // Dispatchers.Main (not .immediate): run after the constructor, when all properties below exist.
        viewModelScope.launch(Dispatchers.Main) { TraderService.copyTicks.collect { if (it > 0 && tab.value == "copy") loadCopy(false) } }
    }

    fun reload() { config.value = engine.cfg(); lastError.value = store.lastError }
    fun startService() = TraderService.start(getApplication())
    fun finishSetup() { store.setupDone = true; setupDone.value = true; startService() }
    fun loadLogs() = viewModelScope.launch { logs.value = withContext(Dispatchers.IO) { store.logs() } }

    private fun act(block: suspend () -> String) = viewModelScope.launch {
        busy.value = true
        try { toast.value = block() } catch (e: Exception) { toast.value = e.message ?: e.javaClass.simpleName } finally { busy.value = false; reload() }
    }

    fun saveKeys(mode: String, key: String, secret: String) = act {
        store.saveKeys(mode, key, secret)
        withContext(Dispatchers.IO) { engine.testConnection(mode) }.joinToString("\n")
    }
    fun testKeys(mode: String) = act { withContext(Dispatchers.IO) { engine.testConnection(mode) }.joinToString("\n") }
    fun oneWay() = act { withContext(Dispatchers.IO) { engine.setOneWay() } }

    // ------------------------------------------------------------------ mode
    /** Why the mode cannot change now (null = fine). Open copies are only managed in their own mode. */
    fun modeBlock(to: String): String? {
        val now = config.value.mode
        val n = copyBot.state(now).copies.size
        return when {
            n > 0 -> "Close your $n open ${now.uppercase()} cop${if (n == 1) "y" else "ies"} first."
            to == "live" && store.keyHint("live") == null -> "Add your Binance API key first."
            else -> null
        }
    }

    fun setMode(m: String) = act {
        withContext(Dispatchers.IO) {
            if (m == "live") {
                val api = engine.client(engine.cfg().copy(mode = "live"))
                api.syncTime()
                if (api.isHedgeMode()) throw UserError("Your Binance account is in Hedge mode. Tap 'Switch account to One-way mode' first.")
                api.equity()
            }
            copyBot.saveCfg(copyBot.cfg().copy(enabled = false))
            copyBot.resetBaseline()                             // waits for a poll that is running now to finish
            modeBlock(m)?.let { throw UserError(it) }           // checked again: a copy may have opened meanwhile
            store.saveConfig(store.config().copy(mode = m, auto = false))
        }
        config.value = engine.cfg(); copy.value = null
        TraderService.start(getApplication(), TraderService.ACTION_COPY)
        loadCopy(true)
        "${m.uppercase()} mode. Copying is off: switch it on in the Copy tab."
    }

    // ------------------------------------------------------------------ copy
    val copyBot = CopyBot(store)                       // reads / settings / manual close; the service runs the trading one

    class LeaderView(val leader: Leader, val detail: LeadDetail?, val positions: Map<String, LeadPos>?, val loaded: Boolean)
    class CopyView(val cfg: CopyCfg, val open: List<Pair<CopyPos, Double?>>, val journal: List<CopyDone>, val leaders: List<LeaderView>, val equity: Double?)
    val copy = MutableStateFlow<CopyView?>(null)
    val copyErr = MutableStateFlow<String?>(null)
    private val seen = HashMap<String, Pair<Long, LeaderView>>()
    private var copyBusy = false

    /** Followed traders are refreshed every 30 s, the others every 10 minutes (each reply is large). */
    fun loadCopy(all: Boolean = true) {
        if (copyBusy) return
        copyBusy = true
        viewModelScope.launch {
            try {
                val mode = config.value.mode
                val (open, jr) = withContext(Dispatchers.IO) { copyBot.openWithMarks(mode, pub) to copyBot.journal(mode).reversed() }
                var eqErr: String? = null
                val eq = withContext(Dispatchers.IO) {
                    try { if (mode == "paper") copyBot.state(mode).paperEquity + open.sumOf { it.second ?: 0.0 } else engine.client(engine.cfg()).equity().first }
                    catch (e: Exception) { eqErr = "Binance account: ${e.message}"; null }
                }
                fun publish() {
                    val c = copyBot.cfg()
                    if (mode == config.value.mode) copy.value = CopyView(c, open, jr,
                        c.leaders.map { l -> seen[l.id]?.second?.let { LeaderView(l, it.detail, it.positions, true) } ?: LeaderView(l, null, null, false) }, eq)
                }
                publish(); copyErr.value = eqErr
                val now = System.currentTimeMillis()
                val due = copyBot.cfg().leaders.filter { l ->
                    val at = seen[l.id]?.first ?: 0L
                    now - at > (if (l.enabled) 28_000L else 600_000L) || (all && now - at > 60_000L)
                }
                for (part in due.chunked(4)) {
                    val got = part.map { l -> async(Dispatchers.IO) {
                        val d = Bapi.detail(l.id)
                        LeaderView(l, d, if (d?.show == false) null else Bapi.positions(l.id), true)
                    } }.awaitAll()
                    got.forEach { seen[it.leader.id] = System.currentTimeMillis() to it }
                    publish()
                }
            } catch (e: Exception) {
                copyErr.value = e.message ?: e.javaClass.simpleName
            } finally { copyBusy = false }
        }
    }

    fun saveCopyCfg(c: CopyCfg) {
        copyBot.saveCfg(c)
        copy.value?.let { v -> copy.value = CopyView(c, v.open, v.journal,
            c.leaders.map { l -> seen[l.id]?.second?.let { LeaderView(l, it.detail, it.positions, true) } ?: LeaderView(l, null, null, false) }, v.equity) }
        TraderService.start(getApplication(), TraderService.ACTION_COPY)
    }

    fun addLeader(text: String) = act {
        val id = Bapi.parseId(text) ?: throw UserError("Paste a Binance lead-trader link or ID.")
        if (copyBot.cfg().leaders.any { it.id == id }) throw UserError("Already in the list.")
        val d = withContext(Dispatchers.IO) { Bapi.detail(id) } ?: throw UserError("Binance has no lead trader $id.")
        val c = copyBot.cfg()
        saveCopyCfg(c.copy(leaders = c.leaders + Leader(id, d.name, false, "added by you")))
        loadCopy(false)
        if (d.show) "Added ${d.name}. Switch it on to follow." else "Added ${d.name}, but they hide their positions, so they cannot be copied."
    }

    fun removeLeader(id: String) { val c = copyBot.cfg(); saveCopyCfg(c.copy(leaders = c.leaders.filter { it.id != id })) }

    fun copyClose(ck: String) = act {
        val r = withContext(Dispatchers.IO) {
            val c = engine.cfg(); val api = engine.client(c); api.syncTime()
            copyBot.closeManual(c.mode, api, pub, ck)
        }
        loadCopy(false); r
    }

    fun resetPaper() = act {
        val ok = withContext(Dispatchers.IO) { copyBot.resetPaper() }
        loadCopy(false)
        if (ok) "Paper account reset." else "Close the open paper copies first."
    }

    // ------------------------------------------------------------------ signals (view only)
    private val taScanner = TaScanner(store)
    private val stratBook = StratBook(store)
    private val breakouts = Breakouts(store)
    val scan = MutableStateFlow<Scan?>(null)
    val sigLog = MutableStateFlow<List<SigRec>>(emptyList())
    val taSignals = MutableStateFlow<List<TaSignal>>(emptyList())
    val stratSigs = MutableStateFlow<List<StratSig>>(emptyList())
    val breakoutScan = MutableStateFlow<BreakoutScan?>(null)
    val marks = MutableStateFlow<Map<String, Double>>(emptyMap())

    fun loadSignals() = viewModelScope.launch {
        scan.value = withContext(Dispatchers.IO) { store.scan() }
        sigLog.value = withContext(Dispatchers.IO) { store.signalLog() }
        taSignals.value = withContext(Dispatchers.IO) { taScanner.all() }.sortedByDescending { it.since }
        stratSigs.value = withContext(Dispatchers.IO) { stratBook.signals() }.sortedByDescending { it.time }
        breakoutScan.value = withContext(Dispatchers.IO) { breakouts.lastScan() }
        lastError.value = store.lastError
    }
    fun refreshMarks() = viewModelScope.launch {
        runCatching { withContext(Dispatchers.IO) { pub.markPrices() } }.onSuccess { marks.value = it }
    }
    fun scanNow() { toast.value = "Scanning..."; TraderService.start(getApplication(), TraderService.ACTION_CYCLE) }

    // ------------------------------------------------------------------ chart
    class ChartSignal(val title: String, val side: String, val entry: Double, val sl: Double, val tp: Double, val why: List<String>)
    /** An open copy on the coin, drawn on the chart. */
    class PosLine(val source: String, val side: String, val entry: Double, val qty: Double, val sl: Double?, val tp: Double?, val opened: Long?) {
        fun pnl(px: Double) = qty * (px - entry) * (if (side == "LONG") 1 else -1)
    }
    val coins = MutableStateFlow<List<CoinRow>>(emptyList())
    val coinsErr = MutableStateFlow<String?>(null)
    val chartSym = MutableStateFlow<String?>(null)
    val chartTf = MutableStateFlow("15m")
    val chartSignal = MutableStateFlow<ChartSignal?>(null)
    val analysis = MutableStateFlow<Advisor.Analysis?>(null)
    val analysisErr = MutableStateFlow<String?>(null)
    val analysisLoading = MutableStateFlow(false)
    val livePx = MutableStateFlow<Double?>(null)
    val openPos = MutableStateFlow<PosLine?>(null)
    private var backTab: String? = null
    private var anaJob: Job? = null
    private var pxJob: Job? = null

    fun loadCoins() = viewModelScope.launch {
        try { coins.value = withContext(Dispatchers.IO) { pub.usdtPerps() }; coinsErr.value = null }
        catch (e: Exception) { coinsErr.value = e.message ?: e.javaClass.simpleName }
    }

    fun showChart(symbol: String, tf: String? = null, signal: ChartSignal? = null) {
        backTab = tab.value.takeIf { it != "chart" }
        tf?.takeIf { it in Advisor.TFS }?.let { chartTf.value = it }
        chartSignal.value = signal; analysis.value = null; analysisErr.value = null; openPos.value = null; livePx.value = null
        page.value = null; tab.value = "chart"; chartSym.value = symbol
        startAnalysis()
    }

    /** Back: to the list the chart was opened from. */
    fun closeChart() {
        stopAnalysis(); chartSym.value = null; chartSignal.value = null; analysis.value = null; openPos.value = null
        backTab?.let { tab.value = it }; backTab = null
    }

    fun setTf(tf: String) { if (tf != chartTf.value) { chartTf.value = tf; analysis.value = null; startAnalysis() } }

    private fun position(symbol: String): PosLine? = copyBot.state(engine.cfg().mode).copies.values.firstOrNull { it.symbol == symbol }
        ?.let { PosLine("Copy of ${it.leader}", it.side, it.entry, it.qty, null, null, it.opened) }

    /** Re-analyse the open coin every 10 s and refresh its price every 3 s while the chart is on screen. */
    fun startAnalysis() {
        stopAnalysis()
        anaJob = viewModelScope.launch {
            while (isActive) {
                val s = chartSym.value ?: break; val tf = chartTf.value
                analysisLoading.value = true
                try {
                    val a = withContext(Dispatchers.IO) { Advisor.load(pub, s, tf, 800) }
                    if (s == chartSym.value && tf == chartTf.value) { analysis.value = a; analysisErr.value = null }
                    openPos.value = withContext(Dispatchers.IO) { position(s) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) { analysisErr.value = "Could not load $s: ${e.message ?: e.javaClass.simpleName}"
                } finally { analysisLoading.value = false }
                delay(10_000)
            }
        }
        pxJob = viewModelScope.launch {
            while (isActive) {
                val s = chartSym.value ?: break
                runCatching { withContext(Dispatchers.IO) { pub.markPrice(s) } }.onSuccess { if (s == chartSym.value) livePx.value = it }
                delay(3_000)
            }
        }
    }

    fun stopAnalysis() { anaJob?.cancel(); anaJob = null; pxJob?.cancel(); pxJob = null }
    fun resume() { reload(); if (tab.value == "chart" && chartSym.value != null) startAnalysis(); if (setupDone.value) startService() }
}
