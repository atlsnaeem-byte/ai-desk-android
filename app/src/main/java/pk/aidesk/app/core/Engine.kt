package pk.aidesk.app.core

import android.content.Context
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

class Event(val kind: String, val title: String, val text: String, val loud: Boolean, val symbol: String? = null)

class UserError(msg: String) : Exception(msg)

/** AI signal scanner (alerts only, it has no order code) + API key checks. All calls are blocking: run off the main thread. */
class Engine(context: Context) {
    private val ctx = context.applicationContext
    val store = Store(ctx)

    companion object {
        private val LOCK = Any()
        @Volatile private var cachedModel: SignalModel? = null
        val PKT: ZoneId = ZoneId.of("Asia/Karachi")
        fun fmt(v: Double): String = when {
            v == 0.0 -> "0"
            abs(v) >= 1000 -> String.format(Locale.US, "%,.1f", v)
            abs(v) >= 1 -> String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
            else -> String.format(Locale.US, "%.6g", v)
        }
    }

    val model: SignalModel
        get() = cachedModel ?: synchronized(LOCK) {
            cachedModel ?: SignalModel.load(ctx.assets.open("model.json").bufferedReader().use { it.readText() }).also { cachedModel = it }
        }

    fun cfg(): Config {
        val m = model.meta
        return store.config().copy(
            tpAtr = m.optDouble("tp_atr", 2.0), slAtr = m.optDouble("sl_atr", 1.0), horizonBars = m.optInt("horizon_bars", 16),
        )
    }

    private fun trading(c: Config) = c.mode == "live" || c.mode == "testnet"

    fun client(c: Config): Binance {
        if (!trading(c)) return Binance()
        val (k, s) = store.keys(c.mode) ?: throw UserError("No ${c.mode} API key. Add it in Settings > API key.")
        val base = if (c.mode == "testnet") ctx.getSharedPreferences("aidesk", 0).getString("testnetBase", Binance.TESTNET)!! else Binance.MAINNET
        return Binance(k, s, base)
    }

    // ------------------------------------------------------------------ scan
    private class Scanned(val signal: Signal, val candles: Candles, val row: Map<String, Double>)

    private fun scanSymbols(c: Config, api: Binance, symbols: List<String>): Map<String, Scanned> {
        val all = (symbols + "BTCUSDT").distinct()
        val raw = all.associateWith { api.recent(it) }
        val btc = Features.btcContext(raw.getValue("BTCUSDT"))
        val out = LinkedHashMap<String, Scanned>()
        for (s in symbols) {
            val df = raw.getValue(s)
            if (df.size < 260) continue
            val r = Features.indicators(df)
            val i = df.size - 1
            val row = Features.row(r, df, i, btc)
            val (pl, ps) = model.predict(row)
            val price = df.close[i]
            val atr = r.atr[i]
            val dec = Strategy.decide(pl, ps, price, atr, c)
            val lv = dec ?: Strategy.decide(pl, ps, price, atr, c, minEv = -99.0) ?: continue
            val drv = model.drivers(row, lv.side, 6).map { it.label to it.impact }
            val pats = Features.patternsAt(r, i).map { Features.PATTERNS.getValue(it) }
            val from = maxOf(0, df.size - 60)
            out[s] = Scanned(Signal(
                s, df.openTime[i], price, lv.side, dec != null, lv.prob, pl, ps, lv.evR, price, lv.tp, lv.sl, atr, pats, drv,
                df.open.slice(from until df.size), df.high.slice(from until df.size),
                df.low.slice(from until df.size), df.close.slice(from until df.size),
            ), df, row)
        }
        return out
    }

