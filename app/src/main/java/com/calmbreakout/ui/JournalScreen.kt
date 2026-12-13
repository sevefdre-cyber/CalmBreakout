package com.calmbreakout.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calmbreakout.TradeRecord
import com.calmbreakout.TradingApp

@Composable
fun JournalScreen(pad: PaddingValues) {
    val e = TradingApp.engine
    val ctx = LocalContext.current
    val trades by e.journal.collectAsState()
    val logs by e.logs.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(e.csv().toByteArray()) } }
        }
    }

    val total = trades.sumOf { it.pnl }
    val wins = trades.count { it.pnl > 0 }
    val rate = if (trades.isEmpty()) 0.0 else wins * 100.0 / trades.size

    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(pad),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item { ScreenTitle("Journal", "Historique des trades et événements du scanner") }
        item {
            AppCard {
                Text("Résultat cumulé", color = Pal.Muted, fontSize = 13.sp)
                Text("${fmtSigned(total, 3)} USDT", color = pnlColor(total), fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column {
                        Text("Trades", color = Pal.Muted, fontSize = 12.sp)
                        Text("${trades.size}", fontWeight = FontWeight.SemiBold)
                    }
                    Column {
                        Text("Gagnants", color = Pal.Muted, fontSize = 12.sp)
                        Text("${fmtNum(rate, 0)} %", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { export.launch("journal_trades.csv") }, modifier = Modifier.weight(1f), enabled = trades.isNotEmpty()) {
                    Icon(Icons.Rounded.FileDownload, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Exporter en CSV")
                }
                OutlinedButton(onClick = { confirmClear = true }, enabled = trades.isNotEmpty()) {
                    Icon(Icons.Rounded.Delete, null, tint = Pal.Red)
                }
            }
        }
        item {
            TabRow(selectedTabIndex = tab, containerColor = Color.Transparent, contentColor = Pal.Mint) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Trades") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Événements") })
            }
        }
        if (tab == 0) {
            if (trades.isEmpty()) {
                item { EmptyState("Aucun trade pour l'instant", "Les positions clôturées apparaissent ici avec leur résultat.") }
            } else {
                items(trades, key = { "${it.closedAt}-${it.symbol}" }) { t -> TradeRow(t, Modifier.animateItem()) }
            }
        } else {
            if (logs.isEmpty()) {
                item { EmptyState("Aucun événement", "Le détail du scan et des ordres s'affichera ici.") }
            } else {
                items(logs, key = { "${it.ts}-${it.msg.hashCode()}" }) { l ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(fmtTime(l.ts), color = Pal.Muted, fontSize = 12.sp)
                        Text(l.msg, fontSize = 13.sp)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Vider le journal ?") },
            text = { Text("Tous les trades enregistrés seront supprimés. Pensez à exporter le CSV avant.") },
            confirmButton = { TextButton(onClick = { e.clearJournal(); confirmClear = false }) { Text("Vider", color = Pal.Red) } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annuler") } },
            containerColor = Pal.CardHi
        )
    }
}

@Composable
private fun TradeRow(t: TradeRecord, modifier: Modifier = Modifier) {
    AppCard(modifier) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.symbol.removeSuffix("USDT") + " /USDT", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(fmtDate(t.closedAt) + " · " + fmtDuration(t.closedAt - t.openedAt), color = Pal.Muted, fontSize = 12.sp)
            }
            Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                Text("${fmtSigned(t.pnl, 3)} USDT", color = pnlColor(t.pnl), fontWeight = FontWeight.Bold)
                Text("${fmtSigned(t.pnlPct, 2)} %", color = pnlColor(t.pnl), fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${fmtPrice(t.entryPrice)} → ${fmtPrice(t.exitPrice)}", color = Pal.Muted, fontSize = 12.sp)
            Text(t.reason, color = Pal.Muted, fontSize = 12.sp)
        }
    }
}
