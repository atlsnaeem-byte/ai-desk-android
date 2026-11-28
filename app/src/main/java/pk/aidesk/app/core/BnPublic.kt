package pk.aidesk.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Binance Prediction (Predict.fun, BNB chain) PUBLIC data, no API key (2026-11-28). The app's orders go to these markets, so their
 * OWN settlement is the truth: Up if the Chainlink ETH/USDT price at the END of the round > the price at the START (Binance top-of-book
 * mid), Down if lower, 50-50 if equal. This is NOT Polymarket's rule (60 s averages), which gave a different winner on ~11% of rounds.
 *  - event/detail {eventSlug "<coin>-up-or-down-<n>m", startDate ms}: status, startPrice / endPrice, winner, marketId
 *  - pf/market/activity {marketId, lastBlockTime s, lastId}: the 20 latest trades at or before lastBlockTime (price + time)
 * Verified in Python (bn_results.py / bn_tapes.py): 7,950 Nov rounds, prices matched the user's real fills.
 */
object BnPublic {
    private const val BASE = "https://www.binance.com/bapi/defi/v1/public/wallet-direct/prediction"
    private val marketIds = ConcurrentHashMap<String, Long>()
    /** Up price (mean of real trades 8-14 s after the start) used for a round's call: T -> q */
    val qByRound = ConcurrentHashMap<Long, Double>()

    fun slug(mk: Btc5mStruct.Mk) = "${mk.coin.lowercase()}-up-or-down-${mk.roundMin}m"

    private fun post(path: String, body: JSONObject): JSONObject? {
        val c = java.net.URL("$BASE$path").openConnection() as java.net.HttpURLConnection
        try {
            c.requestMethod = "POST"; c.connectTimeout = 8_000; c.readTimeout = 8_000; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("clienttype", "web")
            c.setRequestProperty("User-Agent", "Mozilla/5.0")
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (c.responseCode >= 400) return null
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    }

    fun detail(mk: Btc5mStruct.Mk, T: Long): JSONObject? =
        post("/web/market/event/detail", JSONObject().put("eventSlug", slug(mk)).put("startDate", T))?.optJSONObject("data")
            ?.takeIf { it.optLong("startDate") == T }

    /** Official result of a detail: 1 = Up, 0 = Down, 2 = 50-50, null = not resolved yet. Pure (tested). */
    fun resultOf(d: JSONObject?): Int? {
        if (d == null || !d.optString("status").equals("RESOLVED", true)) return null
        val m = d.optJSONArray("ungroupedMarkets")?.optJSONObject(0) ?: return null
        val outs = m.optJSONArray("outcomes") ?: JSONArray()
        val win = (0 until outs.length()).map { outs.getJSONObject(it) }.filter { it.optBoolean("winner") }.map { it.optString("name") }
        return when {
            win.size == 1 && win[0].equals("Up", true) -> 1
            win.size == 1 && win[0].equals("Down", true) -> 0
            win.isEmpty() && m.optBoolean("settled") -> 2
            else -> null
        }
    }

    fun result(mk: Btc5mStruct.Mk, T: Long): Int? = try { resultOf(detail(mk, T)) } catch (e: Exception) { null }

    fun marketId(mk: Btc5mStruct.Mk, T: Long): Long? {
        val k = "${mk.id}:$T"
        marketIds[k]?.let { return it }
        val id = detail(mk, T)?.optJSONArray("ungroupedMarkets")?.optJSONObject(0)?.optLong("marketId")?.takeIf { it > 0 } ?: return null
        marketIds[k] = id
        if (marketIds.size > 100) marketIds.keys.filter { (it.substringAfter(':').toLongOrNull() ?: 0L) < T - 3_600_000L }.forEach { marketIds.remove(it) }
        return id
    }

    /** trades of the round at or before T + upToSec: (seconds after start, Up price). Down trades count as 1 - price. */
    fun trades(marketId: Long, T: Long, upToSec: Int): List<Pair<Int, Double>> {
        val o = post("/pf/market/activity", JSONObject().put("marketId", marketId).put("pageSize", 20)
            .put("lastBlockTime", T / 1000 + upToSec).put("lastId", 1_000_000_000_000L)) ?: return emptyList()
        val a = o.optJSONObject("data")?.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            val p = it.optString("avgPrice").toDoubleOrNull() ?: Double.NaN
            ((it.optLong("blockTimeMs") / 1000 - T / 1000).toInt()) to (if (it.optString("outcomeName").equals("Up", true)) p else 1 - p)
        }.filter { it.second.isFinite() }
    }

    /** The backtest's market price: mean Up price of trades lo..hi s after the start, else of trades 0..fallbackHi s. Pure (tested). */
    fun upPrice(tr: List<Pair<Int, Double>>, lo: Int, hi: Int, fallbackHi: Int): Double? {
        val a = tr.filter { it.first in lo..hi }.map { it.second }
        if (a.isNotEmpty()) return a.average().coerceIn(0.02, 0.98)
        val b = tr.filter { it.first in 0..fallbackHi }.map { it.second }
        return if (b.isNotEmpty()) b.average().coerceIn(0.02, 0.98) else null
    }
}
