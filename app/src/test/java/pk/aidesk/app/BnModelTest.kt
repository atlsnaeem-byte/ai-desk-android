package pk.aidesk.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pk.aidesk.app.core.BnPublic
import pk.aidesk.app.core.Btc5mS1
import pk.aidesk.app.core.Btc5mStruct
import kotlin.math.abs

/**
 * Binance model (market eth5b, 2026-11-28). pred_eth5b_fixture.json comes from Documents/BTC Structure 5m AI/export_bn.py: real 1 s
 * windows, the 24 features recomputed in numpy, the LightGBM stage-1 P(Up), the round's real Binance Up price q and the stage-2 P(Up).
 * bn_detail_fixture.json = two real Binance Prediction results (28 Nov 7:25 ET Up won, 7:40 ET Down won).
 */
class BnModelTest {
    private fun res(n: String) = javaClass.classLoader!!.getResource(n)!!.readText()
    private fun d(o: JSONObject, x: String) = o.getJSONArray(x).let { a -> DoubleArray(a.length()) { a.getDouble(it) } }

    @Test
    fun binanceModelMatchesPython() {
        val m = Btc5mStruct.load(res("pred_eth5b.json"))
        assertTrue("bn + s1 flags", m.bn && m.s1 && m.s2W != null)
        val fx = JSONObject(res("pred_eth5b_fixture.json"))
        assertTrue("decision second", fx.getInt("decisionSec") == Btc5mS1.D && fx.getInt("lookback") == Btc5mS1.LOOKBACK)
        val cases = fx.getJSONArray("cases"); val bad = mutableListOf<String>()
        for (k in 0 until cases.length()) {
            val cs = cases.getJSONObject(k)
            val sec = Btc5mS1.Sec(cs.getLong("start"), d(cs, "c"), d(cs, "v"), d(cs, "tb"))
            val x = Btc5mS1.featuresBn(sec, cs.getLong("T"), cs.getDouble("c1h"))
            if (x == null) { bad += "case $k: features null"; continue }
            val want = d(cs, "features")
            if (x.size != want.size) { bad += "case $k: ${x.size} features vs ${want.size}"; continue }
            for (i in x.indices) if (abs(x[i] - want[i]) > 1e-6 * maxOf(1.0, abs(want[i]))) bad += "case $k feat $i: ${x[i]} vs ${want[i]}"
            val p1 = m.pUp(x)
            if (abs(p1 - cs.getDouble("p")) > 1e-6) bad += "case $k p1: $p1 vs ${cs.getDouble("p")}"
            val pm = m.pMkt(p1, cs.getDouble("q"), x)
            if (abs(pm - cs.getDouble("pMkt")) > 1e-6) bad += "case $k pMkt: $pm vs ${cs.getDouble("pMkt")}"
        }
        assertTrue(bad.take(30).joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun officialBinanceResultIsRead() {
        val fx = JSONObject(res("bn_detail_fixture.json"))
        assertEquals(1, BnPublic.resultOf(fx.getJSONObject("up_0725et")))       // the round the app had scored as Polymarket "Down"
        assertEquals(0, BnPublic.resultOf(fx.getJSONObject("down_0740et")))
        val open = JSONObject(fx.getJSONObject("up_0725et").toString()).put("status", "ACTIVE")
        assertNull(BnPublic.resultOf(open))                                       // not resolved yet
        val tie = JSONObject(fx.getJSONObject("up_0725et").toString())
        tie.getJSONArray("ungroupedMarkets").getJSONObject(0).getJSONArray("outcomes").let { for (i in 0 until it.length()) it.getJSONObject(i).put("winner", false) }
        assertEquals(2, BnPublic.resultOf(tie))                                   // resolved, no winner = 50-50
        assertNull(BnPublic.resultOf(null))
    }

    @Test
    fun marketPriceIsTheBacktestWindowMean() {
        val tr = listOf(7 to 0.55, 8 to 0.64, 10 to 0.69, 15 to 0.70, 3 to 0.50)
        assertEquals((0.64 + 0.69) / 2, BnPublic.upPrice(tr, 8, 14, 14)!!, 1e-12)  // only trades 8-14 s
        assertEquals((0.55 + 0.50) / 2, BnPublic.upPrice(listOf(7 to 0.55, 3 to 0.50), 8, 14, 14)!!, 1e-12)   // none there: 0-14 s
        assertNull(BnPublic.upPrice(emptyList(), 8, 14, 14))
        assertEquals(0.98, BnPublic.upPrice(listOf(9 to 0.999), 8, 14, 14)!!, 0.0)                         // clipped like the backtest
    }

    @Test
    fun binanceMarketIsRegistered() {
        val mk = Btc5mStruct.mk("eth5b")
        assertTrue(mk.bn && mk.s1 && mk.asset == "pred_eth5b.json" && mk.symbol == "ETHUSDT")
        assertEquals("eth-up-or-down-5m", BnPublic.slug(mk))
    }
}
