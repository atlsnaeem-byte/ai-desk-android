package pk.aidesk.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// ------------------------------------------------------------------ Binance copy-trading public data
class LeadPos(val symbol: String, val side: String, val amt: Double, val entry: Double, val mark: Double, val lev: Int, val notional: Double)

class LeadDetail(val name: String, val margin: Double, val show: Boolean, val status: String, val slots: String)

/** Public Binance copy-trading endpoints (the data the Binance web page shows). Every call returns null on failure. */
object Bapi : LeaderFeed {
    private const val BASE = "https://www.binance.com/bapi/futures/v1/friendly/future/copy-trade/"

    private fun http(method: String, url: String, body: String? = null): JSONObject? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 10_000; c.readTimeout = 10_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0")
        c.setRequestProperty("Content-Type", "application/json")
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        try {
            if (c.responseCode != 200) null
            else JSONObject(c.inputStream.bufferedReader().use { it.readText() }).takeIf { it.optString("code") == "000000" }
        } finally { c.disconnect() }
    } catch (e: Exception) { null }

    private fun q(pid: String) = "portfolioId=" + URLEncoder.encode(pid, "UTF-8")

    /** "SYM|LONG" -> position, or null if the read failed (never treat a failed read as "no positions"). */
    override fun positions(pid: String): Map<String, LeadPos>? {
        val a = http("GET", BASE + "lead-data/positions?" + q(pid))?.optJSONArray("data") ?: return null
        if (a.length() == 0) return null           // a real reply lists every symbol (hundreds of rows)
        val out = LinkedHashMap<String, LeadPos>()
        for (i in 0 until a.length()) {
            val x = a.getJSONObject(i)
            val amt = x.optString("positionAmount").toDoubleOrNull() ?: 0.0
            if (amt == 0.0) continue
            val ps = x.optString("positionSide", "BOTH")
            val side = if (ps == "LONG" || ps == "SHORT") ps else if (amt > 0) "LONG" else "SHORT"
            val sym = x.getString("symbol")
            out["$sym|$side"] = LeadPos(sym, side, abs(amt), x.optString("entryPrice").toDoubleOrNull() ?: 0.0,
                x.optString("markPrice").toDoubleOrNull() ?: 0.0, x.optString("leverage").toDoubleOrNull()?.toInt() ?: 1,
                abs(x.optString("notionalValue").toDoubleOrNull() ?: 0.0))
        }
        return out
    }

    override fun detail(pid: String): LeadDetail? {
        val d = http("GET", BASE + "lead-portfolio/detail?" + q(pid))?.optJSONObject("data") ?: return null
        return LeadDetail(d.optString("nickname").ifEmpty { pid.takeLast(6) }, d.optString("marginBalance").toDoubleOrNull() ?: 0.0,
            d.optBoolean("positionShow", false), d.optString("status"),
            "${d.optInt("currentCopyCount")}/${d.optInt("maxCopyCount")}")
    }

    override fun history(pid: String): List<JSONObject> {
        val body = JSONObject().put("pageNumber", 1).put("pageSize", 50).put("portfolioId", pid).put("sort", "OPENING").toString()
        val a = http("POST", BASE + "lead-portfolio/position-history", body)?.optJSONObject("data")?.optJSONArray("list") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    /** Accepts a portfolio id or a Binance lead-details link. */
    fun parseId(s: String): String? = Regex("(\\d{15,22})").find(s.trim())?.groupValues?.get(1)
}

// ------------------------------------------------------------------ config / state
class Leader(val id: String, val name: String, val enabled: Boolean, val note: String = "") {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("enabled", enabled).put("note", note)
    fun with(enabled: Boolean) = Leader(id, name, enabled, note)

    companion object {
        fun from(o: JSONObject) = Leader(o.getString("id"), o.optString("name", o.getString("id")), o.optBoolean("enabled", false), o.optString("note"))
    }
}

