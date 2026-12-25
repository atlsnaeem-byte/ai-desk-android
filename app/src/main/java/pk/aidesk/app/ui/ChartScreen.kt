package pk.aidesk.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import pk.aidesk.app.MainActivity
import pk.aidesk.app.TopBar
import pk.aidesk.app.core.Advisor
import java.math.BigDecimal
import java.math.MathContext
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
private fun pctS(v: Double) = String.format(Locale.US, "%+.2f%%", v)

@Composable
fun ChartScreen(vm: AppVM) {
    val sym by vm.chartSym.collectAsState()
    LaunchedEffect(Unit) { if (vm.coins.value.isEmpty()) vm.loadCoins() }
    if (sym == null) CoinPicker(vm) else CoinView(vm, sym!!)
}

// ================================================================== coin list
@Composable
private fun CoinPicker(vm: AppVM) {
    val coins by vm.coins.collectAsState()
    val err by vm.coinsErr.collectAsState()
    var q by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        TopBar(vm, "Chart patterns")
        OutlinedTextField(q, { q = it.uppercase().trim() }, singleLine = true, colors = fieldColors(),
            placeholder = { Text("Search any coin, e.g. SOL, PEPE…") }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(if (q.isEmpty()) "Most traded" else "Results")
                    Box(Modifier.weight(1f))
                    T("Refresh", 12.sp, C.Blue, FontWeight.SemiBold, modifier = Modifier.clickable { vm.loadCoins() })
                }
                err?.let { T(it, 12.sp, C.Amber) }
                if (coins.isEmpty() && err == null) T("Loading coins…", 13.sp, C.Muted)
            }
            val list = if (q.isEmpty()) coins.take(80) else coins.filter { it.symbol.contains(q) }.take(80)
            for (cr in list) item(key = "c" + cr.symbol) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { vm.showChart(cr.symbol) }.padding(vertical = 9.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        T(cr.symbol.removeSuffix("USDT"), 15.sp, C.Txt, FontWeight.Bold)
                        T("Vol ${String.format(Locale.US, "%.1f", cr.volume / 1e6)}M", 11.sp, C.Dim)
                    }
                    T(px(cr.price), 14.sp, C.Txt, mono = true); HGap(10.dp)
                    Box(Modifier.clip(RoundedCornerShape(6.dp)).background(if (cr.changePct >= 0) C.GreenBg else C.RedBg).padding(horizontal = 8.dp, vertical = 3.dp)) {
                        T(pctS(cr.changePct), 12.sp, if (cr.changePct >= 0) C.Green else C.Red, FontWeight.Bold)
                    }
                }
            }
            item { Gap(24.dp) }
        }
    }
}