    // ------------------------------------------------------------------ cycle
    fun cycle(): List<Event> = synchronized(LOCK) {
        val c = cfg()
        val events = mutableListOf<Event>()
        val api = Binance()          // public data only: signals never touch the account
        api.syncTime()
        val sc = try {
            scanSymbols(c, api, c.symbols)
        } catch (e: Exception) {
            store.scan()?.let { store.saveScan(it.copy(error = "Binance did not respond (${e.javaClass.simpleName}); showing the last scan")) }
            throw e
        }
        // Keep the original start time while the same side + strength repeats on consecutive bars.
        val prev = store.scan()?.signals?.associateBy { it.symbol } ?: emptyMap()
        val tracked = sc.values.map { x ->
            val s = x.signal
            val p = prev[s.symbol]
            val continues = p != null && p.side == s.side && p.strong == s.strong &&
                s.barTime - p.barTime in 0..Config.BAR_MS
            if (continues) s.copy(since = p!!.since, origEntry = p.origEntry, origTp = p.origTp, origSl = p.origSl) else s
        }
        store.saveScan(Scan(api.nowMs(), tracked))

        for (sig in sc.values.map { it.signal }.filter { it.strong }) {
            val k = "${sig.symbol}@${sig.barTime}"
            if (store.lastAlert.contains(k)) continue
            store.lastAlert = (store.lastAlert.split(",").takeLast(30) + k).joinToString(",")
            events += Event("signal", "${sig.side} ${sig.symbol}  -  win ${(sig.prob * 100).toInt()}%",
                "EV ${"%+.2f".format(Locale.US, sig.evR)}R  -  entry ${fmt(sig.entry)}  TP ${fmt(sig.tp)}  SL ${fmt(sig.sl)}", false, sig.symbol)
        }
        try {   // record every signal's result
            SignalLog.update(store, c.copy(mode = "paper"), tracked, sc.mapValues { it.value.candles }, ModeState(equity = 0.0), api.nowMs())
        } catch (x: Exception) {
            store.log("WARN", "signal results: ${x.message ?: x.javaClass.simpleName}")
        }
        store.lastCycle = System.currentTimeMillis()
        store.lastError = null
        events
    }

    /** Settings > API key > Test: checks keys, environment, position mode and key permissions. */
    fun testConnection(mode: String): List<String> {
        val (k, s) = store.keys(mode) ?: throw UserError("No $mode API key saved.")
        val out = mutableListOf<String>()
        val bases = if (mode == "live") listOf(Binance.MAINNET) else listOf(Binance.TESTNET, Binance.DEMO)
        var found: Binance? = null
        var err: Exception? = null
        for (b in bases) {
            val a = Binance(k, s, b)
            try { a.syncTime(); a.account(); found = a; break } catch (e: Exception) { err = e }
        }
        val api = found ?: run {
            val be = err as? BinanceException
            val msg = be?.msg ?: err?.message ?: "unknown error"
            val hint = if (be?.code == -2015)
                " This usually means the key is IP-restricted and this phone's IP is not on the list, or Futures is not enabled on the key." else ""
            throw UserError("Connection failed: $msg.$hint")
        }
        if (mode == "testnet") ctx.getSharedPreferences("aidesk", 0).edit().putString("testnetBase", api.base).apply()
        val (eq, av) = api.equity()
        out += "Connected: " + if (mode == "live") "Binance Futures LIVE" else api.base
        out += "Equity ${"%.2f".format(Locale.US, eq)} USDT, available ${"%.2f".format(Locale.US, av)}"
        out += if (api.isHedgeMode()) "WARNING: account is in Hedge mode; tap 'Switch to One-way'." else "Position mode: One-way (OK)"
        if (mode == "live") runCatching { api.apiRestrictions() }.onSuccess { r: JSONObject ->
            if (r.optBoolean("enableWithdrawals")) out += "WARNING: this key can WITHDRAW funds. Turn withdrawals off in Binance."
            if (!r.optBoolean("enableFutures")) out += "WARNING: Futures trading is not enabled on this key."
            out += if (r.optBoolean("ipRestrict")) "IP restricted: yes (the phone's current IP must be on the list)" else "IP restricted: no"
        }
        return out
    }

    fun setOneWay(): String {
        val c = cfg()
        val api = client(c)
        api.syncTime()
        if (api.positions().isNotEmpty()) throw UserError("Close all open positions first.")
        api.setOneWay()
        return "Position mode is now One-way"
    }

    fun barTimeText(ms: Long): String = Instant.ofEpochMilli(ms).atZone(PKT).toLocalTime().toString().take(5)
}
