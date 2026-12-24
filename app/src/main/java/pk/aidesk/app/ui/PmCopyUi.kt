package pk.aidesk.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import pk.aidesk.app.MainActivity
import pk.aidesk.app.TopBar
import pk.aidesk.app.core.PmCopy
import java.util.Locale

private val hm = java.time.format.DateTimeFormatter.ofPattern("dd MMM HH:mm").withZone(pk.aidesk.app.core.Engine.PKT)
private fun t(ms: Long) = hm.format(java.time.Instant.ofEpochMilli(ms))
private fun c1(p: Double) = String.format(Locale.US, "%.1f¢", p * 100)

/** More > Polymarket copy (V57): follow one Polymarket trader, PAPER (real order book) or LIVE (FOK orders). */
@Composable
fun PmCopyScreen(vm: AppVM, act: MainActivity) {
    val cfg by vm.pmCopyCfg.collectAsState()
    val st by vm.pmCopySt.collectAsState()
    val tgt by vm.pmCopyTarget.collectAsState()
    val tgtErr by vm.pmCopyTargetErr.collectAsState()
    var view by remember { mutableStateOf("positions") }
    var askLive by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.loadPmCopy(); vm.loadPmTarget() }
    LaunchedEffect(cfg.enabled, cfg.mode) { while (true) { delay(cfg.pollSec.coerceIn(5, 120) * 1000L); if (cfg.enabled) vm.stepPmCopy() else vm.loadPmCopy() } }

    Column(Modifier.fillMaxSize()) {
        TopBar(vm, "Polymarket copy", onBack = { vm.tab.value = "more" })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
            // ---- header: who, on/off, mode
            Card(border = if (cfg.mode == "live") C.Red else null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        T("Copying ${cfg.targetName}", 16.sp, C.Txt, FontWeight.Bold)
                        T("${cfg.target.take(8)}…${cfg.target.takeLast(6)}", 11.sp, C.Muted, mono = true)
                    }
                    Switch(cfg.enabled, { on -> vm.savePmCopy(cfg.copy(enabled = on)) })
                }
                Gap(6.dp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("PAPER", C.Blue, filled = cfg.mode == "paper") { if (cfg.mode != "paper") vm.savePmCopy(cfg.copy(mode = "paper")) }
                    Pill("LIVE", C.Red, filled = cfg.mode == "live") { if (cfg.mode != "live") askLive = true }
                }
                st?.let { s ->
                    Gap(6.dp)
                    val closed = s.pos.filter { it.status != "open" }
                    val open = s.open()
                    val realized = closed.sumOf { it.proceeds - it.cost }
                    val unreal = open.sumOf { (it.mark ?: 0.0) * it.shares - it.cost }
                    val wins = closed.count { it.proceeds > it.cost }
                    if (cfg.mode == "paper") KV("Paper cash", "$" + f2(s.cash))
                    KV("Open", "${open.size} · cost $${f2(open.sumOf { it.cost })} · now ${sgn2(unreal)}", if (unreal >= 0) C.Green else C.Red)
                    KV("Closed", "${closed.size} · won $wins · P&L ${sgn2(realized)}", if (realized >= 0) C.Green else C.Red)
                    KV("Spent today", "$${f2(s.daySpent)} of $${f2(cfg.dailyCap)}")
                    T(if (s.lastPoll > 0) "Last check ${t(s.lastPoll)}" + (if (s.lastErr.isNotBlank()) " · ${s.lastErr.take(80)}" else "") else "Not started",
                        10.sp, if (s.lastErr.isBlank()) C.Dim else C.Amber)
                }
                if (cfg.enabled && !pk.aidesk.app.service.TraderService.running.value)
                    T("Background service is off: copying runs only while this screen is open.", 10.sp, C.Amber)
            }
            Gap()
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((k, lab) in listOf("positions" to "Positions", "log" to "Log", "target" to "Target trades", "settings" to "Settings"))
                    Pill(lab, C.Blue, filled = view == k) { view = k; if (k == "target") vm.loadPmTarget() }
            }
            Gap()
            when (view) {
                "positions" -> Positions(st)
                "log" -> st?.log?.reversed()?.take(120)?.forEach { (ms, msg) ->
                    T("${t(ms)}  $msg", 11.sp, when { msg.startsWith("LIVE") || msg.startsWith("PAPER") -> C.Txt; msg.startsWith("WON") -> C.Green
                        msg.startsWith("LOST") -> C.Red; msg.startsWith("error") -> C.Amber; else -> C.Muted }, modifier = Modifier.padding(vertical = 2.dp))
                } ?: T("No log yet", 12.sp, C.Muted)
                "target" -> TargetTrades(tgt, tgtErr)
                else -> Settings(vm, cfg)
            }
            Gap(24.dp)
        }
    }
    if (askLive) AlertDialog(onDismissRequest = { askLive = false }, containerColor = C.Panel,
        title = { Text("Copy with REAL money?") },
        text = { Text("LIVE places real Polymarket orders from your connected wallet each time ${cfg.targetName} buys (within your filters): " +
            "up to $${f2(cfg.maxTrade)} per copy, $${f2(cfg.maxPerMarket)} per market and $${f2(cfg.dailyCap)} per day. " +
            "You may get worse prices than the trader, and past results do not guarantee future ones. Keep only a small balance in the wallet.") },
        confirmButton = { TextButton({ askLive = false; act.confirmUser("Turn on LIVE copy") { vm.savePmCopy(cfg.copy(mode = "live")) } }) { Text("Turn on LIVE") } },
        dismissButton = { TextButton({ askLive = false }) { Text("Cancel") } })
}