data class CopyCfg(
    val enabled: Boolean = false,
    val leaders: List<Leader> = DEFAULT_LEADERS,
    val sizeMult: Double = 1.0,
    val bumpToMin: Boolean = true,
    val maxNotional: Double = 30.0,
    val maxLev: Int = 5,
    val maxPositions: Int = 5,
    val maxExposureX: Double = 3.0,
    val followAdds: Boolean = true,
    val stopPct: Double = 15.0,
    val dailyLossPct: Double = 15.0,
    val pollSec: Int = 10,
    val paperStart: Double = 30.0,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled); put("leaders", JSONArray(leaders.map { it.toJson() })); put("sizeMult", sizeMult); put("bumpToMin", bumpToMin)
        put("maxNotional", maxNotional); put("maxLev", maxLev); put("maxPositions", maxPositions); put("maxExposureX", maxExposureX)
        put("followAdds", followAdds); put("stopPct", stopPct); put("dailyLossPct", dailyLossPct); put("pollSec", pollSec)
        put("paperStart", paperStart)
    }

    companion object {
        /** The 20 traders (25 Dec 2026 scan) whose copiers are in profit overall. The first 8 show their positions; the rest hide them. */
        val DEFAULT_LEADERS = listOf(
            Leader("4253504316155642624", "旺财不吃饼", false, "My pick · 772 days, copiers +1,197 USDT, 155 wins / 112 losses"),
            Leader("5097159892038704640", "IAmAzy", false, "Backup · 190 days, last 30 days +26%, copiers +518 USDT"),
            Leader("4751341070898456065", "SatoshiW", false, "428 days, copiers +1,199 USDT, recent trades about break-even"),
            Leader("5021576324585842176", "Crypto糖宝", false, "242 days, copiers +480 USDT, low return for a 19% drop"),
            Leader("4480185549170733825", "Carlson_555", false, "615 days, last 30 days +17.5%, copiers +11,421 USDT"),
            Leader("4601272841042714369", "RadicalTrading", false, "532 days, 35 wins / 0 losses: never closes a loss, careful"),
            Leader("4882735096799123968", "京吉", false, "Mostly BTC (needs max size 55+) · last 30 days -14.7%"),
            Leader("4965482140792366337", "ExecutorBTC", false, "BTC only (needs max size 55+) · trades rarely"),
            Leader("4995352820626030848", "ElroyMolly", false, "+351% in 90 days, but positions up to 11x balance"),
            Leader("5140120897920903168", "RocketTrader", false, "Copiers +216,318 USDT, but last 30 days -18%"),
            Leader("4648561235444262401", "Sky翊", false, "499 days, copiers +111,081 USDT"),
            Leader("5063499887967605249", "紫宫初雪", false, "Positions up to 12.7x balance"),
            Leader("4946457421040053760", "HeavyBot", false, "294 days, very small frequent trades"),
            Leader("5037679152959447809", "BTC远征", false, "Only 1 closed trade"),
            Leader("4546620064582182401", "ian-trade", false, "569 days, recent closed trades lost overall"),
            Leader("4552147201733391616", "荒天di", false, "566 days, 4 wins / 41 losses"),
            Leader("4286775714676474369", "小小的躺赢", false, "749 days, only 2 closed trades"),
            Leader("4790469828689935617", "bberry_777", false, "401 days, last 30 days -14%"),
            Leader("5105441994801342464", "智能操作Money2倍", false, "184 days, last 30 days +30%, 20% drop"),
            Leader("4740924716673131521", "做最优质的猫猫", false, "435 days, copiers about break-even"),
        )

        fun from(o: JSONObject?): CopyCfg {
            val d = CopyCfg(); o ?: return d
            return CopyCfg(o.optBoolean("enabled", d.enabled),
                o.optJSONArray("leaders")?.let { a -> (0 until a.length()).map { Leader.from(a.getJSONObject(it)) } } ?: d.leaders,
                o.optDouble("sizeMult", d.sizeMult), o.optBoolean("bumpToMin", d.bumpToMin), o.optDouble("maxNotional", d.maxNotional),
                o.optInt("maxLev", d.maxLev), o.optInt("maxPositions", d.maxPositions),
                o.optDouble("maxExposureX", d.maxExposureX),
                o.optBoolean("followAdds", d.followAdds), o.optDouble("stopPct", d.stopPct), o.optDouble("dailyLossPct", d.dailyLossPct),
                o.optInt("pollSec", d.pollSec), o.optDouble("paperStart", d.paperStart))
        }
    }
}

class CopyPos(
    val key: String, val leaderId: String, val leader: String, val symbol: String, val side: String,
    var qty: Double, var qty0: Double, var entry: Double, val lev: Int, val opened: Long, var entryFee: Double,
    val ratio: Double, val leaderEntry: Double, var leaderAmt: Double, val slipPct: Double?, var realized: Double = 0.0,
    /** live: the emergency stop is confirmed on Binance */ var hasStop: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key); put("leaderId", leaderId); put("leader", leader); put("symbol", symbol); put("side", side); put("qty", qty)
        put("qty0", qty0); put("entry", entry); put("lev", lev); put("opened", opened); put("entryFee", entryFee); put("ratio", ratio)
        put("leaderEntry", leaderEntry); put("leaderAmt", leaderAmt); slipPct?.let { put("slipPct", it) }; put("realized", realized); put("hasStop", hasStop)
    }

    companion object {
        fun from(o: JSONObject) = CopyPos(o.getString("key"), o.getString("leaderId"), o.getString("leader"), o.getString("symbol"),
            o.getString("side"), o.getDouble("qty"), o.optDouble("qty0", o.getDouble("qty")), o.getDouble("entry"), o.getInt("lev"),
            o.getLong("opened"), o.optDouble("entryFee", 0.0), o.getDouble("ratio"), o.optDouble("leaderEntry", 0.0),
            o.optDouble("leaderAmt", 0.0), if (o.has("slipPct")) o.getDouble("slipPct") else null, o.optDouble("realized", 0.0), o.optBoolean("hasStop", true))
    }
}

