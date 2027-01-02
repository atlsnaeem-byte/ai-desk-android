package pk.aidesk.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class ScalpCfg(
    val auto: Boolean = true,
    val riskUsdt: Double = 1.0,
    val maxUsdt: Double = 50.0,
    val maxLev: Int = 3,
    val maxOpen: Int = 3,
    val dailyLoss: Double = 5.0,
    val paperStart: Double = 100.0,
    /** close everything at target 1 */ val tp1All: Boolean = false,
    /** paper only: 1 or 2 */ val stopX: Int = 1,
    /** paper only: minutes, Spike.HOLD or Plan.LONG */ val holdMin: Int = Spike.HOLD,
) {
    /** What new signals use. A wider stop and a longer hold never reach real money. */
    fun plan(mode: String) = if (mode == "live") Plan(tp1All) else Plan(tp1All, if (stopX == 2) 2 else 1, if (holdMin == Plan.LONG) Plan.LONG else Spike.HOLD)

    fun toJson(): JSONObject = JSONObject().put("auto", auto).put("riskUsdt", riskUsdt).put("maxUsdt", maxUsdt).put("maxLev", maxLev)
        .put("maxOpen", maxOpen).put("dailyLoss", dailyLoss).put("paperStart", paperStart)
        .put("tp1All", tp1All).put("stopX", stopX).put("holdMin", holdMin)

    companion object {
        fun from(o: JSONObject?): ScalpCfg {
            val d = ScalpCfg(); o ?: return d
            return ScalpCfg(o.optBoolean("auto", d.auto), o.optDouble("riskUsdt", d.riskUsdt), o.optDouble("maxUsdt", d.maxUsdt),
                o.optInt("maxLev", d.maxLev), o.optInt("maxOpen", d.maxOpen), o.optDouble("dailyLoss", d.dailyLoss), o.optDouble("paperStart", d.paperStart),
                o.optBoolean("tp1All"), o.optInt("stopX", 1), o.optInt("holdMin", Spike.HOLD))
        }
    }
}

/** One signal, its own result (r, always recorded) and the trade made from it (pnl in USDT, if it was traded). */
class Sig(
    val sym: String, val ts: Long, val side: Int, val price: Double, val atr: Double, val stopBp: Double,
    val r15: Double, val r60: Double, val vs: Double, val flow: Double,
    var entry: Double? = null, var hit: Int = 0, var r: Double? = null, var done: Boolean = false, var closed: Long? = null, var reason: String = "",
    /** paper | live when traded, else empty and [note] says why not */ var mode: String = "", var note: String = "",
    var usdt: Double = 0.0, var lev: Int = 1, var tradeOpen: Boolean = false, var pnl: Double? = null, var tradeEnd: String = "", var tradeClosed: Long? = null,
    /** live: read the final income again at this time */ var recheck: Long = 0, var liveEntry: Double? = null,
    /** how this signal is closed; stopBp already includes stopX */ val plan: Plan = Plan(),
) {
    val id get() = "$sym@$ts"
    val sideTxt get() = if (side > 0) "LONG" else "SHORT"
    val base get() = liveEntry ?: entry ?: price
    val sl get() = base * (1 - side * stopBp / 1e4)
    val baseStop get() = stopBp / plan.stopX
    fun tp(k: Int) = base * (1 + side * baseStop / 1e4 * Spike.TPS[k])
    val ends get() = ts + Spike.MIN + plan.hold * Spike.MIN

    fun toJson(): JSONObject = JSONObject().apply {
        put("all", plan.all); put("stopX", plan.stopX); put("hold", plan.hold)
        put("sym", sym); put("ts", ts); put("side", side); put("price", price); put("atr", atr); put("stopBp", stopBp); put("r15", r15); put("r60", r60)
        put("vs", vs); put("flow", flow); entry?.let { put("entry", it) }; put("hit", hit); r?.let { put("r", it) }; put("done", done)
        closed?.let { put("closed", it) }; put("reason", reason); put("mode", mode); put("note", note); put("usdt", usdt); put("lev", lev)
        put("tradeOpen", tradeOpen); pnl?.let { put("pnl", it) }; put("tradeEnd", tradeEnd); tradeClosed?.let { put("tradeClosed", it) }
        put("recheck", recheck); liveEntry?.let { put("liveEntry", it) }
    }

    companion object {
        private fun JSONObject.d(k: String) = if (has(k)) getDouble(k) else null
        private fun JSONObject.l(k: String) = if (has(k)) getLong(k) else null
        fun from(o: JSONObject) = Sig(o.getString("sym"), o.getLong("ts"), o.getInt("side"), o.getDouble("price"), o.getDouble("atr"), o.getDouble("stopBp"),
            o.getDouble("r15"), o.getDouble("r60"), o.getDouble("vs"), o.getDouble("flow"), o.d("entry"), o.optInt("hit"), o.d("r"), o.optBoolean("done"),
            o.l("closed"), o.optString("reason"), o.optString("mode"), o.optString("note"), o.optDouble("usdt", 0.0), o.optInt("lev", 1),
            o.optBoolean("tradeOpen"), o.d("pnl"), o.optString("tradeEnd"), o.l("tradeClosed"), o.optLong("recheck"), o.d("liveEntry"),
            Plan(o.optBoolean("all"), o.optInt("stopX", 1).coerceAtLeast(1), o.optInt("hold", Spike.HOLD)))
    }
}

