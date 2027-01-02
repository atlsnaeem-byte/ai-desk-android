package pk.aidesk.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pk.aidesk.app.MainActivity
import pk.aidesk.app.core.Candles
import pk.aidesk.app.core.Sig
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Chart of one signal with its entry, three targets and stop. */
@Composable
fun ChartScreen(vm: AppVM, act: MainActivity, s: Sig) {
    val tf by vm.tf.collectAsState(); val k by vm.candles.collectAsState(); val err by vm.chartErr.collectAsState()
    var bars by remember(s.id, tf) { mutableFloatStateOf(100f) }
    var off by remember(s.id, tf) { mutableFloatStateOf(0f) }
    var ask by remember { mutableStateOf(false) }
    val last = k?.close?.lastOrNull()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
            T("←", 22.sp, C.Txt, FontWeight.Bold, modifier = Modifier.clickable { vm.closeChart() }.padding(end = 14.dp))
            T(s.sym.removeSuffix("USDT") + " / USDT", 18.sp, C.Txt, FontWeight.Bold); HGap(8.dp)
            Pill(s.sideTxt, C.side(s.sideTxt), filled = true); Box(Modifier.weight(1f)); T(px(last), 15.sp, LivePx, FontWeight.Bold, mono = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (t in listOf("1m", "5m", "15m", "1h")) Pill(t, if (t == tf) C.Blue else C.Muted, filled = t == tf) { vm.setTf(t) }
            Box(Modifier.weight(1f))
            Pill("−", C.Muted) { bars = (bars * 1.4f).coerceAtMost(500f) }; Pill("+", C.Muted) { bars = (bars / 1.4f).coerceAtLeast(20f) }
            if (off > 0.5f) Pill("Now", C.Blue) { off = 0f }
        }
        Gap(8.dp)
        val cd = k
        if (cd == null || cd.size < 5) Box(Modifier.fillMaxWidth().height(400.dp).clip(RoundedCornerShape(12.dp)).background(C.Panel), contentAlignment = Alignment.Center) {
            T(err ?: "Loading the $tf chart…", 13.sp, if (err != null) C.Amber else C.Muted)
        } else {
            val shown by rememberUpdatedState(bars); val lim by rememberUpdatedState((cd.size - 20).coerceAtLeast(0).toFloat())
            Canvas(Modifier.fillMaxWidth().height(400.dp).clip(RoundedCornerShape(12.dp)).background(C.Panel)
                .pointerInput(s.id, tf) { detectTransformGestures { _, pan, zoom, _ ->
                    if (zoom != 1f) bars = (bars / zoom).coerceIn(20f, 500f)
                    if (pan.x != 0f) off = (off + pan.x / (size.width * 0.85f / shown)).coerceIn(0f, lim)
                } }
                .pointerInput(s.id, tf) { detectTapGestures(onDoubleTap = { off = 0f; bars = 100f }) }) { draw(cd, bars.toInt(), off.toInt(), s, tf) }
            Gap(4.dp); T("Pinch to zoom, drag to scroll back, double-tap to reset", 10.sp, C.Dim)
            err?.let { T(it, 11.sp, C.Amber) }
        }
        Gap(8.dp)
        Card {
            KV(if (s.liveEntry != null || s.entry != null) "Entry" else "Signal price", px(s.base))
            for (i in 0 until s.plan.n) KV("TP${i + 1}, close ${Math.round(s.plan.share(i) * 100)}%" + (if (s.hit > i) "  ✓ hit" else ""), px(s.tp(i)), C.Green)
            KV("Stop", "${px(s.sl)}  (${String.format(Locale.US, "%.1f", s.stopBp / 100)}%)", C.Red)
            KV("Setup", s.plan.name)
            KV("Signal time", dayHhmm(s.ts + 60_000))
            KV("Move before the signal", String.format(Locale.US, "%+.1f%% / 15 min, %+.1f%% / 60 min", s.r15, s.r60))
            KV("Volume", String.format(Locale.US, "%.1fx normal", s.vs))
        }
        Gap(8.dp)
        Card(border = if (s.tradeOpen || s.pnl != null) pnlColor(if (s.tradeOpen) openPnl(s, last) else s.pnl) else C.Border) {
            if (s.mode.isEmpty()) T("Not traded: ${s.note}", 13.sp, C.Muted)
            else {
                KV("${s.mode.uppercase()} trade", "${f2(s.usdt)} USDT at ${s.lev}x")
                if (s.tradeOpen) KV("P&L now", openPnl(s, last)?.let { "${sgn2(it)} USDT" } ?: "-", pnlColor(openPnl(s, last)))
                else { KV("Result", "${sgn2(s.pnl ?: 0.0)} USDT", pnlColor(s.pnl)); KV("Closed", s.tradeEnd) }
            }
            KV("Signal result", s.r?.let { String.format(Locale.US, "%+.2fR", it) + (if (s.done) ", ${s.reason}" else " so far") } ?: "waiting for the first minute", pnlColor(s.r))
        }
        if (s.tradeOpen) { Gap(8.dp); Btn("Close now", C.Red, outline = true, height = 42.dp) { ask = true } }
        Gap(24.dp)
    }
    if (ask) AlertDialog(onDismissRequest = { ask = false }, containerColor = C.Panel, title = { Text("Close ${s.sym} ${s.sideTxt}?") },
        text = { Text("Closes the whole ${s.mode} trade at the market price now.") },
        confirmButton = { TextButton({ ask = false; if (s.mode == "live") act.confirmUser("Close LIVE ${s.sym}") { vm.close(s) } else vm.close(s) }) { Text("Close at market", color = C.Red) } },
        dismissButton = { TextButton({ ask = false }) { Text("Keep") } })
}