class CopyState(var paperEquity: Double, val copies: MutableMap<String, CopyPos> = linkedMapOf(),
                var day: String = "", var dayStart: Double? = null, var dayPnl: Double = 0.0) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("paperEquity", paperEquity); put("day", day); put("dayPnl", dayPnl); dayStart?.let { put("dayStart", it) }
        put("copies", JSONObject().also { o -> copies.forEach { (k, v) -> o.put(k, v.toJson()) } })
    }

    companion object {
        fun from(o: JSONObject?, start: Double): CopyState {
            o ?: return CopyState(start)
            val c = o.optJSONObject("copies")
            return CopyState(o.optDouble("paperEquity", start),
                c?.keys()?.asSequence()?.associateWith { CopyPos.from(c.getJSONObject(it)) }?.toMutableMap() ?: linkedMapOf(),
                o.optString("day"), if (o.has("dayStart")) o.getDouble("dayStart") else null, o.optDouble("dayPnl", 0.0))
        }
    }
}

class CopyDone(val leader: String, val symbol: String, val side: String, val entry: Double, val exit: Double, val leaderEntry: Double,
               val slipPct: Double?, val delayS: Double?, val lev: Int, val opened: Long, val closed: Long, val reason: String,
               val pnl: Double, val retPct: Double) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("leader", leader); put("symbol", symbol); put("side", side); put("entry", entry); put("exit", exit); put("leaderEntry", leaderEntry)
        slipPct?.let { put("slipPct", it) }; delayS?.let { put("delayS", it) }; put("lev", lev); put("opened", opened); put("closed", closed)
        put("reason", reason); put("pnl", pnl); put("retPct", retPct)
    }

    companion object {
        fun from(o: JSONObject) = CopyDone(o.getString("leader"), o.getString("symbol"), o.getString("side"), o.getDouble("entry"),
            o.getDouble("exit"), o.optDouble("leaderEntry", 0.0), if (o.has("slipPct")) o.getDouble("slipPct") else null,
            if (o.has("delayS")) o.getDouble("delayS") else null, o.optInt("lev", 1), o.getLong("opened"), o.getLong("closed"),
            o.getString("reason"), o.getDouble("pnl"), o.optDouble("retPct", 0.0))
    }
}

/** What the copy bot needs from storage (an interface so the bot can be unit-tested without Android). */
interface CopyStore {
    fun readObj(name: String): JSONObject?
    fun writeObj(name: String, o: JSONObject)
    fun readArr(name: String): JSONArray?
    fun writeArr(name: String, a: JSONArray)
    fun log(level: String, msg: String)
}

/** Where leader positions come from (Binance in the app, a fake in tests). */
interface LeaderFeed {
    fun positions(pid: String): Map<String, LeadPos>?
    fun detail(pid: String): LeadDetail?
    fun history(pid: String): List<JSONObject>
}

// ------------------------------------------------------------------ bot
/**
 * Mirrors leaders' PUBLIC positions: new position -> open the same coin + side; leader reduces -> reduce by the same
 * fraction; leader closes -> close. Positions a leader already held when following started are skipped.
 * Keep ONE instance alive (the baseline lives in memory).
 *
 * Live-money rules: a copy is written to storage the moment its order is accepted, an order with an unknown result
 * (timeout / 5xx) is checked against the account, every copy has a stop on Binance (retried until it is there), and an
 * error with one trader never stops the others from being managed.
 */
class CopyBot(private val store: CopyStore, private val feed: LeaderFeed = Bapi, private val pauseMs: Long = 1000L) {
    companion object {
        private const val FEE = 0.0005
        private const val SLIP = 0.05
        private const val MAX_GAP = 5 * 60_000L
        private val STEP_LOCK = Any()
    }

    private val baseline = HashMap<String, MutableSet<String>>()
    private val caps = HashMap<String, Double>()
    private var capsAt = 0L
    private val fails = HashMap<String, Int>()
    private var lastMode: String? = null
    /** Last time a followed trader was seen. After a gap (phone offline) trades opened meanwhile are not chased. */
    private val seenAt = HashMap<String, Long>()

