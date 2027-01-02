package pk.aidesk.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

class Event(val kind: String, val title: String, val text: String, val loud: Boolean, val id: String? = null)

class UserError(msg: String) : Exception(msg)

class Candles(
    val openTime: LongArray, val open: DoubleArray, val high: DoubleArray, val low: DoubleArray, val close: DoubleArray,
    val volume: DoubleArray, val takerBuyBase: DoubleArray, val closeTime: LongArray,
) {
    val size get() = openTime.size
}

/** What the bot needs from storage (an interface so it can be unit-tested without Android). */
interface JsonStore {
    fun readObj(name: String): JSONObject?
    fun writeObj(name: String, o: JSONObject)
    fun readArr(name: String): JSONArray?
    fun writeArr(name: String, a: JSONArray)
    fun log(level: String, msg: String)
}

object Fmt {
    val PKT: ZoneId = ZoneId.of("Asia/Karachi")
    fun p(v: Double): String = when {
        v == 0.0 -> "0"
        abs(v) >= 1000 -> String.format(Locale.US, "%,.1f", v)
        abs(v) >= 1 -> String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')
        else -> String.format(Locale.US, "%.5g", v)
    }
    fun f2(v: Double): String = String.format(Locale.US, "%.2f", v)
    fun s2(v: Double): String = String.format(Locale.US, "%+.2f", v)
}