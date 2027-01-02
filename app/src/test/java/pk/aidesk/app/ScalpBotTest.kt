package pk.aidesk.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pk.aidesk.app.core.Binance
import pk.aidesk.app.core.BinanceException
import pk.aidesk.app.core.JsonStore
import pk.aidesk.app.core.ScalpBot
import pk.aidesk.app.core.ScalpCfg
import java.io.IOException

/** The bot against a fake exchange: one coin (HOTUSDT) spikes 6% in the last 15 minutes, a signal to go LONG. */
class ScalpBotTest {
    class MemStore : JsonStore {
        val m = java.util.concurrent.ConcurrentHashMap<String, String>()
        override fun readObj(name: String) = m[name]?.let { JSONObject(it) }
        override fun writeObj(name: String, o: JSONObject) { m[name] = o.toString() }
        override fun readArr(name: String) = m[name]?.let { JSONArray(it) }
        override fun writeArr(name: String, a: JSONArray) { m[name] = a.toString() }
        override fun log(level: String, msg: String) {}
    }

    class Fake : Binance() {
        val day0 = 20_800L * 86_400_000; var clock = day0 + 600 * 60_000 + 2_000          // 10:00:02 UTC
        val spikeEnd = 599L                                                            // minute of the signal bar
        /** Price at the close of a minute of the day; after the signal it follows [after]. */
        var after: (Long) -> Double = { 106.0 }
        fun hot(min: Long): Double = when { min <= spikeEnd - 15 -> 100.0; min <= spikeEnd -> 100.0 + 6.0 * (min - (spikeEnd - 15)) / 15; else -> after(min - spikeEnd) }
        var mark = 106.0; var acc = 0.0; val orders = ArrayList<String>(); val triggers = ArrayList<String>(); var cancelled = 0
        var orderErr: Exception? = null; var fillsAnyway = false; var stopErr: Exception? = null; var posErr = false; var foreignOrders = false; var income = -0.5
        override fun nowMs() = clock
        private fun row(t: Long, o: Double, c: Double, w: Double, v: Double) = JSONArray(listOf(t, "$o", "${maxOf(o, c) * (1 + w)}", "${minOf(o, c) * (1 - w)}", "$c", "1", t + 1, "$v", 1, "1", "${v * 0.5}", "0"))
        override fun klines(symbol: String, interval: String, start: Long?, limit: Int): JSONArray {
            val out = JSONArray(); val hot = symbol == "HOTUSDT"
            if (interval == "1d") return out.put(row(start!!, 1.0, 1.0, 0.0, if (hot) 5e8 else 1e8))
            val ms = when (interval) { "1m" -> 60_000L; "5m" -> 300_000L; else -> 900_000L }
            val first = start ?: ((clock / ms - limit + 1) * ms); var t = first
            while (t <= clock && out.length() < limit) {
                val m = (t - day0) / 60_000
                if (!hot) out.put(row(t, 50.0, 50.0, 0.0005, 1000.0))
                else if (interval == "1m") out.put(row(t, hot(m - 1), hot(m), if (m > spikeEnd) 0.0 else 0.006, if (m > spikeEnd - 6) 9000.0 else 1000.0))
                else out.put(row(t, hot(m - 1), hot(minOf(m + ms / 60_000 - 1, maxOf(m, (clock - day0) / 60_000 - 1))), 0.001, 5000.0))
                t += ms
            }
            return out
        }
        override fun exchangeInfo(fresh: Boolean) = listOf("HOTUSDT", "BTCUSDT").associateWith { JSONObject("""{"status":"TRADING","contractType":"PERPETUAL","filters":[
            {"filterType":"LOT_SIZE","stepSize":"0.001","minQty":"0.001"},{"filterType":"PRICE_FILTER","tickSize":"0.0001"},{"filterType":"MIN_NOTIONAL","notional":"5"}]}""") }
        override fun ticker24h() = JSONArray("""[{"symbol":"HOTUSDT","quoteVolume":"5"},{"symbol":"BTCUSDT","quoteVolume":"9"}]""")
        override fun prices() = mapOf("HOTUSDT" to hot((clock - day0) / 60_000 - 1), "BTCUSDT" to 50.0)
        override fun markPrice(symbol: String) = mark
        override fun equity() = 100.0 to 100.0
        override fun positions(): Map<String, JSONObject> { if (posErr) throw IOException("offline"); return if (Math.abs(acc) < 1e-9) emptyMap() else mapOf("HOTUSDT" to JSONObject().put("positionAmt", "$acc").put("entryPrice", "106.0").put("markPrice", "$mark")) }
        override fun openOrdersAll(symbol: String) = if (foreignOrders) listOf(JSONObject()) else emptyList()
        override fun setLeverage(symbol: String, lev: Int): Any = 1
        override fun setMarginType(symbol: String, type: String): Any? = null
        override fun incomeSince(symbol: String, startMs: Long) = income
        override fun fundingSum(symbol: String, t0: Long, t1: Long) = 0.001
        override fun cancelAll(symbol: String) { cancelled++; triggers.clear() }
        override fun marketOrder(symbol: String, side: String, qty: String, reduceOnly: Boolean): JSONObject {
            if (orderErr == null || fillsAnyway) { orders += side + (if (reduceOnly) " reduce " else " ") + qty; acc += (if (side == "BUY") 1 else -1) * qty.toDouble() }
            orderErr?.let { throw it }
            return JSONObject().put("avgPrice", "106.0").put("executedQty", qty)
        }
        override fun closeTrigger(symbol: String, side: String, kind: String, trigger: String): Any { stopErr?.let { throw it }; triggers += "STOP $trigger"; return 1 }
        override fun reduceTrigger(symbol: String, side: String, kind: String, trigger: String, qty: String): Any { triggers += "${if (kind.startsWith("STOP")) "BE" else "TP"} $trigger x$qty"; return 1 }
    }