/** A real position on Binance that this app opened. */
class LiveTrade(
    val id: String, val sym: String, val side: Int, var qty: Double, var entry: Double, val stopBp: Double, val opened: Long,
    var pending: Boolean = true, var checks: Int = 0, var hasStop: Boolean = false, var tpsSent: Int = 0, var stage: Int = 0, var beStage: Int = 0,
    var beyond: Int = 0, var ending: String = "", val all: Boolean = false,
) {
    fun tp(k: Int) = entry * (1 + side * stopBp / 1e4 * Spike.TPS[k])
    fun toJson(): JSONObject = JSONObject().put("id", id).put("sym", sym).put("side", side).put("qty", qty).put("entry", entry).put("stopBp", stopBp)
        .put("opened", opened).put("pending", pending).put("checks", checks).put("hasStop", hasStop).put("tpsSent", tpsSent).put("stage", stage)
        .put("beStage", beStage).put("beyond", beyond).put("ending", ending).put("all", all)

    companion object {
        fun from(o: JSONObject) = LiveTrade(o.getString("id"), o.getString("sym"), o.getInt("side"), o.getDouble("qty"), o.getDouble("entry"),
            o.getDouble("stopBp"), o.getLong("opened"), o.optBoolean("pending"), o.optInt("checks"), o.optBoolean("hasStop"), o.optInt("tpsSent"),
            o.optInt("stage"), o.optInt("beStage"), o.optInt("beyond"), o.optString("ending"), o.optBoolean("all"))
    }
}

/**
 * Finds spikes on the 60 most traded coins every minute, trades them when Auto is on, and records the result of every signal.
 * PAPER trades use the backtest's own trade simulator on 1-minute bars. LIVE trades keep the stop and all three targets on Binance;
 * the phone moves the stop to the entry after target 1 and closes what is left after 60 minutes.
 * Keep ONE scanning instance alive (price history is in memory); others may read, save settings and close by hand.
 */
class ScalpBot(private val store: JsonStore, private val pauseMs: Long = 1000L) {
    companion object {
        private const val MIN = 60_000L
        private const val DAY = 86_400_000L
        private val LOCK = Any()
        private const val SIGS = "signals.json"; private const val LIVE = "live.json"; private const val STATE = "state.json"; private const val CFG = "scalp_cfg.json"
    }

    // ------------------------------------------------------------------ storage
    fun cfg(): ScalpCfg = ScalpCfg.from(store.readObj(CFG))
    fun saveCfg(c: ScalpCfg) = store.writeObj(CFG, c.toJson())
    private fun list(name: String): List<JSONObject> = store.readArr(name)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()
    fun signals(): List<Sig> = synchronized(LOCK) { list(SIGS).mapNotNull { runCatching { Sig.from(it) }.getOrNull() } }
    private fun saveSigs(l: List<Sig>) = store.writeArr(SIGS, JSONArray(l.takeLast(3000).map { it.toJson() }))
    fun liveTrades(): List<LiveTrade> = synchronized(LOCK) { list(LIVE).map { LiveTrade.from(it) } }
    private fun saveLive(l: List<LiveTrade>) = store.writeArr(LIVE, JSONArray(l.map { it.toJson() }))
    private fun state(): JSONObject = store.readObj(STATE) ?: JSONObject()
    private fun edit(f: (JSONObject) -> Unit) = state().let { f(it); store.writeObj(STATE, it) }
    fun paperEquity(): Double = state().optDouble("paperEquity", cfg().paperStart)
    private fun utcDay(now: Long) = now / DAY
    fun dayPnl(mode: String, now: Long): Double = state().let { if (it.optLong("day_$mode") == utcDay(now)) it.optDouble("dayPnl_$mode", 0.0) else 0.0 }
    private fun addPnl(mode: String, v: Double, now: Long) = edit {
        val d = if (it.optLong("day_$mode") == utcDay(now)) it.optDouble("dayPnl_$mode", 0.0) else 0.0
        it.put("day_$mode", utcDay(now)); it.put("dayPnl_$mode", d + v)
        if (mode == "paper") it.put("paperEquity", it.optDouble("paperEquity", cfg().paperStart) + v)
    }
    fun resetPaper(): Boolean = synchronized(LOCK) {
        val l = signals()
        if (l.any { it.tradeOpen && it.mode == "paper" }) return false
        edit { it.put("paperEquity", cfg().paperStart); it.remove("dayPnl_paper") }
        l.filter { it.mode == "paper" }.forEach { it.mode = ""; it.pnl = null; it.note = "paper account was reset" }
        saveSigs(l); true
    }

