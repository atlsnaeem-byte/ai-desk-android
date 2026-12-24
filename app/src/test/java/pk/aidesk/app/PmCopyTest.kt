package pk.aidesk.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pk.aidesk.app.core.PmCopy
import pk.aidesk.app.core.PmTrader
import java.math.BigInteger

/** V57 Polymarket copy bot: pure parts. The gamma market is a real reply saved 2026-12-24 (testTopMis's BTC reach $52k, Dec 21-27). */
class PmCopyTest {
    private val gamma = JSONObject("""{"conditionId":"0x019297ce0410afe9b4ed50b39bf50fdf04000000000000000000000000000000",
        "slug":"will-bitcoin-reach-52k-december-21-27-2026","outcomes":"[\"Yes\", \"No\"]","outcomePrices":"[\"0.268\", \"0.732\"]",
        "clobTokenIds":"[\"711320237916403174718466626139614949353662319527219011843463028446152622080\", \"711320237916403174718466626139614949353662319527219011843463028446152622081\"]",
        "positionIds":["711320237916403174718466626139614949353662319527219011843463028446152622080","711320237916403174718466626139614949353662319527219011843463028446152622081"],
        "version":"v2","negRisk":false,"orderPriceMinTickSize":0.001,"orderMinSize":5,"endDate":"2026-12-28T05:00:00Z",
        "acceptingOrders":true,"closed":false,"feesEnabled":true,"feeSchedule":{"exponent":1,"rate":0.01,"takerOnly":true,"rebateRate":0.2}}""")

    private fun row(ts: Long, side: String, size: Double, usd: Double, slug: String = "will-bitcoin-reach-52k-december-21-27-2026", tok: String = "1") =
        JSONObject().put("timestamp", ts).put("side", side).put("size", size).put("usdc_size", usd).put("token_id", tok).put("slug", slug)
            .put("title", "t").put("outcome", "Yes").put("condition_id", "c").put("type", "TRADE")

    @Test fun parsesRealGammaMarket() {
        val m = PmCopy.parseMkt(gamma)!!
        assertEquals(listOf("Yes", "No"), m.outcomes)
        assertTrue(m.tokens[0].endsWith("080"))
        assertEquals(0.268, m.prices[0], 1e-9)
        assertEquals(0.001, m.m.tick, 1e-12)
        assertEquals(0.01, m.m.feeRate, 1e-12)
        assertEquals(5.0, m.minSize, 1e-9)
        assertTrue(m.m.accepting)
        assertEquals(java.time.Instant.parse("2026-12-28T05:00:00Z").toEpochMilli(), m.endMs)
    }

    @Test fun groupsFillsOfOneOrder() {
        val g = PmCopy.group(listOf(row(10, "BUY", 20.0, 5.0), row(11, "BUY", 30.0, 8.0), row(12, "SELL", 5.0, 2.0), row(13, "BUY", 4.0, 1.0, tok = "2")))
        assertEquals(3, g.size)
        val b = g.first { it.token == "1" && it.side == "BUY" }
        assertEquals(50.0, b.shares, 1e-9); assertEquals(13.0, b.usd, 1e-9); assertEquals(0.26, b.px, 1e-9); assertEquals(11L, b.ts)
    }

    @Test fun filters() {
        val cfg = PmCopy.Cfg()
        fun agg(px: Double, usd: Double, slug: String) = PmCopy.group(listOf(row(1, "BUY", usd / px, usd, slug))).first()
        assertNull(PmCopy.filter(cfg, agg(0.27, 20.0, "will-bitcoin-reach-52k-december-21-27-2026")))
        assertNotNull(PmCopy.filter(cfg, agg(0.85, 20.0, "will-bitcoin-dip-to-35k-in-december-2026")))      // above 50c
        assertNotNull(PmCopy.filter(cfg, agg(0.27, 5.0, "will-bitcoin-reach-52k-december-21-27-2026")))      // dust
        assertNotNull(PmCopy.filter(cfg, agg(0.40, 20.0, "btc-updown-5m-1798132800")))                       // fast round
        assertNotNull(PmCopy.filter(cfg, agg(0.40, 20.0, "will-trump-win")))                                 // not crypto
        assertNull(PmCopy.filter(cfg, agg(0.40, 20.0, "will-ethereum-dip-to-1000-in-december-2026")))
        assertEquals("eth", PmCopy.coinOf("will-ethereum-dip-to-1000-in-december-2026"))
    }

    @Test fun stakeSizing() {
        assertEquals(5.0, PmCopy.Cfg().stakeFor(500.0), 1e-9)
        val r = PmCopy.Cfg(sizing = "ratio", ratioPct = 2.0, maxTrade = 20.0)
        assertEquals(4.0, r.stakeFor(200.0), 1e-9); assertEquals(1.0, r.stakeFor(10.0), 1e-9); assertEquals(20.0, r.stakeFor(5000.0), 1e-9)
    }

    @Test fun sellFillWalksBidsAndStopsAtMin() {
        val bids = PmCopy.bidsOf(JSONObject("""{"bids":[{"price":"0.01","size":"1000"},{"price":"0.30","size":"10"},{"price":"0.29","size":"10"}]}"""))
        assertEquals(0.30, bids[0].first, 1e-9)
        val f = PmCopy.sellFill(bids, 15.0, 0.28, 0.0, 1.0)!!
        assertEquals(10 * 0.30 + 5 * 0.29, f.first, 1e-9); assertEquals(0.29, f.second, 1e-9)
        assertNull(PmCopy.sellFill(bids, 25.0, 0.28, 0.0, 1.0))             // 20 shares above 28c only
    }

    @Test fun orderAmountsForMilliTicks() {
        val (m, t) = PmTrader.buyAmounts(5.0, 0.273, 0.001)
        assertEquals(BigInteger("5000000"), m)
        assertEquals(BigInteger("18315010"), t)                               // 5 / 0.273 = 18.31501 (5 dp)
        val (sm, st) = PmTrader.sellAmounts(18.319, 0.27, 0.001)
        assertEquals(BigInteger("18310000"), sm)                              // shares 2 dp down
        assertEquals(BigInteger("4943700"), st)                               // 18.31 x 0.27 = 4.9437
    }
}
