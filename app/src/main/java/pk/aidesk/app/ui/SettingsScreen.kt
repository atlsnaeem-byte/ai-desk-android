package pk.aidesk.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import pk.aidesk.app.MainActivity
import pk.aidesk.app.TopBar
import pk.aidesk.app.service.TraderService

// ------------------------------------------------------------------ rows
@Composable
internal fun RowBox(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(vertical = 1.dp).background(C.Panel).padding(horizontal = 12.dp, vertical = 10.dp)) { content() }
}

@Composable
internal fun SwitchRow(label: String, sub: String? = null, on: Boolean, onChange: (Boolean) -> Unit) = RowBox {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { T(label, 14.sp); sub?.let { T(it, 11.sp, C.Muted) } }
        Switch(on, onChange, colors = SwitchDefaults.colors(checkedTrackColor = C.Green, checkedThumbColor = C.Txt))
    }
}

@Composable
internal fun LinkRow(label: String, value: String, color: Color = C.Txt, onClick: () -> Unit) = RowBox {
    Row(Modifier.fillMaxWidth().clickable { onClick() }, verticalAlignment = Alignment.CenterVertically) {
        T(label, 14.sp, modifier = Modifier.weight(1f)); T("$value  >", 13.sp, color, FontWeight.SemiBold)
    }
}

/** One of a few fixed values. */
@Composable
internal fun <V> Choice(label: String, sub: String, opts: List<Pair<String, V>>, now: V, enabled: Boolean = true, onPick: (V) -> Unit) = RowBox {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { T(label, 14.sp); T(sub, 11.sp, C.Muted) }
        for ((t, v) in opts) { HGap(6.dp); Pill(t, if (v == now) C.Blue else C.Muted, filled = v == now) { if (enabled && v != now) onPick(v) } }
    }
}

/** − value + row. With [onSet], tapping the value lets you type any number (validated by the caller). */
@Composable
internal fun Stepper(label: String, value: String, sub: String? = null, color: Color = C.Txt, onMinus: () -> Unit, onPlus: () -> Unit,
                     onSet: ((Double) -> Unit)? = null) = RowBox {
    var edit by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { T(label, 14.sp); sub?.let { T(it, 11.sp, C.Muted) } }
        Pill("  -  ", C.Muted, onClick = onMinus); HGap(10.dp)
        T(value, 14.sp, color, FontWeight.Bold, modifier = if (onSet != null) Modifier.clickable { edit = true } else Modifier); HGap(10.dp)
        Pill("  +  ", C.Muted, onClick = onPlus)
    }
    if (edit && onSet != null) {
        var txt by remember { mutableStateOf(value.filter { it.isDigit() || it == '.' }) }
        AlertDialog(onDismissRequest = { edit = false }, containerColor = C.Panel,
            title = { Text(label) },
            text = { OutlinedTextField(txt, { txt = it.filter { c -> c.isDigit() || c == '.' } }, singleLine = true, colors = fieldColors(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal)) },
            confirmButton = { TextButton({ txt.toDoubleOrNull()?.let { onSet(it) }; edit = false }, enabled = txt.toDoubleOrNull() != null) { Text("Set") } },
            dismissButton = { TextButton({ edit = false }) { Text("Cancel") } })
    }
}