// ================================================================== coin view (chart only, no orders)
@Composable
private fun CoinView(vm: AppVM, sym: String) {
    val tf by vm.chartTf.collectAsState()
    val a by vm.analysis.collectAsState()
    val err by vm.analysisErr.collectAsState()
    val loading by vm.analysisLoading.collectAsState()
    val signal by vm.chartSignal.collectAsState()
    val live by vm.livePx.collectAsState()
    val pos by vm.openPos.collectAsState()
    var sel by remember(sym, tf) { mutableStateOf<Int?>(null) }
    var bars by remember { mutableStateOf(120f) }
    var offset by remember(sym, tf) { mutableStateOf(0f) }
    DisposableEffect(sym) { vm.startAnalysis(); onDispose { vm.stopAnalysis() } }
    val an = a?.takeIf { it.symbol == sym && it.tf == tf }
    // lines on the chart: the setup you tapped, else the signal you came from
    val lv = sel?.let { an?.plans?.getOrNull(it) }?.let { ChartLevels(it.entry, it.sl, it.tp, it.side) }
        ?: signal?.let { ChartLevels(it.entry, it.sl, it.tp, it.side) }

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        item {
            Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                T("←", 22.sp, C.Txt, FontWeight.Bold, modifier = Modifier.clickable { vm.closeChart() }.padding(end = 12.dp))
                Column(Modifier.weight(1f)) {
                    T(sym.removeSuffix("USDT") + " / USDT", 18.sp, C.Txt, FontWeight.Bold)
                    T((live ?: an?.price)?.let { px(it) } ?: "…", 13.sp, C.Muted, mono = true)
                }
                if (loading) T("updating…", 11.sp, C.Dim)
            }
            signal?.let { s ->
                Card(border = C.side(s.side)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Pill(s.side, C.side(s.side), filled = true); HGap(6.dp)
                        T(s.title, 13.sp, C.Txt, FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 2)
                    }
                    T("Entry ${px(s.entry)} · SL ${px(s.sl)} · TP ${px(s.tp)}", 11.sp, C.Muted, mono = true)
                    for (w in s.why) T(w, 11.sp, when { w.startsWith("+") -> C.Green; w.startsWith("-") -> C.Red; else -> C.Muted })
                }
                Gap(6.dp)
            }
            pos?.let { p ->
                val now = live ?: an?.price
                val pnl = now?.let { p.pnl(it) }
                Card(border = pnlColor(pnl)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Pill(p.side, C.side(p.side), filled = true); HGap(6.dp)
                        T(p.source, 12.sp, C.Muted, modifier = Modifier.weight(1f), maxLines = 1)
                        T(pnl?.let { "${sgn2(it)} USDT" } ?: "-", 17.sp, pnlColor(pnl), FontWeight.Bold)
                    }
                    T("Entry ${px(p.entry)} · now ${px(now)} · qty ${px(p.qty)}", 11.sp, C.Muted, mono = true)
                }
                Gap(6.dp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                for (t in Advisor.TFS) Pill(t, if (t == tf) C.Blue else C.Muted, filled = t == tf) { vm.setTf(t) }
                Box(Modifier.weight(1f))
                Pill("−", C.Muted) { bars = (bars * 1.4f).coerceAtMost(600f) }
                Pill("+", C.Muted) { bars = (bars / 1.4f).coerceAtLeast(20f) }
                if (offset > 0.5f) Pill("Now ▸", C.Blue) { offset = 0f }
            }
            Gap(8.dp)
            if (an == null) {
                Box(Modifier.fillMaxWidth().height(340.dp).clip(RoundedCornerShape(12.dp)).background(C.Panel), contentAlignment = Alignment.Center) {
                    T(err ?: "Loading $tf chart…", 13.sp, if (err != null) C.Amber else C.Muted)
                }
            } else {
                val maxOff = (an.closed.size - 20).coerceAtLeast(0).toFloat()
                PatternChart(an, bars, offset, lv, pos, live,
                    onZoom = { z -> bars = (bars / z).coerceIn(20f, 600f) },
                    onPan = { dBars -> offset = (offset + dBars).coerceIn(0f, maxOff) },
                    onReset = { offset = 0f; bars = 120f })
                Gap(4.dp)
                Legend()
                T("Pinch to zoom · drag sideways to scroll back · double-tap to reset", 10.sp, C.Dim)
            }
        }
        if (an != null) {
            item {
                SectionTitle("Analysis")
                Card {
                    for ((i, line) in an.summary.withIndex()) {
                        val last = i == an.summary.size - 1
                        T(line, if (last) 14.sp else 13.sp, if (last) C.Txt else C.Muted, if (last) FontWeight.Bold else FontWeight.Normal)
                        Gap(3.dp)
                    }
                    T("Rule-based read of the chart, not a promise. Backtests found no reliable edge in chart patterns alone.", 10.sp, C.Dim)
                }
            }
            for ((kind, title, empty) in listOf(
                Triple(Advisor.PATTERN, "Chart pattern signals", "No chart pattern near a breakout on $tf right now."),
                Triple(Advisor.SETUP, "Trade setups", "No trade setup on $tf right now."))) {
                item(key = "h$kind") {
                    SectionTitle(title)
                    if (an.plans.none { it.kind == kind }) T(empty, 13.sp, C.Muted, modifier = Modifier.padding(bottom = 4.dp))
                }
                for ((i, p) in an.plans.withIndex()) if (p.kind == kind) item(key = "p$i${p.setup}${p.side}") {
                    SuggestionCard(p, i == sel, onSelect = { sel = if (sel == i) null else i })
                    Gap(6.dp)
                }
            }
        }
        item { Gap(32.dp) }
    }
}