    private fun log(m: String) = store.log("INFO", m)
    private fun why(e: Exception) = (e as? BinanceException)?.msg ?: e.message ?: e.javaClass.simpleName
    /** True when Binance clearly refused the request, so nothing was executed. Timeouts and 5xx are "unknown". */
    private fun refused(e: Exception) = e is BinanceException && (e.status == 0 || (e.status in 400..499 && e.status != 408 && e.code != -1007))

    // ------------------------------------------------------------------ scanning
    private val hist = HashMap<String, HashMap<Long, Double>>()      // coin -> minute -> close
    private var lastMin = 0L
    private var scanned = 0L
    @Volatile var coins = 0; private set
    @Volatile var watch: List<Triple<String, Double, Double>> = emptyList(); private set     // coin, 15 min %, 60 min %

    private fun <A, B> par(l: List<A>, f: (A) -> B): List<B> {
        val ex = Executors.newFixedThreadPool(8)
        try { return ex.invokeAll(l.map { Callable { f(it) } }).map { try { it.get() } catch (e: java.util.concurrent.ExecutionException) { throw (e.cause as? Exception ?: e) } } }
        finally { ex.shutdown() }
    }

    /** The 60 USDT perpetuals with the highest volume on the previous UTC day (as in the backtest). Worked out once a day. */
    private fun universe(pub: Binance, now: Long): List<String> {
        val st = state(); val d = utcDay(now)
        if (st.optLong("uniDay") == d) st.optJSONArray("uni")?.let { a -> if (a.length() > 0) return (0 until a.length()).map { a.getString(it) } }
        val ok = pub.exchangeInfo(fresh = true).filterValues { it.optString("status") == "TRADING" && it.optString("contractType") in setOf("PERPETUAL", "TRADIFI_PERPETUAL") }.keys
            .filter { Regex("[A-Z0-9]+USDT").matches(it) }.toSet()
        val t = pub.ticker24h()
        val near = (0 until t.length()).map { t.getJSONObject(it) }.filter { it.getString("symbol") in ok }
            .sortedByDescending { it.getString("quoteVolume").toDouble() }.take(160).map { it.getString("symbol") }
        val vol = par(near) { s -> Bars.from(pub.klines(s, "1d", (d - 1) * DAY, 1)).let { b -> s to (if (b.size > 0 && b.t[0] == (d - 1) * DAY) b.v[0] else 0.0) } }
        val top = vol.sortedByDescending { it.second }.take(60).map { it.first }
        edit { it.put("uniDay", d); it.put("uni", JSONArray(top)) }
        hist.clear(); lastMin = 0
        return top
    }

