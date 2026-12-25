package pk.aidesk.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import pk.aidesk.app.TopBar
import pk.aidesk.app.core.ExitCfg
import pk.aidesk.app.core.Signal
import pk.aidesk.app.core.StratBook
import pk.aidesk.app.service.TraderService

/** Every signal list of AI Desk, view only: tap a signal to see it on the pattern chart. Nothing here can place an order. */
@Composable
fun SignalsScreen(vm: AppVM) {
    val scan by vm.scan.collectAsState()
    val err by vm.lastError.collectAsState()
    val running by TraderService.running.collectAsState()
    val ticks by TraderService.ticks.collectAsState()
    val log by vm.sigLog.collectAsState()
    val marks by vm.marks.collectAsState()
    val ta by vm.taSignals.collectAsState()
    val strat by vm.stratSigs.collectAsState()
    val bos by vm.breakoutScan.collectAsState()
    var show by remember { mutableStateOf("ai") }
    LaunchedEffect(ticks) { vm.loadSignals() }
    LaunchedEffect(Unit) { while (true) { vm.refreshMarks(); delay(15_000) } }

    fun hit(side: String, sl: Double, tp: Double, m: Double?): String? {
        m ?: return null
        val dr = if (side == "LONG") 1 else -1
        return when { (m - sl) * dr <= 0 -> "SL"; (m - tp) * dr >= 0 -> "TP"; else -> null }
    }
    fun closedWhy(s: Signal): String? = log.firstOrNull { it.symbol == s.symbol && it.side == s.side && it.since == s.since }?.outcome
        ?.takeIf { it in setOf("SL", "TP", "TIME") } ?: hit(s.side, s.origSl, s.origTp, marks[s.symbol])

    val ai = (scan?.signals ?: emptyList()).filter { closedWhy(it) == null }.sortedWith(compareByDescending<Signal> { it.strong }.thenByDescending { it.evR })
    val course = ta.filter { it.active && hit(it.side, it.sl, it.tp, marks[it.symbol]) == null }
    val sOpen = strat.filter { it.result == null }.take(60)
    val bo = bos?.list ?: emptyList()

    Column(Modifier.fillMaxSize()) {
        TopBar(vm, "Signals")
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            item {
                if (!running) Card(border = C.Amber, onClick = { vm.startService() }) { T("Scanner stopped. Tap to start.", 13.sp, C.Amber) }
                err?.let { T("Last error: $it", 12.sp, C.Amber) }
                Gap(6.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((k, l) in listOf("ai" to "AI ${ai.size}", "course" to "Course ${course.size}", "strat" to "Strategy ${sOpen.size}", "bo" to "Breakout ${bo.size}"))
                        Pill(l, if (show == k) C.Blue else C.Muted, filled = show == k) { show = k }
                }
                Gap(6.dp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(when (show) {
                        "ai" -> scan?.let { "AI model · 15m · scanned ${hhmm(it.time)} PKT" } ?: "AI model · 15m · runs at every 15-minute close"
                        "course" -> "TA course · 4h · RSI divergence, range fade"
                        "strat" -> "Gold and market structure · 15m"
                        else -> bos?.let { "60-day base breakout · ${it.checked} coins checked" } ?: "60-day base breakout · checked once a day"
                    }, 11.sp, C.Dim, modifier = Modifier.weight(1f))
                    T("Scan now", 12.sp, C.Blue, FontWeight.SemiBold, modifier = Modifier.clickable { vm.scanNow() })
                }
                T("For viewing only. These signals have not shown a dependable profit in backtests.", 10.sp, C.Dim)
                Gap(8.dp)
            }
            if (when (show) { "ai" -> ai.isEmpty(); "course" -> course.isEmpty(); "strat" -> sOpen.isEmpty(); else -> bo.isEmpty() })
                item { T("Nothing active right now.", 13.sp, C.Muted, modifier = Modifier.padding(8.dp)) }
            when (show) {
                "ai" -> items(ai, key = { "a" + it.symbol }) { s ->
                    val col = C.side(s.side)
                    Card(border = if (s.strong) col else C.Border, faded = !s.strong, onClick = {
                        vm.showChart(s.symbol, "15m", AppVM.ChartSignal("AI signal · win ${pct0(s.prob)} · EV ${sgn2(s.evR)}R", s.side, s.origEntry, s.origSl, s.origTp,
                            s.drivers.take(4).map { (n, v) -> (if ((v > 0) == (s.side == "LONG")) "+ " else "- ") + n } + s.patterns))
                    }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            T(s.symbol, 15.sp, C.Txt, FontWeight.Bold); HGap(8.dp); Pill(s.side, col, filled = s.strong)
                            Box(Modifier.weight(1f))
                            T(if (s.strong) "STRONG" else "WEAK", 11.sp, if (s.strong) col else C.Muted, FontWeight.Bold); HGap(8.dp)
                            T(hhmm(s.since), 13.sp, C.Txt, mono = true)
                        }
                        Gap(6.dp)
                        T("Win ${pct0(s.prob)}   EV ${sgn2(s.evR)}R", 13.sp, C.Txt, FontWeight.SemiBold)
                        Gap(4.dp)
                        Levels(s.origEntry, s.origTp, s.origSl)
                    }
                    Gap(8.dp)
                }
                "course" -> items(course, key = { "t" + it.id }) { s ->
                    Card(border = C.side(s.side), onClick = { vm.showChart(s.symbol, s.tf, AppVM.ChartSignal("Course ${s.tf}: ${s.title}", s.side, s.entry, s.sl, s.tp, s.why)) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            T(s.symbol, 15.sp, C.Txt, FontWeight.Bold); HGap(8.dp); Pill(s.side, C.side(s.side), filled = true); HGap(6.dp)
                            Pill("score ${s.score}", if (s.score >= 4) C.Green else C.Amber); Box(Modifier.weight(1f))
                            T(dayHhmm(s.since), 12.sp, C.Muted, mono = true)
                        }
                        T(s.title, 13.sp, C.Txt)
                        Gap(4.dp)
                        Levels(s.entry, s.tp, s.sl)
                    }
                    Gap(8.dp)
                }
                "strat" -> items(sOpen, key = { "s" + it.id }) { s ->
                    T(StratBook.info(s.strat).name, 11.sp, C.Muted)
                    SignalCard(SigView(s.symbol, s.side, s.entry, s.sl, s.time, s.tpHit, s.result), marks[s.symbol], 1, ExitCfg(), System.currentTimeMillis(),
                        onChart = { vm.showChart(s.symbol, "15m", AppVM.ChartSignal(StratBook.info(s.strat).name, s.side, s.entry, s.sl, s.tps.first(), emptyList())) })
                    Gap(8.dp)
                }
                else -> items(bo, key = { "b" + it.symbol }) { b ->
                    Card(border = C.Green, onClick = { vm.showChart(b.symbol, "4h", AppVM.ChartSignal("60-day base breakout", "LONG", b.close,
                        b.close * (1 - b.slPct / 100), b.close * (1 + b.tpPct / 100), emptyList())) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            T(b.symbol, 15.sp, C.Txt, FontWeight.Bold); HGap(8.dp); Pill("LONG", C.Green, filled = true)
                            Box(Modifier.weight(1f)); T("${sgn2(b.dayPct)}%", 13.sp, C.Green, FontWeight.SemiBold, mono = true)
                        }
                        Levels(b.close, b.close * (1 + b.tpPct / 100), b.close * (1 - b.slPct / 100))
                    }
                    Gap(8.dp)
                }
            }
            item { Gap(20.dp) }
        }
    }
}

@Composable
private fun Levels(e: Double, tp: Double, sl: Double) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        T("E ${px(e)}", 11.sp, C.Muted, mono = true); T("TP ${px(tp)}", 11.sp, C.Green, mono = true); T("SL ${px(sl)}", 11.sp, C.Red, mono = true)
    }
}