@Composable
private fun Legend() {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((c, l) in listOf(LivePx to "price", C.Red to "resistance", C.Green to "support", C.Amber to "neck",
            Color(0xFF3B82F6) to "EMA20", Color(0xFFA78BFA) to "EMA50")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.height(3.dp).padding(horizontal = 6.dp).background(c)); T(l, 10.sp, C.Muted)
            }
        }
    }
}

@Composable
private fun SuggestionCard(p: Advisor.Plan, selected: Boolean, onSelect: () -> Unit) {
    val gc = when (p.grade) { "Strong" -> C.Green; "Good" -> C.Blue; "Weak" -> C.Amber; else -> C.Red }
    Card(border = if (selected) C.Blue else C.Border, onClick = onSelect) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill(p.side, C.side(p.side), filled = true); HGap(6.dp)
            Pill(p.type, C.Muted); HGap(6.dp)
            T(p.setup, 13.sp, C.Txt, FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 2)
            Pill("${p.grade} ${if (p.score >= 0) "+" else ""}${p.score}", gc)
        }
        Gap(4.dp)
        Row {
            KVmini("Entry", px(p.entry), C.Txt); KVmini("Stop", px(p.sl), C.Red); KVmini("Target", px(p.tp), C.Green)
            KVmini("R:R", String.format(Locale.US, "%.2f", p.rr), if (p.rr >= 2) C.Green else if (p.rr < 1.2) C.Red else C.Txt)
        }
        if (selected) {
            Gap(4.dp)
            for (w in p.why) T(w, 11.sp, when { w.startsWith("+") -> C.Green; w.startsWith("-") -> C.Red; else -> C.Muted })
        }
        Gap(6.dp)
        if (p.type == Advisor.WAIT) T("Watch only: the course enters after a candle CLOSES through the line.", 11.sp, C.Amber)
        else T(if (selected) "Shown on the chart" else "Tap to show it on the chart", 11.sp, C.Blue)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.KVmini(k: String, v: String, c: Color) {
    Column(Modifier.weight(1f)) { T(k, 10.sp, C.Dim); T(v, 12.sp, c, FontWeight.SemiBold, mono = true, maxLines = 1) }
}

class ChartLevels(val entry: Double?, val sl: Double?, val tp: Double?, val side: String)

// ================================================================== chart
private val Ema20 = Color(0xFF3B82F6)
private val Ema50 = Color(0xFFA78BFA)
private val LivePx = Color(0xFF22D3EE)      // cyan: never confused with the blue EMA20

@Composable
private fun PatternChart(a: Advisor.Analysis, bars: Float, offset: Float, lv: ChartLevels?, pos: AppVM.PosLine?, livePx: Double?,
                         onZoom: (Float) -> Unit, onPan: (Float) -> Unit, onReset: () -> Unit) {
    val visible by rememberUpdatedState(bars)
    val zoomCb by rememberUpdatedState(onZoom)
    val panCb by rememberUpdatedState(onPan)
    val resetCb by rememberUpdatedState(onReset)
    Canvas(Modifier.fillMaxWidth().height(360.dp).clip(RoundedCornerShape(12.dp)).background(C.Panel)
        .pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                if (zoom != 1f) zoomCb(zoom)
                if (pan.x != 0f) {
                    val stepPx = size.width * 0.85f / visible.coerceAtLeast(20f)
                    panCb(pan.x / stepPx)                       // drag right = look further back
                }
            }
        }
        .pointerInput(Unit) { detectTapGestures(onDoubleTap = { resetCb() }) }) {
        drawPatternChart(a, bars.toInt(), offset.toInt(), lv, pos, livePx)
    }
}

