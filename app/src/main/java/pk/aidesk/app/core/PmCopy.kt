package pk.aidesk.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Polymarket COPY bot (V57, 2026-12-24): follows one Polymarket wallet (default testTopMis) and copies its new BUYs, mirrors its SELLs,
 * and settles on Polymarket's own resolved result.
 *
 * Data (public, no key; checked on the live API 2026-12-24):
 *  - data-api /v2/activity?user=<wallet>&limit=100: newest first; TRADE rows carry timestamp (s), token_id, side, size (shares), usdc_size,
 *    price, outcome, slug, title, condition_id, transaction_hash
 *  - gamma /markets?slug=<slug>: outcomes, outcomePrices, clobTokenIds / positionIds (v2), version, negRisk, orderPriceMinTickSize,
 *    orderMinSize, endDate, acceptingOrders, closed, feeSchedule
 *  - clob /book?token_id=: asks / bids
 * PAPER = the real order book at copy time (asks walked for the stake, capped at the target's price + slippage, taker fee on top).
 * LIVE  = FOK orders through PmTrader (needs the Polymarket connection). Winnings must be redeemed on polymarket.com.
 */
class PmCopy(private val store: Store) {
    companion object {
        const val DATA = "https://data-api.polymarket.com/v2"
        val PRESETS = listOf(
            "testTopMis" to "0xdfa633fc711f49b6ede7d86a23a5322d1822779a",
            "Tokor" to "0xa19cbababc312f9df185e49d7004c249ed1ade6b",
            "justdance" to "0xcc500cbcc8b7cf5bd21975ebbea34f21b5644c82",
            "Garibaldi43b" to "0x97bcb1873605e3b07e74898e2050974c8bf930cd",
            "borderlocket" to "0x7d211801a13f12357505c90b88f2b46e61598e39")
        private val us = Locale.US
        fun f2(v: Double) = String.format(us, "%.2f", v)
        fun c(p: Double) = String.format(us, "%.1f", p * 100)

        /** market family of a slug: btc / eth / sol / xrp / other, and whether it is a fast Up/Down round. Pure (tested). */
        fun coinOf(slug: String): String { val s = slug.lowercase()
            return when { "bitcoin" in s || s.startsWith("btc-") -> "btc"; "ethereum" in s || s.startsWith("eth-") -> "eth"
                "solana" in s || s.startsWith("sol-") -> "sol"; "xrp" in s -> "xrp"; else -> "other" } }
        fun isUpDown(slug: String) = slug.lowercase().let { "updown" in it || "up-or-down" in it }

        /** bids of a book, best (highest) first */
        fun bidsOf(book: JSONObject): List<Pair<Double, Double>> {
            val a = book.optJSONArray("bids") ?: JSONArray()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull {
                val p = it.optString("price").toDoubleOrNull(); val s = it.optString("size").toDoubleOrNull()
                if (p == null || s == null || s <= 0 || p <= 0 || p >= 1) null else p to s
            }.sortedByDescending { it.first }
        }

        /** SELL [shares] into the bids: (usdc after taker fee, worst price) or null if the bids above [minPx] are too thin. Pure (tested). */
        fun sellFill(bids: List<Pair<Double, Double>>, shares: Double, minPx: Double, rate: Double, exp: Double): Pair<Double, Double>? {
            var left = shares; var usd = 0.0; var worst = 0.0
            for ((p, s) in bids) {
                if (p < minPx - 1e-9 || left <= 1e-9) break
                val n = min(s, left); usd += n * p - PmPublic.fee(n, p, rate, exp); left -= n; worst = p
            }
            return if (left > 1e-6) null else usd to worst
        }

        /** group one poll's new TRADE rows by (token, side): fills of one order arrive as many rows. Pure (tested). */
        fun group(rows: List<JSONObject>): List<Agg> {
            val m = linkedMapOf<String, Agg>()
            for (r in rows.sortedBy { it.optLong("timestamp") }) {
                val k = r.optString("token_id") + ":" + r.optString("side")
                val a = m.getOrPut(k) { Agg(r.optString("token_id"), r.optString("side"), r.optString("slug"), r.optString("title"),
                    r.optString("outcome"), r.optString("condition_id"), 0.0, 0.0, r.optLong("timestamp")) }
                a.shares += r.optDouble("size", 0.0); a.usd += r.optDouble("usdc_size", 0.0); a.ts = max(a.ts, r.optLong("timestamp"))
            }
            return m.values.toList()
        }
        private fun arr(m: JSONObject, k: String): JSONArray =
            m.optJSONArray(k) ?: m.optString(k, "").takeIf { it.startsWith("[") }?.let { JSONArray(it) } ?: JSONArray()

        /** gamma market -> Mkt. Pure (tested on a real reply). */
        fun parseMkt(m: JSONObject): Mkt? {
            val outs = arr(m, "outcomes"); val version = m.optString("version", "v1")
            val toks = if (version == "v2" && arr(m, "positionIds").length() == outs.length()) arr(m, "positionIds") else arr(m, "clobTokenIds")
            if (outs.length() != 2 || toks.length() != 2) return null
            val px = arr(m, "outcomePrices")
            val fs = m.optJSONObject("feeSchedule")
            val rate = if (!m.optBoolean("feesEnabled", fs != null)) 0.0 else fs?.optDouble("rate", 0.0) ?: 0.0
            val end = runCatching { java.time.Instant.parse(m.optString("endDate")).toEpochMilli() }.getOrDefault(0L)
            val pm = PmPublic.Market(end, m.optString("conditionId"), toks.getString(0), toks.getString(1), m.optDouble("orderPriceMinTickSize", 0.01),
                m.optDouble("orderMinSize", 0.0), m.optBoolean("negRisk", false), version, if (rate.isNaN()) 0.0 else rate,
                fs?.optDouble("exponent", 1.0) ?: 1.0, m.optBoolean("acceptingOrders", true) && !m.optBoolean("closed", false))
            return Mkt(pm, (0 until 2).map { outs.getString(it) }, (0 until 2).map { toks.getString(it) },
                (0 until px.length()).map { px.optString(it).toDoubleOrNull() ?: Double.NaN }, m.optBoolean("closed", false), end, m.optDouble("orderMinSize", 0.0))
        }

        /** why a target BUY is not copied (null = copy it). Pure (tested). */
        fun filter(cfg: Cfg, a: Agg): String? {
            val coin = coinOf(a.slug)
            return when {
                a.usd < cfg.minTargetUsd -> "target size \$${f2(a.usd)} < \$${f2(cfg.minTargetUsd)}"
                a.px < cfg.minPx -> "price ${c(a.px)}¢ below min ${c(cfg.minPx)}¢"
                a.px > cfg.maxPx -> "price ${c(a.px)}¢ above max ${c(cfg.maxPx)}¢"
                coin == "btc" && !cfg.btc -> "BTC markets off"
                coin == "eth" && !cfg.eth -> "ETH markets off"
                coin !in setOf("btc", "eth") && !cfg.others -> "not BTC/ETH ($coin)"
                isUpDown(a.slug) && !cfg.upDown -> "fast Up/Down rounds off"
                else -> null
            }
        }

    }

    class Agg(val token: String, val side: String, val slug: String, val title: String, val outcome: String, val cid: String,
              var shares: Double, var usd: Double, var ts: Long) { val px get() = if (shares > 0) usd / shares else 0.0 }

    data class Cfg(
        val enabled: Boolean = false, val mode: String = "paper", val target: String = PRESETS[0].second, val targetName: String = PRESETS[0].first,
        /** fixed = stake USDC per copy; ratio = target's USDC x ratioPct % (clamped to [1, maxTrade]) */
        val sizing: String = "fixed", val stake: Double = 5.0, val ratioPct: Double = 2.0, val maxTrade: Double = 20.0,
        val maxPerMarket: Double = 15.0, val dailyCap: Double = 60.0, val maxOpen: Int = 30,
        val minPx: Double = 0.03, val maxPx: Double = 0.50, val slipC: Double = 3.0, val minTargetUsd: Double = 10.0,
        val btc: Boolean = true, val eth: Boolean = true, val others: Boolean = false, val upDown: Boolean = false,
        val minHoursLeft: Double = 1.0, val mirrorSells: Boolean = true, val paperBank: Double = 200.0, val pollSec: Int = 15,
    ) {
        fun toJson(): JSONObject = JSONObject().put("enabled", enabled).put("mode", mode).put("target", target).put("targetName", targetName)
            .put("sizing", sizing).put("stake", stake).put("ratioPct", ratioPct).put("maxTrade", maxTrade).put("maxPerMarket", maxPerMarket)
            .put("dailyCap", dailyCap).put("maxOpen", maxOpen).put("minPx", minPx).put("maxPx", maxPx).put("slipC", slipC)
            .put("minTargetUsd", minTargetUsd).put("btc", btc).put("eth", eth).put("others", others).put("upDown", upDown)
            .put("minHoursLeft", minHoursLeft).put("mirrorSells", mirrorSells).put("paperBank", paperBank).put("pollSec", pollSec)
        companion object {
            fun from(o: JSONObject?): Cfg { val d = Cfg(); o ?: return d
                return Cfg(o.optBoolean("enabled", d.enabled), o.optString("mode", d.mode), o.optString("target", d.target),
                    o.optString("targetName", d.targetName), o.optString("sizing", d.sizing), o.optDouble("stake", d.stake),
                    o.optDouble("ratioPct", d.ratioPct), o.optDouble("maxTrade", d.maxTrade), o.optDouble("maxPerMarket", d.maxPerMarket),
                    o.optDouble("dailyCap", d.dailyCap), o.optInt("maxOpen", d.maxOpen), o.optDouble("minPx", d.minPx), o.optDouble("maxPx", d.maxPx),
                    o.optDouble("slipC", d.slipC), o.optDouble("minTargetUsd", d.minTargetUsd), o.optBoolean("btc", d.btc), o.optBoolean("eth", d.eth),
                    o.optBoolean("others", d.others), o.optBoolean("upDown", d.upDown), o.optDouble("minHoursLeft", d.minHoursLeft),
                    o.optBoolean("mirrorSells", d.mirrorSells), o.optDouble("paperBank", d.paperBank), o.optInt("pollSec", d.pollSec)) }
        }
        /** USDC to spend copying a target buy of [targetUsd] */
        fun stakeFor(targetUsd: Double) = if (sizing == "ratio") (targetUsd * ratioPct / 100.0).coerceIn(1.0, maxTrade) else min(stake, maxTrade)
    }

    /** one copied position (per token). status open | won | lost | sold | void */
    class Pos(val token: String, val slug: String, val title: String, val outcome: String, val cid: String, var shares: Double, var cost: Double,
              val opened: Long, var tgtShares: Double, var status: String = "open", var proceeds: Double = 0.0, var closed: Long = 0,
              var mark: Double? = null, var endDate: String = "", var note: String = "") {
        val pnl get() = proceeds - cost + (if (status == "open") (mark ?: 0.0) * shares else 0.0)
        fun toJson(): JSONObject = JSONObject().put("token", token).put("slug", slug).put("title", title).put("outcome", outcome).put("cid", cid)
            .put("shares", shares).put("cost", cost).put("opened", opened).put("tgtShares", tgtShares).put("status", status)
            .put("proceeds", proceeds).put("closed", closed).put("mark", mark ?: JSONObject.NULL).put("endDate", endDate).put("note", note)
        companion object {
            fun from(o: JSONObject) = Pos(o.getString("token"), o.optString("slug"), o.optString("title"), o.optString("outcome"), o.optString("cid"),
                o.optDouble("shares"), o.optDouble("cost"), o.optLong("opened"), o.optDouble("tgtShares", 0.0), o.optString("status", "open"),
                o.optDouble("proceeds", 0.0), o.optLong("closed"), if (o.isNull("mark")) null else o.optDouble("mark"),
                o.optString("endDate"), o.optString("note"))
        }
    }

    class St(var target: String = "", var lastTs: Long = 0, var seen: MutableList<String> = mutableListOf(), var cash: Double = 0.0,
             var day: String = "", var daySpent: Double = 0.0, val pos: MutableList<Pos> = mutableListOf(),
             val log: MutableList<Pair<Long, String>> = mutableListOf(), var lastPoll: Long = 0, var lastErr: String = "",
             var lastSettle: Long = 0) {
        fun open() = pos.filter { it.status == "open" }
        fun toJson(): JSONObject = JSONObject().put("target", target).put("lastTs", lastTs).put("seen", JSONArray(seen.takeLast(400))).put("cash", cash)
            .put("day", day).put("daySpent", daySpent).put("pos", JSONArray(pos.takeLast(500).map { it.toJson() }))
            .put("log", JSONArray(log.takeLast(200).map { JSONArray().put(it.first).put(it.second) })).put("lastPoll", lastPoll)
            .put("lastErr", lastErr).put("lastSettle", lastSettle)
        companion object {
            fun from(o: JSONObject) = St(o.optString("target"), o.optLong("lastTs"),
                o.optJSONArray("seen")?.let { a -> (0 until a.length()).map { a.getString(it) }.toMutableList() } ?: mutableListOf(),
                o.optDouble("cash", 0.0), o.optString("day"), o.optDouble("daySpent", 0.0),
                o.optJSONArray("pos")?.let { a -> (0 until a.length()).mapNotNull { runCatching { Pos.from(a.getJSONObject(it)) }.getOrNull() }.toMutableList() } ?: mutableListOf(),
                o.optJSONArray("log")?.let { a -> (0 until a.length()).map { a.getJSONArray(it).let { p -> p.getLong(0) to p.getString(1) } }.toMutableList() } ?: mutableListOf(),
                o.optLong("lastPoll"), o.optString("lastErr"), o.optLong("lastSettle"))
        }
    }

    @Synchronized fun cfg(): Cfg = Cfg.from(store.readObj("pmcopy_cfg.json"))
    @Synchronized fun saveCfg(c: Cfg) = store.writeObj("pmcopy_cfg.json", c.toJson())
    @Synchronized fun state(mode: String): St = store.readObj("pmcopy_state_$mode.json")?.let { runCatching { St.from(it) }.getOrNull() }
        ?: St(cash = cfg().paperBank)
    @Synchronized private fun save(mode: String, s: St) = store.writeObj("pmcopy_state_$mode.json", s.toJson())
    @Synchronized fun resetPaper() = save("paper", St(cash = cfg().paperBank))

    private fun note(s: St, msg: String) { s.log.add(System.currentTimeMillis() to msg) }

    // ------------------------------------------------------------------ market info (cached per slug)
    class Mkt(val m: PmPublic.Market, val outcomes: List<String>, val tokens: List<String>, val prices: List<Double>, val closed: Boolean,
              val endMs: Long, val minSize: Double)
    private val mkts = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Mkt>>()

    private fun mkt(slug: String, maxAgeMs: Long = 60_000): Mkt? {
        mkts[slug]?.let { (t, m) -> if (System.currentTimeMillis() - t < maxAgeMs) return m }
        val (st, txt) = PmPublic.http("GET", "${PmPublic.GAMMA}/markets?slug=$slug")
        if (st >= 400) throw IllegalStateException("gamma HTTP $st")
        val m = JSONArray(txt).optJSONObject(0)?.let { parseMkt(it) } ?: return null
        mkts[slug] = System.currentTimeMillis() to m
        if (mkts.size > 300) mkts.keys.take(100).forEach { mkts.remove(it) }
        return m
    }

    private fun book(token: String) = PmPublic.http("GET", "${PmPublic.CLOB}/book?token_id=$token").let { (st, txt) ->
        if (st >= 400) throw IllegalStateException("book HTTP $st ${txt.take(80)}"); JSONObject(txt) }

    // ------------------------------------------------------------------ one poll
    /** Poll the target once, copy / mirror, settle. Returns notification events. */
    @Synchronized fun step(pm: PmTrader?): List<Event> {
        val cfg = cfg(); val mode = cfg.mode
        val s = state(mode)
        val ev = mutableListOf<Event>()
        val now = System.currentTimeMillis()
        val today = java.time.LocalDate.now(Engine.PKT).toString()
        if (s.day != today) { s.day = today; s.daySpent = 0.0 }
        try {
            if (cfg.enabled) poll(cfg, s, pm, ev)
            if (now - s.lastSettle > 120_000 || ev.isNotEmpty()) { settle(cfg, s, ev); s.lastSettle = now }
            s.lastErr = ""
        } catch (e: Exception) {
            val m = e.message ?: e.javaClass.simpleName
            if (m != s.lastErr) note(s, "error: ${m.take(160)}")
            s.lastErr = m
        }
        s.lastPoll = now
        save(mode, s)
        return ev
    }

    private fun poll(cfg: Cfg, s: St, pm: PmTrader?, ev: MutableList<Event>) {
        if (s.target != cfg.target) { s.target = cfg.target; s.lastTs = 0; s.seen.clear() }
        val (st, txt) = PmPublic.http("GET", "$DATA/activity?user=${cfg.target}&limit=100")
        if (st >= 400) throw IllegalStateException("activity HTTP $st ${txt.take(80)}")
        val data = JSONObject(txt).optJSONArray("data") ?: JSONArray()
        val rows = (0 until data.length()).mapNotNull { data.optJSONObject(it) }.filter { it.optString("type") == "TRADE" }
        if (s.lastTs == 0L) {   // first poll for this target: baseline, never copy history
            s.lastTs = rows.maxOfOrNull { it.optLong("timestamp") } ?: (System.currentTimeMillis() / 1000)
            s.seen.addAll(rows.map { key(it) })
            note(s, "watching ${cfg.targetName} (${cfg.target.take(6)}…${cfg.target.takeLast(4)}): copying new trades from now on")
            return
        }
        val fresh = rows.filter { it.optLong("timestamp") >= s.lastTs && key(it) !in s.seen }
        if (fresh.isEmpty()) return
        s.seen.addAll(fresh.map { key(it) }); if (s.seen.size > 600) s.seen.subList(0, s.seen.size - 400).clear()
        s.lastTs = max(s.lastTs, fresh.maxOf { it.optLong("timestamp") })
        for (a in group(fresh)) {
            try { if (a.side == "BUY") copyBuy(cfg, s, pm, a, ev) else if (cfg.mirrorSells) mirrorSell(cfg, s, pm, a, ev) }
            catch (e: Exception) { note(s, "${a.side} ${a.title.take(50)} failed: ${(e.message ?: e.javaClass.simpleName).take(120)}" +
                if (cfg.mode == "live") " · LIVE order outcome unknown: check polymarket.com" else "") }
        }
    }
    private fun key(r: JSONObject) = r.optString("transaction_hash") + ":" + r.optString("token_id") + ":" + r.optString("side") + ":" + r.optString("size")

    private fun skip(s: St, a: Agg, why: String) = note(s, "skip BUY ${a.outcome} ${c(a.px)}¢ \$${f2(a.usd)} · ${a.title.take(60)} · $why")

    private fun copyBuy(cfg: Cfg, s: St, pm: PmTrader?, a: Agg, ev: MutableList<Event>) {
        filter(cfg, a)?.let { return skip(s, a, it) }
        val held = s.pos.firstOrNull { it.token == a.token && it.status == "open" }
        if (held != null) held.tgtShares += a.shares           // keep the target's size for proportional exits
        val inMarket = s.pos.filter { it.cid == a.cid && it.status == "open" }.sumOf { it.cost }
        if (held == null && s.open().size >= cfg.maxOpen) return skip(s, a, "max ${cfg.maxOpen} open positions")
        var stake = cfg.stakeFor(a.usd)
        stake = min(stake, cfg.maxPerMarket - inMarket)
        if (stake < 1.0) return skip(s, a, "market cap \$${f2(cfg.maxPerMarket)} reached")
        if (s.daySpent + stake > cfg.dailyCap + 1e-9) return skip(s, a, "daily cap \$${f2(cfg.dailyCap)} reached (spent \$${f2(s.daySpent)})")
        val mk = mkt(a.slug) ?: return skip(s, a, "market not found")
        if (!mk.m.accepting) return skip(s, a, "market not accepting orders")
        if (mk.endMs > 0 && mk.endMs - System.currentTimeMillis() < cfg.minHoursLeft * 3_600_000) return skip(s, a, "ends in < ${cfg.minHoursLeft} h")
        val cap = min(cfg.maxPx, a.px + cfg.slipC / 100.0)
        val asks = PmPublic.asksOf(book(a.token)).filter { it.first <= cap + 1e-9 }
        if (asks.isEmpty()) return skip(s, a, "no sellers at or below ${c(cap)}¢ now")
        val fill = PmPublic.buyFill(asks, stake, mk.m.feeRate, mk.m.feeExp) ?: return skip(s, a, "book too thin for \$${f2(stake)} under ${c(cap)}¢")
        if (mk.minSize > 0 && fill.shares < mk.minSize) return skip(s, a, "${f2(fill.shares)} shares < market minimum ${f2(mk.minSize)}")
        var shares = fill.shares; var cost = fill.cost; var tag = "PAPER"
        if (cfg.mode == "live") {
            pm ?: return skip(s, a, "LIVE needs the Polymarket connection")
            val bal = pm.balance() ?: 0.0
            if (bal < stake) return skip(s, a, "Polymarket balance ${f2(bal)} < \$${f2(stake)}")
            val r = pm.buy(mk.m, a.token, stake, fill.worstPx)
            if (!r.success || r.status.lowercase() !in setOf("matched", "")) {
                return skip(s, a, "LIVE order not filled: ${r.status} ${r.error.ifBlank { r.raw.take(100) }}")
            }
            shares = r.taking ?: fill.shares; cost = (r.making ?: stake) + fill.fee; tag = "LIVE"
        } else {
            if (s.cash < cost) return skip(s, a, "paper cash \$${f2(s.cash)} too low")
            s.cash -= cost
        }
        s.daySpent += cost
        if (held != null) { held.shares += shares; held.cost += cost }
        else s.pos.add(Pos(a.token, a.slug, a.title, a.outcome, a.cid, shares, cost, System.currentTimeMillis(), a.shares,
            endDate = if (mk.endMs > 0) java.time.Instant.ofEpochMilli(mk.endMs).toString().take(10) else ""))
        val msg = "$tag BUY ${a.outcome} ${f2(shares)} sh at ${c(cost / shares)}¢ (target ${c(a.px)}¢, \$${f2(a.usd)}) · ${a.title}"
        note(s, msg)
        ev.add(Event("copy", "Copy ${cfg.targetName}: $tag BUY ${a.outcome} ${c(cost / shares)}¢", "${a.title} · \$${f2(cost)}", loud = cfg.mode == "live"))
    }

    private fun mirrorSell(cfg: Cfg, s: St, pm: PmTrader?, a: Agg, ev: MutableList<Event>) {
        val p = s.pos.firstOrNull { it.token == a.token && it.status == "open" } ?: return
        val frac = if (p.tgtShares > 0) min(1.0, a.shares / p.tgtShares) else 1.0
        p.tgtShares = max(0.0, p.tgtShares - a.shares)
        var qty = if (frac > 0.95) p.shares else p.shares * frac
        val mk = mkt(a.slug, 0) ?: return note(s, "SELL ${p.title.take(50)}: market not found, holding")
        if (mk.minSize > 0 && qty < mk.minSize) { if (p.shares - qty < mk.minSize) qty = p.shares else return note(s, "target sold ${(frac * 100).toInt()}%: our part below market minimum, holding") }
        val minPx = max(0.001, a.px - cfg.slipC / 100.0)
        val fill = sellFill(bidsOf(book(a.token)), qty, minPx, mk.m.feeRate, mk.m.feeExp)
            ?: return note(s, "target sold at ${c(a.px)}¢: not enough buyers above ${c(minPx)}¢, holding · ${p.title.take(50)}")
        var usd = fill.first; var tag = "PAPER"
        if (cfg.mode == "live") {
            pm ?: return note(s, "SELL skipped: LIVE needs the Polymarket connection")
            val r = pm.sell(mk.m, a.token, qty, fill.second)
            if (!r.success || r.status.lowercase() !in setOf("matched", "")) return note(s, "LIVE SELL not filled: ${r.status} ${r.error.ifBlank { r.raw.take(100) }}")
            usd = r.taking ?: usd; tag = "LIVE"
        } else s.cash += usd
        val part = qty / p.shares
        val costPart = p.cost * part
        p.shares -= qty; p.cost -= costPart
        if (p.shares <= 1e-6) { p.status = "sold"; p.closed = System.currentTimeMillis(); p.cost += costPart; p.proceeds += usd; p.shares = 0.0 }
        else s.pos.add(Pos(p.token, p.slug, p.title, p.outcome, p.cid, 0.0, costPart, p.opened, 0.0, "sold", usd, System.currentTimeMillis(), note = "part sale"))
        val pl = usd - costPart
        note(s, "$tag SELL ${f2(qty)} sh at ${c(usd / qty)}¢ (target ${c(a.px)}¢) · P&L ${String.format(us, "%+.2f", pl)} · ${p.title}")
        ev.add(Event("copy", "Copy ${cfg.targetName}: $tag SELL ${String.format(us, "%+.2f", pl)}", p.title, loud = false))
    }

    /** marks open positions and settles resolved ones on Polymarket's result */
    private fun settle(cfg: Cfg, s: St, ev: MutableList<Event>) {
        for (p in s.open()) {
            val mk = runCatching { mkt(p.slug, 0) }.getOrNull() ?: continue
            val i = mk.tokens.indexOf(p.token).takeIf { it >= 0 } ?: mk.outcomes.indexOfFirst { it.equals(p.outcome, true) }
            if (i < 0) continue
            val px = mk.prices.getOrNull(i) ?: continue
            if (!px.isNaN()) p.mark = px
            if (mk.closed && !px.isNaN() && (px >= 0.999 || px <= 0.001 || abs(px - 0.5) < 1e-6)) {
                val pay = p.shares * (if (px >= 0.999) 1.0 else if (px <= 0.001) 0.0 else 0.5)
                p.status = if (px >= 0.999) "won" else if (px <= 0.001) "lost" else "void"
                p.proceeds += pay; p.closed = System.currentTimeMillis(); p.mark = null
                if (cfg.mode == "paper") s.cash += pay
                val pl = p.proceeds - p.cost
                note(s, "${p.status.uppercase()} ${String.format(us, "%+.2f", pl)} · ${p.outcome} · ${p.title}" + if (cfg.mode == "live" && pay > 0) " · redeem on polymarket.com" else "")
                ev.add(Event("copy", "Copy ${cfg.targetName}: ${p.status.uppercase()} ${String.format(us, "%+.2f", pl)}", p.title, loud = false))
            }
        }
    }

    /** the target's latest trades (for the screen), newest first */
    fun targetTrades(wallet: String, n: Int = 25): List<JSONObject> {
        val (st, txt) = PmPublic.http("GET", "$DATA/activity?user=$wallet&limit=$n")
        if (st >= 400) throw IllegalStateException("activity HTTP $st")
        val d = JSONObject(txt).optJSONArray("data") ?: JSONArray()
        return (0 until d.length()).mapNotNull { d.optJSONObject(it) }.filter { it.optString("type") == "TRADE" }
    }
}
