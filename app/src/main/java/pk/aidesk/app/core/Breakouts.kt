package pk.aidesk.app.core

import org.json.JSONArray
import org.json.JSONObject

/** Daily base-breakout scan (signals only). Same rules as AI Desk's Pump hunter. */
class Breakout(val symbol: String, val day: Long, val close: Double, val dayPct: Double, val baseHigh: Double, val baseLow: Double,
               val rangePct: Double, val volX: Double, val slPct: Double, val tpPct: Double) {
    val entryFrom: Long get() = day + Breakouts.DAY
    fun toJson(): JSONObject = JSONObject().apply {
        put("symbol", symbol); put("day", day); put("close", close); put("dayPct", dayPct); put("baseHigh", baseHigh); put("baseLow", baseLow)
        put("rangePct", rangePct); put("volX", volX); put("slPct", slPct); put("tpPct", tpPct)
    }

    companion object {
        fun from(o: JSONObject) = Breakout(o.getString("symbol"), o.getLong("day"), o.getDouble("close"), o.getDouble("dayPct"),
            o.getDouble("baseHigh"), o.getDouble("baseLow"), o.getDouble("rangePct"), o.getDouble("volX"), o.optDouble("slPct", 20.0), o.optDouble("tpPct", 60.0))
    }
}

class BreakoutScan(val day: Long, val at: Long, val checked: Int, val list: List<Breakout>)

class Breakouts(private val store: Store) {
    companion object {
        const val DAY = 86_400_000L
        private val SCAN_LOCK = Any()
        private val SKIP = setOf("BTCUSDT", "ETHUSDT", "USDCUSDT", "BTCDOMUSDT")
        const val BASE_DAYS = 60; const val RANGE = 60.0; const val MIN_DAY = 8.0; const val MAX_DAY = 35.0
        const val VOL_X = 3.0; const val SL = 20.0; const val TP = 60.0
    }

    private fun coins(api: Binance): Map<String, JSONObject> = api.exchangeInfo(fresh = false).filterValues {
        it.optString("quoteAsset") == "USDT" && it.optString("contractType") == "PERPETUAL" &&
            it.optString("status") == "TRADING" && it.optString("underlyingType", "COIN") == "COIN"
    }

    fun lastScan(): BreakoutScan? = store.readObj("pump_breakouts.json")?.let { o ->
        runCatching {
            val a = o.getJSONArray("list")
            BreakoutScan(o.getLong("day"), o.getLong("at"), o.optInt("checked"), (0 until a.length()).map { Breakout.from(a.getJSONObject(it)) })
        }.getOrNull()
    }

    /** Scan every USDT perp's daily candles once per UTC day (after 00:00 UTC = 05:00 PKT). force = scan again now. */
    fun breakouts(api: Binance, now: Long = api.nowMs(), force: Boolean = false): BreakoutScan = synchronized(SCAN_LOCK) {
        val today = now / DAY * DAY
        lastScan()?.let { if (!force && it.day == today) return it }
        val W = BASE_DAYS
        val out = ArrayList<Breakout>()
        var checked = 0
        for (s in coins(api).keys) {
            if (s in SKIP) continue
            val k = runCatching { api.klines(s, "1d", limit = W + 14) }.getOrNull() ?: continue
            val rows = (0 until k.length()).map { k.getJSONArray(it) }.filter { it.getLong(6) < now }
            if (rows.size < W + 11) continue                 // coin must be old enough (same as the backtest)
            checked++
            val i = rows.size - 1
            val h = rows.map { it.getString(2).toDouble() }; val l = rows.map { it.getString(3).toDouble() }
            val cl = rows.map { it.getString(4).toDouble() }; val qv = rows.map { it.getString(7).toDouble() }
            val r1 = (cl[i] / cl[i - 1] - 1) * 100
            if (r1 < MIN_DAY || r1 > MAX_DAY) continue
            val hi = h.subList(i - W, i).max(); val lo = l.subList(i - W, i).min()
            val range = (hi / lo - 1) * 100
            if (range > RANGE || cl[i] <= hi) continue
            val avg = qv.subList(i - W, i).average()
            if (avg <= 0 || qv[i] < VOL_X * avg) continue
            out += Breakout(s, rows[i].getLong(0), cl[i], r1, hi, lo, range, qv[i] / avg, SL, TP)
        }
        val sc = BreakoutScan(today, now, checked, out.sortedByDescending { it.volX })
        store.writeObj("pump_breakouts.json", JSONObject().apply {
            put("day", sc.day); put("at", sc.at); put("checked", sc.checked); put("list", JSONArray(sc.list.map { it.toJson() }))
        })
        store.log("INFO", "Daily breakout scan checked $checked coins, ${out.size} breakout(s)")
        sc
    }
}