private fun DrawScope.drawPatternChart(a: Advisor.Analysis, barsWanted: Int, offset: Int, lv: ChartLevels?, pos: AppVM.PosLine?, livePx: Double?) {
    val cl = a.closed
    val n = cl.size
    if (n < 5) return
    val off = offset.coerceIn(0, max(0, n - 20))
    val end = n - off                                    // exclusive: last visible closed candle = end - 1
    val show = min(barsWanted.coerceAtLeast(20), end)
    val start = end - show
    val isNow = off == 0
    val hasForm = isNow && a.forming != null && a.forming.size > 0
    val fut = if (isNow) max(6, show / 10) else 0
    val slots = show + (if (hasForm) 1 else 0) + fut
    val axisW = 64.dp.toPx()
    val padT = 8.dp.toPx(); val padB = 18.dp.toPx()
    val W = size.width - axisW
    val H = size.height - padT - padB
    val step = W / slots
    fun x(i: Double) = ((i - start) + 0.5) * step
    fun x(i: Int) = x(i.toDouble())
    val endIdx = n + fut

    // forming candle with the live price
    var fO = 0.0; var fH = 0.0; var fL = 0.0; var fC = 0.0
    if (hasForm) {
        val f = a.forming!!
        fO = f.open[0]; fH = f.high[0]; fL = f.low[0]; fC = f.close[0]
        livePx?.let { fC = it; fH = max(fH, it); fL = min(fL, it) }
    }
    val last = if (hasForm) fC else cl.close[end - 1]

    // price range: visible candles + visible pattern lines + order / position levels
    var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
    for (i in start until end) { lo = min(lo, cl.low[i]); hi = max(hi, cl.high[i]) }
    if (hasForm) { lo = min(lo, fL); hi = max(hi, fH) }
    val span0 = hi - lo
    fun incl(v: Double?) { if (v != null && v.isFinite() && v > lo - span0 && v < hi + span0) { lo = min(lo, v); hi = max(hi, v) } }
    if (isNow) for (p in a.scan.active) { p.up?.let { incl(it.at(n)) }; p.dn?.let { incl(it.at(n)) } }
    if (isNow) { lv?.let { incl(it.entry); incl(it.sl); incl(it.tp) }; pos?.let { incl(it.entry); incl(it.sl); incl(it.tp) } }
    (a.supports.take(2) + a.resistances.take(2)).forEach { incl(it) }
    val pad = (hi - lo) * 0.06 + 1e-12
    lo -= pad; hi += pad
    fun y(v: Double) = (padT + (1 - (v - lo) / (hi - lo)) * H).toFloat()

    val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = 10.sp.toPx(); color = C.Muted.toArgb() }
    fun text(s: String, xx: Float, yy: Float, col: Color, bold: Boolean = false) {
        paint.color = col.toArgb(); paint.isFakeBoldText = bold
        drawIntoCanvas { it.nativeCanvas.drawText(s, xx, yy, paint) }
    }
    val tags = ArrayList<Triple<Double, String, Color>>()

    // grid + axis labels
    for (k in 0..4) {
        val v = lo + (hi - lo) * k / 4
        drawLine(C.Border.copy(alpha = 0.5f), Offset(0f, y(v)), Offset(W, y(v)), 1f)
        text(px(v), W + 4.dp.toPx(), y(v) + 3.dp.toPx(), C.Dim)
    }
    if (isNow) {
        val futX = (x(n + (if (hasForm) 1 else 0)) - step / 2).toFloat()
        drawRect(C.Panel2.copy(alpha = 0.6f), Offset(futX, padT), Size(W - futX, H))
    }

    clipRect(0f, 0f, W, size.height) {
        // pattern zones (behind candles)
        for (p in a.scan.active) {
            val up = p.up; val dn = p.dn
            if (up != null && dn != null && !p.neck) {
                val s0 = p.start.toDouble()
                val e0 = min(p.expires.toDouble(), endIdx.toDouble())
                val path = Path().apply {
                    moveTo(x(s0).toFloat(), y(up.at(s0))); lineTo(x(e0).toFloat(), y(up.at(e0)))
                    lineTo(x(e0).toFloat(), y(dn.at(e0))); lineTo(x(s0).toFloat(), y(dn.at(s0))); close()
                }
                val zc = when (p.bias) { 1 -> C.Green; -1 -> C.Red; else -> C.Blue }
                drawPath(path, zc.copy(alpha = 0.10f))
            }
        }
        // horizontal support (green) / resistance (red) zones: band = level ± 0.25 ATR
        val atrNow = a.atr
        for ((levels, col, tag) in listOf(Triple(a.supports, C.Green, "S"), Triple(a.resistances, C.Red, "R"))) {
            levels.forEachIndexed { k, v ->
                if (v < lo || v > hi) return@forEachIndexed
                val strong = k == 0                                   // nearest level to the price
                val b = 0.25 * atrNow
                drawRect(col.copy(alpha = if (strong) 0.16f else 0.09f), Offset(0f, y(v + b)), Size(W, max(2f, y(v - b) - y(v + b))))
                drawLine(col.copy(alpha = if (strong) 0.95f else 0.6f), Offset(0f, y(v)), Offset(W, y(v)), (if (strong) 2f else 1.2f).dp.toPx())
                paint.textSize = 10.sp.toPx()
                val lab = "$tag${k + 1} ${px(v)}"
                paint.isFakeBoldText = true
                val tw = paint.measureText(lab)
                drawRect(C.Bg.copy(alpha = 0.75f), Offset(3.dp.toPx(), y(v) - 12.dp.toPx()), Size(tw + 6.dp.toPx(), 13.dp.toPx()))
                text(lab, 6.dp.toPx(), y(v) - 2.dp.toPx(), col, bold = true)
            }
        }
        // EMAs
        for ((arr, col) in listOf(a.ema20 to Ema20, a.ema50 to Ema50)) {
            val path = Path()
            for (i in start until end) { val px0 = x(i).toFloat(); val py = y(arr[i]); if (i == start) path.moveTo(px0, py) else path.lineTo(px0, py) }
            drawPath(path, col.copy(alpha = 0.7f), style = Stroke(1.2f.dp.toPx()))
        }
        // candles
        val bw = max(1.5f, (step * 0.62f).toFloat())
        fun candle(xc: Float, o: Double, h: Double, l: Double, c: Double, alpha: Float) {
            val col = (if (c >= o) C.Green else C.Red).copy(alpha = alpha)
            drawLine(col, Offset(xc, y(h)), Offset(xc, y(l)), 1.2f)
            val top = y(max(o, c)); val bot = y(min(o, c))
            drawRect(col, Offset(xc - bw / 2, top), Size(bw, max(1.5f, bot - top)))
        }
        for (i in start until end) candle(x(i).toFloat(), cl.open[i], cl.high[i], cl.low[i], cl.close[i], 1f)
        if (hasForm) candle(x(n).toFloat(), fO, fH, fL, fC, 0.6f)

        // pattern lines, touch points, labels
        val dash = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))
        for (p in a.scan.active) {
            val lines = listOfNotNull(p.up?.let { it to (if (p.neck) C.Amber else C.Red) }, p.dn?.let { it to (if (p.neck) C.Amber else C.Green) })
            for ((ln, col) in lines) {
                val s0 = (if (p.neck) ln.i0 else p.start).toDouble()
                val nowI = n.toDouble()
                val e0 = min(p.expires.toDouble(), endIdx.toDouble())
                drawLine(col, Offset(x(s0).toFloat(), y(ln.at(s0))), Offset(x(nowI).toFloat(), y(ln.at(nowI))), 2.6f.dp.toPx())
                if (e0 > nowI) drawLine(col, Offset(x(nowI).toFloat(), y(ln.at(nowI))), Offset(x(e0).toFloat(), y(ln.at(e0))), 2f.dp.toPx(), pathEffect = dash)
                if (isNow) tags += Triple(ln.at(n), (if (p.neck) "NECK " else if (col == C.Red) "BRK↑ " else "BRK↓ ") + px(ln.at(n)), col)
            }
            if (p.neck) {
                val path = Path()
                p.points.forEachIndexed { k, pt -> if (k == 0) path.moveTo(x(pt.i).toFloat(), y(pt.price)) else path.lineTo(x(pt.i).toFloat(), y(pt.price)) }
                drawPath(path, C.Txt.copy(alpha = 0.55f), style = Stroke(1.4f.dp.toPx()))
            }
            for (pt in p.points) {
                drawCircle(C.Panel, 4.5f.dp.toPx(), Offset(x(pt.i).toFloat(), y(pt.price)))
                drawCircle(C.Txt, 4.5f.dp.toPx(), Offset(x(pt.i).toFloat(), y(pt.price)), style = Stroke(2f.dp.toPx()))
                if (pt.label.isNotEmpty()) text(pt.label, x(pt.i).toFloat() - 10.dp.toPx(), y(pt.price) - 8.dp.toPx(), C.Txt, bold = true)
            }
            val topV = listOfNotNull(p.up?.at(p.start), p.points.maxOfOrNull { it.price }).maxOrNull() ?: continue
            val nameX = max(x(p.start).toFloat(), 4.dp.toPx())
            val nameY = (y(topV) - 10.dp.toPx()).coerceAtLeast(padT + 10.dp.toPx())
            val nc = when (p.bias) { 1 -> C.Green; -1 -> C.Red; else -> C.Blue }
            val label = "${p.name} · ${p.touches} touches"
            paint.textSize = 10.sp.toPx(); paint.isFakeBoldText = true
            val tw = paint.measureText(label)
            drawRect(nc, Offset(nameX - 3.dp.toPx(), nameY - 11.dp.toPx()), Size(tw + 6.dp.toPx(), 15.dp.toPx()))
            text(label, nameX, nameY, Color.White, bold = true)
            if (isNow) {   // measured-move targets in the future area
                val tx = x(n + fut * 0.6).toFloat()
                val dot = PathEffect.dashPathEffect(floatArrayOf(4f, 6f))
                p.up?.let { u -> if (p.bias >= 0) { val tv = u.at(n) + p.height; if (tv < hi) {
                    drawLine(C.Green, Offset(tx, y(u.at(n))), Offset(tx, y(tv)), 1.5f, pathEffect = dot)
                    drawLine(C.Green, Offset(tx - 10f, y(tv)), Offset(tx + 10f, y(tv)), 3f); text("target", tx - 16.dp.toPx(), y(tv) - 4.dp.toPx(), C.Green) } } }
                p.dn?.let { d -> if (p.bias <= 0) { val tv = d.at(n) - p.height; if (tv > lo) {
                    drawLine(C.Red, Offset(tx, y(d.at(n))), Offset(tx, y(tv)), 1.5f, pathEffect = dot)
                    drawLine(C.Red, Offset(tx - 10f, y(tv)), Offset(tx + 10f, y(tv)), 3f); text("target", tx - 16.dp.toPx(), y(tv) + 12.dp.toPx(), C.Red) } } }
            }
        }
        // breakout arrows
        for (b in a.scan.breakouts.filter { it.i in start until end }.takeLast(6)) {
            val xc = x(b.i).toFloat()
            val col = if (b.side == 1) C.Green else C.Red
            val yy = if (b.side == 1) y(cl.low[b.i]) + 12.dp.toPx() else y(cl.high[b.i]) - 12.dp.toPx()
            val s = 6.dp.toPx()
            val path = Path().apply {
                if (b.side == 1) { moveTo(xc, yy - s); lineTo(xc - s, yy + s * 0.8f); lineTo(xc + s, yy + s * 0.8f) }
                else { moveTo(xc, yy + s); lineTo(xc - s, yy - s * 0.8f); lineTo(xc + s, yy - s * 0.8f) }
                close()
            }
            drawPath(path, col)
        }
        // open position (solid) and order ticket (dashed)
        pos?.let { p ->
            val xs = p.opened?.let { t -> val i = cl.openTime.indexOfFirst { it >= t }; if (i >= 0) x(i).toFloat() else x(n).toFloat() } ?: 0f
            val pnlCol = if (p.pnl(last) >= 0) C.Green else C.Red
            if (p.tp != null) drawRect(C.Green.copy(alpha = 0.16f), Offset(xs, min(y(p.tp), y(p.entry))), Size(W - xs, abs(y(p.tp) - y(p.entry))))
            if (p.sl != null) drawRect(C.Red.copy(alpha = 0.16f), Offset(xs, min(y(p.sl), y(p.entry))), Size(W - xs, abs(y(p.sl) - y(p.entry))))
            drawLine(C.Amber, Offset(xs, y(p.entry)), Offset(W, y(p.entry)), 2f.dp.toPx())
            p.sl?.let { drawLine(C.Red, Offset(0f, y(it)), Offset(W, y(it)), 2.4f.dp.toPx()) }
            p.tp?.let { drawLine(C.Green, Offset(0f, y(it)), Offset(W, y(it)), 2.4f.dp.toPx()) }
            tags += Triple(p.entry, "POS " + px(p.entry), C.Amber)
            p.sl?.let { tags += Triple(it, "SL " + px(it), C.Red) }
            p.tp?.let { tags += Triple(it, "TP " + px(it), C.Green) }
            text("${p.side} ${String.format(Locale.US, "%+.2f", p.pnl(last))} USDT", xs + 4.dp.toPx(), y(p.entry) - 5.dp.toPx(), pnlCol, bold = true)
        }
        if (lv != null && pos == null) {
            // planned trade: shaded reward (green) / risk (red) boxes from the current candle, thick TP / SL lines
            val xs = (x(n) - step / 2).toFloat()
            val e = lv.entry ?: last
            fun pctTxt(v: Double) = String.format(Locale.US, "%+.2f%%", (v / last - 1) * 100)
            lv.tp?.let { drawRect(C.Green.copy(alpha = 0.16f), Offset(xs, min(y(it), y(e))), Size(W - xs, abs(y(it) - y(e)))) }
            lv.sl?.let { drawRect(C.Red.copy(alpha = 0.16f), Offset(xs, min(y(it), y(e))), Size(W - xs, abs(y(it) - y(e)))) }
            val dd = PathEffect.dashPathEffect(floatArrayOf(12f, 6f))
            lv.entry?.let { drawLine(C.Txt, Offset(0f, y(it)), Offset(W, y(it)), 1.6f.dp.toPx(), pathEffect = dd); tags += Triple(it, "ENTRY " + px(it), C.Txt) }
            lv.sl?.let {
                drawLine(C.Red, Offset(0f, y(it)), Offset(W, y(it)), 2.4f.dp.toPx())
                text("SL ${px(it)}  ${pctTxt(it)}", xs + 4.dp.toPx(), y(it) + (if (it < e) 13 else -5).dp.toPx(), C.Red, bold = true)
                tags += Triple(it, "SL " + px(it), C.Red)
            }
            lv.tp?.let {
                drawLine(C.Green, Offset(0f, y(it)), Offset(W, y(it)), 2.4f.dp.toPx())
                text("TP ${px(it)}  ${pctTxt(it)}", xs + 4.dp.toPx(), y(it) + (if (it < e) 13 else -5).dp.toPx(), C.Green, bold = true)
                tags += Triple(it, "TP " + px(it), C.Green)
            }
        }
        // current price: solid blue line across the chart
        drawLine(LivePx, Offset(0f, y(last)), Offset(W, y(last)), 1.6f.dp.toPx())
    }

    // right-axis tags: the current price sits exactly on its line, the others are pushed away from it and from each other
    val th = 16.dp.toPx()
    val py = y(last)
    val others = tags.map { Triple(y(it.first), it.second, it.third) }.filter { it.first in padT..(padT + H) }
    val above = others.filter { it.first <= py }.sortedByDescending { it.first }.toMutableList()
    val below = others.filter { it.first > py }.sortedBy { it.first }.toMutableList()
    var lim = py - th - 1
    for (k in above.indices) { if (above[k].first > lim) above[k] = Triple(lim, above[k].second, above[k].third); lim = above[k].first - th - 1 }
    lim = py + th + 1
    for (k in below.indices) { if (below[k].first < lim) below[k] = Triple(lim, below[k].second, below[k].third); lim = below[k].first + th + 1 }
    paint.textSize = 10.sp.toPx()
    for ((yy, label, col) in above + below) {
        drawRect(col, Offset(W + 2f, yy - th / 2), Size(axisW - 4f, th))
        text(label, W + 5.dp.toPx(), yy + 3.5f.dp.toPx(), C.Bg, bold = true)
    }
    val ph = 20.dp.toPx()
    drawRect(LivePx, Offset(W, py - ph / 2), Size(axisW, ph))
    paint.textSize = 11.sp.toPx()
    text(px(last), W + 4.dp.toPx(), py + 4.dp.toPx(), C.Bg, bold = true)
    // time labels
    val tfMs = Advisor.TF_MS[a.tf] ?: 900_000L
    for (k in 0..3) {
        val i = start + (show - 1) * k / 3
        val t = cl.openTime[i]
        text(if (tfMs >= 3_600_000L) dayHhmm(t) else hhmm(t), x(i).toFloat() - 14.dp.toPx(), size.height - 4.dp.toPx(), C.Dim)
    }
    if (!isNow) text("◂ ${off} candles back · double-tap for now", 6.dp.toPx(), padT + 12.dp.toPx(), C.Amber, bold = true)
}

