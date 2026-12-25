package pk.aidesk.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import pk.aidesk.app.core.Binance
import pk.aidesk.app.core.BinanceException
import pk.aidesk.app.core.CopyBot
import pk.aidesk.app.core.CopyCfg
import pk.aidesk.app.core.CopyStore
import pk.aidesk.app.core.LeadDetail
import pk.aidesk.app.core.LeadPos
import pk.aidesk.app.core.Leader
import pk.aidesk.app.core.LeaderFeed
import java.io.IOException

/** The copy bot against a fake Binance account: normal trades and the failures that could lose track of real money. */
class CopyBotTest {
    class MemStore : CopyStore {
        val m = HashMap<String, String>(); val logs = ArrayList<String>()
        override fun readObj(name: String) = m[name]?.let { JSONObject(it) }
        override fun writeObj(name: String, o: JSONObject) { m[name] = o.toString() }
        override fun readArr(name: String) = m[name]?.let { JSONArray(it) }
        override fun writeArr(name: String, a: JSONArray) { m[name] = a.toString() }
        override fun log(level: String, msg: String) { logs += "$level $msg" }
    }

    class FakeFeed : LeaderFeed {
        val pos = HashMap<String, Map<String, LeadPos>?>(); var show = true
        fun set(id: String, vararg p: LeadPos) { pos[id] = p.associateBy { "${it.symbol}|${it.side}" } }
        override fun positions(pid: String) = pos[pid]
        override fun detail(pid: String) = LeadDetail(pid, 3000.0, show, "ACTIVE", "1/200")
        override fun history(pid: String) = emptyList<JSONObject>()
    }

    class FakeBinance : Binance() {
        val px = hashMapOf("SOLUSDT" to 60.0, "XRPUSDT" to 0.8, "BTCUSDT" to 50000.0)
        val acc = HashMap<String, Double>(); val stops = HashSet<String>(); val orders = ArrayList<String>()
        var orderFails: Exception? = null; var fillsAnyway = false; var stopFails: Exception? = null; var positionsFail = false
        var failSymbol: String? = null
        var clock = 1_800_000_000_000L
        override fun nowMs() = clock
        override fun markPrice(symbol: String) = px.getValue(symbol)
        override fun markPrices(): Map<String, Double> = px
        override fun equity() = 30.0 to 30.0
        override fun exchangeInfo(fresh: Boolean) = px.keys.associateWith { s ->
            JSONObject("""{"status":"TRADING","filters":[{"filterType":"LOT_SIZE","stepSize":"0.001","minQty":"0.001"},
                {"filterType":"PRICE_FILTER","tickSize":"0.0001"},{"filterType":"MIN_NOTIONAL","notional":"${if (s == "BTCUSDT") 50 else 5}"}]}""")
        }
        override fun positions(): Map<String, JSONObject> {
            if (positionsFail) throw IOException("no network")
            return acc.filterValues { it != 0.0 }.mapValues { JSONObject().put("positionAmt", it.value.toString()).put("entryPrice", px.getValue(it.key).toString()) }
        }
        override fun setLeverage(symbol: String, lev: Int): Any = 1
        override fun setMarginType(symbol: String, type: String): Any? = null
        override fun incomeSince(symbol: String, startMs: Long) = -1.0
        override fun cancelAll(symbol: String) { stops -= symbol }
        override fun marketOrder(symbol: String, side: String, qty: String, reduceOnly: Boolean): JSONObject {
            val e = orderFails?.takeIf { failSymbol == null || failSymbol == symbol }
            if (e == null || fillsAnyway) {
                orders += "$side $symbol $qty${if (reduceOnly) " reduce" else ""}"
                val a = (acc[symbol] ?: 0.0) + (if (side == "BUY") 1 else -1) * qty.toDouble()
                acc[symbol] = if (Math.abs(a) < 1e-9) 0.0 else a
            }
            e?.let { throw it }
            return JSONObject().put("avgPrice", px.getValue(symbol).toString()).put("executedQty", qty)
        }
        override fun closeTrigger(symbol: String, side: String, kind: String, trigger: String): Any { stopFails?.let { throw it }; stops += symbol; return 1 }
    }