    fun cfg(): CopyCfg = CopyCfg.from(store.readObj("copy_cfg.json"))
    fun saveCfg(c: CopyCfg) = store.writeObj("copy_cfg.json", c.toJson())
    fun state(mode: String): CopyState = CopyState.from(store.readObj("copy_state_$mode.json"), cfg().paperStart)
    private fun saveState(mode: String, s: CopyState) = store.writeObj("copy_state_$mode.json", s.toJson())
    fun journal(mode: String): List<CopyDone> = store.readArr("copy_journal_$mode.json")?.let { a ->
        (0 until a.length()).mapNotNull { runCatching { CopyDone.from(a.getJSONObject(it)) }.getOrNull() }
    } ?: emptyList()
    private fun addJournal(mode: String, d: CopyDone) =
        store.writeArr("copy_journal_$mode.json", JSONArray((journal(mode) + d).takeLast(2000).map { it.toJson() }))

    /** Paper account back to its start money. Only when no paper copy is open. */
    fun resetPaper(): Boolean = synchronized(STEP_LOCK) {
        if (state("paper").copies.isNotEmpty()) return false
        saveState("paper", CopyState(cfg().paperStart)); store.writeArr("copy_journal_paper.json", JSONArray()); true
    }

    /** Forget which leader positions were "already open" (e.g. after enabling a leader or switching mode). */
    fun resetBaseline(leaderId: String? = null) = synchronized(STEP_LOCK) {
        if (leaderId == null) baseline.clear() else baseline.remove(leaderId); Unit
    }

    private fun log(msg: String) = store.log("INFO", "Copy: $msg")
    private fun why(e: Exception) = (e as? BinanceException)?.msg ?: e.message ?: e.javaClass.simpleName

    /** True when Binance clearly refused the request, so nothing was executed. Timeouts and 5xx are "unknown". */
    private fun refused(e: Exception) = e is BinanceException && (e.status == 0 || (e.status in 400..499 && e.status != 408 && e.code != -1007))

    /** One poll. Shares a lock with closeManual (the UI and the background service use different instances). */
    fun step(mode: String, api: Binance, pub: Binance): List<Event> = synchronized(STEP_LOCK) { stepLocked(mode, api, pub) }

    /** Close one copy now at market. ck = key in CopyState.copies. */
    fun closeManual(mode: String, api: Binance, pub: Binance, ck: String): String = synchronized(STEP_LOCK) {
        val st = state(mode)
        val cp = st.copies[ck] ?: throw UserError("That copy is already closed.")
        val ev = ArrayList<Event>()
        try { reduce(mode, st, api, pub, ck, cp, cp.qty, "closed by you", api.nowMs(), ev) } finally { saveState(mode, st) }
        ev.firstOrNull()?.let { it.title + "  " + it.text } ?: "Closed ${cp.symbol}"
    }

    private fun stepLocked(mode: String, api: Binance, pub: Binance): List<Event> {
        val c = cfg()
        val st = state(mode)
        val ev = mutableListOf<Event>()
        if (lastMode != mode) { baseline.clear(); lastMode = mode; capsAt = 0 }
        if (!c.enabled && st.copies.isEmpty()) { baseline.clear(); return ev }
        val live = mode != "paper"
        val now = api.nowMs()
        if (System.currentTimeMillis() - capsAt > 30 * 60_000L) {
            capsAt = System.currentTimeMillis()
            for (l in c.leaders.filter { it.enabled }) feed.detail(l.id)?.let { caps[l.id] = it.margin }
        }
        val livePos = if (live) api.positions() else emptyMap()
        try {
            emergency(mode, c, st, api, pub, now, livePos, ev)
            for (l in c.leaders) {
                if (!c.enabled || !l.enabled) {
                    baseline.remove(l.id)                 // switched on again later = start fresh, no late copies
                    if (st.copies.values.none { it.leaderId == l.id }) continue
                }
                try {
                    follow(mode, c, st, api, pub, l, now, livePos, ev)
                } catch (e: Exception) {              // one trader's error must not stop the others
                    store.log("ERROR", "Copy ${l.name}: ${why(e)}")
                }
            }
            // a copy whose trader was removed from the list still follows that trader's exit
            for (id in st.copies.values.map { it.leaderId }.toSet() - c.leaders.map { it.id }.toSet()) {
                val name = st.copies.values.first { it.leaderId == id }.leader
                try { follow(mode, c, st, api, pub, Leader(id, name, false), now, livePos, ev) }
                catch (e: Exception) { store.log("ERROR", "Copy $name: ${why(e)}") }
            }
        } finally {
            saveState(mode, st)
        }
        return ev
    }