// ------------------------------------------------------------------ settings
@Composable
fun SettingsScreen(vm: AppVM, act: MainActivity) {
    val mode by vm.mode.collectAsState()
    val c by vm.cfg.collectAsState()
    val running by TraderService.running.collectAsState()
    var liveAsk by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    val ctx = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    Column(Modifier.fillMaxSize()) {
        TopBar(vm, "Settings")
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            SectionTitle("Mode")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (m in listOf("paper", "live")) {
                    val on = mode == m
                    Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(8.dp)).background(if (on) C.mode(m) else C.Panel)
                        .clickable {
                            if (m == mode) return@clickable
                            val block = vm.modeBlock(m)
                            if (block != null) vm.toast.value = block
                            else if (m == "live") liveAsk = true
                            else vm.setMode("paper")
                        }, contentAlignment = Alignment.Center) {
                        T(if (m == "paper") "Paper (practice)" else "Live (real money)", 14.sp, if (on) C.Bg else C.Muted, FontWeight.Bold)
                    }
                }
            }
            T("Live uses the USDT in your Binance Futures wallet. Changing mode switches Auto trading off; turn it on again on the Signals tab.", 11.sp, C.Muted,
                modifier = Modifier.padding(top = 4.dp))

            SectionTitle("Trade size and safety")
            Stepper("Risk per trade", "${f2(c.riskUsdt)} USDT", "About what one stop costs, before fees", C.Red,
                onMinus = { vm.saveCfg(c.copy(riskUsdt = (c.riskUsdt - 0.5).coerceAtLeast(0.3))) }, onPlus = { vm.saveCfg(c.copy(riskUsdt = c.riskUsdt + 0.5)) },
                onSet = { vm.saveCfg(c.copy(riskUsdt = it.coerceIn(0.1, 10_000.0))) })
            Stepper("Max position size", "${c.maxUsdt.toInt()} USDT", "Value of one trade, whatever the risk says",
                onMinus = { vm.saveCfg(c.copy(maxUsdt = (c.maxUsdt - 10).coerceAtLeast(6.0))) }, onPlus = { vm.saveCfg(c.copy(maxUsdt = c.maxUsdt + 10)) },
                onSet = { vm.saveCfg(c.copy(maxUsdt = it.coerceIn(6.0, 100_000.0))) })
            Stepper("Max leverage", "${c.maxLev}x", "Lowered by itself when the stop is far away",
                onMinus = { vm.saveCfg(c.copy(maxLev = (c.maxLev - 1).coerceAtLeast(1))) }, onPlus = { vm.saveCfg(c.copy(maxLev = (c.maxLev + 1).coerceAtMost(10))) })
            Stepper("Max open trades", "${c.maxOpen}", onMinus = { vm.saveCfg(c.copy(maxOpen = (c.maxOpen - 1).coerceAtLeast(1))) }, onPlus = { vm.saveCfg(c.copy(maxOpen = (c.maxOpen + 1).coerceAtMost(20))) })
            Stepper("Daily loss limit", "${f2(c.dailyLoss)} USDT", "No new trades for the rest of the UTC day", C.Red,
                onMinus = { vm.saveCfg(c.copy(dailyLoss = (c.dailyLoss - 1).coerceAtLeast(1.0))) }, onPlus = { vm.saveCfg(c.copy(dailyLoss = c.dailyLoss + 1)) },
                onSet = { vm.saveCfg(c.copy(dailyLoss = it.coerceIn(0.5, 100_000.0))) })

            SectionTitle("How trades are closed")
            Choice("Close at TP1", "40% keeps the rest running to TP2 and TP3", listOf("40%" to false, "100%" to true), c.tp1All) { vm.saveCfg(c.copy(tp1All = it)) }
            val po = if (mode == "live") "Paper only. Live always uses the first choice." else "Paper only"
            Choice("Stop distance", "$po. 2x halves the trade size, so the risk stays the same.", listOf("1x" to 1, "2x" to 2), if (mode == "live") 1 else c.stopX, mode != "live") { vm.saveCfg(c.copy(stopX = it)) }
            Choice("Longest hold", po, listOf("60 min" to 60, "7 days" to pk.aidesk.app.core.Plan.LONG), if (mode == "live") 60 else c.holdMin, mode != "live") { vm.saveCfg(c.copy(holdMin = it)) }
            T("Changes apply to new signals. Results are counted separately for each setup.", 11.sp, C.Muted, modifier = Modifier.padding(top = 4.dp))

            SectionTitle("Binance")
            val hint = tick.let { vm.engine.store.keyHint("live") }
            LinkRow("API key", hint ?: "not set", if (hint != null) C.Green else C.Amber) { vm.page.value = "apikey" }
            LinkRow("Switch account to One-way mode", "") { vm.oneWay() }

            SectionTitle("Notifications")
            for ((cat, label) in pk.aidesk.app.service.Notifier.CATS) {
                val on = tick.let { pk.aidesk.app.service.Notifier.enabled(ctx, cat) }
                SwitchRow(label, if (on) null else "Off (errors still notify)", on) { pk.aidesk.app.service.Notifier.setEnabled(ctx, cat, it); tick++ }
            }

            SectionTitle("Phone")
            LinkRow("Background service", if (running) "running" else "stopped, tap to start", if (running) C.Green else C.Amber) { TraderService.start(ctx) }
            LinkRow("Battery: unrestricted", if (tick.let { batteryOk(ctx) }) "OK" else "fix", if (batteryOk(ctx)) C.Green else C.Amber) { openBattery(ctx) }
            LinkRow("Exact alarms", if (tick.let { alarmsOk(ctx) }) "OK" else "fix", if (alarmsOk(ctx)) C.Green else C.Amber) { openAlarms(ctx) }
            LinkRow("Activity log", "") { vm.loadLogs(); vm.page.value = "logs" }
            LinkRow("Reset paper account", "") { vm.resetPaper() }
            T("Signals only arrive while the phone is on and online. In live mode the stop and all three targets are kept on Binance. Moving the stop to the " +
                "entry after TP1 and the 60-minute close need the phone.", 11.sp, C.Muted, modifier = Modifier.padding(top = 4.dp))
            Gap(24.dp)
        }
    }

    if (liveAsk) {
        var typed by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { liveAsk = false }, containerColor = C.Panel,
            title = { Text("Switch to LIVE (real money)?") },
            text = {
                Column {
                    Text("Trades will use the real USDT in your Binance Futures wallet and you can lose it. This strategy lost money in its final backtest. Type LIVE to confirm.")
                    Gap(8.dp)
                    OutlinedTextField(typed, { typed = it }, singleLine = true, colors = fieldColors())
                }
            },
            confirmButton = {
                TextButton({
                    act.confirmUser("Switch to LIVE trading") { vm.setMode("live"); liveAsk = false }
                }, enabled = typed.trim().uppercase() == "LIVE") { Text("Switch to LIVE", color = C.Red) }
            },
            dismissButton = { TextButton({ liveAsk = false }) { Text("Cancel") } })
    }
}

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(focusedTextColor = C.Txt, unfocusedTextColor = C.Txt,
    focusedBorderColor = C.Blue, unfocusedBorderColor = C.Border, cursorColor = C.Txt)

