package pk.aidesk.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import pk.aidesk.app.MainActivity
import pk.aidesk.app.TopBar
import pk.aidesk.app.core.CopyCfg
import pk.aidesk.app.core.Liq
import java.util.Locale

@Composable
private fun Kpis(items: List<Triple<String, String, Color>>) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((k, v, c) in items) {
            Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(C.Panel).padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                T(k, 10.sp, C.Muted); T(v, 14.sp, c, FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

@Composable
fun CopyScreen(vm: AppVM, act: MainActivity) {
    val cfgApp by vm.config.collectAsState()
    val v by vm.copy.collectAsState()
    val err by vm.copyErr.collectAsState()
    var addOpen by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(cfgApp.mode) { vm.loadCopy(true) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); vm.loadCopy(false) } }
    val c = v?.cfg ?: vm.copyBot.cfg()
    val mode = cfgApp.mode
    val live = mode == "live"
    val jr = v?.journal ?: emptyList()
    val following = c.leaders.filter { it.enabled }

    Column(Modifier.fillMaxSize()) {
        TopBar(vm, "Copy traders")
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            item {
                Card(border = if (c.enabled) C.Green else C.Border) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            T("Copying", 16.sp, C.Txt, FontWeight.Bold)
                            T(when {
                                !c.enabled -> "Off. Pick traders below, then switch this on."
                                following.isEmpty() -> "On, but no trader is selected."
                                else -> "Following ${following.joinToString { it.name }} · checks every ${c.pollSec} s"
                            }, 11.sp, if (c.enabled && following.isEmpty()) C.Amber else C.Muted)
                        }
                        Switch(c.enabled, { on ->
                            fun go() { vm.saveCopyCfg(c.copy(enabled = on)); vm.toast.value = if (on) "Copying on (${mode.uppercase()})" else "Copying off. Open copies still close when the trader closes." }
                            if (on && live) act.confirmUser("Start LIVE copying") { go() } else go()
                        }, colors = SwitchDefaults.colors(checkedTrackColor = C.Green, checkedThumbColor = C.Txt))
                    }
                }
                Gap(8.dp)
                val pnl = jr.sumOf { it.pnl }
                val upnl = v?.open?.sumOf { it.second ?: 0.0 } ?: 0.0
                Kpis(listOf(
                    Triple(if (live) "Futures wallet" else "Paper money", v?.equity?.let { f2(it) } ?: "-", C.Txt),
                    Triple("Open", "${v?.open?.size ?: 0}/${c.maxPositions}", C.Txt),
                    Triple("Open P&L", sgn2(upnl), pnlColor(upnl)),
                    Triple("Closed P&L", sgn2(pnl), pnlColor(pnl)),
                ))
                err?.let { Gap(6.dp); T(it, 12.sp, C.Amber) }
                Liq.warn(c.stopPct, c.maxLev, "Emergency stop at max leverage")?.let { Gap(6.dp); T(it, 11.sp, C.Red) }
                if (live) { Gap(6.dp); T("Do not copy the same traders live in the main AI Desk app or on Binance too: trades would double.", 11.sp, C.Amber) }
            }

            val open = v?.open ?: emptyList()
            if (open.isNotEmpty()) item { SectionTitle("Open copies") }
            for ((cp, u) in open) item(key = "c" + cp.leaderId + cp.key) {
                Card(border = if (u == null) C.Border else pnlColor(u), onClick = { vm.showChart(cp.symbol) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        T(cp.symbol, 14.sp, C.Txt, FontWeight.Bold); HGap(8.dp); Pill(cp.side, C.side(cp.side), filled = true); HGap(6.dp)
                        T("${cp.lev}x", 11.sp, C.Muted); Box(Modifier.weight(1f))
                        T(u?.let { "${sgn2(it)} USDT" } ?: "-", 14.sp, pnlColor(u), FontWeight.Bold)
                    }
                    T("From ${cp.leader} · ${dayHhmm(cp.opened)} · tap for the chart", 11.sp, C.Muted)
                    T("Trader ${px(cp.leaderEntry)} · you ${px(cp.entry)}" + (cp.slipPct?.let { " (${String.format(Locale.US, "%+.2f", it)}%)" } ?: "") +
                        " · ${f2(cp.qty * cp.entry)} USDT", 11.sp, C.Muted, mono = true)
                    if (live && !cp.hasStop) T("Emergency stop not on Binance yet: trying again", 11.sp, C.Red, FontWeight.Bold)
                    var ask by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        T("Closes when ${cp.leader} closes", 10.sp, C.Dim, modifier = Modifier.weight(1f))
                        T("Close now", 13.sp, C.Red, FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(C.RedBg)
                            .clickable { ask = true }.padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                    if (ask) AlertDialog(onDismissRequest = { ask = false },
                        confirmButton = { TextButton({ ask = false
                            val ck = cp.leaderId + "|" + cp.key
                            if (live) act.confirmUser("Close LIVE copy ${cp.symbol}") { vm.copyClose(ck) } else vm.copyClose(ck)
                        }) { Text("Close at market", color = C.Red) } },
                        dismissButton = { TextButton({ ask = false }) { Text("Keep") } },
                        title = { Text("Close ${cp.symbol} ${cp.side}?") },
                        text = { Text("Closes your copy at the market price now. The app will not re-open this trade.") },
                        containerColor = C.Panel)
                }
                Gap(6.dp)
            }

            item {
                SectionTitle("Pick traders")
                T("Positions a trader already holds are skipped; only their new trades are copied. A trader who hides positions cannot be copied by any app.", 11.sp, C.Dim)
                Gap(6.dp)
            }
            val lvs = (v?.leaders ?: c.leaders.map { AppVM.LeaderView(it, null, null, false) }).sortedByDescending { it.leader.enabled }
            for (lv in lvs) item(key = "L" + lv.leader.id) {
                val l = lv.leader
                val can = lv.positions != null
                Card(border = if (l.enabled) C.Green else C.Border, faded = lv.loaded && !can && !l.enabled) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            T(l.name, 14.sp, C.Txt, FontWeight.Bold)
                            if (l.note.isNotEmpty()) T(l.note, 11.sp, C.Muted)
                            T(when {
                                !lv.loaded -> "checking…"
                                can -> "Can be copied · balance ${lv.detail?.margin?.let { "$" + f2(it) } ?: "-"} · ${lv.positions!!.size} open now"
                                lv.detail?.show == false -> "Hides positions: cannot be copied"
                                else -> "Binance gives no position data right now: cannot be copied"
                            }, 11.sp, if (can) C.Green else C.Amber)
                        }
                        Switch(l.enabled, { on -> vm.saveCopyCfg(c.copy(leaders = c.leaders.map { if (it.id == l.id) it.with(on) else it })) },
                            enabled = can || l.enabled, colors = SwitchDefaults.colors(checkedTrackColor = C.Green, checkedThumbColor = C.Txt))
                    }
                    lv.positions?.values?.take(6)?.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp).clickable { vm.showChart(p.symbol) }) {
                            Pill(p.side, C.side(p.side)); HGap(6.dp)
                            T("${p.symbol} ${p.lev}x · $${f2(p.notional)} @ ${px(p.entry)}", 11.sp, C.Muted, mono = true)
                        }
                    }
                    val mine = jr.filter { it.leader == l.name }
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                        val sum = mine.sumOf { it.pnl }
                        T(if (mine.isEmpty()) "" else "Your result: ${sgn2(sum)} USDT · ${mine.size} trades", 11.sp, pnlColor(sum), modifier = Modifier.weight(1f))
                        T("Remove", 11.sp, C.Dim, modifier = Modifier.clickable { remove = l.id })
                    }
                }
                Gap(6.dp)
            }
            item { Btn("+ Add a trader (link or ID)", C.Blue, outline = true, height = 40.dp) { addOpen = true } }

            item {
                SectionTitle("Closed copies")
                if (jr.isEmpty()) T("None yet.", 13.sp, C.Muted)
                else {
                    val sl = jr.mapNotNull { it.slipPct }; val ds = jr.mapNotNull { it.delayS }.sorted()
                    T("${jr.size} closed · ${jr.count { it.pnl > 0 } * 100 / jr.size}% won" +
                        (if (sl.isEmpty()) "" else " · price ${String.format(Locale.US, "%+.2f%%", sl.average())} vs trader") +
                        (if (ds.isEmpty()) "" else " · ${ds[ds.size / 2].toInt()} s late"), 12.sp, C.Muted)
                }
            }
            for ((i, t) in jr.take(100).withIndex()) item(key = "cj$i") {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row { T(t.symbol, 13.sp, C.Txt, FontWeight.SemiBold); HGap(6.dp); T(t.side, 11.sp, C.side(t.side), FontWeight.Bold) }
                        T("${t.leader} · ${dayHhmm(t.opened)} → ${dayHhmm(t.closed)} · ${t.reason}", 11.sp, C.Muted)
                    }
                    T(sgn2(t.pnl), 13.sp, pnlColor(t.pnl), FontWeight.Bold)
                }
            }
            item { CopySettings(vm, c) }
        }
    }

    if (addOpen) {
        var text by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { addOpen = false },
            confirmButton = { TextButton({ vm.addLeader(text); addOpen = false }) { Text("Add") } },
            dismissButton = { TextButton({ addOpen = false }) { Text("Cancel") } },
            title = { Text("Add a trader") },
            text = {
                Column {
                    Text("Paste the trader's Binance Copy Trading link or ID.", color = C.Muted)
                    Gap(8.dp)
                    OutlinedTextField(text, { text = it }, singleLine = true, colors = fieldColors(), placeholder = { Text("https://www.binance.com/…/lead-details/…") })
                }
            }, containerColor = C.Panel)
    }
    remove?.let { id ->
        AlertDialog(onDismissRequest = { remove = null },
            confirmButton = { TextButton({ vm.removeLeader(id); remove = null }) { Text("Remove", color = C.Red) } },
            dismissButton = { TextButton({ remove = null }) { Text("Cancel") } },
            title = { Text("Remove this trader from the list?") },
            text = { Text("Copies already open from them still close when they close.") }, containerColor = C.Panel)
    }
}