    private val store = MemStore(); private val bn = Fake(); private val bot = ScalpBot(store, 0)
    private fun step(mode: String = "live") = bot.step(mode, bn, bn)
    private fun next(sec: Long = 60) { bn.clock += sec * 1000 }
    private fun sig() = bot.signals().single()
    private val qty get() = bot.liveTrades().single().qty

    @Test fun paperTradesTheSignalAndRecordsTheResult() {
        bn.after = { m -> 106.0 * (1 + 0.02 * m) }                       // straight up, 2% a minute
        val ev = step("paper")
        assertEquals("open", ev.single().kind); assertTrue(sig().tradeOpen); assertEquals("paper", sig().mode); assertTrue(bn.orders.isEmpty())
        assertEquals(1.0, sig().usdt * sig().stopBp / 1e4, 1e-6)         // sized to lose 1 USDT at the stop
        repeat(20) { next(); step("paper") }
        val s = sig(); assertTrue(s.done); assertEquals(3, s.hit); assertFalse(s.tradeOpen)
        assertEquals(s.r!! * 1.0, s.pnl!!, 1e-6); assertTrue(s.pnl!! > 0.9); assertEquals(100 + s.pnl!!, bot.paperEquity(), 1e-9)
    }

    @Test fun paperStopLosesAboutTheRisk() {
        bn.after = { m -> 106.0 * (1 - 0.01 * m) }; step("paper"); repeat(15) { next(); step("paper") }
        assertEquals(0, sig().hit); assertTrue(sig().pnl!! in -1.15..-1.0); assertEquals("Stop", sig().tradeEnd)
    }

    @Test fun autoOffStillRecordsEverySignal() {
        bot.saveCfg(ScalpCfg(auto = false)); val ev = step(); assertEquals("signal", ev.single().kind); assertTrue(bn.orders.isEmpty())
        repeat(62) { next(); step() }
        assertTrue(sig().done); assertNotNull(sig().r); assertEquals("", sig().mode); assertEquals("60 minutes", sig().reason)
    }

    @Test fun resultIsRecordedAfterThePhoneWasOff() {
        bn.after = { m -> 106.0 * (1 + 0.02 * m) }; step("paper"); next(3 * 3600); ScalpBot(store, 0).step("paper", bn, bn)
        assertTrue(sig().done); assertEquals(3, sig().hit); assertFalse(sig().tradeOpen)
    }

    @Test fun oneSignalPerCoinPerHourAndNoneOnTheSameMinute() { step("paper"); step("paper"); next(); step("paper"); assertEquals(1, bot.signals().size) }