    private val store = MemStore(); private val feed = FakeFeed(); private val bn = FakeBinance()
    private val bot = CopyBot(store, feed, 0)
    private fun p(sym: String, side: String = "LONG", amt: Double = 25.0, notional: Double = 1500.0) = LeadPos(sym, side, amt, bn.px.getValue(sym), bn.px.getValue(sym), 10, notional)
    private fun step(mode: String = "live") = bot.step(mode, bn, bn)
    private fun open(mode: String = "live") = bot.state(mode).copies.values.toList()

    @Before fun setup() {
        bot.saveCfg(CopyCfg(enabled = true, leaders = listOf(Leader("A", "Ann", true), Leader("B", "Bob", true))))
        feed.set("A"); feed.set("B")
    }

    @Test fun opensSizedCopyWithStopThenClosesWithLeader() {
        step(); feed.set("A", p("SOLUSDT")); step()
        assertEquals(1, open().size)
        assertEquals(15.0, open()[0].qty * 60, 0.1)                 // 1500 of 3000 -> half of 30 USDT
        assertEquals(5, open()[0].lev)
        assertTrue("SOLUSDT" in bn.stops && open()[0].hasStop)
        feed.set("A"); step()
        assertTrue(open().isEmpty()); assertEquals(0.0, bn.acc["SOLUSDT"]!!, 0.0); assertTrue(bn.stops.isEmpty())
        assertEquals(1, bot.journal("live").size)
    }

    @Test fun skipsWhatTheLeaderAlreadyHeldAndFollowsPartialClose() {
        feed.set("A", p("XRPUSDT")); step(); step(); assertTrue(open().isEmpty())
        feed.set("A", p("XRPUSDT"), p("SOLUSDT", "SHORT")); step()
        assertEquals(listOf("SOLUSDT"), open().map { it.symbol }); val q = open()[0].qty
        feed.set("A", p("XRPUSDT"), p("SOLUSDT", "SHORT", 12.5, 750.0)); step()
        assertEquals(q / 2, open()[0].qty, 0.002); assertEquals(-open()[0].qty, bn.acc["SOLUSDT"]!!, 1e-9)
    }

    @Test fun orderTimeoutThatFilledIsStillTracked() {
        step(); feed.set("A", p("SOLUSDT")); bn.orderFails = IOException("timeout"); bn.fillsAnyway = true; step()
        assertEquals(1, open().size); assertTrue("SOLUSDT" in bn.stops)
        bn.orderFails = null; bn.fillsAnyway = false; feed.set("A"); step()
        assertEquals(0.0, bn.acc["SOLUSDT"]!!, 0.0)
    }

    @Test fun orderTimeoutThatDidNotFillLeavesNothing() {
        step(); feed.set("A", p("SOLUSDT")); bn.orderFails = IOException("timeout"); step()
        assertTrue(open().isEmpty()); assertTrue(bn.stops.isEmpty())
    }

    @Test fun oneFailedCloseDoesNotLoseAnotherTradersNewCopy() {
        step(); feed.set("A", p("SOLUSDT")); step(); assertEquals(1, open().size)
        bn.orderFails = IOException("network"); bn.failSymbol = "SOLUSDT"
        feed.set("A"); feed.set("B", p("XRPUSDT", amt = 1000.0, notional = 800.0)); step()
        assertEquals(setOf("SOLUSDT", "XRPUSDT"), open().map { it.symbol }.toSet())
        assertTrue("stop stays while the close has not gone through", "SOLUSDT" in bn.stops)
        bn.orderFails = null; step()                                  // the close is retried
        assertEquals(listOf("XRPUSDT"), open().map { it.symbol })
    }

    @Test fun rejectedStopClosesTheCopyAndUnansweredStopIsRetried() {
        step(); bn.stopFails = BinanceException(400, -2021, "would trigger"); feed.set("A", p("SOLUSDT")); step()
        assertTrue(open().isEmpty()); assertEquals(0.0, bn.acc["SOLUSDT"]!!, 0.0)
        bn.stopFails = IOException("timeout"); feed.set("B", p("XRPUSDT", amt = 1000.0, notional = 800.0)); step()
        assertFalse(open()[0].hasStop)
        bn.stopFails = null; step(); assertTrue(open()[0].hasStop); assertTrue("XRPUSDT" in bn.stops)
    }