    /** Spikes on the bar that has just closed. Full bars are downloaded only for coins that are close to one, to save mobile data. */
    private fun scan(pub: Binance, now: Long, plan: Plan): List<Sig> {
        val t = now / MIN * MIN; val min = t / MIN - 1                       // min = number of the newest closed minute
        if (scanned == min) return emptyList()
        val uni = universe(pub, now); coins = uni.size
        if (lastMin == min - 1 && hist.isNotEmpty()) {
            val px = pub.prices()
            for (s in uni) px[s]?.let { hist.getOrPut(s) { HashMap() }[min] = it }
        } else {
            hist.clear()
            par(uni) { s -> s to Bars.from(pub.klines(s, "1m", null, 75)).closedBy(t, MIN) }.forEach { (s, b) ->
                hist[s] = HashMap<Long, Double>().also { m -> for (i in 0 until b.size) m[b.t[i] / MIN] = b.c[i] }
            }
        }
        lastMin = min; scanned = min
        hist.values.forEach { m -> m.keys.removeAll { it < min - 70 } }
        val mv = uni.mapNotNull { s ->
            val h = hist[s] ?: return@mapNotNull null; val c = h[min] ?: return@mapNotNull null
            Triple(s, h[min - 15]?.let { (c / it - 1) * 100 } ?: 0.0, h[min - 60]?.let { (c / it - 1) * 100 } ?: 0.0)
        }.sortedByDescending { max(abs(it.second) / 5, abs(it.third) / 8) }
        watch = mv.take(8)
        if (min % 1440 !in 60 until 1370) return emptyList()                // hours that were backtested: 01:00 to 22:50 UTC
        val last = state().optJSONObject("last") ?: JSONObject()
        var btc: Bars? = null
        val out = ArrayList<Sig>()
        for ((s, a, b) in mv) {
            if (abs(a) < 4.0 && abs(b) < 6.5) continue
            if (min * MIN - last.optLong(s) < 60 * MIN) continue            // one spike per coin per hour
            try {
                var m = Bars.from(pub.klines(s, "1m", null, 99)).closedBy(t, MIN)
                if (m.size > 0 && m.t[m.size - 1] != min * MIN) { if (pauseMs > 0) Thread.sleep(pauseMs); m = Bars.from(pub.klines(s, "1m", null, 99)).closedBy(t, MIN) }
                if (m.size == 0 || m.t[m.size - 1] != min * MIN || Spike.direction(m) == 0) continue
                fun ctx(x: String) = Bars.from(pub.klines(x, "5m", null, 320)).closedBy(t, 5 * MIN).let { it.range(max(0, it.size - 289), it.size) }
                val sp = Spike.evaluate(m, ctx(s), btc ?: ctx("BTCUSDT").also { btc = it }) ?: continue
                last.put(s, min * MIN)
                if (sp.fails.isNotEmpty()) { log("$s spike ignored: ${sp.fails.joinToString()}"); continue }
                out += Sig(s, min * MIN, sp.side, sp.price, sp.atr, sp.stopBp * plan.stopX, sp.r15, sp.r60, sp.vs, sp.flow, plan = plan)
            } catch (e: Exception) { store.log("WARN", "$s: ${why(e)}") }
        }
        edit { it.put("last", last) }
        return out
    }

    // ------------------------------------------------------------------ main step (once a minute)
    fun step(mode: String, api: Binance, pub: Binance): List<Event> = synchronized(LOCK) {
        val ev = ArrayList<Event>(); val now = pub.nowMs(); var err: Exception? = null
        fun part(f: () -> Unit) { try { f() } catch (e: Exception) { err = err ?: e } }
        part { manage(api, pub, now, ev) }                                   // real money first
        part {
            for (s in scan(pub, now, cfg().plan(mode))) {
                saveSigs(signals() + s)                                      // recorded before anything else can fail
                val c = cfg()
                val w = if (!c.auto) "Auto was off" else try { if (mode == "live") openLive(c, s, api, pub, ev) else openPaper(c, s, now) } catch (e: Exception) { why(e) }
                put(s.also { if (w != null) it.note = w })
                log("SIGNAL ${s.sideTxt} ${s.sym} at ${Fmt.p(s.price)}" + (w?.let { ", not traded: $it" } ?: ""))
                ev += if (w == null) Event("open", "${mode.uppercase()} ${s.sideTxt} ${s.sym}", "${Fmt.f2(s.usdt)} USDT at ${s.lev}x  -  entry ${Fmt.p(s.base)}  ${tps(s)}  SL ${Fmt.p(s.sl)}", true, s.id)
                else Event("signal", "Signal: ${s.sideTxt} ${s.sym}", "Not traded: $w.  Entry ${Fmt.p(s.price)}  ${tps(s)}  SL ${Fmt.p(s.sl)}", false, s.id)
            }
        }
        part { resolve(pub, now, ev) }
        part { recheck(api, now) }
        if (ev.isEmpty()) err?.let { throw it } else err?.let { store.log("ERROR", why(it)) }
        ev
    }

    /** Only the real positions (every few seconds while one is open). */
    fun watchLive(api: Binance, pub: Binance): List<Event> = synchronized(LOCK) { ArrayList<Event>().also { manage(api, pub, pub.nowMs(), it) } }

