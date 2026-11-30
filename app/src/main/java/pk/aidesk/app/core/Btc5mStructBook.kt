package pk.aidesk.app.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Record + auto trader for the structure AI (one call per round, made at the round start).
 *
 * Decision path, the same for PAPER and LIVE (taken from the user's PredictAI V7.3.0):
 *   call (P(UP) past the call threshold) -> backtest win rate p for that confidence -> executable Binance quote
 *   -> EV gate: p >= min p AND (p * shares - cost) / cost >= min edge (cost = amountIn + 2 % fee)
 *   -> hard risk limits (kill switch, daily loss, max trades/day, loss-streak pause) -> execute.
 * Only the last step differs: LIVE places a Binance Prediction order, PAPER records the same fill without ordering.
 * PAPER prices every bet at a REAL quote (2026-11-28); only without an API key is the "paper price" used, and those bets are marked assumed.
 * LIVE safety: the round is marked as traded BEFORE the order is sent; a definite 4xx rejection unmarks it;
 * an unknown outcome keeps it marked, so a round can never be bought twice.
 * Settlement: Binance Prediction's own official result (see settle); a tie pays 0.5 per share.
 */
class Btc5mStructBook(private val store: Store, val mk: Btc5mStruct.Mk = Btc5mStruct.BTC5) {
    data class Cfg(
        val auto: Boolean = true,          // background loop: call + auto bet every round
        val mode: String = "paper",        // paper | live
        val stake: Double = 1.0,           // USDT per bet (LIVE minimum 1.5)
        val thrPct: Double = 60.0,         // call when P(UP) >= 60% -> UP, <= 40% -> DOWN
        val paperCents: Double = 50.0,     // paper fill price when no Binance quote is available
        val alerts: Boolean = true,
        val minP: Double = 0.0,            // min backtest win rate of the called side (0 = off)
        val minEdgePct: Double = 3.0,      // min EV / cost after the fee (-100 = off)
        val windowSec: Int = 20,           // enter only in the first N seconds of the round
        val useQuotes: Boolean = true,     // PAPER uses real Binance quotes when an API key is saved
        val armed: Boolean = false,        // LIVE orders allowed
        val killSwitch: Boolean = false,
        val dailyLossUsdt: Double = 0.0,   // 0 = off
        val maxTradesDay: Int = 0,         // 0 = off
        val lossStreak: Int = 0,           // pause after N losses in a row, 0 = off
        val pauseMin: Int = 60,
        val early: Boolean = false,        // call BEFORE the round starts (from the still-forming candles)
        val leadSec: Int = 30,             // ... this many seconds before (10 or 30)
        val hoursMask: Int = ALL_HOURS,    // hour clusters (PKT) to bet in: bits 0-5 = weekday 4h blocks 00-04..20-24, bits 6-11 = weekend
        val maxPriceCents: Double = 0.0,   // hard cap: never pay more than this many cents per share (0 = off)
        val stakeMode: String = "flat",    // flat | edge | tiers | kelly (rules in Staking.kt; LIVE floor 1.5)
        val edgeUnitPct: Double = 10.0,
        val stakeCapX: Double = 3.0,
        val orderTries: Int = 3,           // LIVE: a killed (not filled) FOK order is re-quoted and sent again, up to this many orders per round
        val kellyFrac: Double = 0.25,      // kelly mode: fraction of the full Kelly stake (0.25 = quarter-Kelly)
        val kellyCapPct: Double = 4.0,     // kelly mode: one bet is at most this % of the bankroll
        val bankroll: Double = 100.0,      // kelly mode, PAPER: bankroll in USDT (LIVE uses the real Prediction balance)
    ) {
        val thr get() = thrPct / 100
        /** Is the round starting at T inside the selected hour clusters? (PKT: Mon-Fri = weekday, Sat-Sun = weekend) */
        fun inHours(T: Long) = hoursMask and (1 shl bit(T)) != 0
        val allHours get() = hoursMask and ALL_HOURS == ALL_HOURS
        fun json() = JSONObject().put("v", 5).put("auto", auto).put("mode", mode).put("stake", stake).put("thrPct", thrPct)
            .put("paperCents", paperCents).put("alerts", alerts).put("minP", minP).put("minEdgePct", minEdgePct)
            .put("windowSec", windowSec).put("useQuotes", useQuotes).put("armed", armed).put("killSwitch", killSwitch)
            .put("dailyLossUsdt", dailyLossUsdt).put("maxTradesDay", maxTradesDay).put("lossStreak", lossStreak).put("pauseMin", pauseMin).put("early", early).put("leadSec", leadSec).put("hoursMask", hoursMask).put("maxPriceCents", maxPriceCents)
            .put("stakeMode", stakeMode).put("edgeUnitPct", edgeUnitPct).put("stakeCapX", stakeCapX).put("orderTries", orderTries)
            .put("kellyFrac", kellyFrac).put("kellyCapPct", kellyCapPct).put("bankroll", bankroll)
        companion object {
            const val ALL_HOURS = 0xFFF
            /** 180-day BTC 5m scan: weekday 08-12 and 20-24 PKT were weakest on BTC and ETH in both halves */
            const val SKIP_WEAK = 0xFDB        // all bits except weekday 08-12 (bit 2) and 20-24 (bit 5)
            /** only 00-04 on weekdays, all day on weekends */
            const val NIGHT_WEEKEND = 0xFC1    // bit 0 + bits 6-11
            val BLOCKS = listOf("00-04", "04-08", "08-12", "12-16", "16-20", "20-24")
            /** bit index of the round start T: 4h block in PKT, +6 on Sat/Sun */
            fun bit(T: Long): Int {
                val z = java.time.Instant.ofEpochMilli(T).atZone(java.time.ZoneOffset.ofHours(5))
                val wk = z.dayOfWeek == java.time.DayOfWeek.SATURDAY || z.dayOfWeek == java.time.DayOfWeek.SUNDAY
                return z.hour / 4 + if (wk) 6 else 0
            }
            fun label(T: Long) = (if (bit(T) >= 6) "weekend " else "weekday ") + BLOCKS[bit(T) % 6] + " PKT"
            /** The exact rules of backtest method S4 (ETH 1-second model, Nov 2026 and 2 years): call every round (50% rule), bet only when the
             *  calibrated win rate beats the share price (edge > 0, no price cap, no hour filter), quarter-Kelly stake capped at 4% of the bankroll. */
            fun s4Backtest(c: Cfg) = c.copy(stakeMode = "kelly", kellyFrac = 0.25, kellyCapPct = 4.0, bankroll = 100.0, thrPct = 50.0,
                minEdgePct = 0.0, minP = 0.0, maxPriceCents = 0.0, hoursMask = ALL_HOURS, early = false)
            fun of(o: JSONObject?): Cfg {
                if (o == null) return Cfg()
                val d = Cfg()
                val c = Cfg(o.optBoolean("auto", d.auto), o.optString("mode", d.mode), o.optDouble("stake", d.stake), o.optDouble("thrPct", d.thrPct),
                    o.optDouble("paperCents", d.paperCents), o.optBoolean("alerts", d.alerts), o.optDouble("minP", d.minP),
                    o.optDouble("minEdgePct", d.minEdgePct), o.optInt("windowSec", d.windowSec), o.optBoolean("useQuotes", d.useQuotes),
                    o.optBoolean("armed", d.armed), o.optBoolean("killSwitch", d.killSwitch), o.optDouble("dailyLossUsdt", d.dailyLossUsdt),
                    o.optInt("maxTradesDay", d.maxTradesDay), o.optInt("lossStreak", d.lossStreak), o.optInt("pauseMin", d.pauseMin), o.optBoolean("early", d.early), o.optInt("leadSec", 10), o.optInt("hoursMask", ALL_HOURS), o.optDouble("maxPriceCents", d.maxPriceCents),
                    o.optString("stakeMode", d.stakeMode), o.optDouble("edgeUnitPct", d.edgeUnitPct), o.optDouble("stakeCapX", d.stakeCapX), o.optInt("orderTries", d.orderTries),
                    o.optDouble("kellyFrac", d.kellyFrac), o.optDouble("kellyCapPct", d.kellyCapPct), o.optDouble("bankroll", d.bankroll))
                // v2 (2026-11-22): one rule only, P(UP) >= 52% -> UP, <= 48% -> DOWN, every call bet; edge gate off
                // v3 (2026-11-22): exactly the 1-second backtest that made +$322 in 60 days: 52% rule, call + buy 10 s before the
                // round start, every call bet ($1, no price check), no daily / streak / trade-count limits, no kill switch
                return if (o.optInt("v", 1) < 3) c.copy(minP = 0.0, minEdgePct = -100.0, early = true, stake = if (c.mode == "live") maxOf(c.stake, 1.5) else 1.0,
                    paperCents = 50.0, dailyLossUsdt = 0.0, maxTradesDay = 0, lossStreak = 0, killSwitch = false, thrPct = 60.0, leadSec = 30).copy(early = false, windowSec = 20, minEdgePct = 3.0, useQuotes = true)
                    // v4 (2026-11-23): order-flow model; 56% rule (the only one profitable at the ~54c real price), call 30 s before
                    else if (o.optInt("v", 1) < 4) c.copy(killSwitch = false, thrPct = 60.0, early = false, windowSec = 20, minEdgePct = 3.0, minP = 0.0, useQuotes = true)
                    // v5 (2026-11-25): TWAP model. The price to beat is the 60 s average BEFORE the start, so the call is made AT the
                    // start (bar ending at T closed); 60% rule; bet only if the calibrated win rate beats the real quote by >= 3%
                    else if (o.optInt("v", 1) < 5) c.copy(killSwitch = false, thrPct = 60.0, early = false, windowSec = 20, minEdgePct = 3.0, minP = 0.0, useQuotes = true)
                    else c.copy(killSwitch = false)
            }
        }
    }

    class RoundRow(val T: Long, val p: Double, val side: String, val open: Double, val projClose: Double, val up: Int?,
                   val winP: Double?, val price: Double?, val edge: Double?, val note: String, val diag: String = "") {
        val win get() = if (side == "NONE" || up == null || up == 2) null else (up == 1) == (side == "UP")
    }

    /** share = effective price per share incl. fee (cost / shares); stake = cost. up: 1 / 0 / 2 = tie. */
    class Bet(val id: Long, val mode: String, val T: Long, val side: String, val share: Double, val stake: Double,
              val assumed: Boolean, val auto: Boolean, val up: Int?, val orderId: String?, val status: String, val winP: Double?) {
        /** false = the exchange killed / failed the order: no shares were bought, so no result and no P&L (see reconcileFills) */
        val filled get() = status != "NOT FILLED"
        val shares get() = stake / share
        val win get() = if (!filled || up == null || up == 2) null else (up == 1) == (side == "UP")
        val pnl get() = if (!filled) null else when (up) { null -> null; 2 -> 0.5 * shares - stake; else -> if (win == true) shares - stake else -stake }
    }

    class Stats(val n: Int, val wins: Int, val pnl: Double, val staked: Double, val open: Int, val maxDd: Double) {
        val rate get() = if (n > 0) wins.toDouble() / n else 0.0
    }

    private val CFG = "${mk.prefix}_cfg.json"; private val ROUNDS = "${mk.prefix}_rounds.json"; private val BETS = "${mk.prefix}_bets.json"
    private val STATUS = "${mk.prefix}_status.json"
    /** a market never set up starts with auto OFF (only BTC 5m keeps its old default: on) */
    fun cfg(): Cfg {
        val c = store.readObj(CFG)?.let { Cfg.of(it) }
            ?: Cfg(auto = mk.id == Btc5mStruct.BTC5.id, windowSec = if (mk.bn) 25 else if (mk.s1) 45 else 20).let { if (mk.s1) Cfg.s4Backtest(it) else it }   // 1-second ETH markets start on the S4 backtest settings, PAPER, auto off
        return if (mk.s1 && c.early) c.copy(early = false) else c        // the 1-second model calls 10 s AFTER the start
    }
    fun saveCfg(c: Cfg) = store.writeObj(CFG, c.json())

    fun status(): Pair<Long, String> = store.readObj(STATUS)?.let { it.optLong("t") to it.optString("s") } ?: (0L to "")
    fun setStatus(s: String) = store.writeObj(STATUS, JSONObject().put("t", System.currentTimeMillis()).put("s", s))

    private fun raw(f: String) = (store.readArr(f) ?: JSONArray()).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun up(o: JSONObject) = if (o.has("up")) o.getInt("up") else null
    private fun dOpt(o: JSONObject, k: String) = if (o.has(k) && !o.isNull(k)) o.getDouble(k) else null

    @Synchronized fun rounds(): List<RoundRow> = raw(ROUNDS).map {
        RoundRow(it.getLong("T"), it.getDouble("p"), it.getString("side"), it.getDouble("open"), it.optDouble("pc", 0.0), up(it),
            dOpt(it, "wp"), dOpt(it, "px"), dOpt(it, "edge"), it.optString("note"), it.optString("mkDiag"))
    }
    @Synchronized fun bets(): List<Bet> = raw(BETS).map {
        Bet(it.getLong("id"), it.getString("mode"), it.getLong("T"), it.getString("side"), it.getDouble("share"), it.getDouble("stake"),
            it.optBoolean("assumed"), it.optBoolean("auto"), up(it), it.optString("orderId").ifBlank { null }, it.optString("status", "OK"), dOpt(it, "wp"))
    }
    private fun saveRounds(l: List<JSONObject>) = store.writeArr(ROUNDS, JSONArray(l.takeLast(20_000)))
    private fun saveBets(l: List<JSONObject>) = store.writeArr(BETS, JSONArray(l.takeLast(20_000)))

    /** Record the round once (call made at the round start). Returns true if it is a NEW call (UP/DOWN). */
    @Synchronized fun recordRound(c: Btc5mStruct.Call): Boolean {
        val all = raw(ROUNDS).toMutableList()
        if (all.any { it.getLong("T") == c.roundStart }) return false
        all += JSONObject().put("T", c.roundStart).put("t", c.now).put("p", c.pUp).put("side", c.side).put("open", c.open)
            .put("pc", c.projClose).put("wp", c.winP).put("note", if (c.side == "NONE") "no call" else "")
            .also { o -> pendingDiag.remove(c.roundStart)?.let { (d, _) -> o.put("mkDiag", "1 min before: $d") } }
        saveRounds(all)
        return c.side != "NONE"
    }

    @Synchronized private fun noteRound(T: Long, note: String, price: Double? = null, edge: Double? = null) {
        saveRounds(raw(ROUNDS).onEach { o ->
            if (o.getLong("T") == T) { o.put("note", note); price?.let { o.put("px", it) }; edge?.let { o.put("edge", it) } }
        })
    }

    /** First time the round's market was seen open (seconds vs the round start) and its listed price: early-call check. */
    @Synchronized private fun noteMarket(T: Long, now: Long, px: Double?) {
        saveRounds(raw(ROUNDS).onEach { o ->
            if (o.getLong("T") == T && !o.has("mkAt")) { o.put("mkAt", (now - T) / 1000); px?.let { o.put("mkPx", it) } }
        })
    }
    /** How the round's market was found (or why not): list / timeline / search / tradingStatus. */
    @Synchronized fun noteDiag(T: Long, d: String) {
        if (d.isBlank()) return
        saveRounds(raw(ROUNDS).onEach { o -> if (o.getLong("T") == T && !o.optString("mkDiag").startsWith("found")) o.put("mkDiag", d) })
    }

    /** Look the market up early (1 min before): records when it was first listed + how. No quote, no bet. */
    fun prefetchMarket(T: Long, api: PredictionApi, now: Long) {
        val m = try { api.market(T, mk) } catch (e: Exception) { noteDiagAny(T, api.lastDiag.ifBlank { e.message ?: "error" }); return }
        noteDiagAny(T, api.lastDiag)
        synchronized(this) {
            val l = raw(ROUNDS).toMutableList()
            if (l.none { it.getLong("T") == T }) return       // round row is created at the call; keep the result for then
            saveRounds(l.onEach { o -> if (o.getLong("T") == T && !o.has("mkAt")) { o.put("mkAt", (now - T) / 1000); m.up.price?.let { o.put("mkPx", it) } } })
        }
    }
    private val pendingDiag = HashMap<Long, Pair<String, Long>>()
    @Synchronized private fun noteDiagAny(T: Long, d: String) { pendingDiag[T] = d to System.currentTimeMillis(); noteDiag(T, d) }

    fun marketSeen(T: Long): Pair<Long, Double?>? = raw(ROUNDS).firstOrNull { it.getLong("T") == T && it.has("mkAt") }
        ?.let { it.getLong("mkAt") to dOpt(it, "mkPx") }

    /** Early-call check: (rounds checked, market already open before the round start, average listed price before start). */
    fun marketStats(): Triple<Int, Int, Double?> {
        val r = raw(ROUNDS).filter { it.has("mkAt") }
        val before = r.filter { it.getLong("mkAt") <= 0 }
        val px = before.mapNotNull { dOpt(it, "mkPx") }
        return Triple(r.size, before.size, if (px.isEmpty()) null else px.average())
    }

    @Synchronized fun hasBet(T: Long, mode: String) = raw(BETS).any { it.getLong("T") == T && it.getString("mode") == mode }

    /** Bet with an effective price per share (cents, fee included) or null = paper price + fee. */
    @Synchronized fun addBet(mode: String, T: Long, side: String, cents: Double?, stake: Double, auto: Boolean = false,
                             orderId: String? = null, status: String = "OK", winP: Double? = null) {
        val share = ((cents ?: (cfg().paperCents / (1 - PredictionApi.FEE_BPS / 10_000.0))) / 100).coerceIn(0.01, 0.99)
        val l = raw(BETS).toMutableList()
        l += JSONObject().put("id", System.currentTimeMillis()).put("mode", mode).put("T", T).put("side", side)
            .put("share", share).put("stake", stake).put("assumed", cents == null).put("auto", auto)
            .put("orderId", orderId ?: "").put("status", status).put("wp", winP ?: JSONObject.NULL)
            .put("dt", (System.currentTimeMillis() - T) / 1000)
        saveBets(l)
    }

    @Synchronized fun deleteBet(id: Long) = saveBets(raw(BETS).filter { it.getLong("id") != id })

    @Synchronized fun clear(what: String) {   // "rounds" | "paper" | "live"
        if (what == "rounds") saveRounds(emptyList()) else saveBets(raw(BETS).filter { it.getString("mode") != what })
    }

    // ------------------------------------------------------------------ LIVE per-round mark (S1)
    private fun markKey() = "${mk.prefix}_mark.json"
    @Synchronized fun marked(T: Long) = store.readObj(markKey())?.optLong("T") == T
    @Synchronized fun mark(T: Long) = store.writeObj(markKey(), JSONObject().put("T", T))
    @Synchronized fun unmark(T: Long) { if (marked(T)) store.writeObj(markKey(), JSONObject()) }

    // ------------------------------------------------------------------ settlement
    /**
     * Settlement (2026-11-28, fixed): the bets are made on BINANCE Prediction (Predict.fun), so the result is BINANCE's OWN official
     * result (BnPublic, public, no key): Up if the Chainlink price at the round END > the price at the START, Down if lower, 50-50 if
     * equal. Until 2026-11-28 the app used Polymarket's result (60 s average rule), which named a different winner on ~11% of rounds:
     * the app showed wins the account did not get.
     * If Binance has not published 3 min after the round end, an ESTIMATE from Binance spot 1m bars is shown (close of the last minute
     * vs open of the first, tie = 50-50; matched the official result 99.6% with 1 s data) and replaced by the official result later.
     */
    fun settle(api: Binance, now: Long = api.nowMs()) {
        // provisional = anything not from Binance's official result (incl. old Polymarket results): re-checked for 48 h and corrected
        val official = if (mk.pm) PM_OFFICIAL else OFFICIAL
        fun officialResult(T: Long) = if (mk.pm) PmPublic.result(mk, T) else BnPublic.result(mk, T)
        val provisional = (raw(ROUNDS) + raw(BETS)).filter { it.has("up") && it.optString("src") != official && it.getLong("T") > now - 48 * 3_600_000L }
            .map { it.getLong("T") }.filter { (recheckAt[it] ?: 0L) <= now }.toSortedSet().toList().takeLast(10)
        provisional.forEach { recheckAt[it] = now + 120_000L }
        val pending = (raw(ROUNDS).filter { !it.has("up") }.map { it.getLong("T") } + raw(BETS).filter { !it.has("up") }.map { it.getLong("T") })
            .filter { it + mk.round + 5_000 <= now }.toSortedSet()
        if (pending.isEmpty() && provisional.isEmpty()) return
        val res = HashMap<Long, Int>(); val src = HashMap<Long, String>()
        for (T in provisional) officialResult(T)?.let { res[T] = it; src[T] = official }
        for (T in pending.toList().takeLast(200)) {
            val real = officialResult(T)
            if (real != null) { res[T] = real; src[T] = official; continue }
            // give the venue time to publish (Binance 3 min; Polymarket's oracle can take ~10 min)
            if (now < T + mk.round + (if (mk.pm) 600_000 else 180_000)) continue
            val n = mk.roundMin
            if (mk.pm) {
                // Polymarket estimate: average of the last minute >= average of the minute before the start (typical price of 1m bars)
                val a = api.request("GET", "/api/v3/klines", mapOf("symbol" to mk.symbol, "interval" to "1m", "startTime" to T - MIN_MS, "limit" to n + 1), host = Binance.SPOT) as JSONArray
                if (a.length() < n + 1 || a.getJSONArray(0).getLong(0) != T - MIN_MS) continue
                fun tp(i: Int) = a.getJSONArray(i).let { (it.getString(2).toDouble() + it.getString(3).toDouble() + it.getString(4).toDouble()) / 3 }
                res[T] = if (tp(n) >= tp(0)) 1 else 0
                src[T] = "polymarket estimate"
                continue
            }
            val a = api.request("GET", "/api/v3/klines", mapOf("symbol" to mk.symbol, "interval" to "1m", "startTime" to T, "limit" to n), host = Binance.SPOT) as JSONArray
            if (a.length() < n || a.getJSONArray(0).getLong(0) != T) continue
            fun px(i: Int, k: Int) = a.getJSONArray(i).getString(k).toDouble()
            val start = px(0, 1); val end = px(n - 1, 4)
            res[T] = if (end > start) 1 else if (end < start) 0 else 2
            src[T] = "binance estimate"
        }
        if (res.isEmpty()) return
        synchronized(this) {
            // a market result always wins; a Binance calc only fills a row that has no result yet
            fun apply(o: JSONObject) {
                val T = o.getLong("T"); val r = res[T] ?: return; val s = src[T]
                if (replaceResult(o.has("up"), o.optString("src"), s)) { o.put("up", r); o.put("src", s) }
            }
            saveRounds(raw(ROUNDS).onEach { apply(it) })
            saveBets(raw(BETS).onEach { if (isOfficial(src[it.getLong("T")])) apply(it) })
        }
    }
    private val recheckAt = HashMap<Long, Long>()
    companion object {
        /** result source: Binance Prediction's own official result (final) */
        const val OFFICIAL = "binance official"
        /** result source of the Polymarket markets: Polymarket's own resolved result (final) */
        const val PM_OFFICIAL = "polymarket official"
        private const val MIN_MS = 60_000L
        fun isOfficial(s: String?) = s == OFFICIAL || s == PM_OFFICIAL
        /** Should a new result replace the stored one? No result yet: yes. The venue's official result replaces anything else (an estimate,
         *  or an old result from the other venue); nothing replaces an official result; an estimate never replaces anything. */
        fun replaceResult(hasUp: Boolean, curSrc: String?, newSrc: String?) = !hasUp || (isOfficial(newSrc) && curSrc != newSrc)
    }

    // ------------------------------------------------------------------ risk (PredictAI RiskManager, from the bet record)
    private fun dayStart(now: Long) = now - (now + 5 * 3_600_000L) % 86_400_000L     // midnight PKT

    /** null = allowed, else the reason it is blocked. */
    fun riskBlock(cfg: Cfg, mode: String, now: Long): String? {
        val b = bets().filter { it.mode == mode && it.filled }
        val today = b.filter { it.T >= dayStart(now) }
        if (cfg.maxTradesDay > 0 && today.size >= cfg.maxTradesDay) return "max ${cfg.maxTradesDay} trades today reached"
        val dayPnl = today.sumOf { it.pnl ?: 0.0 }
        if (cfg.dailyLossUsdt > 0 && dayPnl <= -cfg.dailyLossUsdt) return "daily loss limit ${String.format(java.util.Locale.US, "%.2f", cfg.dailyLossUsdt)} USDT reached"
        if (cfg.lossStreak > 0) {
            val done = b.filter { it.pnl != null }.sortedBy { it.T }
            val tail = done.takeLastWhile { (it.pnl ?: 0.0) < 0 }
            if (tail.size >= cfg.lossStreak) {
                val until = tail.last().T + mk.round + cfg.pauseMin * 60_000L
                if (now < until) return "${tail.size} losses in a row: paused for ${(until - now) / 60_000 + 1} min"
            }
        }
        return null
    }

    // ------------------------------------------------------------------ the shared entry path
    /** killed (not filled) orders per round, for the retry limit (in memory: it only matters inside the entry window) */
    private val failedTries = HashMap<Long, Int>()

    /**
     * Stake in USDT (rules in Staking.kt). flat: the base stake. edge / tiers / kelly: sized from the calibrated win rate against the
     * share price; floor 1.5 in LIVE (the exchange minimum), 0.1 in PAPER. 0 = no edge at this price: no bet.
     * No price known: the base stake. bankroll = kelly mode only: LIVE = the real Prediction balance, PAPER = cfg.bankroll.
     */
    fun sizedStake(cfg: Cfg, p: Double, price: Double?, mode: String, bankroll: Double = cfg.bankroll): Double =
        Staking.sized(cfg.stakeMode, cfg.stake, p, price, mode == "live", cfg.edgeUnitPct, cfg.stakeCapX, cfg.kellyFrac, cfg.kellyCapPct, bankroll)

    /** exchange order status -> "NOT FILLED" / "PARTIAL" / "FILLED"; null = still pending or unknown wording */
    fun classify(status: String?): String? {
        val s = status?.lowercase() ?: return null
        return when {
            listOf("fail", "cancel", "reject", "expire", "kill", "unfill", "refund").any { s.contains(it) } -> "NOT FILLED"
            s.contains("partial") -> "PARTIAL"
            s.contains("fill") -> "FILLED"
            else -> null
        }
    }

    /** Watch a just-placed order for a moment: "NOT FILLED" / "FILLED" / "PARTIAL", or null = not visible or still pending. */
    private fun confirmFill(api: PredictionApi, w: PredictionApi.Wallet, id: String): String? {
        for (i in 0 until 4) {
            Thread.sleep(if (i == 0) 1_000L else 1_500L)
            val s = runCatching { api.orders(w).firstOrNull { it.orderId == id }?.status }.getOrNull()
            classify(s)?.let { return it }
        }
        return null
    }

    /** quiet = skipped on purpose (outside the selected hours): no alert */
    class Step(val done: Boolean, val text: String, val placed: Boolean = false, val quiet: Boolean = false)

    /** effective entry window: the 1-second models are called 10-15 s after the start, so they get at least 30 s */
    fun window(cfg: Cfg) = if (mk.s1) maxOf(cfg.windowSec, 30) else cfg.windowSec

    /**
     * One attempt to enter the round of call c. done = stop trying this round. Blocking network calls.
     * api = Binance Prediction API (null without a saved key: PAPER then uses the paper price); pm = Polymarket trader (Polymarket markets).
     */
    @Synchronized fun tryEnter(c: Btc5mStruct.Call, cfg: Cfg, api: PredictionApi?, now: Long, pm: PmTrader? = null): Step {
        val T = c.roundStart
        val mode = cfg.mode
        val us = java.util.Locale.US
        fun skip(note: String): Step { noteRound(T, note); return Step(true, note) }
        if (c.side == "NONE") return Step(true, "no call this round")
        if (hasBet(T, mode) || (mode == "live" && marked(T))) return Step(true, "round already traded")
        if (!cfg.inHours(T)) { noteRound(T, "outside selected hours (${Cfg.label(T)}): not bet"); return Step(true, "outside selected hours (${Cfg.label(T)})", quiet = true) }
        // early mode: buy only BEFORE the round starts (the call was made from the candles at T-10 s); no entry window
        if (cfg.early && now >= T) return skip("round started before an early buy was possible: skipped")
        if (!cfg.early && (now - T) / 1000 > window(cfg)) return skip("entry window (${window(cfg)}s) passed: call ready ${(now - T) / 1000}s after the start")
        if (mode == "live" && !cfg.armed) return skip("LIVE not armed")
        liveBlock(mode, cfg, api, pm)?.let { return skip(it) }
        if (mode == "paper" && !mk.pm) {
            if (!mk.bn) return skip("UNVERIFIED_SETTLEMENT: This model uses TWAP. Select ETH 5m 1s on Binance for its venue-aligned model.")
            if (api == null) return skip("INVALID_EXECUTION: Connect Binance Prediction credentials for executable paper quotes.")
            if (!cfg.useQuotes) return skip("INVALID_EXECUTION: Enable real Binance quotes for paper auto-entry.")
        }
        riskBlock(cfg, mode, now)?.let { return skip("risk: $it") }
        val p = c.winP
        if (p < cfg.minP) return skip("win rate ${String.format(us, "%.1f", p * 100)}% < min ${String.format(us, "%.1f", cfg.minP * 100)}%")
        return enter(T, c.side, p, cfg, api, pm, now, manual = false)
    }

    private fun liveBlock(mode: String, cfg: Cfg, api: PredictionApi?, pm: PmTrader?): String? = when {
        mode != "live" -> null
        !mk.pm && api == null -> "LIVE needs a Binance Prediction API key"
        mk.pm && pm == null -> "LIVE needs the Polymarket connection (key + wallet address)"
        cfg.stake < (if (mk.pm) 1.0 else 1.5) -> "LIVE stake must be at least ${if (mk.pm) "1.00 USDC" else "1.50 USDT"}"
        else -> null
    }

    /**
     * Manual trade (build #47): the UP / DOWN buttons buy the CURRENT round at the base stake, in the market's mode (PAPER or LIVE),
     * on the market's venue, through the same price / order / settlement path as the auto bets; no model, edge or hour check.
     */
    @Synchronized fun manualEnter(side: String, cfg: Cfg, api: PredictionApi?, pm: PmTrader?, now: Long): Step {
        val T = now / mk.round * mk.round
        val mode = cfg.mode
        if (side != "UP" && side != "DOWN") return Step(true, "unknown side $side")
        if (hasBet(T, mode) || (mode == "live" && marked(T))) return Step(true, "this round already has a ${mode.uppercase()} bet")
        if (now - T > mk.round - 20_000L) return Step(true, "less than 20 s left in this round: wait for the next one")
        liveBlock(mode, cfg, api, pm)?.let { return Step(true, it) }
        riskBlock(cfg, mode, now)?.let { return Step(true, "risk: $it") }
        return enter(T, side, null, cfg, api, pm, now, manual = true)
    }

    private fun availablePaperCapital(cfg: Cfg): Double {
        val paper = bets().filter { it.mode == "paper" && it.filled }
        return cfg.bankroll + paper.sumOf { it.pnl ?: -it.stake }
    }

    /** price + (LIVE) order for one bet. p = calibrated win rate (null = manual bet: base stake, no edge / price gates) */
    private fun enter(T: Long, side: String, p: Double?, cfg: Cfg, api: PredictionApi?, pm: PmTrader?, now: Long, manual: Boolean): Step {
        val mode = cfg.mode
        val us = java.util.Locale.US
        val tag = if (manual) "MANUAL " else ""
        fun skip(note: String, price: Double? = null, edge: Double? = null, done: Boolean = true): Step {
            if (!manual) noteRound(T, note, price, edge); return Step(done, tag + note)
        }
        fun size(px: Double?, bank: Double) = if (p == null) cfg.stake else sizedStake(cfg, p, px, mode, bank)
        fun edgeTxt(e: Double?) = e?.let { " · edge ${String.format(us, "%+.1f", it)}%" } ?: ""
        if (mk.pm) return enterPm(T, side, p, cfg, pm, now, manual)

        // executable price (Binance Prediction)
        val quoteStarted = android.os.SystemClock.elapsedRealtime()
        val fee = PredictionApi.FEE_BPS / 10_000.0
        var cost: Double; var shares: Double; var source: String
        var q: PredictionApi.Quote? = null
        var quoteReceived: Long? = null
        var wallet: PredictionApi.Wallet? = null
        var plan: PredictionApi.Funding? = null
        var market: PredictionApi.Market? = null
        var stake: Double
        var usedLivePx = false
        // no key (or manual): Binance markets use the live Binance trade price of the round (the Binance model's call price if it has one)
        val useLiveTrades = api == null || BnPublic.qByRound[T] != null || manual
        if (api != null && (mode == "live" || cfg.useQuotes)) {
            try {
                wallet = api.wallet()
                val bal = api.balances()
                market = try { api.market(T, mk) } catch (e: UserError) {
                    if (cfg.early && !manual) { noteDiag(T, api.lastDiag); return Step(false, "next round market not listed yet (${(now - T) / 1000}s)") } else throw e
                }
                if (!manual) noteDiag(T, api.lastDiag)
                if (cfg.early && !manual) noteMarket(T, now, market.let { if (side == "UP") it.up.price else it.down.price })
                val tok = if (side == "UP") market.up else market.down
                // stake by edge: size the bet from the calibrated win rate against the listed price (the real quote is checked again below)
                val wb = runCatching { api.walletBalance(wallet) }.getOrNull()
                stake = size(tok.price, if (mode == "live") api.bankroll(bal, wb) else cfg.bankroll)
                if (stake <= 0.0) return skip("stake rule (${Staking.title(cfg.stakeMode)}): no bet at the listed price ${String.format(us, "%.1f", (tok.price ?: 0.0) * 100)} cents", done = false)
                plan = api.funding(bal, wb, stake)
                if (plan == null && mode == "live") return skip("not enough Prediction balance for ${String.format(us, "%.2f", stake)} USDT")
                // PAPER (2026-11-28): always a REAL quote. The exchange refuses quotes above the balance ("enough USDT") or below its
                // minimum ("too small"), so paper asks for a quote it can get (balance-limited, at least 1.5 USDT) and uses that real
                // price per share for its paper stake. No real quote = no paper bet (retried inside the window), never an assumed price.
                val qAmt = if (mode == "live") stake else Staking.paperQuoteAmount(stake, api.bankroll(bal, wb))
                val qPlan = if (mode == "live") plan else api.funding(bal, wb, qAmt)
                q = api.quote(wallet, tok.tokenId, qAmt, minOf(market.slippageBps, 200), qPlan?.source ?: "MPC")
                quoteReceived = android.os.SystemClock.elapsedRealtime()
                if (q.expireAt > 0 && q.expireAt <= api.nowMs()) return Step(false, tag + "quote expired, retrying")
                if (!(q.shares > 0)) return Step(false, tag + "quote returned no shares, retrying")
                if (mode == "live" || kotlin.math.abs(qAmt - stake) < 1e-9) { cost = q.cost; shares = q.shares; source = "quote" }
                else { cost = stake; shares = stake * q.shares / q.cost; source = "real quote for ${String.format(us, "%.2f", qAmt)} USDT, same price per share" }
            } catch (e: Exception) {
                val m = (e as? BinanceException)?.msg ?: e.message ?: e.javaClass.simpleName
                if (mode == "live") return Step(false, tag + "Binance quote failed: $m")
                return skip("PAPER: no real Binance quote (${m.take(80)}): not bet, retrying", done = false)
            }
        } else if (useLiveTrades) {
            // without a key: the LIVE Binance trade price of the side (Binance model: the 8-14 s mean used by the call; otherwise / manual:
            // the latest trades of the round) + the 2% fee
            val qq = BnPublic.qByRound[T] ?: runCatching {
                val id = BnPublic.marketId(mk, T) ?: return skip("Binance market for this round not found", done = false)
                ((now - T) / 1000).toInt().coerceIn(1, 299).let { sec -> BnPublic.upPrice(BnPublic.trades(id, T, sec), (sec - 30).coerceAtLeast(0), sec, sec) }
            }.getOrElse { return skip("Binance trades failed: ${it.message?.take(80)}", done = false) }
                ?: return skip("no Binance trades in this round yet: no live price", done = false)
            val sidePx = if (side == "UP") qq else 1 - qq
            stake = size(sidePx / (1 - fee), cfg.bankroll)
            if (stake <= 0.0) return skip("stake rule (${Staking.title(cfg.stakeMode)}): no bet at the live Binance price ${String.format(us, "%.1f", sidePx * 100)} cents")
            cost = stake; shares = stake * (1 - fee) / sidePx
            source = "live Binance trades price ${String.format(us, "%.1f", sidePx * 100)}c + 2% fee (no Prediction key: no quote)"
            usedLivePx = true
        } else {
            stake = size(cfg.paperCents / 100, cfg.bankroll)
            if (stake <= 0.0) return skip("stake rule (${Staking.title(cfg.stakeMode)}): no bet at the paper price")
            cost = stake; shares = stake * (1 - fee) / (cfg.paperCents / 100)
            source = "ASSUMED paper price ${cfg.paperCents.toInt()}c (no Prediction API key or real quotes off): not a real price"
        }
        val price = cost / shares
        if (mode == "paper" && !manual) {
            val received = quoteReceived
                ?: return skip("INVALID_EXECUTION: paper auto-entry requires an executable quote", done = false)
            val available = availablePaperCapital(cfg)
            val checkedAt = android.os.SystemClock.elapsedRealtime()
            val executionNow = now + (checkedAt - quoteStarted)
            val entryDeadline = if (cfg.early) T else T + window(cfg) * 1000L
            if (executionNow >= entryDeadline) return skip("INSUFFICIENT_TIME: Binance quote arrived after the entry window")
            if (q != null && q.expireAt > 0 && q.expireAt <= executionNow) {
                return skip("STALE_QUOTE: Binance quote expired", done = false)
            }
            val decision = QuantDecision.evaluate(
                p, price, shares, available, checkedAt - received, T + mk.round - executionNow,
                settlementVerified = market != null && mk.bn
            )
            decision.rejection?.let { return skip("${it.name}: ${it.description}", price, done = false) }
        } else if (mode == "paper" && cost > availablePaperCapital(cfg)) {
            return skip("RISK_LIMIT: insufficient paper capital", price)
        }
        val edge = p?.let { (it * shares - cost) / cost * 100 }
        if (!manual && cfg.maxPriceCents > 0 && price * 100 > cfg.maxPriceCents) {
            // price cap: the share can still get cheaper inside the window, so retry with a fresh quote (not for the paper price)
            return skip("price ${String.format(us, "%.1f", price * 100)} cents > cap ${String.format(us, "%.0f", cfg.maxPriceCents)} cents",
                price, edge, done = q == null)
        }
        if (!manual && edge != null && p != null && edge < cfg.minEdgePct) {
            // the share price can still drop inside the window: retry with a fresh quote unless it is the paper price
            return skip("edge ${String.format(us, "%+.1f", edge)}% < ${cfg.minEdgePct}% at ${String.format(us, "%.1f", price * 100)}¢ (break-even ${String.format(us, "%.1f", p * 100)}¢)",
                price, edge, done = q == null)
        }

        if (mode == "paper") {
            addBet("paper", T, side, if (q == null && !usedLivePx) null else price * 100, cost, auto = !manual, winP = p)   // null = assumed price (flagged)
            if (!manual) noteRound(T, "PAPER $side at ${(now - T) / 1000}s · ${String.format(us, "%.1f", price * 100)}¢${edgeTxt(edge)} · $source", price, edge)
            return Step(true, "${tag}paper bet $side ${String.format(us, "%.2f", cost)} USDT at ${String.format(us, "%.1f", price * 100)}¢${edgeTxt(edge)}", placed = true)
        }

        // LIVE: mark first (S1), then order once
        val quote = q ?: return Step(false, tag + "no quote")
        val w = wallet!!; val pl = plan!!; val mkt = market!!
        if (marked(T)) return Step(true, "round already traded")
        mark(T)
        return try {
            val id = api!!.placeOrder(w, quote, pl.accountType, minOf(mkt.slippageBps, 200), pl.source)
            // a FOK order that the exchange kills still returns an id: look the order up before it counts as a bet
            val fill = confirmFill(api, w, id)
            if (fill == "NOT FILLED") {
                unmark(T)
                val n = (failedTries[T] ?: 0) + 1; failedTries[T] = n
                if (failedTries.size > 50) failedTries.keys.filter { it < T - 3_600_000L }.forEach { failedTries.remove(it) }
                if (!manual) noteRound(T, "order $id killed by the exchange (not filled), order $n of ${cfg.orderTries}", price, edge)
                return if (n >= cfg.orderTries || manual) Step(true, "${tag}order not filled (killed by Binance): no money spent")
                       else Step(false, "order not filled (killed), re-quoting: order $n of ${cfg.orderTries}")
            }
            addBet("live", T, side, price * 100, cost, auto = !manual, orderId = id, winP = p, status = fill ?: "OK")
            if (!manual) noteRound(T, "LIVE $side at ${(now - T) / 1000}s · order $id · ${String.format(us, "%.1f", price * 100)}¢${edgeTxt(edge)}", price, edge)
            Step(true, "${tag}LIVE $side ${String.format(us, "%.2f", cost)} USDT at ${String.format(us, "%.1f", price * 100)}¢ · order $id", placed = true)
        } catch (e: BinanceException) {
            if (e.status in 400..499) {
                unmark(T)
                Step(manual, "${tag}Binance rejected the order: ${e.msg}")
            } else {
                addBet("live", T, side, price * 100, cost, auto = !manual, status = "UNKNOWN", winP = p)
                skip("LIVE order outcome UNKNOWN (${e.msg}): not resent, check Binance", price, edge)
            }
        } catch (e: Exception) {
            addBet("live", T, side, price * 100, cost, auto = !manual, status = "UNKNOWN", winP = p)
            skip("LIVE order outcome UNKNOWN (${e.message}): not resent, check Binance", price, edge)
        }
    }

    /**
     * Polymarket (build #47): price = the real order book (asks walked for the stake, taker fee on top, market's own fee schedule);
     * PAPER records that fill, LIVE sends a FOK market BUY capped 2 ticks above the last level needed.
     */
    private fun enterPm(T: Long, side: String, p: Double?, cfg: Cfg, pm: PmTrader?, now: Long, manual: Boolean): Step {
        val mode = cfg.mode
        val us = java.util.Locale.US
        val tag = if (manual) "MANUAL " else ""
        fun skip(note: String, price: Double? = null, edge: Double? = null, done: Boolean = true): Step {
            if (!manual) noteRound(T, note, price, edge); return Step(done, tag + note)
        }
        fun c(x: Double) = String.format(us, "%.1f", x * 100)
        val m = try { PmPublic.market(mk, T) } catch (e: Exception) { return skip("Polymarket market lookup failed: ${e.message?.take(80)}", done = false) }
            ?: return skip("Polymarket market for this round not found yet", done = false)
        if (!m.accepting) return skip("Polymarket market is not accepting orders")
        val tok = if (side == "UP") m.up else m.down
        val quoteStarted = android.os.SystemClock.elapsedRealtime()
        val asks = try { PmPublic.asks(tok) } catch (e: Exception) { return skip("Polymarket order book failed: ${e.message?.take(80)}", done = false) }
        val best = asks.firstOrNull()?.first ?: return skip("no Polymarket sellers of $side right now", done = false)
        val bank = if (mode == "live") (try { pm!!.balance() } catch (e: Exception) { return skip("Polymarket balance failed: ${e.message?.take(120)}", done = manual) } ?: 0.0) else cfg.bankroll
        val per = best + PmPublic.fee(1.0, best, m.feeRate, m.feeExp)
        val stake = if (p == null) cfg.stake else sizedStake(cfg, p, per, mode, bank)
        if (stake <= 0.0) return skip("stake rule (${Staking.title(cfg.stakeMode)}): no bet at ${c(per)}¢", done = false)
        if (mode == "live" && stake > bank + 1e-9) return skip("not enough Polymarket balance (${String.format(us, "%.2f", bank)} USDC) for ${String.format(us, "%.2f", stake)}")
        val fill = PmPublic.buyFill(asks, stake, m.feeRate, m.feeExp) ?: return skip("not enough Polymarket sellers for ${String.format(us, "%.2f", stake)} USDC", done = false)
        val price = fill.price
        if (mode == "paper" && !manual) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - quoteStarted
            val decision = QuantDecision.evaluate(
                p, price, fill.shares, availablePaperCapital(cfg), elapsed, T + mk.round - now - elapsed,
                settlementVerified = m.conditionId.isNotBlank()
            )
            decision.rejection?.let { return skip("${it.name}: ${it.description}", price, done = false) }
        } else if (mode == "paper" && fill.cost > availablePaperCapital(cfg)) {
            return skip("RISK_LIMIT: insufficient paper capital", price)
        }
        val edge = p?.let { (it * fill.shares - fill.cost) / fill.cost * 100 }
        val edgeTxt = edge?.let { " · edge ${String.format(us, "%+.1f", it)}%" } ?: ""
        if (!manual && cfg.maxPriceCents > 0 && price * 100 > cfg.maxPriceCents)
            return skip("price ${c(price)}¢ > cap ${cfg.maxPriceCents.toInt()}¢", price, edge, done = false)
        if (!manual && edge != null && edge < cfg.minEdgePct)
            return skip("edge ${String.format(us, "%+.1f", edge)}% < ${cfg.minEdgePct}% at ${c(price)}¢", price, edge, done = false)
        val src = "Polymarket book, best ask ${c(best)}¢, fee ${String.format(us, "%.3f", fill.fee)}"
        if (mode == "paper") {
            addBet("paper", T, side, price * 100, fill.cost, auto = !manual, winP = p)
            if (!manual) noteRound(T, "PAPER $side at ${(now - T) / 1000}s · ${c(price)}¢$edgeTxt · $src", price, edge)
            return Step(true, "${tag}paper bet $side ${String.format(us, "%.2f", fill.cost)} USDC at ${c(price)}¢$edgeTxt", placed = true)
        }
        // LIVE
        if (marked(T)) return Step(true, "round already traded")
        mark(T)
        val maxPx = minOf(0.99, kotlin.math.ceil((fill.worstPx + 2 * m.tick) / m.tick - 1e-9) * m.tick)
        // the fee is charged on top: send the notional only
        val r = try { pm!!.buy(m, tok, fill.usdt, maxPx) } catch (e: Exception) {
            addBet("live", T, side, price * 100, fill.cost, auto = !manual, status = "UNKNOWN", winP = p)
            return skip("LIVE Polymarket order outcome UNKNOWN (${e.message?.take(120)}): not resent, check polymarket.com", price, edge)
        }
        if (r.success && r.status.equals("matched", true)) {
            val sh = r.taking?.takeIf { it > 0 } ?: fill.shares
            val spent = r.making?.takeIf { it > 0 } ?: fill.usdt
            val cost = spent + PmPublic.fee(sh, spent / sh, m.feeRate, m.feeExp)
            addBet("live", T, side, cost / sh * 100, cost, auto = !manual, orderId = r.orderId, winP = p, status = "FILLED")
            if (!manual) noteRound(T, "LIVE $side at ${(now - T) / 1000}s · Polymarket order ${r.orderId.take(12)} · ${c(cost / sh)}¢$edgeTxt", cost / sh, edge)
            return Step(true, "${tag}LIVE $side ${String.format(us, "%.2f", cost)} USDC at ${c(cost / sh)}¢ · Polymarket order ${r.orderId.take(12)}", placed = true)
        }
        if (r.success && (r.status.equals("delayed", true) || r.status.equals("live", true))) {
            addBet("live", T, side, price * 100, fill.cost, auto = !manual, orderId = r.orderId, winP = p, status = "UNKNOWN")
            return skip("Polymarket order ${r.status} (not filled yet): check polymarket.com", price, edge)
        }
        unmark(T)
        val n = (failedTries[T] ?: 0) + 1; failedTries[T] = n
        val why = "Polymarket rejected the order: ${r.error.ifBlank { r.raw.take(160) }}"
        return skip(why, price, edge, done = manual || n >= cfg.orderTries)
    }

    /**
     * LIVE fill check (2026-11-27). place-order returns an order id for a FOK order even when the exchange then kills it
     * (order history: "Failed 0.00%"), so an order id is NOT proof of a fill. Every live bet still "OK" is looked up in the
     * wallet's order list: Failed / cancelled / rejected / expired -> "NOT FILLED" (no shares, no payout: left out of results
     * and stats); Filled -> "FILLED"; partly filled -> "PARTIAL"; not found or still pending -> unchanged, checked again next loop.
     */
    fun reconcileFills(api: PredictionApi, now: Long) {
        val pend = raw(BETS).filter { it.getString("mode") == "live" && it.optString("orderId").isNotBlank() &&
            it.optString("status", "OK") == "OK" && now - it.getLong("id") > 15_000 }
        if (pend.isEmpty()) return
        val byId = api.orders(api.wallet()).associateBy { it.orderId }
        val upd = HashMap<Long, String>()
        for (o in pend) {
            val ns = classify(byId[o.optString("orderId")]?.status) ?: continue
            upd[o.getLong("id")] = ns
        }
        if (upd.isEmpty()) return
        synchronized(this) { saveBets(raw(BETS).onEach { o -> upd[o.getLong("id")]?.let { o.put("status", it) } }) }
    }

    // ------------------------------------------------------------------ stats
    fun stats(mode: String, since: Long = 0L): Stats {
        val b = bets().filter { it.mode == mode && it.T >= since && it.filled }
        val done = b.filter { it.pnl != null }.sortedBy { it.T }
        var eq = 0.0; var peak = 0.0; var dd = 0.0
        for (x in done) { eq += x.pnl ?: 0.0; peak = maxOf(peak, eq); dd = maxOf(dd, peak - eq) }
        return Stats(done.size, done.count { it.win == true }, eq, done.sumOf { it.stake }, b.size - done.size, dd)
    }

    fun callStats(): Pair<Int, Int> {
        val c = rounds().filter { it.win != null }
        return c.size to c.count { it.win == true }
    }

    fun csv(): String {
        val us = java.util.Locale.US
        val sb = StringBuilder("type,mode,round_utc_ms,side,p_up,backtest_win_p,price_per_share,edge_pct,open,projected_close,stake,order_id,status,result,pnl,note,market_open_at_s,market_listed_price,bet_at_s,market_diag,result_source,price_assumed\n")
        val srcR = raw(ROUNDS).associate { it.getLong("T") to it.optString("src") }
        val srcB = raw(BETS).associate { it.getLong("id") to it.optString("src") }
        val mk = raw(ROUNDS).filter { it.has("mkAt") }.associate { it.getLong("T") to (it.getLong("mkAt") to dOpt(it, "mkPx")) }
        val dg = raw(ROUNDS).filter { it.has("mkDiag") }.associate { it.getLong("T") to it.getString("mkDiag").replace("\"", "'").replace(",", ";") }
        val dts = raw(BETS).associate { it.getLong("id") to (if (it.has("dt")) it.getLong("dt").toString() else "") }
        for (r in rounds()) sb.append("round,,${r.T},${r.side},${String.format(us, "%.4f", r.p)},${r.winP ?: ""},${r.price ?: ""},${r.edge?.let { String.format(us, "%.2f", it) } ?: ""}," +
            "${r.open},${String.format(us, "%.2f", r.projClose)},,,,${r.win?.let { if (it) "WIN" else "LOSS" } ?: if (r.up == 2) "TIE" else ""},,\"${r.note.replace("\"", "'")}\",${mk[r.T]?.first ?: ""},${mk[r.T]?.second ?: ""},,\"${dg[r.T] ?: ""}\",${srcR[r.T] ?: ""},\n")
        for (b in bets()) sb.append("bet,${b.mode},${b.T},${b.side},,${b.winP ?: ""},${String.format(us, "%.4f", b.share)},,,,${b.stake},${b.orderId ?: ""},${b.status}," +
            "${b.win?.let { if (it) "WIN" else "LOSS" } ?: if (b.up == 2) "TIE" else ""},${b.pnl?.let { String.format(us, "%.4f", it) } ?: ""},,,,${dts[b.id] ?: ""},,${srcB[b.id] ?: ""},${if (b.assumed) "YES" else ""}\n")
        return sb.toString()
    }
}
