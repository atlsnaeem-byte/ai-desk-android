package pk.aidesk.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pk.aidesk.app.core.Bars
import pk.aidesk.app.core.Sim
import pk.aidesk.app.core.Spike

/** Real Binance bars in, the laptop agent's (and so the backtest's) answers out. */
class SpikeParityTest {
    private val fx = JSONObject(javaClass.classLoader!!.getResource("scalp_fixture.json")!!.readText())
    private fun bars(a: JSONArray): Bars {
        val r = (0 until a.length()).map { a.getJSONArray(it) }
        fun c(i: Int) = DoubleArray(r.size) { if (i < r[it].length()) r[it].getDouble(i) else 0.0 }
        return Bars(LongArray(r.size) { r[it].getDouble(0).toLong() }, c(1), c(2), c(3), c(4), c(5), c(7))
    }

    @Test fun sameSignals() {
        val cs = fx.getJSONArray("cases"); var events = 0
        for (i in 0 until cs.length()) {
            val o = cs.getJSONObject(i); val b = o.getJSONArray("btc"); val n = b.length(); val z = DoubleArray(n)
            val btc = Bars(LongArray(n) { b.getJSONArray(it).getDouble(0).toLong() }, z, z, z, DoubleArray(n) { b.getJSONArray(it).getDouble(1) }, z, z)
            val got = Spike.evaluate(bars(o.getJSONArray("m")), bars(o.getJSONArray("five")), btc)
            val tag = "${o.getString("sym")} ${o.getLong("t")}"
            if (o.isNull("out")) { assertNull(tag, got); continue }
            events++; assertNotNull(tag, got); val e = o.getJSONObject("out")
            assertEquals(tag, e.getInt("side"), got!!.side); assertEquals(tag, e.getBoolean("ok"), got.fails.isEmpty())
            for ((k, v) in listOf("price" to got.price, "atr" to got.atr, "stop_bp" to got.stopBp, "r15" to got.r15, "r60" to got.r60, "vs" to got.vs, "flow" to got.flow, "btc24" to got.btc24))
                assertEquals("$tag $k", e.getDouble(k), v, 1e-6 * maxOf(1.0, Math.abs(v)))
        }
        assertTrue(events >= 20)
    }

    /** 2x stop, everything at target 1, up to 7 days: same as the no-stop study (study/nostop.py), before funding. */
    @Test fun sameLongResults() {
        val s = JSONArray(javaClass.classLoader!!.getResource("long_fixture.json")!!.readText())
        for (i in 0 until s.length()) {
            val o = s.getJSONObject(i); val b = bars(o.getJSONArray("b"))
            val x = Sim.run(b, o.getInt("side"), o.getDouble("stop"), o.getDouble("atr"), pk.aidesk.app.core.Plan(o.getBoolean("all"), 2, 10080), b.t.last() + 900_000)!!
            assertTrue(x.done); assertEquals("R $i", o.getDouble("R"), x.r * 2, 1e-6)
        }
        assertTrue(s.length() >= 40)
    }

    @Test fun sameResults() {
        val s = fx.getJSONArray("sims")
        for (i in 0 until s.length()) {
            val o = s.getJSONObject(i); val b = bars(o.getJSONArray("b"))      // bar 0 = signal bar, trade starts at bar 1
            val x = Sim.run(b.range(1, b.size), o.getInt("side"), o.getDouble("stop"), o.getDouble("atr"))!!
            assertTrue(x.done); assertEquals("R $i", o.getDouble("R"), x.r, 1e-6); assertEquals("hit $i", o.getInt("hit"), x.hit); assertEquals(o.getDouble("entry"), x.entry, 1e-12)
        }
    }
}