    private fun tps(s: Sig) = (0 until s.plan.n).joinToString("  ") { "TP${it + 1} ${Fmt.p(s.tp(it))}" }

    /** Bars of a signal from its entry. A long hold uses 1m bars for the first 46 to 60 minutes and 15m bars after that, as in the backtest. */
    private fun bars(pub: Binance, s: Sig, now: Long, forming: Boolean = false): Bars {
        val start = s.ts + MIN; val a = Bars.from(pub.klines(s.sym, "1m", start, 70)).let { if (forming) it else it.closedBy(now, MIN) }
        val q = 15 * MIN; val cut = (start / q + 1) * q + 45 * MIN
        if (s.plan.hold <= Spike.HOLD || now < cut) return a
        return a.range(0, a.t.count { it < cut }) + Bars.from(pub.klines(s.sym, "15m", cut, 700))     // the newest one is still forming: its high and low already happened
    }
    /** Net result in bp; a long hold also pays or receives funding. */
    private fun net(pub: Binance, s: Sig, x: Sim, end: Long) = if (s.plan.hold > Spike.HOLD) x.bp - s.side * pub.fundingSum(s.sym, s.ts + MIN, end) * 1e4 else x.bp

    private fun put(s: Sig) { val l = signals().toMutableList(); val i = l.indexOfLast { it.id == s.id }; if (i >= 0) l[i] = s else l += s; saveSigs(l) }

    /** Results of signals from real 1-minute bars. Works after the phone was off too: the bars are read from the signal's start. */
    private fun resolve(pub: Binance, now: Long, ev: MutableList<Event>) {
        val l = signals(); val open = l.filter { !it.done }
        if (open.isEmpty()) return
        for (s in open) try {
            val b = bars(pub, s, now)
            val x = Sim.run(b, s.side, s.baseStop, s.atr, s.plan, now) ?: continue
            val was = s.hit
            s.entry = x.entry; s.hit = x.hit; s.r = x.r; s.reason = x.reason; s.done = x.done
            var bp = x.bp
            if (x.done) {
                val i = x.exitBar; val len = if (i + 1 < b.size) b.t[i + 1] - b.t[i] else if (i > 0) b.t[i] - b.t[i - 1] else MIN
                s.closed = min(now, b.t[i] + len); bp = net(pub, s, x, s.closed!!); s.r = bp / s.stopBp
            }
            if (s.mode == "paper" && s.tradeOpen) {
                if (x.hit > was && !x.done) ev += Event("tp", "TP${x.hit} hit: ${s.sym}", "Stop is now at the entry. Paper trade.", false, s.id)
                if (x.done) endPaper(s, bp, x.reason, now, ev)
            }
        } catch (e: Exception) { store.log("WARN", "Result of ${s.sym}: ${why(e)}") }
        saveSigs(l)
    }

    // ------------------------------------------------------------------ size
    private class Size(val usdt: Double, val lev: Int)

    /** Position value so that the stop loses about riskUsdt; throws the reason when it cannot be traded. */
    private fun size(c: ScalpCfg, s: Sig, f: Filters, open: Int, day: Double, avail: Double): Size {
        if (open >= c.maxOpen) throw UserError("${c.maxOpen} trades are already open")
        if (day <= -c.dailyLoss) throw UserError("today's loss limit is reached")
        val want = min(c.riskUsdt / (s.stopBp / 1e4), c.maxUsdt)
        val floor = max(f.minNotional, f.minQty * s.price / (if (s.plan.all) 1.0 else 0.3)) * 1.05      // each target needs at least the smallest order
        if (want < floor) throw UserError("Binance's smallest usable size is ${Fmt.f2(floor)} USDT, your settings allow ${Fmt.f2(want)}")
        val lev = min(c.maxLev, floor(100 / (s.stopBp / 100 * 1.15 + 2)).toInt()).coerceAtLeast(1)     // liquidation stays beyond the stop
        if (want / lev > avail) throw UserError("free margin is ${Fmt.f2(avail)} USDT, ${Fmt.f2(want / lev)} is needed")
        return Size(want, lev)
    }