    @Test fun stopHitOnBinanceIsRecorded() {
        step(); feed.set("A", p("SOLUSDT")); step(); bn.acc["SOLUSDT"] = 0.0; step()
        assertTrue(open().isEmpty()); assertEquals(-1.0, bot.journal("live")[0].pnl, 1e-9)
        step(); assertTrue("not re-opened", open().isEmpty())
    }

    @Test fun failedFeedOrAccountReadNeverCloses() {
        step(); feed.set("A", p("SOLUSDT")); step(); val n = bn.orders.size
        feed.pos["A"] = null; repeat(70) { step() }
        bn.positionsFail = true; runCatching { step() }; bn.positionsFail = false
        assertEquals(1, open().size); assertEquals(n, bn.orders.size)
    }

    @Test fun restartStillFollowsTheExit() {
        step(); feed.set("A", p("SOLUSDT")); step(); feed.set("A")
        CopyBot(store, feed, 0).step("live", bn, bn)
        assertTrue(open().isEmpty()); assertEquals(0.0, bn.acc["SOLUSDT"]!!, 0.0)
    }

    @Test fun removedOrSwitchedOffTraderStillFollowsTheExitButOpensNothing() {
        step(); feed.set("A", p("SOLUSDT")); step()
        bot.saveCfg(bot.cfg().copy(leaders = listOf(Leader("B", "Bob", false))))
        feed.set("B", p("XRPUSDT")); step(); assertEquals(listOf("SOLUSDT"), open().map { it.symbol })
        feed.set("A"); step(); assertTrue(open().isEmpty())
    }

    @Test fun noLateCopiesAfterSwitchingOffOrBeingOffline() {
        step(); val on = bot.cfg()
        bot.saveCfg(on.copy(leaders = on.leaders.map { it.with(false) })); feed.set("A", p("SOLUSDT")); step()
        bot.saveCfg(on); step(); step(); assertTrue(open().isEmpty())
        feed.set("A", p("SOLUSDT"), p("XRPUSDT", amt = 1000.0, notional = 800.0)); bn.clock += 3_600_000; step(); step()
        assertTrue("opened while offline", open().isEmpty())
        feed.set("A"); step(); feed.set("A", p("SOLUSDT")); step(); assertEquals(1, open().size)
    }

    @Test fun manySmallCutsAreFollowed() {
        step(); feed.set("A", p("SOLUSDT", amt = 100.0)); step(); val q = open()[0].qty
        for (i in 1..50) { feed.set("A", p("SOLUSDT", amt = 100.0 - i)); step() }
        assertEquals(q / 2, open()[0].qty, q * 0.03)
    }

    @Test fun limits() {
        step(); feed.set("A", p("BTCUSDT", amt = 0.03)); val ev = step()
        assertTrue(open().isEmpty()); assertTrue(ev.any { it.kind == "skip" })     // BTC minimum is above the 30 USDT cap
        bn.acc["SOLUSDT"] = 3.0; feed.set("A", p("SOLUSDT")); step()
        assertTrue("never touches a coin you hold yourself", open().isEmpty()); assertEquals(3.0, bn.acc["SOLUSDT"]!!, 0.0)
    }

    @Test fun paperNeverSendsOrdersAndUsesTheEmergencyStop() {
        step("paper"); feed.set("A", p("SOLUSDT")); step("paper"); assertEquals(1, open("paper").size)
        bn.px["SOLUSDT"] = 50.0; step("paper")
        assertTrue(open("paper").isEmpty()); assertTrue(bn.orders.isEmpty()); assertTrue(bot.state("paper").paperEquity < 28.0)
    }

    @Test fun theTwentyTradersStartSwitchedOff() {
        assertEquals(20, CopyCfg.DEFAULT_LEADERS.map { it.id }.toSet().size)
        assertTrue(CopyCfg.DEFAULT_LEADERS.none { it.enabled }); assertFalse(CopyCfg().enabled)
    }
}