    @Test fun liveOpensWithStopAndThreeTargets() {
        step(); val q = qty
        assertEquals(1, bn.orders.size); assertEquals(q, bn.acc, 1e-9); assertEquals(1, bn.triggers.count { it.startsWith("STOP") }); assertEquals(3, bn.triggers.count { it.startsWith("TP") })
        assertEquals(q, bn.triggers.filter { it.startsWith("TP") }.sumOf { it.substringAfter("x").toDouble() }, 1e-9)
        assertTrue(sig().lev <= 3)
    }

    @Test fun liveTp1MovesTheStopThenStopAtEntry() {
        step(); val q = qty; bn.acc = q - Math.floor(q * 0.4 * 1000) / 1000; bn.mark = 110.0; next(10); bot.watchLive(bn, bn)
        assertEquals(1, bot.liveTrades().single().stage); assertEquals(1, bn.triggers.count { it.startsWith("BE 106") }); assertEquals(1, bn.triggers.count { it.startsWith("STOP") })
        next(10); bot.watchLive(bn, bn); assertEquals("only one stop at entry", 1, bn.triggers.count { it.startsWith("BE") })
        bn.mark = 105.9; next(10); bot.watchLive(bn, bn)                  // Binance has not closed it: the phone does
        assertEquals(0.0, bn.acc, 1e-9); assertTrue(bot.liveTrades().isEmpty()); assertEquals("TP1, then stop at entry", sig().tradeEnd); assertTrue(bn.triggers.isEmpty())
    }

    @Test fun missingTargetOrderIsDoneByThePhone() {
        step(); val q = qty; bn.mark = bot.liveTrades().single().tp(0) * 1.001
        next(10); bot.watchLive(bn, bn); assertEquals(q, bn.acc, 1e-9); next(10); bot.watchLive(bn, bn)
        assertEquals(q * 0.6, bn.acc, 0.002); next(10); bot.watchLive(bn, bn); assertEquals(1, bot.liveTrades().single().stage)
    }

    @Test fun liveClosesAfterSixtyMinutesAndRefreshesTheIncome() {
        step(); next(3601); step(); assertEquals(0.0, bn.acc, 1e-9); assertEquals("60 minutes", sig().tradeEnd); assertEquals(-0.5, sig().pnl!!, 1e-9)
        bn.income = -0.7; next(61); step(); assertEquals(-0.7, sig().pnl!!, 1e-9); assertEquals(-0.7, bot.dayPnl("live", bn.clock), 1e-9)
    }

    @Test fun stopHitOnBinanceIsRecorded() { step(); bn.acc = 0.0; next(10); bot.watchLive(bn, bn); assertTrue(bot.liveTrades().isEmpty()); assertEquals(-0.5, sig().pnl!!, 1e-9); assertEquals(1, bn.orders.size) }

    @Test fun orderTimeoutThatFilledIsProtected() {
        bn.orderErr = IOException("timeout"); bn.fillsAnyway = true; step()
        assertFalse(bot.liveTrades().single().pending); assertEquals(1, bn.triggers.count { it.startsWith("STOP") })
    }

    @Test fun orderTimeoutFoundLaterIsStillProtected() {
        bn.orderErr = IOException("timeout"); bn.fillsAnyway = true; var n = 0
        val api = object : Binance() {                                   // the account shows the position only on the third read
            override fun nowMs() = bn.nowMs(); override fun equity() = bn.equity(); override fun openOrdersAll(symbol: String) = bn.openOrdersAll(symbol)
            override fun positions() = if (++n < 3) emptyMap() else bn.positions()
            override fun setLeverage(symbol: String, lev: Int): Any = 1; override fun setMarginType(symbol: String, type: String): Any? = null
            override fun marketOrder(symbol: String, side: String, qty: String, reduceOnly: Boolean) = bn.marketOrder(symbol, side, qty, reduceOnly)
            override fun closeTrigger(symbol: String, side: String, kind: String, trigger: String) = bn.closeTrigger(symbol, side, kind, trigger)
            override fun reduceTrigger(symbol: String, side: String, kind: String, trigger: String, qty: String) = bn.reduceTrigger(symbol, side, kind, trigger, qty)
        }
        bot.step("live", api, bn); assertTrue(bot.liveTrades().single().pending); next(10); bot.watchLive(api, bn)
        assertFalse(bot.liveTrades().single().pending); assertEquals(1, bn.triggers.count { it.startsWith("STOP") })
    }