    // ------------------------------------------------------------------ paper
    private fun openPaper(c: ScalpCfg, s: Sig, now: Long): String? {
        val open = signals().filter { it.mode == "paper" && it.tradeOpen }
        if (open.any { it.sym == s.sym && (it.plan.hold > Spike.HOLD || s.plan.hold > Spike.HOLD) }) return "${s.sym} is already open"
        val z = size(c, s, Filters(0.0, 0.0, 0.0, 5.0), open.size, dayPnl("paper", now), paperEquity() - open.sumOf { it.usdt / it.lev })
        s.mode = "paper"; s.usdt = z.usdt; s.lev = z.lev; s.tradeOpen = true
        return null
    }

    private fun endPaper(s: Sig, bp: Double, reason: String, now: Long, ev: MutableList<Event>) {
        val pnl = bp / 1e4 * s.usdt
        s.tradeOpen = false; s.pnl = pnl; s.tradeEnd = reason; s.tradeClosed = s.closed ?: now
        addPnl("paper", pnl, now); closedEvent(s, ev)
    }

    private fun closedEvent(s: Sig, ev: MutableList<Event>) {
        log("CLOSED ${s.mode} ${s.sideTxt} ${s.sym}: ${s.tradeEnd}, ${Fmt.s2(s.pnl ?: 0.0)} USDT")
        ev += Event("close", "Closed ${s.sym}: ${Fmt.s2(s.pnl ?: 0.0)} USDT", "${s.mode.uppercase()} ${s.sideTxt}  -  ${s.tradeEnd}", true, s.id)
    }

    // ------------------------------------------------------------------ live
    private fun put(t: LiveTrade) { val l = liveTrades().toMutableList(); val i = l.indexOfFirst { it.id == t.id }; if (i >= 0) l[i] = t else l += t; saveLive(l) }
    private fun drop(t: LiveTrade) = saveLive(liveTrades().filter { it.id != t.id })
    private fun exitSide(t: LiveTrade) = if (t.side > 0) "SELL" else "BUY"

    /** Quantity that should be left after target 1, 2, 3. */
    private fun left(pub: Binance, t: LiveTrade): DoubleArray {
        if (t.all) return DoubleArray(3)
        val a = pub.fmtQty(t.sym, t.qty * Spike.SHARE[0]).first; val b = pub.fmtQty(t.sym, t.qty * Spike.SHARE[1]).first
        return doubleArrayOf(t.qty - a, t.qty - a - b, 0.0)
    }

    private fun openLive(c: ScalpCfg, s: Sig, api: Binance, pub: Binance, ev: MutableList<Event>): String? {
        val now = pub.nowMs()
        if (now - s.ts > 3 * MIN) return "the signal is too old"
        if (api.positions().containsKey(s.sym)) return "you already hold ${s.sym}"
        if (api.openOrdersAll(s.sym).isNotEmpty()) return "you have open orders on ${s.sym}"
        val px = pub.markPrice(s.sym)
        val move = s.side * (px / s.price - 1) * 1e4
        if (move >= s.stopBp * Spike.TPS[0] || move <= -s.stopBp) return "the price has already moved too far"
        val z = size(c, s, pub.filters(s.sym), liveTrades().size, dayPnl("live", now), api.equity().second)
        val (qty, q) = pub.fmtQty(s.sym, z.usdt / px)
        api.setMarginType(s.sym, "ISOLATED"); api.setLeverage(s.sym, z.lev)
        val t = LiveTrade(s.id, s.sym, s.side, qty, px, s.stopBp, now, all = s.plan.all)
        put(t)                                                               // written first: a crash right after the order cannot lose the position
        s.mode = "live"; s.usdt = qty * px; s.lev = z.lev; s.tradeOpen = true; put(s)
        try {
            val r = api.marketOrder(s.sym, if (s.side > 0) "BUY" else "SELL", q)
            r.optString("avgPrice").toDoubleOrNull()?.takeIf { it > 0 }?.let { t.entry = it }
            r.optString("executedQty").toDoubleOrNull()?.takeIf { it > 0 }?.let { t.qty = it }
            filled(t, s)
        } catch (e: Exception) {
            if (refused(e)) { drop(t); s.mode = ""; s.usdt = 0.0; s.tradeOpen = false; return why(e) }
            store.log("WARN", "${s.sym}: order result unknown (${why(e)}), checking the account")
            if (pauseMs > 0) Thread.sleep(pauseMs)
            val p = runCatching { api.positions()[s.sym] }.getOrNull()
            if (p != null) { adopt(t, p); filled(t, s) }                     // else the next checks decide
        }
        if (!t.pending) protect(t, s, api, pub, now, ev)
        return null
    }