@Composable
private fun Positions(st: PmCopy.St?) {
    val s = st ?: return T("Loading…", 12.sp, C.Muted)
    if (s.pos.isEmpty()) return T("No copies yet. New buys by the trader that pass your filters appear here.", 12.sp, C.Muted)
    for (p in s.pos.sortedWith(compareBy<PmCopy.Pos> { it.status != "open" }.thenByDescending { maxOf(it.opened, it.closed) }).take(80)) {
        val pl = p.pnl
        Card(Modifier.padding(bottom = 6.dp), faded = p.status != "open") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(p.title, 12.sp, C.Txt, FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 2)
                Pill(p.status.uppercase(), when (p.status) { "won" -> C.Green; "lost" -> C.Red; "open" -> C.Blue; else -> C.Muted })
            }
            T("${p.outcome} · ${f2(p.shares)} sh · cost $${f2(p.cost)}" + (if (p.shares > 0) " · avg ${c1(p.cost / p.shares)}" else "") +
                (p.mark?.let { " · now ${c1(it)}" } ?: "") + (if (p.endDate.isNotBlank()) " · ends ${p.endDate}" else ""), 11.sp, C.Muted)
            T("P&L ${sgn2(pl)}" + (if (p.status == "open") " (at current price)" else "") + " · opened ${t(p.opened)}", 11.sp, if (pl >= 0) C.Green else C.Red)
        }
    }
}

