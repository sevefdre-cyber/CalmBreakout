package com.calmbreakout.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calmbreakout.PositionView
import com.calmbreakout.TradingApp

@Composable
fun TradeScreen(pad: PaddingValues) {
    val e = TradingApp.engine
    val positions by e.positions.collectAsState()
    val balance by e.balance.collectAsState()
    val running by e.running.collectAsState()
    val s by e.store.flow.collectAsState()
    var toClose by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { e.refreshBalance() }

    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(pad),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { ScreenTitle("Trade", "Ordres exécutés sur Binance Demo Trading") }
        item {
            AppCard {
                Text("Solde disponible", color = Pal.Muted, fontSize = 13.sp)
                Text(
                    balance?.let { "${fmtNum(it, 2)} USDT" } ?: "—",
                    fontSize = 30.sp, fontWeight = FontWeight.Bold
                )
            }
        }
        item {
            AppCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Trading automatique", fontWeight = FontWeight.SemiBold)
                        Text(
                            if (s.autoTrade) "Les cassures déclenchent des ordres" else "Surveillance seule, aucun ordre",
                            color = Pal.Muted, fontSize = 13.sp
                        )
                    }
                    Switch(
                        checked = s.autoTrade, onCheckedChange = { v -> e.store.update { it.copy(autoTrade = v) } },
                        colors = SwitchDefaults.colors(checkedTrackColor = Pal.Mint, checkedThumbColor = Pal.Bg)
                    )
                }
            }
        }
        item {
            Text("Positions ouvertes (${positions.size})", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.padding(top = 6.dp))
            if (positions.isNotEmpty() && !running) {
                Text("Le scan est arrêté : ces positions ne sont pas surveillées.", color = Pal.Waking, fontSize = 13.sp)
            }
        }
        if (positions.isEmpty()) {
            item { EmptyState("Aucune position ouverte", "Une position s'ouvre quand l'écart EMA7/EMA25 sort d'une phase de calme.") }
        } else {
            items(positions, key = { it.pos.symbol }) { pv -> PositionCard(pv, Modifier.animateItem()) { toClose = pv.pos.symbol } }
        }
    }

    toClose?.let { sym ->
        AlertDialog(
            onDismissRequest = { toClose = null },
            title = { Text("Clôturer $sym ?") },
            text = { Text("La position sera vendue au marché sur Binance Demo.") },
            confirmButton = { TextButton(onClick = { e.manualClose(sym); toClose = null }) { Text("Clôturer", color = Pal.Red) } },
            dismissButton = { TextButton(onClick = { toClose = null }) { Text("Annuler") } },
            containerColor = Pal.CardHi
        )
    }
}

@Composable
private fun PositionCard(pv: PositionView, modifier: Modifier = Modifier, onClose: () -> Unit) {
    val color by animateColorAsState(pnlColor(pv.pnlPct), tween(300), label = "pnl")
    AppCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(pv.pos.symbol.removeSuffix("USDT") + " /USDT", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("Ouverte il y a ${fmtDuration(System.currentTimeMillis() - pv.pos.openedAt)}", color = Pal.Muted, fontSize = 12.sp)
            }
            Text(
                if (pv.price > 0) "${fmtSigned(pv.pnlPct, 2)} %" else "—",
                color = color, fontWeight = FontWeight.Bold, fontSize = 22.sp
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("Entrée", color = Pal.Muted, fontSize = 12.sp)
                Text(fmtPrice(pv.pos.entryPrice), fontSize = 14.sp)
            }
            Column {
                Text("Prix actuel", color = Pal.Muted, fontSize = 12.sp)
                Text(if (pv.price > 0) fmtPrice(pv.price) else "—", fontSize = 14.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("Écart EMA (pic ${fmtNum(pv.pos.peakGap, 3)} %)", color = Pal.Muted, fontSize = 12.sp)
                Text("${fmtSigned(pv.gapPct, 3)} %", fontSize = 14.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
            Text("Clôturer maintenant", color = Pal.Red)
        }
    }
}
