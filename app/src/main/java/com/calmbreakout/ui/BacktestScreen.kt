package com.calmbreakout.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calmbreakout.QProfile
import com.calmbreakout.QResult
import com.calmbreakout.QStats
import com.calmbreakout.TIMEFRAMES
import com.calmbreakout.TokenAnalysis
import com.calmbreakout.TradingApp
import com.calmbreakout.analysisCsv
import com.calmbreakout.describeQ
import com.calmbreakout.resultsCsv
import com.calmbreakout.tfMinutes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BacktestScreen(pad: PaddingValues) {
    val e = TradingApp.engine
    val bt = e.backtester
    val ui by bt.ui.collectAsState()
    val s by e.store.flow.collectAsState()

    var tf by remember { mutableStateOf(if (s.timeframe == "15m") "1h" else s.timeframe) }
    var depth by remember { mutableIntStateOf(5000) }
    var nSym by remember { mutableIntStateOf(80) }
    var preset by remember { mutableIntStateOf(1) }
    var token by remember { mutableStateOf("INIT") }
    var msg by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    var tradesPreset by remember { mutableIntStateOf(0) }
    val stamp = { SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) }

    fun writeTo(uri: android.net.Uri?, text: String?) {
        if (uri == null) return
        if (text == null) {
            msg = "Export impossible : données absentes (relancez le calcul)"
            return
        }
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { os ->
                os.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                os.write(text.toByteArray(Charsets.UTF_8))
            }
        }.isSuccess
        msg = if (ok) "Fichier enregistré" else "Échec de l'enregistrement du fichier"
    }

    val expCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        writeTo(uri, bt.ui.value.result?.let { resultsCsv(it) })
    }
    val expTrades = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        writeTo(uri, bt.tradesCsv(tradesPreset))
    }
    val expAnalysis = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        writeTo(uri, bt.ui.value.analysis?.let { analysisCsv(it) })
    }

    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(pad),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ScreenTitle("Backtest", "Stratégie Qualité : peu de trades, grosses envolées") }

        item {
            AppCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Cherche le modèle INIT et ALGO : une longue phase plate (boîte de calme), puis une bougie verte puissante qui sort de la boîte " +
                            "avec un gros volume. Stop sous la bougie, puis on laisse courir en ne rendant qu'une part du gain. " +
                            "Trois réglages fixes sont comparés (Strict, Équilibré, Souple) : aucune optimisation, donc pas de réglage choisi par chance.",
                        color = Pal.Muted, fontSize = 12.sp
                    )
                    Choice("Intervalle", TIMEFRAMES, tf, { it }) { tf = it }
                    Choice("Profondeur d'historique", listOf(2000, 5000, 10000), depth, { "$it bougies" }) { depth = it }
                    Choice("Nombre de jetons (les plus échangés)", listOf(40, 80, 150), nSym, { "$it jetons" }) { nSym = it }
                    Spacer(Modifier.height(2.dp))
                    Button(
                        onClick = { bt.start(tf, depth, nSym) },
                        enabled = !ui.running,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Pal.Mint, contentColor = Color(0xFF00281D)),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Lancer le backtest en $tf", fontWeight = FontWeight.Bold) }
                }
            }
        }

        item {
            AppCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Vérifier sur un jeton", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Rejoue un réglage sur un seul jeton et explique, pour chaque grosse hausse, pourquoi elle est prise ou ratée. " +
                            "Essayez INIT et ALGO en 1h avec assez de profondeur pour couvrir le 3 et le 13 décembre.",
                        color = Pal.Muted, fontSize = 13.sp
                    )
                    Choice("Réglage", QProfile.PRESETS.indices.toList(), preset, { QProfile.PRESETS[it].name }) { preset = it }
                    OutlinedTextField(
                        value = token, onValueChange = { token = it.uppercase() },
                        label = { Text("Jeton (ex. INIT, ALGO)") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = { bt.analyze(token, tf, depth, preset) },
                        enabled = !ui.running && token.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Analyser $token en $tf") }
                }
            }
        }

        if (ui.running || ui.message.isNotEmpty()) {
            item {
                AppCard {
                    Text(ui.message, fontSize = 14.sp)
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { ui.progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = Pal.Mint, trackColor = Pal.Line
                    )
                    if (ui.running) {
                        TextButton(onClick = { bt.cancel() }) { Text("Annuler", color = Pal.Red) }
                    }
                }
            }
        }
        ui.error?.let { err -> item { Text(err, color = Pal.Red, fontSize = 14.sp) } }
        ui.analysis?.let { an -> item(key = "analysis") { AnalysisCard(an) } }
        msg?.let { m -> item { Text(m, color = Pal.Mint, fontSize = 13.sp) } }

        ui.result?.let { run ->
            item(key = "run") {
                AppCard {
                    Text("${run.tf} · ${run.symbols} jetons", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text("${run.barsPerSymbol} bougies par jeton (≈ ${fmtNum(run.days, 0)} jours)", color = Pal.Muted, fontSize = 12.sp)
                }
            }
            run.results.forEachIndexed { idx, r ->
                item(key = "res-$idx") {
                    ResultCard(r, run.tf) {
                        tradesPreset = idx
                        expTrades.launch("backtest_trades_${r.profile.name}_${run.tf}_${stamp()}.csv")
                    }
                }
            }
        }

        if (ui.result != null || ui.analysis != null) {
            item {
                AppCard {
                    Text("Exporter pour analyse", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Fichiers à ouvrir dans un tableur ou à renvoyer pour analyse. Dates en UTC.", color = Pal.Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { expCsv.launch("backtest_resultats_${stamp()}.csv") },
                        enabled = ui.result != null, modifier = Modifier.fillMaxWidth()
                    ) { Text("Résultats (CSV)") }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { expAnalysis.launch("analyse_jeton_${stamp()}.csv") },
                        enabled = ui.analysis != null, modifier = Modifier.fillMaxWidth()
                    ) { Text("Analyse du jeton (CSV)") }
                    Spacer(Modifier.height(6.dp))
                    Text("Les trades d'un réglage s'exportent depuis sa carte.", color = Pal.Muted, fontSize = 12.sp)
                }
            }
        }

        item {
            Text(
                "Résultats en R : 1 R = le risque pris sur le trade (distance entre l'entrée et le stop). " +
                    "Frais de 0,10 % et glissement de 0,05 % par côté inclus ; entrée à l'ouverture de la bougie suivant le signal. " +
                    "« Validé » = rentable aussi sur les 30 % de données les plus récentes. Avec peu de trades, un seul coup de chance suffit à tout changer : " +
                    "regardez « sans le meilleur trade ». Cette stratégie n'est pas encore branchée au scanner en direct.",
                color = Pal.Muted, fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun <T> Choice(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Text(title, color = Pal.Muted, fontSize = 13.sp)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            FilterChip(
                selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Pal.Mint.copy(alpha = 0.18f), selectedLabelColor = Pal.Mint
                )
            )
        }
    }
}