    @Test fun orderTimeoutThatDidNotFillLeavesNothing() {
        bn.orderErr = IOException("timeout"); step(); repeat(3) { next(10); bot.watchLive(bn, bn) }
        assertTrue(bot.liveTrades().isEmpty()); assertFalse(sig().tradeOpen); assertEquals("the order did not go through", sig().note)
    }

    @Test fun refusedOrderIsNoted() { bn.orderErr = BinanceException(400, -2019, "Margin is insufficient."); step(); assertTrue(bot.liveTrades().isEmpty()); assertEquals("Margin is insufficient.", sig().note); assertEquals("", sig().mode) }

    @Test fun refusedStopClosesAndUnansweredStopIsRetried() {
        bn.stopErr = BinanceException(400, -2021, "would trigger"); step(); assertEquals(0.0, bn.acc, 1e-9); assertTrue(bot.liveTrades().isEmpty())
        val st2 = MemStore(); val b2 = Fake(); val bot2 = ScalpBot(st2, 0); b2.stopErr = IOException("timeout"); bot2.step("live", b2, b2)
        assertFalse(bot2.liveTrades().single().hasStop); b2.stopErr = null; b2.clock += 10_000; bot2.watchLive(b2, b2)
        assertTrue(bot2.liveTrades().single().hasStop); assertEquals(3, b2.triggers.count { it.startsWith("TP") })
    }

    @Test fun failedAccountReadNeverCloses() { step(); bn.posErr = true; next(10); runCatching { bot.watchLive(bn, bn) }; next(50); runCatching { step() }; assertEquals(1, bot.liveTrades().size); assertEquals(1, bn.orders.size) }

    @Test fun neverTouchesACoinYouHoldOrHaveOrdersOn() {
        bn.acc = 3.0; step(); assertEquals(3.0, bn.acc, 0.0); assertEquals("you already hold HOTUSDT", sig().note); assertTrue(bn.triggers.isEmpty())
        val b2 = Fake(); b2.foreignOrders = true; val bot2 = ScalpBot(MemStore(), 0); bot2.step("live", b2, b2); assertTrue(b2.orders.isEmpty()); assertEquals(0, b2.cancelled)
    }

    @Test fun limits() {
        bot.saveCfg(ScalpCfg(riskUsdt = 0.1)); step(); assertTrue(sig().note.contains("smallest usable size")); assertTrue(bn.orders.isEmpty())
        val st = MemStore(); val b = ScalpBot(st, 0); st.writeObj("state.json", JSONObject().put("day_live", bn.clock / 86_400_000).put("dayPnl_live", -5.0)); b.step("live", bn, bn)
        assertEquals("today's loss limit is reached", b.signals().single().note); assertTrue(bn.orders.isEmpty())
    }

    @Test fun closeByHand() {
        step(); bot.close(sig().id, bn, bn); assertEquals(0.0, bn.acc, 1e-9); assertEquals("Closed by you", sig().tradeEnd); assertFalse(sig().done)
        val b2 = Fake(); val bot2 = ScalpBot(MemStore(), 0); bot2.step("paper", b2, b2); b2.clock += 120_000; bot2.close(bot2.signals().single().id, b2, b2)
        assertFalse(bot2.signals().single().tradeOpen); assertNotNull(bot2.signals().single().pnl); assertNull(bot2.signals().single().closed)
    }

    private fun setup(all: Boolean = false, x: Int = 1, hold: Int = 60) = bot.saveCfg(ScalpCfg(tp1All = all, stopX = x, holdMin = hold))

    @Test fun paperClosesEverythingAtTp1() {
        setup(all = true); bn.after = { m -> 106.0 * (1 + 0.02 * m) }; step("paper"); repeat(5) { next(); step("paper") }
        val s = sig(); assertTrue(s.done); assertEquals("TP1", s.tradeEnd); assertEquals(1, s.hit); assertTrue(s.pnl!! in 0.35..0.5); assertEquals(1, s.plan.n)
    }