    private fun adopt(t: LiveTrade, p: JSONObject) {
        t.qty = abs(p.getString("positionAmt").toDouble()); p.optString("entryPrice").toDoubleOrNull()?.takeIf { it > 0 }?.let { t.entry = it }
    }
    private fun filled(t: LiveTrade, s: Sig) { t.pending = false; s.liveEntry = t.entry; s.usdt = t.qty * t.entry; put(t); put(s) }

    /** Stop and targets on Binance. Stop refused -> close. Unanswered -> tried again. A missing target is done by the phone (see manage). */
    private fun protect(t: LiveTrade, s: Sig, api: Binance, pub: Binance, now: Long, ev: MutableList<Event>) {
        if (!t.hasStop) try {
            api.closeTrigger(t.sym, exitSide(t), "STOP_MARKET", pub.fmtPrice(t.sym, t.entry * (1 - t.side * t.stopBp / 1e4)).second)
            t.hasStop = true; put(t)
        } catch (e: Exception) {
            if (!refused(e)) { store.log("WARN", "${t.sym}: stop not confirmed (${why(e)}), trying again"); return }
            if ((e as? BinanceException)?.code == -4130) { t.hasStop = true; put(t) }        // it is already there (an earlier try went through)
            else {
                store.log("ERROR", "${t.sym}: stop refused (${why(e)}), closing for safety")
                try { closeLive(t, s, api, pub, now, "Binance refused the stop", ev) } catch (e2: Exception) {
                    ev += Event("error", "${t.sym} has NO stop", "The stop was refused and closing failed (${why(e2)}). The app keeps trying; check it in Binance.", true, t.id)
                }
                return
            }
        }
        val rem = left(pub, t); var prev = t.qty
        for (k in 0 until (if (t.all) 1 else 3)) {
            val q = pub.fmtQty(t.sym, prev - rem[k] + 1e-12); prev = rem[k]
            if (k < t.tpsSent) continue
            try { api.reduceTrigger(t.sym, exitSide(t), "TAKE_PROFIT_MARKET", pub.fmtPrice(t.sym, t.tp(k)).second, q.second) }
            catch (e: Exception) { store.log("WARN", "${t.sym}: TP${k + 1} order not confirmed (${why(e)}), the phone will watch it") }
            t.tpsSent = if (t.all) 3 else k + 1; put(t)
        }
    }

    private fun manage(api: Binance, pub: Binance, now: Long, ev: MutableList<Event>) {
        val l = liveTrades()
        if (l.isEmpty()) return
        val pos = api.positions()                                            // a failed read throws: nothing is ever closed on a guess
        for (t in l) try { one(t, pos[t.sym], api, pub, now, ev) } catch (e: Exception) { store.log("ERROR", "${t.sym}: ${why(e)} (will try again)") }
    }

    private fun one(t: LiveTrade, p: JSONObject?, api: Binance, pub: Binance, now: Long, ev: MutableList<Event>) {
        val s = signals().lastOrNull { it.id == t.id } ?: Sig(t.sym, t.opened, t.side, t.entry, 0.0, t.stopBp, 0.0, 0.0, 0.0, 0.0, mode = "live", tradeOpen = true)
        val amt = (p?.getString("positionAmt")?.toDouble() ?: 0.0) * t.side
        if (t.pending) {
            if (amt <= 0) {
                if (++t.checks >= 3) { drop(t); s.mode = ""; s.tradeOpen = false; s.note = "the order did not go through"; put(s) } else put(t)
                return
            }
            adopt(t, p!!); filled(t, s)
        }
        if (amt <= 0) { finish(t, s, api, now, t.ending.ifEmpty { if (t.all) "" else if (t.stage == 2) "TP3 or stop at entry" else if (t.stage == 1) "TP1, then closed on Binance" else "Stop, or closed by hand" }, amt == 0.0, ev); return }
        if (!t.hasStop || t.tpsSent < 3) { protect(t, s, api, pub, now, ev); if (liveTrades().none { it.id == t.id }) return }
        if (now - t.opened >= Spike.HOLD * MIN) { closeLive(t, s, api, pub, now, if (t.stage == 0) "60 minutes" else "TP${t.stage}, then 60 minutes", ev); return }
        val rem = left(pub, t); val half = pub.filters(t.sym).step / 2
        val before = t.stage
        while (t.stage < 2 && amt <= rem[t.stage] + half) t.stage++
        if (t.stage > before) { s.hit = max(s.hit, t.stage); t.beyond = 0; put(t); put(s); ev += Event("tp", "TP${t.stage} hit: ${t.sym}", "Moving the stop to the entry.", true, t.id) }
        val mark = p!!.optString("markPrice").toDoubleOrNull()?.takeIf { it > 0 } ?: pub.markPrice(t.sym)
        if (t.stage >= 1) {
            if (t.side * (mark - t.entry) <= 0) { closeLive(t, s, api, pub, now, "TP${t.stage}, then stop at entry", ev); return }
            if (t.beStage < t.stage) try {
                // a second stop at the entry; the first one stays behind it, so there is never a moment without a stop
                api.reduceTrigger(t.sym, exitSide(t), "STOP_MARKET", pub.fmtPrice(t.sym, t.entry).second, pub.fmtQty(t.sym, amt).second)
                t.beStage = t.stage; put(t)
            } catch (e: Exception) {
                store.log("WARN", "${t.sym}: stop at entry not confirmed (${why(e)}), the phone is watching the price")
                if (refused(e)) { t.beStage = t.stage; put(t) }
            }
        }
        if (t.side * (mark - t.tp(t.stage)) >= 0) {                          // past a target for two checks and Binance has not closed that part
            if (++t.beyond >= 2) {
                if (t.stage == 2 || t.all) { closeLive(t, s, api, pub, now, if (t.all) "TP1" else "TP3", ev); return }
                val q = pub.fmtQty(t.sym, amt - rem[t.stage])
                if (q.first > 0) api.marketOrder(t.sym, exitSide(t), q.second, reduceOnly = true)
                t.beyond = 0
            }
            put(t)
        } else if (t.beyond != 0) { t.beyond = 0; put(t) }
    }

