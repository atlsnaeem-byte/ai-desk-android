package pk.aidesk.app.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import pk.aidesk.app.MainActivity
import pk.aidesk.app.TopBar
import pk.aidesk.app.core.Sig
import pk.aidesk.app.service.TraderService
import java.util.Locale

@Composable
private fun Kpis(items: List<Triple<String, String, Color>>) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((k, v, c) in items) Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(C.Panel).padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) { T(k, 10.sp, C.Muted); T(v, 14.sp, c, FontWeight.Bold, maxLines = 1) }
    }
}

private fun r2(v: Double) = String.format(Locale.US, "%+.2fR", v)

/** Money made by the open trade at this price: closed parts at their targets + the rest at the price (before fees). */
fun openPnl(s: Sig, px: Double?): Double? {
    px ?: return null
    val now = s.side * (px / s.base - 1); var left = 1.0; var got = 0.0
    for (k in 0 until s.hit.coerceAtMost(3)) { got += s.plan.share(k) * s.baseStop / 1e4 * pk.aidesk.app.core.Spike.TPS[k]; left -= s.plan.share(k) }
    return (got + left * now) * s.usdt
}

@Composable
fun SignalRow(vm: AppVM, s: Sig, px: Double?) {
    val pnl = if (s.tradeOpen) openPnl(s, px) else s.pnl
    Card(border = if (s.tradeOpen) pnlColor(pnl) else C.Border, onClick = { vm.openChart(s) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(s.sym.removeSuffix("USDT"), 15.sp, C.Txt, FontWeight.Bold); HGap(8.dp); Pill(s.sideTxt, C.side(s.sideTxt), filled = true)
            if (s.mode.isNotEmpty()) { HGap(6.dp); Pill(s.mode.uppercase(), C.mode(s.mode)) }
            Box(Modifier.weight(1f))
            if (s.mode.isNotEmpty() && pnl != null) T("${sgn2(pnl)} USDT", 14.sp, pnlColor(pnl), FontWeight.Bold)
            else s.r?.let { T(r2(it), 14.sp, pnlColor(it), FontWeight.Bold) }
        }
        T("${dayHhmm(s.ts + 60_000)} · entry ${px(s.base)} · SL ${px(s.sl)}", 11.sp, C.Muted, mono = true, modifier = Modifier.padding(top = 3.dp))
        Row(Modifier.padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (k in 0 until s.plan.n) T((if (s.hit > k) "✓ " else "") + "TP${k + 1} ${px(s.tp(k))}", 11.sp, if (s.hit > k) C.Green else C.Muted, if (s.hit > k) FontWeight.Bold else FontWeight.Normal, mono = true, maxLines = 1)
        }
        T(when {
            s.tradeOpen -> "Open · ${f2(s.usdt)} USDT at ${s.lev}x · closes by ${if (s.plan.hold > 60) dayHhmm(s.ends) else hhmm(s.ends)}"
            s.mode.isNotEmpty() -> s.tradeEnd + (if (s.done) " · signal ${r2(s.r ?: 0.0)}" else "")
            s.done -> "${s.reason} · not traded: ${s.note}"
            else -> "Running · not traded: ${s.note}"
        }, 11.sp, C.Dim, modifier = Modifier.padding(top = 3.dp))
    }
}

