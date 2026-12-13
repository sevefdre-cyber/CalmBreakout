package com.calmbreakout.ui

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calmbreakout.BtResult
import com.calmbreakout.BtTf
import com.calmbreakout.TokenAnalysis
import com.calmbreakout.Stats
import com.calmbreakout.TIMEFRAMES
import com.calmbreakout.UNIVERSE_MODES
import com.calmbreakout.TradingApp

@Composable
fun BacktestScreen(pad: PaddingValues) {
    val e = TradingApp.engine
    val bt = e.backtester
    val ui by bt.ui.collectAsState()
    val s by e.store.flow.collectAsState()

    var tf by remember { mutableStateOf(s.timeframe) }
    var depth by remember { mutableIntStateOf(2000) }
    var nSym by remember { mutableIntStateOf(40) }
    var mode by remember { mutableStateOf("Liquides") }
    var token by remember { mutableStateOf("ALGO") }
    var applied by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(pad),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ScreenTitle("Backtest", "Test sur l'historique et recherche des meilleurs seuils") }

        item {
            AppCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Choice("Intervalle", TIMEFRAMES, tf, { it }) { tf = it }
                    Choice("Profondeur d'historique", listOf(1000, 2000, 3000, 5000, 10000), depth, { "$it bougies" }) { depth = it }
                    Choice("Nombre de jetons testés", listOf(20, 40, 60), nSym, { "$it jetons" }) { nSym = it }
                    Choice("Sélection des jetons", UNIVERSE_MODES, mode, { it }) { mode = it }
                    Text(
                        "Liquides : les plus échangés. Mouvementés : plus forte amplitude sur 24 h, plus proches de vos exemples INIT et ALGO. Mixte : moitié-moitié.",
                        color = Pal.Muted, fontSize = 12.sp
                    )
                    Spacer(Modifier.height(2.dp))
                    Button(
                        onClick = { bt.start(listOf(tf), false, depth, nSym, mode) },
                        enabled = !ui.running,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Pal.Calm, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Tester les seuils actuels de $tf", fontWeight = FontWeight.Bold) }
                    Button(
                        onClick = { bt.start(listOf(tf), true, depth, nSym, mode) },
                        enabled = !ui.running,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Pal.Mint, contentColor = Color(0xFF00281D)),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Optimiser $tf", fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = { bt.start(TIMEFRAMES, true, depth, nSym, mode) },
                        enabled = !ui.running,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Optimiser les 3 intervalles") }
                }
            }
        }

        item {
            AppCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Analyser un jeton", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Rejoue la stratégie sur un seul jeton avec les seuils actuels de $tf, pour voir quels trades elle aurait pris. " +
                            "Avec 1 000 bougies en 1h, l'historique couvre environ 41 jours.",
                        color = Pal.Muted, fontSize = 13.sp
                    )
                    OutlinedTextField(
                        value = token, onValueChange = { token = it.uppercase() },
                        label = { Text("Jeton (ex. ALGO, INIT)") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = { bt.analyze(token, tf, depth) },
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
        applied?.let { msg -> item { Text(msg, color = Pal.Mint, fontSize = 13.sp) } }

        TIMEFRAMES.filter { ui.results.containsKey(it) }.forEach { k ->
            item(key = "res-$k") {
                val r = ui.results.getValue(k)
                ResultCard(r) { params ->
                    e.store.setProfile(k, params)
                    applied = "Seuils appliqués pour $k" + if (k != s.timeframe) " (actifs quand vous passerez à cet intervalle)" else ""
                }
            }
        }

        item {
            Text(
                "Le passé ne garantit pas l'avenir. Inclus : frais de 0,10 % et glissement de 0,05 % par côté ; entrée à l'ouverture de la " +
                    "bougie suivant le signal ; positions simulées jeton par jeton (sans limite de positions simultanées). " +
                    "« Validé » = rentable aussi sur les 30 % les plus récents, non utilisés pour choisir les seuils. " +
                    "Les données suivent le réglage « Source des données ».",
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
private fun ResultCard(r: BtTf, onApply: (com.calmbreakout.Profile) -> Unit) {
    AppCard {
        Text("${r.tf} · ${r.symbols} jetons", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("${r.barsPerSymbol} bougies par jeton (≈ ${fmtNum(r.days, 0)} jours)", color = Pal.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))

        Text("Seuils actuels", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        ParamsText(r.baseline)
        StatsText("Période d'optimisation", r.baseline.inSample)
        StatsText("Période de validation", r.baseline.outSample)

        if (r.optimized) {
            Spacer(Modifier.height(12.dp))
            if (r.top.isEmpty()) {
                Text(
                    "Aucune combinaison n'atteint 25 trades sur la période. Augmentez la profondeur ou le nombre de jetons.",
                    color = Pal.Waking, fontSize = 13.sp
                )
            } else {
                val best = r.top.firstOrNull { it.validated }
                if (best != null) {
                    Button(
                        onClick = { onApply(best.params) },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Pal.Mint, contentColor = Color(0xFF00281D)),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Appliquer le meilleur résultat validé", fontWeight = FontWeight.Bold) }
                } else {
                    Text(
                        "Aucune combinaison n'est rentable à la fois sur l'optimisation et sur la validation : " +
                            "ne changez pas vos seuils sur cette base.",
                        color = Pal.Waking, fontSize = 13.sp
                    )
                }
                r.top.forEachIndexed { i, res ->
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("#${i + 1}", fontWeight = FontWeight.Bold, color = Pal.Muted)
                        Spacer(Modifier.padding(horizontal = 6.dp))
                        Badge(if (res.validated) "Validé" else "Non validé", if (res.validated) Pal.Mint else Pal.Waking)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { onApply(res.params) }) { Text("Appliquer", color = Pal.Calm) }
                    }
                    ParamsText(res)
                    StatsText("Optimisation", res.inSample)
                    StatsText("Validation", res.outSample)
                }
            }
        }
    }
}

@Composable
private fun ParamsText(r: BtResult) {
    val p = r.params
    Text(profileText(p), color = Pal.Muted, fontSize = 12.sp)
}

private fun profileText(p: com.calmbreakout.Profile): String {
    fun opt(v: Double, unit: String, d: Int = 1) = if (v > 0) fmtNum(v, d) + unit else "off"
    return "calme ≤ ${fmtNum(p.calmGapPct, 3)} % × ${p.calmBars} barres · entrée ≥ ${fmtNum(p.entryGapPct, 3)} % · " +
        "repli ${fmtNum(p.exitDropPct, 3)} % · suivi du pic ${opt(p.trailPct, " %", 0)} · stop-loss ${opt(p.stopLossPct, " %", 2)} · " +
        "break-even ${opt(p.breakEvenPct, " %")} · stop suiveur ${opt(p.priceTrailPct, " %")} · extension max ${opt(p.maxExtPct, " %")} · " +
        "volume min ${opt(p.minVolRatio, "×")} · hausse confirmée ${if (p.confirmBars > 0) "${p.confirmBars} barres" else "off"} · " +
        "clôture > ${if (p.breakHighBars > 0) "${p.breakHighBars} clôtures" else "off"}"
}

@Composable
private fun AnalysisCard(a: TokenAnalysis) {
    AppCard {
        Text("${a.symbol.removeSuffix("USDT")} /USDT · ${a.tf}", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("${a.bars} bougies (≈ ${fmtNum(a.days, 0)} jours)", color = Pal.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        Text(profileText(a.params), color = Pal.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        Text(
            "${a.calmPhases} phase(s) de calme · écart EMA maximal ${fmtNum(a.maxGapPct, 2)} % · " +
                "achats bloqués : ${a.blockedExt} par l'extension, ${a.blockedVol} par le volume, ${a.blockedConf} par la confirmation, ${a.blockedCool} par la pause",
            fontSize = 13.sp
        )
        Spacer(Modifier.height(8.dp))
        if (a.trades.isEmpty()) {
            Text(
                if (a.calmPhases == 0) "Aucune phase de calme détectée : élargissez « Écart de calme » ou réduisez le nombre de barres de calme."
                else if (a.maxGapPct < a.params.entryGapPct) "L'écart n'a jamais atteint le seuil d'entrée : baissez « Écart d'entrée »."
                else if (a.blockedExt + a.blockedVol + a.blockedConf + a.blockedCool > 0)
                    "Le calme et la cassure existent, mais ${a.blockedExt + a.blockedVol + a.blockedConf + a.blockedCool} achat(s) ont été refusés par un filtre ou la pause (détail dans la liste ci-dessous)."
                else "Aucun filtre ni la pause n'a refusé d'achat. Quand l'écart a franchi le seuil d'entrée, le signal n'était pas armé (calme interrompu, creux prolongé ou délai dépassé). La liste ci-dessous donne la raison pour chaque hausse.",
                color = Pal.Waking, fontSize = 13.sp
            )
        } else {
            Text("Résultat cumulé : ${fmtSigned(a.totalNetPct, 2)} % net sur ${a.trades.size} trade(s)", color = pnlColor(a.totalNetPct), fontWeight = FontWeight.SemiBold)
            a.trades.forEach { t ->
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${fmtDate(t.entryT)} → ${fmtDate(t.exitT)}", fontSize = 13.sp)
                    Text("${fmtSigned(t.netPct, 2)} %", color = pnlColor(t.netPct), fontWeight = FontWeight.Bold)
                }
                Text(
                    "${fmtPrice(t.entryP)} → ${fmtPrice(t.exitP)} · plus haut +${fmtNum(t.runUpPct, 1)} % · ${t.reason}",
                    color = Pal.Muted, fontSize = 12.sp
                )
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("Hausses rapides repérées (≥ ${fmtNum(a.moveThresholdPct, 1)} % en 12 bougies)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        if (a.moves.isEmpty()) {
            Text("Aucune hausse de cette ampleur sur la période.", color = Pal.Muted, fontSize = 12.sp)
        } else {
            val taken = a.moves.count { it.taken }
            Text("${taken} prise(s) sur ${a.moves.size}", color = Pal.Muted, fontSize = 12.sp)
            a.moves.take(20).forEach { m ->
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Badge(if (m.taken) "Prise" else "Manquée", if (m.taken) Pal.Mint else Pal.Waking)
                    Spacer(Modifier.padding(horizontal = 6.dp))
                    Text("${fmtDate(m.t)} · +${fmtNum(m.runUpPct, 1)} %", fontSize = 13.sp)
                }
                Text(m.reason, color = Pal.Muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun StatsText(label: String, st: Stats) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 12.sp, color = Pal.Muted)
        if (st.trades == 0) {
            Text("aucun trade", fontSize = 12.sp, color = Pal.Muted)
        } else {
            Text(
                "${st.trades} trades · ${fmtNum(st.winRate, 0)} % gagnants · moy. ${fmtSigned(st.avgPct, 2)} % · " +
                    "total ${fmtSigned(st.totalPct, 1)} % · FP ${fmtNum(st.profitFactor, 2)} · DD ${fmtNum(st.maxDdPct, 1)} %",
                fontSize = 12.sp, color = pnlColor(st.avgPct)
            )
        }
    }
}