    private fun closeLive(t: LiveTrade, s: Sig, api: Binance, pub: Binance, now: Long, reason: String, ev: MutableList<Event>) {
        t.ending = reason; put(t)
        val amt = (api.positions()[t.sym]?.getString("positionAmt")?.toDouble() ?: 0.0) * t.side       // close what is really there
        if (amt > 0) api.marketOrder(t.sym, exitSide(t), pub.fmtQty(t.sym, amt).second, reduceOnly = true)
        finish(t, s, api, now, reason, amt >= 0, ev)
    }

    private fun finish(t: LiveTrade, s: Sig, api: Binance, now: Long, reason: String, flat: Boolean, ev: MutableList<Event>) {
        if (flat) api.cancelAll(t.sym)                                       // stops go only after the position is gone
        if (pauseMs > 0) Thread.sleep(pauseMs * 2)                           // Binance books the income a moment later
        val pnl = runCatching { api.incomeSince(t.sym, t.opened - 1000) }.getOrNull()
        s.tradeOpen = false; s.pnl = pnl ?: 0.0; s.tradeEnd = reason.ifEmpty { if (pnl == null) "Closed on Binance" else if (pnl > 0) "TP1" else "Stop, or closed by hand" }; s.tradeClosed = now; s.recheck = now + MIN
        drop(t); put(s); addPnl("live", s.pnl!!, now); closedEvent(s, ev)
    }

    /** A minute after a live close, read the income once more so the recorded P&L is final. */
    private fun recheck(api: Binance, now: Long) {
        for (s in signals().filter { it.recheck in 1..now }) {
            if (liveTrades().any { it.sym == s.sym }) continue
            val v = api.incomeSince(s.sym, s.ts + MIN - 1000)
            addPnl("live", v - (s.pnl ?: 0.0), now); s.pnl = v; s.recheck = 0; put(s)
        }
    }

    // ------------------------------------------------------------------ by hand
    fun close(id: String, api: Binance, pub: Binance): String = synchronized(LOCK) {
        val s = signals().lastOrNull { it.id == id && it.tradeOpen } ?: throw UserError("That trade is already closed.")
        val ev = ArrayList<Event>(); val now = pub.nowMs()
        if (s.mode == "live") closeLive(liveTrades().firstOrNull { it.id == id } ?: throw UserError("That trade is already closed."), s, api, pub, now, "Closed by you", ev)
        else {
            val x = Sim.run(bars(pub, s, now, forming = true), s.side, s.baseStop, s.atr, s.plan, now) ?: throw UserError("The trade has just started, try again in a minute.")
            endPaper(s, net(pub, s, x, now), "Closed by you", now, ev); s.tradeClosed = now; put(s)
        }
        ev.lastOrNull()?.title ?: "Closed"
    }
}