@Composable
fun SignalsScreen(vm: AppVM, act: MainActivity) {
    val mode by vm.mode.collectAsState(); val c by vm.cfg.collectAsState(); val sigs by vm.sigs.collectAsState()
    val money by vm.money.collectAsState(); val marks by vm.marks.collectAsState()
    val ok by TraderService.lastOk.collectAsState(); val err by TraderService.error.collectAsState()
    val coins by TraderService.coins.collectAsState(); val watch by TraderService.watch.collectAsState()
    LaunchedEffect(Unit) { while (true) { vm.refreshMarks(); delay(5_000) } }
    val live = mode == "live"
    val open = sigs.filter { it.tradeOpen }
    val today = java.time.LocalDate.now(pk.aidesk.app.core.Fmt.PKT)
    val day = sigs.filter { s -> s.mode == mode && s.pnl != null && java.time.Instant.ofEpochMilli(s.tradeClosed ?: s.ts).atZone(pk.aidesk.app.core.Fmt.PKT).toLocalDate() == today }.sumOf { it.pnl ?: 0.0 }
    Column(Modifier.fillMaxSize()) {
        TopBar(vm, "Scalp signals")
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            item {
                Card(border = if (c.auto) C.Green else C.Border) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            T("Auto trading", 16.sp, C.Txt, FontWeight.Bold)
                            T(if (c.auto) "Every signal is traded in ${mode.uppercase()}, risking ${f2(c.riskUsdt)} USDT" else "Off. Signals and their results are still recorded.", 11.sp, C.Muted)
                        }
                        Switch(c.auto, { on ->
                            fun go() { vm.saveCfg(c.copy(auto = on)); vm.toast.value = if (on) "Auto trading on (${mode.uppercase()})" else "Auto trading off. Open trades are still managed." }
                            if (on && live) act.confirmUser("Start LIVE auto trading") { go() } else go()
                        }, colors = SwitchDefaults.colors(checkedTrackColor = C.Green, checkedThumbColor = C.Txt))
                    }
                }
                Gap(8.dp)
                Kpis(listOf(Triple(if (live) "Futures wallet" else "Paper money", money?.let { f2(it) } ?: "-", C.Txt),
                    Triple("Open trades", "${open.size}/${c.maxOpen}", C.Txt), Triple("Closed today", sgn2(day), pnlColor(day))))
                Gap(6.dp)
                if (err != null) T("Problem, trying again: $err", 12.sp, C.Amber)
                else if (ok == 0L) T("Starting the scanner…", 12.sp, C.Muted)
                else T("Checked $coins coins at ${hhmm(ok)}" + (if (java.time.Instant.ofEpochMilli(ok).atZone(java.time.ZoneOffset.UTC).let { it.hour * 60 + it.minute } in 61..1370) "" else " · paused until 6:00 am"), 12.sp, C.Muted)
                T("Not a proven strategy: its final backtest lost a little.", 11.sp, C.Amber)
            }
            if (open.isNotEmpty()) item { SectionTitle("Open trades") }
            items(open, key = { "o" + it.id }) { SignalRow(vm, it, marks[it.sym]); Gap(6.dp) }
            item { SectionTitle("Latest signals") }
            val rest = sigs.filter { !it.tradeOpen }.take(30)
            if (rest.isEmpty()) item { T("None yet. Expect about 9 a day.", 13.sp, C.Muted) }
            items(rest, key = { "s" + it.id }) { SignalRow(vm, it, marks[it.sym]); Gap(6.dp) }
            if (watch.isNotEmpty()) item {
                SectionTitle("Moving most now")
                Card {
                    for ((s, a, b) in watch.take(6)) Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        T(s.removeSuffix("USDT"), 13.sp, C.Txt, modifier = Modifier.weight(1f))
                        T(String.format(Locale.US, "15 min %+.1f%%", a), 12.sp, pnlColor(a), mono = true); HGap(12.dp); T(String.format(Locale.US, "60 min %+.1f%%", b), 12.sp, pnlColor(b), mono = true)
                    }
                    T("A signal needs 5% in 15 minutes or 8% in 60, with strong volume.", 11.sp, C.Dim)
                }
            }
            item { Gap(24.dp) }
        }
    }
}

@Composable
fun ResultsScreen(vm: AppVM) {
    val sigs by vm.sigs.collectAsState(); val mode by vm.mode.collectAsState(); val ctx = LocalContext.current
    val c by vm.cfg.collectAsState(); val plan = c.plan(mode)
    val done = sigs.filter { it.done && it.plan == plan }; val n = done.size
    val tr = sigs.filter { it.mode == mode && it.pnl != null }
    Column(Modifier.fillMaxSize()) {
        TopBar(vm, "Results")
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            item {
                SectionTitle("${mode} trades")
                val sum = tr.sumOf { it.pnl ?: 0.0 }
                Kpis(listOf(Triple("Closed", "${tr.size}", C.Txt), Triple("Won", if (tr.isEmpty()) "-" else "${tr.count { it.pnl!! > 0 } * 100 / tr.size}%", C.Txt), Triple("Total USDT", sgn2(sum), pnlColor(sum))))
                SectionTitle("All signals with: ${plan.name}")
                val avg = if (n == 0) 0.0 else done.sumOf { it.r ?: 0.0 } / n
                Kpis(listOf(Triple("Finished", "$n", C.Txt), Triple("Won", if (n == 0) "-" else "${done.count { it.r!! > 0 } * 100 / n}%", C.Txt), Triple("Average", if (n == 0) "-" else r2(avg), pnlColor(avg))))
                Gap(6.dp)
                Kpis((1..plan.n).map { k -> Triple("Reached TP$k", if (n == 0) "-" else "${done.count { it.hit >= k } * 100 / n}%", C.Txt) })
                Gap(6.dp)
                T("1R is the amount risked at the stop. " + (if (plan == pk.aidesk.app.core.Plan()) "The backtest won 62 to 66% of trades and averaged between -0.04R and +0.03R. " else "") + "Judge a setup after a few hundred signals.", 11.sp, C.Muted)
                Gap(8.dp)
                Btn("Share the full record (CSV)", C.Blue, outline = true, height = 40.dp, enabled = sigs.isNotEmpty()) {
                    runCatching { ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "AI Desk Scalp results").putExtra(Intent.EXTRA_TEXT, vm.csv()), "Share results")) }
                }
                SectionTitle("Record")
                if (sigs.isEmpty()) T("Every signal and its result will be listed here.", 13.sp, C.Muted)
            }
            items(sigs, key = { it.id }) { SignalRow(vm, it, null); Gap(6.dp) }
            item { Gap(24.dp) }
        }
    }
}