@Composable
private fun CopySettings(vm: AppVM, c: CopyCfg) {
    Column {
        SectionTitle("Size and safety")
        fun save(n: CopyCfg) = vm.saveCopyCfg(n)
        Stepper("Max size per copy", "${c.maxNotional.toInt()} USDT", "Position value. BTC needs at least 55, ETH 22",
            onMinus = { save(c.copy(maxNotional = (c.maxNotional - 5).coerceAtLeast(6.0))) },
            onPlus = { save(c.copy(maxNotional = c.maxNotional + 5)) }, onSet = { save(c.copy(maxNotional = it.coerceAtLeast(6.0))) })
        Stepper("Emergency stop", "${c.stopPct.toInt()}% move", "Kept on Binance in live. Applies to new copies", C.Red,
            onMinus = { save(c.copy(stopPct = (c.stopPct - 1).coerceAtLeast(3.0))) },
            onPlus = { save(c.copy(stopPct = (c.stopPct + 1).coerceAtMost(50.0))) })
        Stepper("Daily loss limit", "${c.dailyLossPct.toInt()}%", "No new copies for the rest of the UTC day", C.Red,
            onMinus = { save(c.copy(dailyLossPct = (c.dailyLossPct - 1).coerceAtLeast(2.0))) },
            onPlus = { save(c.copy(dailyLossPct = (c.dailyLossPct + 1).coerceAtMost(100.0))) })
        Stepper("Max open copies", "${c.maxPositions}",
            onMinus = { save(c.copy(maxPositions = (c.maxPositions - 1).coerceAtLeast(1))) },
            onPlus = { save(c.copy(maxPositions = (c.maxPositions + 1).coerceAtMost(25))) })
        Stepper("Max total exposure", String.format(Locale.US, "%.1f× your money", c.maxExposureX),
            onMinus = { save(c.copy(maxExposureX = (c.maxExposureX - 0.5).coerceAtLeast(0.5))) },
            onPlus = { save(c.copy(maxExposureX = (c.maxExposureX + 0.5).coerceAtMost(10.0))) })
        Stepper("Max leverage", "${c.maxLev}x", "Lower of this and the trader's leverage",
            onMinus = { save(c.copy(maxLev = (c.maxLev - 1).coerceAtLeast(1))) }, onPlus = { save(c.copy(maxLev = (c.maxLev + 1).coerceAtMost(20))) })
        Stepper("Size multiplier", String.format(Locale.US, "%.1fx", c.sizeMult), "1 = same share of money as the trader",
            onMinus = { save(c.copy(sizeMult = ((c.sizeMult * 10 - 1) / 10).coerceAtLeast(0.1))) },
            onPlus = { save(c.copy(sizeMult = ((c.sizeMult * 10 + 1) / 10).coerceAtMost(10.0))) })
        Stepper("Check every", "${c.pollSec} s", "Faster = smaller delay, more battery and data",
            onMinus = { save(c.copy(pollSec = (c.pollSec - 5).coerceAtLeast(5))) },
            onPlus = { save(c.copy(pollSec = (c.pollSec + 5).coerceAtMost(60))) })
        Gap(6.dp)
        T("Size = trader's position × (your money ÷ their money) × multiplier, raised to Binance's minimum when smaller.", 11.sp, C.Muted)
        Gap(24.dp)
    }
}
