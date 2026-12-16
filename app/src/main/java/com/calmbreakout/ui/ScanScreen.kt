package com.calmbreakout.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.calmbreakout.Phase
import com.calmbreakout.ScannerService
import com.calmbreakout.Settings
import com.calmbreakout.SymbolView
import com.calmbreakout.TradingApp
import kotlin.math.abs

@Composable
fun ScanScreen(pad: PaddingValues) {
    val e = TradingApp.engine
    val ctx = LocalContext.current
    val running by e.running.collectAsState()
    val status by e.status.collectAsState()
    val conn by e.conn.collectAsState()
    val all by e.symbols.collectAsState()
    val battery by e.batteryIgnored.collectAsState()
    val s by e.store.flow.collectAsState()

    var filter by remember { mutableStateOf<Phase?>(null) }
    var query by remember { mutableStateOf("") }
    var batteryDismissed by remember { mutableStateOf(false) }

    val shown = remember(all, filter, query) {
        all.filter { (filter == null || it.phase == filter) && (query.isBlank() || it.symbol.contains(query.trim(), ignoreCase = true)) }
    }
    val counts = remember(all) { Phase.entries.associateWith { p -> all.count { it.phase == p } } }

    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(pad),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            HeroCard(
                running = running, status = status, wsUp = conn.first, wsTotal = conn.second,
                counts = counts,
                onToggle = {
                    if (running) {
                        ctx.startService(Intent(ctx, ScannerService::class.java).setAction(ScannerService.ACTION_STOP))
                    } else {
                        ContextCompat.startForegroundService(ctx, Intent(ctx, ScannerService::class.java))
                    }
                }
            )
        }
        if (!battery && !batteryDismissed) {
            item {
                AppCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Bolt, null, tint = Pal.Waking)
                        Spacer(Modifier.width(10.dp))
                        Text("Autonomie : autorisez l'app à tourner en arrière-plan pour ne manquer aucune cassure.", fontSize = 14.sp)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { batteryDismissed = true }) { Text("Plus tard", color = Pal.Muted) }
                        TextButton(onClick = {
                            val i = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                .setData(Uri.parse("package:${ctx.packageName}"))
                            ctx.startActivity(i)
                        }) { Text("Autoriser", color = Pal.Mint) }
                    }
                }
            }
        }
        item {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                placeholder = { Text("Rechercher un jeton (ex. SOL)") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)
            )
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PhaseChip("Tous ${all.size}", filter == null, Pal.Text) { filter = null }
                listOf(Phase.BREAKOUT, Phase.WAKING, Phase.CALM, Phase.NORMAL).forEach { p ->
                    PhaseChip("${p.label} ${counts[p] ?: 0}", filter == p, phaseColor(p)) { filter = if (filter == p) null else p }
                }
            }
        }
        if (shown.isEmpty()) {
            item {
                EmptyState(
                    if (running) "Aucun jeton dans ce filtre" else "Le scan est arrêté",
                    if (running) "Les jetons apparaissent dès que leurs moyennes sont calculées." else "Démarrez le scan pour surveiller les jetons spot USDT."
                )
            }
        } else {
            items(shown, key = { it.symbol }) { v -> SymbolRow(v, s, Modifier.animateItem()) }
        }
    }
}

@Composable
private fun PhaseChip(label: String, selected: Boolean, color: Color, onClick: () -> Unit) {
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = color.copy(alpha = 0.18f),
            selectedLabelColor = color,
            labelColor = Pal.Muted
        )
    )
}

@Composable
private fun HeroCard(
    running: Boolean, status: String, wsUp: Int, wsTotal: Int,
    counts: Map<Phase, Int>, onToggle: () -> Unit
) {
    val shape = RoundedCornerShape(26.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF1A2C55), Color(0xFF12304A), Pal.Card)))
            .border(1.dp, Pal.Line, shape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulseDot(running)
            Spacer(Modifier.width(10.dp))
            Text("Calm Breakout", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            if (running) Badge("WebSocket $wsUp/$wsTotal", if (wsUp == wsTotal && wsTotal > 0) Pal.Mint else Pal.Waking)
        }
        Text(status, color = Pal.Muted, fontSize = 14.sp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatPill("Cassure", counts[Phase.BREAKOUT] ?: 0, Pal.Mint, Modifier.weight(1f))
            StatPill("Réveil", counts[Phase.WAKING] ?: 0, Pal.Waking, Modifier.weight(1f))
            StatPill("Calme", counts[Phase.CALM] ?: 0, Pal.Calm, Modifier.weight(1f))
        }
        val container by animateColorAsState(if (running) Pal.Red else Pal.Mint, tween(300), label = "btn")
        Button(
            onClick = onToggle,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = container,
                contentColor = if (running) Color.White else Color(0xFF00281D)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Icon(if (running) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, null)
            Spacer(Modifier.width(8.dp))
            Text(if (running) "Arrêter le scan" else "Démarrer le scan", fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun SymbolRow(v: SymbolView, s: Settings, modifier: Modifier = Modifier) {
    val color by animateColorAsState(phaseColor(v.phase), tween(400), label = "phase")
    val frac by animateFloatAsState(
        (abs(v.gapPct) / s.entryGapPct.coerceAtLeast(1e-6)).toFloat().coerceIn(0f, 1f),
        tween(500), label = "gap"
    )
    AppCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(v.symbol.removeSuffix("USDT"), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text(" /USDT", fontSize = 12.sp, color = Pal.Muted)
                    if (!v.tradable) {
                        Spacer(Modifier.width(8.dp))
                        Badge("Surveillance seule", Pal.Muted)
                    }
                }
                Text(fmtPrice(v.price), color = Pal.Muted, fontSize = 13.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Badge(v.phase.label, color)
                Spacer(Modifier.height(4.dp))
                Text("${fmtSigned(v.gapPct, 3)} %", color = color, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(CircleShape)
                .background(Pal.Line)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(frac)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(color)
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Calme ${v.calmBars}/${s.calmBars} barres", color = Pal.Muted, fontSize = 12.sp)
            Text("Vol. 24 h ${fmtVol(v.volume24h)}", color = Pal.Muted, fontSize = 12.sp)
        }
    }
}