    private fun follow(mode: String, c: CopyCfg, st: CopyState, api: Binance, pub: Binance, l: Leader, now: Long,
                       livePos: Map<String, JSONObject>, ev: MutableList<Event>) {
        val mine = st.copies.filterValues { it.leaderId == l.id }
        val pos = feed.positions(l.id)
        if (pos == null) {
            val n = (fails[l.id] ?: 0) + 1; fails[l.id] = n
            if (n == 3 || n == 60) log("${l.name}: positions feed failing ($n times in a row); holding copies")
            if (n >= 60 && mine.isNotEmpty()) {
                val d = feed.detail(l.id)
                if (d != null && (!d.show || d.status != "ACTIVE"))
                    for ((ck, cp) in mine) reduce(mode, st, api, pub, ck, cp, cp.qty, "leader hid positions / stopped leading", now, ev)
                else if (n == 60) ev += Event("error", "Copy: cannot see ${l.name}'s positions",
                    "Binance has not answered for a while. ${mine.size} open cop${if (mine.size == 1) "y" else "ies"} will NOT close with the trader until it does. " +
                        "Check them, or close them yourself.", true, mine.values.first().symbol)
            }
            return
        }
        fails[l.id] = 0
        val active = c.enabled && l.enabled
        if (active && now - (seenAt[l.id] ?: now) > MAX_GAP) baseline.remove(l.id)
        if (active) seenAt[l.id] = now else seenAt.remove(l.id)
        val base = baseline[l.id]
        if (base == null && active) {
            baseline[l.id] = pos.keys.toMutableSet()
            log("${l.name}: ${pos.size} position(s) already open, not copied: ${pos.keys.joinToString().ifEmpty { "-" }}")
        } else base?.retainAll(pos.keys)                 // after the leader closes a baseline position, a re-open counts
        for ((ck, cp) in mine) {                        // exits first, also right after a restart
            if (ck !in st.copies) continue
            try {
                val lp = pos[cp.key]
                if (lp == null) { reduce(mode, st, api, pub, ck, cp, cp.qty, "leader closed", now, ev); continue }
                val target = lp.amt * cp.ratio
                val step = api.filters(cp.symbol).step
                if (lp.amt < cp.leaderAmt * 0.98 && cp.qty - target >= step) {
                    reduce(mode, st, api, pub, ck, cp, cp.qty - target, "leader reduced", now, ev)
                    cp.leaderAmt = lp.amt
                } else if (lp.amt > cp.leaderAmt * 1.02 && c.enabled && l.enabled && c.followAdds && target - cp.qty >= step)
                    add(mode, c, st, api, pub, cp, target - cp.qty)
                if (lp.amt > cp.leaderAmt) cp.leaderAmt = lp.amt      // small cuts add up until they reach 2%
            } catch (e: Exception) {
                store.log("ERROR", "Copy ${l.name} ${cp.symbol}: ${why(e)} (will try again)")
            }
        }
        if (base == null || !c.enabled || !l.enabled) return     // only exits are followed for switched-off leaders
        val held = st.copies.values.filter { it.leaderId == l.id }.map { it.key }.toSet()
        for ((key, lp) in pos) {
            if (key in base || key in held) continue
            base += key                                  // one attempt per leader position, never chase it later
            try {
                open(mode, c, st, api, pub, l, key, lp, now, livePos, ev)
            } catch (e: Exception) {
                store.log("ERROR", "Copy ${l.name} ${lp.symbol}: open failed: ${why(e)}")
                ev += Event("error", "Copy: ${lp.symbol} open failed", why(e), false, lp.symbol)
            }
        }
    }

    private fun equity(live: Boolean, st: CopyState, api: Binance): Pair<Double, Double> =
        if (live) api.equity() else st.paperEquity to st.paperEquity - st.copies.values.sumOf { it.qty * it.entry / it.lev }