private val LivePx = Color(0xFF22D3EE)

private fun DrawScope.draw(k: Candles, want: Int, offset: Int, s: Sig, tf: String) {
    val n = k.size; val end = n - offset.coerceIn(0, max(0, n - 20)); val show = min(want.coerceAtLeast(20), end); val start = end - show
    val now = offset == 0; val slots = show + (if (now) max(4, show / 12) else 0)
    val axis = 66.dp.toPx(); val top = 8.dp.toPx(); val bot = 18.dp.toPx(); val w = size.width - axis; val h = size.height - top - bot; val step = w / slots
    fun x(i: Int) = (i - start + 0.5f) * step
    val lines = ArrayList<Triple<Double, String, Color>>()
    lines += Triple(s.base, "ENTRY", C.Amber); for (i in 0 until s.plan.n) lines += Triple(s.tp(i), "TP${i + 1}", C.Green); lines += Triple(s.sl, "SL", C.Red)
    var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
    for (i in start until end) { lo = min(lo, k.low[i]); hi = max(hi, k.high[i]) }
    for ((v, _, _) in lines) { lo = min(lo, v); hi = max(hi, v) }
    val pad = (hi - lo) * 0.05 + 1e-12; lo -= pad; hi += pad
    fun y(v: Double) = (top + (1 - (v - lo) / (hi - lo)) * h).toFloat()
    val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = 10.sp.toPx() }
    fun text(t: String, xx: Float, yy: Float, c: Color, bold: Boolean = false) { paint.color = c.toArgb(); paint.isFakeBoldText = bold; drawIntoCanvas { it.nativeCanvas.drawText(t, xx, yy, paint) } }
    for (i in 0..4) { val v = lo + (hi - lo) * i / 4; drawLine(C.Border.copy(alpha = 0.5f), Offset(0f, y(v)), Offset(w, y(v)), 1f) }
    val last = k.close[n - 1]
    clipRect(0f, 0f, w, size.height) {
        var si = -1                                                          // candle in which the signal came
        for (i in start until end) if (k.openTime[i] <= s.ts + 60_000) si = i
        val sx = if (si < 0) 0f else x(si)
        drawRect(C.Green.copy(alpha = 0.10f), Offset(sx, min(y(s.base), y(s.tp(s.plan.n - 1)))), Size(w - sx, kotlin.math.abs(y(s.base) - y(s.tp(s.plan.n - 1)))))
        drawRect(C.Red.copy(alpha = 0.10f), Offset(sx, min(y(s.base), y(s.sl))), Size(w - sx, kotlin.math.abs(y(s.base) - y(s.sl))))
        val bw = max(1.5f, step * 0.62f)
        for (i in start until end) {
            val c = if (k.close[i] >= k.open[i]) C.Green else C.Red
            drawLine(c, Offset(x(i), y(k.high[i])), Offset(x(i), y(k.low[i])), 1.2f)
            val a = y(max(k.open[i], k.close[i])); drawRect(c, Offset(x(i) - bw / 2, a), Size(bw, max(1.5f, y(min(k.open[i], k.close[i])) - a)))
        }
        if (si > start) { drawLine(C.Txt.copy(alpha = 0.5f), Offset(sx, top), Offset(sx, top + h), 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))); text("signal", sx + 4.dp.toPx(), top + 10.dp.toPx(), C.Muted) }
        for ((v, _, c) in lines) drawLine(c, Offset(0f, y(v)), Offset(w, y(v)), 1.6f.dp.toPx(), pathEffect = if (c == C.Amber) PathEffect.dashPathEffect(floatArrayOf(12f, 6f)) else null)
        drawLine(LivePx, Offset(0f, y(last)), Offset(w, y(last)), 1.2f.dp.toPx())
    }
    // labels on the right, pushed apart so they never overlap
    val th = 15.dp.toPx(); val tags = (lines.map { Triple(y(it.first), "${it.second} ${px(it.first)}", it.third) } + Triple(y(last), px(last), LivePx)).sortedBy { it.first }
    val ys = FloatArray(tags.size) { tags[it].first }
    for (i in 1 until ys.size) ys[i] = max(ys[i], ys[i - 1] + th + 1)
    for (i in ys.indices.reversed()) ys[i] = min(ys[i], top + h - (ys.size - 1 - i) * (th + 1))
    paint.textSize = 9.sp.toPx()
    for ((i, t) in tags.withIndex()) { drawRect(t.third, Offset(w + 2f, ys[i] - th / 2), Size(axis - 2f, th)); text(t.second, w + 4.dp.toPx(), ys[i] + 3.2f.dp.toPx(), C.Bg, true) }
    paint.textSize = 10.sp.toPx()
    for (i in 0..3) { val j = start + (show - 1) * i / 3; text(if (tf == "1h") dayHhmm(k.openTime[j]) else hhmm(k.openTime[j]), x(j).coerceAtMost(w - 34.dp.toPx()), size.height - 4.dp.toPx(), C.Dim) }
}