@Composable
private fun StatsBlock(label: String, st: QStats) {
    Text(label, fontSize = 12.sp, color = Pal.Muted)
    if (st.trades == 0) {
        Text("aucun trade", fontSize = 12.sp, color = Pal.Muted)
        return
    }
    Text(
        "${st.trades} trades · ${fmtNum(st.winRate, 0)} % gagnants · moy. ${fmtSigned(st.avgR, 2)} R · total ${fmtSigned(st.totalR, 1)} R · " +
            "FP ${fmtNum(st.profitFactor, 2)} · repli ${fmtNum(st.maxDdR, 1)} R",
        fontSize = 12.sp, color = pnlColor(st.avgR)
    )
    if (st.winRate > 0 && st.winRate < 100) {
        Text(
            "Gain moyen ${fmtSigned(st.avgWinR, 1)} R, perte moyenne −${fmtNum(st.avgLossR, 1)} R : 1 gagnant compense ${fmtNum(st.payoff, 1)} perdants · " +
                "le meilleur trade (${fmtSigned(st.bestR, 1)} R) en compense ${fmtNum(st.bestCovers, 1)} · sans lui : ${fmtSigned(st.totalWithoutBestR, 1)} R",
            fontSize = 12.sp, color = Pal.Muted
        )
    }
}