    private fun open(mode: String, c: CopyCfg, st: CopyState, api: Binance, pub: Binance, l: Leader, key: String, lp: LeadPos,
                     now: Long, livePos: Map<String, JSONObject>, ev: MutableList<Event>) {
        val s = lp.symbol; val tag = "${l.name} $s ${lp.side}"
        val live = mode != "paper"
        fun skip(why: String, tell: Boolean = false) {
            log("$tag: skip, $why")
            if (tell) ev += Event("skip", "Not copied: ${lp.side} $s", "${l.name} opened it, but $why.", false, s)
        }
        if (st.copies.values.any { it.symbol == s } || s in livePos) return skip("you already hold $s")
        if (st.copies.size >= c.maxPositions) return skip("${c.maxPositions} copies are already open", true)
        val (eq, avail) = equity(live, st, api)
        val today = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()
        if (st.day != today) { st.day = today; st.dayStart = eq; st.dayPnl = 0.0 }
        if (st.dayPnl <= -c.dailyLossPct / 100 * (st.dayStart ?: eq)) return skip("today's loss limit is reached", true)
        val info = api.exchangeInfo()[s]
        if (info == null || info.optString("status") != "TRADING") return skip("$s is not tradable")
        val cap = caps[l.id] ?: feed.detail(l.id)?.margin?.also { caps[l.id] = it } ?: 0.0
        if (cap <= 0) return skip("the trader's capital is unknown")
        val price = pub.markPrice(s)
        val f = api.filters(s)
        var notional = (if (lp.notional > 0) lp.notional else lp.amt * price) * eq / cap * c.sizeMult
        val floor = max(f.minNotional, f.minQty * price) * 1.08
        if (floor > c.maxNotional)
            return skip("Binance's smallest $s order is about ${f2(floor)} USDT and your max size per copy is ${f2(c.maxNotional)}", true)
        if (notional < floor) {
            if (!c.bumpToMin) return skip("size ${f2(notional)} USDT is below Binance's minimum ${f2(floor)}", true)
            notional = floor
        }
        notional = min(notional, c.maxNotional)
        val openN = st.copies.values.sumOf { it.qty * it.entry }
        if (openN + notional > c.maxExposureX * eq) return skip("total exposure would pass ${c.maxExposureX}x your money", true)
        val lev = lp.lev.coerceIn(1, c.maxLev)
        if (notional / lev > avail) return skip("free margin ${f2(avail)} USDT is less than the ${f2(notional / lev)} needed", true)
        val (qty0, q) = api.fmtQty(s, notional / price)
        if (qty0 <= 0 || qty0 * price < f.minNotional) return skip("the rounded size is too small", true)
        val buy = lp.side == "LONG"; val dr = if (buy) 1 else -1
        var qty = qty0
        var entry = price * (1 + dr * SLIP / 100)
        if (!live) {
            st.paperEquity -= qty * entry * FEE
        } else {
            api.setMarginType(s, "ISOLATED"); api.setLeverage(s, lev)
            entry = price
            try {
                val r = api.marketOrder(s, if (buy) "BUY" else "SELL", q)
                r.optString("avgPrice").toDoubleOrNull()?.takeIf { it > 0 }?.let { entry = it }
                r.optString("executedQty").toDoubleOrNull()?.takeIf { it > 0 }?.let { qty = it }
            } catch (e: Exception) {
                if (refused(e)) throw e
                // no clear answer: the order may have been filled. Ask the account; if that fails too, track it as filled:
                // the next poll drops it when Binance shows no such position.
                store.log("WARN", "Copy $tag: order result unknown (${why(e)}), checking the account")
                val chk = lookup(api, s)
                if (chk.first) {
                    val p = chk.second ?: throw e
                    qty = abs(p.getString("positionAmt").toDouble())
                    p.optString("entryPrice").toDoubleOrNull()?.takeIf { it > 0 }?.let { entry = it }
                }
            }
        }
        val slip = if (lp.entry > 0) (entry / lp.entry - 1) * 100 * dr else null
        val ck = "${l.id}|$key"
        val cp = CopyPos(key, l.id, l.name, s, lp.side, qty, qty, entry, lev, now, qty * entry * FEE, qty / lp.amt,
            lp.entry, lp.amt, slip?.let { Math.round(it * 1000) / 1000.0 }, hasStop = !live)
        st.copies[ck] = cp
        saveState(mode, st)                                // before anything else can fail
        log("OPEN ${lp.side} $s copy of ${l.name}: qty $q @ ${Engine.fmt(entry)} (${f2(qty * entry)} USDT, ${lev}x)" +
            (slip?.let { ", ${String.format(Locale.US, "%+.2f", it)}% vs leader" } ?: ""))
        ev += Event("botopen", "Copy: ${lp.side} $s", "Copied ${l.name}  -  ${Engine.fmt(qty)} @ ${Engine.fmt(entry)} (${f2(qty * entry)} USDT, ${lev}x)", true, s)
        if (live) armStop(mode, c, st, api, pub, ck, cp, now, ev)
    }

    /** (answered?, position or null). Tries a few times because a fresh position can take a moment to show. */
    private fun lookup(api: Binance, s: String): Pair<Boolean, JSONObject?> {
        var answered = false
        for (i in 0 until 3) {
            if (pauseMs > 0) Thread.sleep(pauseMs)
            try { answered = true; api.positions()[s]?.let { return true to it } } catch (e: Exception) { answered = false }
        }
        return answered to null
    }

