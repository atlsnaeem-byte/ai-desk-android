package pk.aidesk.app.core

import android.content.Context
import org.json.JSONObject

/** Binance client for the chosen mode + API key checks. All calls are blocking: run off the main thread. */
class Engine(context: Context) {
    val store = Store(context.applicationContext)

    fun client(mode: String = store.mode): Binance {
        if (mode != "live") return Binance()
        val (k, s) = store.keys("live") ?: throw UserError("No Binance API key. Add it in Settings > API key.")
        return Binance(k, s)
    }

    /** Settings > API key > Test: checks the key, position mode and key permissions. */
    fun testConnection(): List<String> {
        val api = client("live"); val out = ArrayList<String>()
        val (eq, av) = try { api.syncTime(); api.equity() } catch (e: Exception) {
            val be = e as? BinanceException
            throw UserError("Connection failed: ${be?.msg ?: e.message ?: "unknown error"}." + if (be?.code == -2015)
                " This usually means the key is IP-restricted and this phone's IP is not on the list, or Futures is not enabled on the key." else "")
        }
        out += "Connected: Binance Futures LIVE"
        out += "Balance ${Fmt.f2(eq)} USDT, available ${Fmt.f2(av)}"
        out += if (api.isHedgeMode()) "WARNING: account is in Hedge mode; use 'Switch account to One-way mode'." else "Position mode: One-way (OK)"
        runCatching { api.apiRestrictions() }.onSuccess { r: JSONObject ->
            if (r.optBoolean("enableWithdrawals")) out += "WARNING: this key can WITHDRAW funds. Turn withdrawals off in Binance."
            if (!r.optBoolean("enableFutures")) out += "WARNING: Futures trading is not enabled on this key."
            out += if (r.optBoolean("ipRestrict")) "IP restricted: yes (the phone's current IP must be on the list)" else "IP restricted: no"
        }
        return out
    }

    fun setOneWay(): String {
        val api = client("live"); api.syncTime()
        if (api.positions().isNotEmpty()) throw UserError("Close all open positions first.")
        api.setOneWay()
        return "Position mode is now One-way"
    }
}