@Composable
private fun TargetTrades(rows: List<org.json.JSONObject>, err: String?) {
    err?.let { T("Could not load: $it", 12.sp, C.Amber) }
    if (rows.isEmpty() && err == null) T("Loading…", 12.sp, C.Muted)
    for (r in rows) {
        val buy = r.optString("side") == "BUY"
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            T(t(r.optLong("timestamp") * 1000), 10.sp, C.Dim, modifier = Modifier.width(78.dp))
            T("${r.optString("side")} ${r.optString("outcome")} ${c1(r.optDouble("price"))} $${f2(r.optDouble("usdc_size"))}", 11.sp,
                if (buy) C.Green else C.Red, modifier = Modifier.width(140.dp))
            T(r.optString("title"), 11.sp, C.Txt, maxLines = 2, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun NumField(label: String, v: Double, modifier: Modifier = Modifier, onSet: (Double) -> Unit) {
    var s by remember(label) { mutableStateOf(String.format(Locale.US, "%.4f", v).trimEnd('0').trimEnd('.')) }
    OutlinedTextField(s, { s = it.filter { ch -> ch.isDigit() || ch == '.' }.take(8); s.toDoubleOrNull()?.let(onSet) }, singleLine = true,
        colors = fieldColors(), label = { Text(label) }, modifier = modifier,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

@Composable
private fun Settings(vm: AppVM, cfg0: PmCopy.Cfg) {
    var c by remember(cfg0) { mutableStateOf(cfg0) }
    var custom by remember { mutableStateOf("") }
    SectionTitle("Trader to copy")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        PmCopy.PRESETS.take(3).forEach { (n, w) -> Pill(n, C.Blue, filled = c.target == w) { c = c.copy(target = w, targetName = n) } }
    }
    Gap(4.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        PmCopy.PRESETS.drop(3).forEach { (n, w) -> Pill(n, C.Blue, filled = c.target == w) { c = c.copy(target = w, targetName = n) } }
    }
    OutlinedTextField(custom, { custom = it.trim() }, singleLine = true, colors = fieldColors(), modifier = Modifier.fillMaxWidth(),
        label = { Text("Or any wallet address (0x…)") })
    if (custom.length == 42 && custom.startsWith("0x"))
        T("Use this wallet", 12.sp, C.Blue, FontWeight.SemiBold, modifier = Modifier.clickable { c = c.copy(target = custom.lowercase(), targetName = custom.take(8)); custom = "" })
    T("testTopMis: ~70% of days green over 30 days, edge mostly from buying BTC dip / reach YES under 50¢.", 10.sp, C.Dim)

    SectionTitle("Size")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Pill("Fixed $", C.Blue, filled = c.sizing == "fixed") { c = c.copy(sizing = "fixed") }
        Pill("% of trader", C.Blue, filled = c.sizing == "ratio") { c = c.copy(sizing = "ratio") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (c.sizing == "fixed") NumField("USDC per copy", c.stake, Modifier.weight(1f)) { c = c.copy(stake = it) }
        else NumField("% of trader's USDC", c.ratioPct, Modifier.weight(1f)) { c = c.copy(ratioPct = it) }
        NumField("Max per copy", c.maxTrade, Modifier.weight(1f)) { c = c.copy(maxTrade = it) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumField("Max per market", c.maxPerMarket, Modifier.weight(1f)) { c = c.copy(maxPerMarket = it) }
        NumField("Daily cap", c.dailyCap, Modifier.weight(1f)) { c = c.copy(dailyCap = it) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumField("Max open", c.maxOpen.toDouble(), Modifier.weight(1f)) { c = c.copy(maxOpen = it.toInt()) }
        NumField("Paper bank", c.paperBank, Modifier.weight(1f)) { c = c.copy(paperBank = it) }
    }

    SectionTitle("Filters")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumField("Min price ¢", c.minPx * 100, Modifier.weight(1f)) { c = c.copy(minPx = it / 100) }
        NumField("Max price ¢", c.maxPx * 100, Modifier.weight(1f)) { c = c.copy(maxPx = it / 100) }
        NumField("Slippage ¢", c.slipC, Modifier.weight(1f)) { c = c.copy(slipC = it) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumField("Min trader $", c.minTargetUsd, Modifier.weight(1f)) { c = c.copy(minTargetUsd = it) }
        NumField("Min hours left", c.minHoursLeft, Modifier.weight(1f)) { c = c.copy(minHoursLeft = it) }
        NumField("Check every s", c.pollSec.toDouble(), Modifier.weight(1f)) { c = c.copy(pollSec = it.toInt().coerceIn(5, 120)) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Pill("BTC", C.Blue, filled = c.btc) { c = c.copy(btc = !c.btc) }
        Pill("ETH", C.Blue, filled = c.eth) { c = c.copy(eth = !c.eth) }
        Pill("Other markets", C.Blue, filled = c.others) { c = c.copy(others = !c.others) }
        Pill("5m/15m Up-Down", C.Blue, filled = c.upDown) { c = c.copy(upDown = !c.upDown) }
    }
    Gap(4.dp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        T("Mirror the trader's sells", 13.sp, C.Txt, modifier = Modifier.weight(1f))
        Switch(c.mirrorSells, { c = c.copy(mirrorSells = it) })
    }
    T("Max price 50¢ keeps the copies where testTopMis's profit came from (cheap YES on dips / reaches). Buys never pay more than the " +
        "trader's price + slippage; sells never accept less than the trader's price − slippage.", 10.sp, C.Dim)
    Gap()
    Btn("Save settings", C.Green, enabled = c != cfg0) { vm.savePmCopy(c) }
    Gap()
    if (c.mode == "paper") Btn("Reset paper account to $${f2(c.paperBank)}", C.Amber, outline = true, height = 40.dp) { vm.resetPmPaper() }

    SectionTitle("Polymarket connection (LIVE only)")
    PmKeyBox(vm, vm.pmKeyHint())
    T("Winnings from resolved markets must be redeemed (Claim) on polymarket.com; the app does not move funds.", 10.sp, C.Dim)
}