fun batteryOk(ctx: Context) = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)
fun alarmsOk(ctx: Context) = Build.VERSION.SDK_INT < 31 || (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()
fun notifOk(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

@SuppressLint("BatteryLife")
fun openBattery(ctx: Context) {
    runCatching {
        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
    }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
}

fun openAlarms(ctx: Context) {
    if (Build.VERSION.SDK_INT >= 31) runCatching {
        ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")))
    }
}

// ------------------------------------------------------------------ sub pages
@Composable
fun ApiKeyPage(vm: AppVM) {
    var key by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    val busy by vm.busy.collectAsState()
    val toast by vm.toast.collectAsState()
    var result by remember { mutableStateOf<String?>(null) }
    if (toast != null && !busy) result = toast
    val hint = remember(busy, result) { vm.engine.store.keyHint("live") }
    Column(Modifier.fillMaxSize()) {
        TopBar(vm, "API key") { vm.page.value = null }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Card {
                KV("Saved key", hint ?: "none", if (hint != null) C.Green else C.Amber)
                T("Stored encrypted with the Android Keystore. The secret is never shown again.", 11.sp, C.Muted)
            }
            Gap(10.dp)
            OutlinedTextField(key, { key = it }, label = { Text("API key") }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors())
            Gap(6.dp)
            OutlinedTextField(secret, { secret = it }, label = { Text("Secret key") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                visualTransformation = PasswordVisualTransformation(), colors = fieldColors())
            Gap(10.dp)
            Btn(if (busy) "Checking..." else "Save and test", C.Green, enabled = !busy && key.isNotBlank() && secret.isNotBlank()) {
                result = null; vm.toast.value = null
                vm.saveKeys(key, secret); key = ""; secret = ""
            }
            Gap(8.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("Test saved key", C.Blue, Modifier.weight(1f), enabled = hint != null && !busy, outline = true) { result = null; vm.toast.value = null; vm.testKeys() }
                Btn("Remove", C.Red, Modifier.weight(1f), enabled = hint != null && !busy, outline = true) {
                    vm.engine.store.clearKeys("live"); result = "Key removed"; vm.toast.value = null
                }
            }
            result?.let { Gap(10.dp); Card { T(it, 13.sp, if (it.contains("fail", true) || it.contains("WARNING")) C.Amber else C.Txt) } }
            Gap(12.dp)
            T("Binance API Management:\n- Enable Futures. Keep Withdrawals OFF.\n- If the key is IP-restricted, add the IP this phone uses (office Wi-Fi, home Wi-Fi, mobile data all differ), otherwise Binance rejects it.\n- Account must be in One-way position mode.",
                12.sp, C.Muted)
            Gap(24.dp)
        }
    }
}

@Composable
fun LogsPage(vm: AppVM) {
    val logs by vm.logs.collectAsState()
    Column(Modifier.fillMaxSize()) {
        TopBar(vm, "Activity log") { vm.page.value = null }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            if (logs.isEmpty()) T("Nothing yet.", 13.sp, C.Muted)
            logs.forEach { l ->
                T("${dayHhmm(l.t)}  ${l.msg}", 11.sp, when (l.level) { "ERROR" -> C.Red; "WARN" -> C.Amber; else -> C.Muted }, mono = true,
                    modifier = Modifier.padding(vertical = 2.dp))
            }
            Gap(24.dp)
        }
    }
}

// ------------------------------------------------------------------ first run
@Composable
fun SetupScreen(vm: AppVM) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val steps = tick.let {
        listOf(
            Triple("Notifications allowed", "to tell you when a trade opens or closes", notifOk(ctx)),
            Triple("Battery: unrestricted", "so Android does not stop the scanner", batteryOk(ctx)),
            Triple("Exact alarms", "restarts the scanner if Android stops it", alarmsOk(ctx)),
        )
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        T("Set up AI Desk Scalp", 22.sp, C.Txt, FontWeight.Bold)
        Gap(16.dp)
        steps.forEachIndexed { i, (title, sub, ok) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(10.dp)).background(C.Panel)
                .border(1.dp, if (ok) C.Border else C.Blue, RoundedCornerShape(10.dp))
                .clickable {
                    when (i) {
                        0 -> if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        1 -> openBattery(ctx)
                        else -> openAlarms(ctx)
                    }
                }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(26.dp).clip(CircleShape).background(if (ok) C.Green else C.Blue), contentAlignment = Alignment.Center) {
                    T(if (ok) "✓" else "${i + 1}", 13.sp, C.Bg, FontWeight.Bold)
                }
                HGap(12.dp)
                Column(Modifier.weight(1f)) { T(title, 15.sp, C.Txt, FontWeight.Bold); T(sub, 12.sp, C.Muted) }
                if (!ok) T("Fix", 13.sp, C.Blue, FontWeight.Bold)
            }
        }
        Box(Modifier.weight(1f))
        T("You start in PAPER mode with 100 pretend USDT and Auto trading on: no API key needed. This strategy lost a little in its final backtest, " +
            "so watch a few hundred results on paper before using real money.", 12.sp, C.Muted)
        Gap(8.dp)
        Btn("Start", C.Green, enabled = notifOk(ctx)) { vm.finishSetup() }
    }
}