    /** Emergency stop on Binance. Refused -> the copy is closed; no answer -> tried again on the next poll. */
    private fun armStop(mode: String, c: CopyCfg, st: CopyState, api: Binance, pub: Binance, ck: String, cp: CopyPos, now: Long, ev: MutableList<Event>) {
        val buy = cp.side == "LONG"
        val stop = cp.entry * (1 - (if (buy) 1 else -1) * c.stopPct / 100)
        try {
            api.closeTrigger(cp.symbol, if (buy) "SELL" else "BUY", "STOP_MARKET", api.fmtPrice(cp.symbol, stop).second)
            cp.hasStop = true
            saveState(mode, st)
        } catch (e: Exception) {
            if (!refused(e)) { store.log("WARN", "Copy ${cp.symbol}: stop not confirmed (${why(e)}), will try again"); return }
            if ((e as? BinanceException)?.code == -4130) { cp.hasStop = true; return }     // a close-all stop is already there
            store.log("ERROR", "Copy ${cp.symbol}: emergency stop rejected (${why(e)}), closing for safety")
            try {
                reduce(mode, st, api, pub, ck, cp, cp.qty, "Binance rejected the emergency stop", now, ev)
            } catch (e2: Exception) {
                store.log("ERROR", "Copy ${cp.symbol}: safety close failed: ${why(e2)}")
                ev += Event("error", "Copy: ${cp.symbol} has NO stop", "The stop was rejected and closing failed (${why(e2)}). The app keeps trying; check it in Binance.", true, cp.symbol)
            }
        }
    }

    private fun reduce(mode: String, st: CopyState, api: Binance, pub: Binance, ck: String, cp: CopyPos, qty0: Double,
                       reason: String, now: Long, ev: MutableList<Event>, pxOverride: Double? = null) {
        val live = mode != "paper"
        val buy = cp.side == "LONG"; val dr = if (buy) 1 else -1
        val full = qty0 >= cp.qty - 1e-12
        if (full && live) {                                // close what is really there, so nothing is left behind
            val amt = api.positions()[cp.symbol]?.getString("positionAmt")?.toDouble() ?: 0.0
            if (amt * dr <= 0) { gone(mode, st, api, pub, ck, cp, now, ev, amt != 0.0); return }
            cp.qty = abs(amt)
        }
        val (qty, q) = api.fmtQty(cp.symbol, if (full) cp.qty else qty0)
        if (qty <= 0) return
        val px: Double; val pnl: Double
        if (!live) {
            px = pxOverride ?: (pub.markPrice(cp.symbol) * (1 - dr * SLIP / 100))
            pnl = (px - cp.entry) * qty * dr - px * qty * FEE
            st.paperEquity += pnl
        } else {
            val r = api.marketOrder(cp.symbol, if (buy) "SELL" else "BUY", q, reduceOnly = true)
            if (full) api.cancelAll(cp.symbol)              // the stop goes only after the close was accepted
            px = r.optString("avgPrice").toDoubleOrNull()?.takeIf { it > 0 } ?: runCatching { pub.markPrice(cp.symbol) }.getOrDefault(cp.entry)
            pnl = (px - cp.entry) * qty * dr - px * qty * FEE
        }
        val partFee = if (cp.qty > 0) cp.entryFee * min(1.0, qty / cp.qty) else 0.0
        cp.realized += pnl - partFee
        cp.entryFee -= partFee
        st.dayPnl += pnl - partFee
        if (full) finish(mode, st, ck, cp, px, reason, now, ev)
        else { cp.qty -= qty; log("REDUCE ${cp.symbol} by $q ($reason), left ${Engine.fmt(cp.qty)}") }
        saveState(mode, st)
    }

    /** The position is no longer on Binance (stop hit, closed by hand) or was turned around by hand. */
    private fun gone(mode: String, st: CopyState, api: Binance, pub: Binance, ck: String, cp: CopyPos, now: Long, ev: MutableList<Event>, flipped: Boolean) {
        if (!flipped) api.cancelAll(cp.symbol)
        val pnl = runCatching { api.incomeSince(cp.symbol, cp.opened - 1000) }.getOrDefault(cp.realized)
        st.dayPnl += pnl - cp.realized
        cp.realized = pnl
        finish(mode, st, ck, cp, runCatching { pub.markPrice(cp.symbol) }.getOrDefault(cp.entry), "closed on Binance (stop or by hand)", now, ev)
        saveState(mode, st)
    }

    private fun finish(mode: String, st: CopyState, ck: String, cp: CopyPos, px: Double, reason: String, now: Long, ev: MutableList<Event>) {
        st.copies.remove(ck)
        var delay: Double? = null
        for (h in feed.history(cp.leaderId)) {
            val opened = h.optLong("opened"); val closed = h.optLong("closed", now).takeIf { it > 0 } ?: now
            if (h.optString("symbol") == cp.symbol && h.optString("side").uppercase() == cp.side && opened <= cp.opened && cp.opened <= closed) {
                delay = (cp.opened - opened) / 1000.0; break
            }
        }
        val margin = cp.entry * cp.qty0 / cp.lev
        addJournal(mode, CopyDone(cp.leader, cp.symbol, cp.side, cp.entry, px, cp.leaderEntry, cp.slipPct, delay, cp.lev, cp.opened, now,
            reason, cp.realized, if (margin > 0) cp.realized / margin * 100 else 0.0))
        log("CLOSE ${cp.side} ${cp.symbol} (${cp.leader}) $reason, PnL ${String.format(Locale.US, "%+.4f", cp.realized)}")
        ev += Event("botclose", "Copy closed ${cp.symbol} ${cp.side}  -  $reason", "${String.format(Locale.US, "%+.4f", cp.realized)} USDT  -  ${cp.leader}", true, cp.symbol)
    }