@Composable
private fun ResultCard(r: QResult, tf: String, onExportTrades: () -> Unit) {
    AppCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(r.profile.name, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Spacer(Modifier.padding(horizontal = 6.dp))
            Badge(if (r.validated) "Validé" else "Non validé", if (r.validated) Pal.Mint else Pal.Waking)
        }
        Text(describeQ(r.profile, tfMinutes(tf)), color = Pal.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        StatsBlock("Total (toute la période)", r.all)
        Spacer(Modifier.height(6.dp))
        StatsBlock("Période d'optimisation (70 % anciens)", r.inSample)
        Spacer(Modifier.height(6.dp))
        StatsBlock("Période de validation (30 % récents)", r.outSample)
        if (r.all.trades in 1..14) {
            Text("Moins de 15 trades : résultat peu fiable, une seule envolée peut tout expliquer.", color = Pal.Waking, fontSize = 12.sp)
        }
        TextButton(onClick = onExportTrades) { Text("Exporter les trades (CSV)", color = Pal.Calm) }
    }
}

@Composable
private fun AnalysisCard(a: TokenAnalysis) {
    AppCard {
        Text("${a.symbol.removeSuffix("USDT")} /USDT · ${a.tf} · ${a.preset}", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("${a.bars} bougies (≈ ${fmtNum(a.days, 0)} jours)", color = Pal.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        Text(a.paramsText, color = Pal.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        Text(a.summary, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        if (a.trades.isEmpty()) {
            if (a.hint.isNotEmpty()) Text(a.hint, color = Pal.Waking, fontSize = 13.sp)
        } else {
            Text(
                "Résultat cumulé : ${fmtSigned(a.totalR, 2)} R sur ${a.trades.size} trade(s)",
                color = pnlColor(a.totalR), fontWeight = FontWeight.SemiBold
            )
            a.trades.forEach { t ->
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${fmtDate(t.entryT)} → ${fmtDate(t.exitT)}", fontSize = 13.sp)
                    Text("${fmtSigned(t.rMult, 1)} R", color = pnlColor(t.rMult), fontWeight = FontWeight.Bold)
                }
                Text(
                    "${fmtPrice(t.entryP)} → ${fmtPrice(t.exitP)} (${fmtSigned(t.netPct, 1)} %) · risque ${fmtNum(t.riskPct, 1)} % · " +
                        "plus haut +${fmtNum(t.runUpPct, 1)} % · ${t.reason}",
                    color = Pal.Muted, fontSize = 12.sp
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("Grosses hausses repérées (≥ ${fmtNum(a.moveThresholdPct, 1)} % en 12 bougies)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        if (a.moves.isEmpty()) {
            Text("Aucune hausse de cette ampleur sur la période.", color = Pal.Muted, fontSize = 12.sp)
        } else {
            Text("${a.moves.count { it.taken }} prise(s) sur ${a.moves.size}", color = Pal.Muted, fontSize = 12.sp)
            a.moves.take(20).forEach { m ->
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Badge(if (m.taken) "Prise" else "Manquée", if (m.taken) Pal.Mint else Pal.Waking)
                    Spacer(Modifier.padding(horizontal = 6.dp))
                    Text("${fmtDate(m.t)} · +${fmtNum(m.runUpPct, 1)} %", fontSize = 13.sp)
                }
                Text(m.reason, color = Pal.Muted, fontSize = 12.sp)
            }
        }
    }
}
