package com.calmbreakout.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calmbreakout.Phase
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun fmtPrice(p: Double): String = when {
    p >= 1000 -> String.format(Locale.US, "%,.2f", p)
    p >= 1 -> String.format(Locale.US, "%.4f", p)
    p >= 0.01 -> String.format(Locale.US, "%.5f", p)
    else -> String.format(Locale.US, "%.8f", p)
}

fun fmtVol(v: Double): String = when {
    v >= 1e9 -> String.format(Locale.US, "%.1f Md", v / 1e9)
    v >= 1e6 -> String.format(Locale.US, "%.1f M", v / 1e6)
    v >= 1e3 -> String.format(Locale.US, "%.0f k", v / 1e3)
    else -> String.format(Locale.US, "%.0f", v)
}

fun fmtSigned(v: Double, d: Int = 2): String = String.format(Locale.US, "%+.${d}f", v)
fun fmtNum(v: Double, d: Int = 2): String = String.format(Locale.US, "%.${d}f", v)
fun fmtDate(ms: Long): String = SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE).format(Date(ms))
fun fmtTime(ms: Long): String = SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(Date(ms))
fun fmtDuration(ms: Long): String {
    val m = ms / 60_000
    return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
}

fun phaseColor(p: Phase): Color = when (p) {
    Phase.NORMAL -> Pal.Muted
    Phase.CALM -> Pal.Calm
    Phase.WAKING -> Pal.Waking
    Phase.BREAKOUT -> Pal.Mint
}

fun pnlColor(v: Double): Color = if (v >= 0) Pal.Mint else Pal.Red

@Composable
fun AppCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Pal.Card)
            .border(1.dp, Pal.Line.copy(alpha = 0.7f), shape)
            .padding(16.dp),
        content = content
    )
}

@Composable
fun Badge(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 10.dp, vertical = 3.dp)
    ) {
        Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun StatPill(label: String, value: Int, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(value.toString(), color = color, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Pal.Muted, fontSize = 12.sp)
    }
}

@Composable
fun PulseDot(active: Boolean) {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(
        initialValue = 0.35f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha"
    )
    Box(
        Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background((if (active) Pal.Mint else Pal.Muted).copy(alpha = if (active) a else 1f))
    )
}

@Composable
fun EmptyState(title: String, hint: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 40.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, textAlign = TextAlign.Center)
        Text(hint, color = Pal.Muted, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        if (subtitle != null) Text(subtitle, color = Pal.Muted, fontSize = 14.sp)
    }
}