    private fun add(mode: String, c: CopyCfg, st: CopyState, api: Binance, pub: Binance, cp: CopyPos, extra: Double) {
        val live = mode != "paper"
        val price = pub.markPrice(cp.symbol)
        val f = api.filters(cp.symbol)
        val (qty, q) = api.fmtQty(cp.symbol, extra)
        if (qty <= 0 || qty * price < f.minNotional) return
        val (eq, avail) = equity(live, st, api)
        val openN = st.copies.values.sumOf { it.qty * it.entry }
        if (openN + qty * price > c.maxExposureX * eq || qty * price / cp.lev > avail || (cp.qty + qty) * price > c.maxNotional) return
        val buy = cp.side == "LONG"
        val fill: Double
        if (!live) {
            st.paperEquity -= qty * price * FEE
            fill = price * (1 + (if (buy) 1 else -1) * SLIP / 100)
        } else {
            // unknown result: not counted here; a full close always closes the whole real position, so nothing is left behind
            fill = api.marketOrder(cp.symbol, if (buy) "BUY" else "SELL", q).optString("avgPrice").toDoubleOrNull()?.takeIf { it > 0 } ?: price
        }
        cp.entry = (cp.entry * cp.qty + fill * qty) / (cp.qty + qty)
        cp.qty += qty
        cp.qty0 = max(cp.qty0, cp.qty)
        cp.entryFee += qty * fill * FEE
        saveState(mode, st)
        log("ADD ${cp.symbol} +$q (leader added), now ${Engine.fmt(cp.qty)}")
    }

    private fun emergency(mode: String, c: CopyCfg, st: CopyState, api: Binance, pub: Binance, now: Long,
                          livePos: Map<String, JSONObject>, ev: MutableList<Event>) {
        if (st.copies.isEmpty()) return
        val marks = if (mode == "paper") runCatching { pub.markPrices() }.getOrDefault(emptyMap()) else emptyMap()
        for ((ck, cp) in st.copies.toMap()) {
            val dr = if (cp.side == "LONG") 1 else -1
            if (mode != "paper") {
                try {
                    val amt = livePos[cp.symbol]?.getString("positionAmt")?.toDouble() ?: 0.0
                    if (amt * dr <= 0) { gone(mode, st, api, pub, ck, cp, now, ev, amt != 0.0); continue }
                    if (abs(amt) < cp.qty * 0.999) { log("${cp.symbol}: size on Binance is ${Engine.fmt(abs(amt))}, updated"); cp.qty = abs(amt) }
                    if (!cp.hasStop) armStop(mode, c, st, api, pub, ck, cp, now, ev)
                } catch (e: Exception) { store.log("ERROR", "Copy ${cp.symbol}: ${why(e)}") }
                continue
            }
            val px = marks[cp.symbol] ?: continue
            val move = (px / cp.entry - 1) * 100 * dr
            val liqD = Liq.distPct(cp.lev.toDouble())
            if (move <= -liqD && liqD < c.stopPct)      // isolated margin gone before the emergency stop
                reduce(mode, st, api, pub, ck, cp, cp.qty, "LIQUIDATED at ${String.format(Locale.US, "%.1f", move)}% (${cp.lev}x)", now, ev,
                    pxOverride = Liq.bankrupt(cp.side, cp.entry, cp.lev.toDouble()))
            else if (move <= -c.stopPct) reduce(mode, st, api, pub, ck, cp, cp.qty, "emergency stop ${String.format(Locale.US, "%.1f", move)}%", now, ev)
        }
    }

    private fun f2(v: Double) = String.format(Locale.US, "%.2f", v)

    /** UI: open copies with live P&L. */
    fun openWithMarks(mode: String, pub: Binance): List<Pair<CopyPos, Double?>> {
        val st = state(mode)
        if (st.copies.isEmpty()) return emptyList()
        val m = runCatching { pub.markPrices() }.getOrDefault(emptyMap())
        return st.copies.values.map { cp -> cp to m[cp.symbol]?.let { (it - cp.entry) * cp.qty * (if (cp.side == "LONG") 1 else -1) } }
    }
}
