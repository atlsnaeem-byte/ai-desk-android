package pk.aidesk.app.core

import org.json.JSONArray
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Price bars; v = quote volume, tb = taker-buy quote volume. */
class Bars(val t: LongArray, val o: DoubleArray, val h: DoubleArray, val l: DoubleArray, val c: DoubleArray, val v: DoubleArray, val tb: DoubleArray) {
    val size get() = t.size

    fun range(from: Int, to: Int) = Bars(t.copyOfRange(from, to), o.copyOfRange(from, to), h.copyOfRange(from, to), l.copyOfRange(from, to),
        c.copyOfRange(from, to), v.copyOfRange(from, to), tb.copyOfRange(from, to))

    /** Only bars that were closed at [now]; [ms] = bar length. */
    fun closedBy(now: Long, ms: Long): Bars { var n = size; while (n > 0 && t[n - 1] + ms > now) n--; return range(0, n) }

    companion object {
        /** From a Binance klines reply. */
        fun from(a: JSONArray): Bars {
            val r = (0 until a.length()).map { a.getJSONArray(it) }
            fun col(i: Int) = DoubleArray(r.size) { r[it].get(i).toString().toDouble() }
            return Bars(LongArray(r.size) { r[it].getLong(0) }, col(1), col(2), col(3), col(4), col(7), col(10))
        }
    }
}

/** A price spike and the checks it passed or failed. Same numbers as agent.py (Scalp Agent) and its backtest. */
class Spike(val side: Int, val price: Double, val atr: Double, val stopBp: Double, val r15: Double, val r60: Double, val vs: Double,
            val flow: Double, val btc24: Double, val fails: List<String>) {
    companion object {
        const val MIN = 60_000L
        val TPS = doubleArrayOf(0.5, 1.0, 2.0)          // targets in multiples of the stop distance
        val SHARE = doubleArrayOf(0.4, 0.3, 0.3)        // part closed at each target
        const val HOLD = 60                             // minutes

        /** +1 / -1 when the newest bar is a spike on price alone, else 0. */
        fun direction(m: Bars): Int {
            val n = m.size
            if (n < 76) return 0
            val c = m.c[n - 1]
            val r15 = (c / m.c[n - 16] - 1) * 100; val r60 = (c / m.c[n - 61] - 1) * 100
            val h60 = hi(m.h, n - 60, n); val l60 = lo(m.l, n - 60, n)
            return if ((r15 >= 5 || r60 >= 8) && hi(m.h, n - 5, n) >= h60) 1
            else if ((r15 <= -5 || r60 <= -8) && lo(m.l, n - 5, n) <= l60) -1 else 0
        }

        /** [m] = closed 1m bars, [five] = 5m bars closed by now, [btc] = BTC 5m bars closed by now. */
        fun evaluate(m: Bars, five: Bars, btc: Bars): Spike? {
            val g = direction(m)
            if (g == 0) return null
            val n = m.size; val w = five.range(max(0, five.size - 288), five.size)
            if (w.size < 144 || btc.size < 289) return null
            val c = m.c[n - 1]
            val top = max(hi(w.h, 0, w.size), hi(m.h, n - 60, n)); val bot = min(lo(w.l, 0, w.size), lo(m.l, n - 60, n))
            val p24 = (c - bot) / max(top - bot, 1e-12)
            val v5 = sum(m.v, n - 5, n)
            val vs = v5 / 5 / max(sum(w.v, 0, w.size) / w.size / 5, 1e-9)
            if (vs < 1.5 || (if (g > 0) p24 < 0.85 else p24 > 0.15)) return null
            val buy = sum(m.tb, n - 5, n) / max(v5, 1e-9)
            val flow = if (g > 0) buy else 1 - buy
            var atr = 0.0
            for (i in n - 15 until n) atr += (max(m.h[i], m.c[i - 1]) - min(m.l[i], m.c[i - 1])) / m.c[i]
            atr = atr / 15 * 1e4
            val b24 = (btc.c[btc.size - 1] / btc.c[btc.size - 289] - 1) * 100 * g
            val fails = ArrayList<String>()
            if (atr < 105) fails += "too quiet, fees would eat the move"
            if (flow > 0.60) fails += "too one-sided"
            if (b24 > 2) fails += "chasing a big BTC move"
            return Spike(g, c, atr, max(4 * atr, 40.0), (c / m.c[n - 16] - 1) * 100, (c / m.c[n - 61] - 1) * 100, vs, flow, b24, fails)
        }

        private fun hi(a: DoubleArray, f: Int, t: Int): Double { var x = a[f]; for (i in f until t) if (a[i] > x) x = a[i]; return x }
        private fun lo(a: DoubleArray, f: Int, t: Int): Double { var x = a[f]; for (i in f until t) if (a[i] < x) x = a[i]; return x }
        private fun sum(a: DoubleArray, f: Int, t: Int): Double { var x = 0.0; for (i in f until t) x += a[i]; return x }
    }
}

/**
 * Result of one trade on 1-minute bars: market entry at the open of the first bar, 40/30/30 closed at the three targets, stop moved to
 * the entry after target 1, the rest closed after 60 minutes. When a bar touches stop and target, the stop counts.
 * bp = net result in 1/100 % of the position after fees and slippage; r = bp / stop distance.
 */
class Sim(val done: Boolean, val entry: Double, val hit: Int, val bp: Double, val r: Double, val exitBar: Int, val reason: String) {
    companion object {
        private const val TAKER = 5.0
        private const val MAKER = 2.0

        /** [b] starts at the entry bar and holds closed bars only. */
        fun run(b: Bars, side: Int, stopBp: Double, atr: Double, tps: DoubleArray = Spike.TPS): Sim? {
            if (b.size == 0) return null
            val e = b.o[0]; val slip = max(2.0, 0.05 * atr)
            fun p(x: Double) = side * (x / e - 1) * 1e4
            var left = 1.0; var got = 0.0; var hit = 0; var hitBar = -1
            val last = min(b.size, Spike.HOLD) - 1
            for (t in 0..last) {
                val bad = p(if (side > 0) b.l[t] else b.h[t]); val good = p(if (side > 0) b.h[t] else b.l[t])
                val stop = if (hit == 0) -stopBp else 0.0
                if (bad <= stop && (hit == 0 || t > hitBar)) {
                    got += left * ((if (t == 0) stop else min(stop, p(b.o[t]))) - TAKER - 2 * slip)
                    return res(true, e, hit, got - TAKER - slip, stopBp, t, if (hit == 0) "Stop" else "TP$hit, then stop at entry")
                }
                while (hit < 3 && good >= tps[hit] * stopBp + 1) {
                    got += Spike.SHARE[hit] * (tps[hit] * stopBp - MAKER); left -= Spike.SHARE[hit]; hit++
                    if (hit == 1) hitBar = t
                }
                if (hit == 3) return res(true, e, 3, got - TAKER - slip, stopBp, t, "TP3")
            }
            got += left * (p(b.c[last]) - TAKER - slip)
            return res(last == Spike.HOLD - 1, e, hit, got - TAKER - slip, stopBp, last, if (hit == 0) "60 minutes" else "TP$hit, then 60 minutes")
        }

        private fun res(d: Boolean, e: Double, h: Int, bp: Double, s: Double, t: Int, why: String) = Sim(d, e, h, bp, bp / s, t, why)
    }
}