    @Test fun doubleStopHalvesTheSizeAndKeepsTheTargets() {
        step("paper"); val a = sig(); val b2 = Fake(); val bot2 = ScalpBot(MemStore(), 0); bot2.saveCfg(ScalpCfg(stopX = 2)); bot2.step("paper", b2, b2); val b = bot2.signals().single()
        assertEquals(a.stopBp * 2, b.stopBp, 1e-9); assertEquals(a.usdt / 2, b.usdt, 1e-9); for (k in 0..2) assertEquals(a.tp(k), b.tp(k), 1e-9)
        b2.after = { m -> 106.0 * (1 - 0.01 * m) }; repeat(30) { b2.clock += 60_000; bot2.step("paper", b2, b2) }
        assertEquals("Stop", bot2.signals().single().tradeEnd); assertTrue(bot2.signals().single().pnl!! in -1.15..-1.0)
    }

    @Test fun longHoldStaysOpenPastAnHourPaysFundingAndEndsAtTp1() {
        setup(all = true, x = 2, hold = 10080); bn.after = { m -> if (m < 300) 106.0 else 112.0 }; step("paper")
        repeat(70) { next(); step("paper") }; assertTrue(sig().tradeOpen); assertFalse(sig().done)
        next(3 * 3600); step("paper"); assertTrue(sig().tradeOpen)
        next(2 * 3600); step("paper"); val s = sig(); assertEquals("TP1", s.tradeEnd)
        assertEquals((s.stopBp / 2 * 0.5 - 2 - 5 - maxOf(2.0, 0.05 * s.atr) - 10) / 1e4 * s.usdt, s.pnl!!, 1e-9)     // target - fees - 0.1% funding
        assertTrue(s.closed!! - s.ts in 299 * 60_000L..330 * 60_000L)
    }

    @Test fun longHoldEndsAfterSevenDays() { setup(hold = 10080); step("paper"); next(7 * 86400 - 600); step("paper"); assertTrue(sig().tradeOpen); next(900); step("paper"); assertEquals("7 days", sig().tradeEnd) }

    @Test fun liveNeverUsesTheWideStopOrTheLongHold() {
        setup(all = true, x = 2, hold = 10080); step(); assertEquals(pk.aidesk.app.core.Plan(true, 1, 60), sig().plan)
        next(3601); step(); assertEquals(0.0, bn.acc, 1e-9); assertEquals("60 minutes", sig().tradeEnd)
    }

    @Test fun liveAllAtTp1HasOneTargetForEverything() {
        setup(all = true); step(); val q = qty; val tp = bn.triggers.single { it.startsWith("TP") }; assertEquals(q, tp.substringAfter("x").toDouble(), 1e-9)
        next(10); bot.watchLive(bn, bn); assertEquals(1, bn.triggers.count { it.startsWith("TP") })
        bn.acc = 0.0; bn.income = 0.4; next(10); bot.watchLive(bn, bn); assertEquals("TP1", sig().tradeEnd); assertTrue(bot.liveTrades().isEmpty())
    }

    @Test fun liveAllAtTp1IsClosedByThePhoneWhenBinanceMissesIt() {
        setup(all = true); step(); bn.mark = bot.liveTrades().single().tp(0) * 1.001; repeat(2) { next(10); bot.watchLive(bn, bn) }
        assertEquals(0.0, bn.acc, 1e-9); assertEquals("TP1", sig().tradeEnd); assertTrue(bn.triggers.isEmpty())
    }

    @Test fun savedTradesFromTheOldVersionStillLoad() {
        step("paper"); val o = sig().toJson(); listOf("all", "stopX", "hold").forEach { o.remove(it) }; val s = pk.aidesk.app.core.Sig.from(o)
        assertEquals(pk.aidesk.app.core.Plan(), s.plan); assertEquals(sig().tp(2), s.tp(2), 0.0)
    }

    @Test fun resetPaperKeepsTheSignals() { step("paper"); assertFalse(bot.resetPaper()); repeat(62) { next(); step("paper") }; assertTrue(bot.resetPaper()); assertEquals(100.0, bot.paperEquity(), 0.0); assertEquals(1, bot.signals().size) }
}