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
import com.calmbreakout.CalmBucket
import com.calmbreakout.tfMinutes
import com.calmbreakout.TokenAnalysis
import com.calmbreakout.Stats
import com.calmbreakout.TIMEFRAMES
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import com.calmbreakout.STRATEGIES
import com.calmbreakout.analysisCsv
import com.calmbreakout.resultsCsv
import com.calmbreakout.resultsJson
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.calmbreakout.UNIVERSE_MODES
import com.calmbreakout.describeExpl
import com.calmbreakout.describeProfile
import com.calmbreakout.TradingApp
import com.calmbreakout.SearchCfg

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
    var strat by remember { mutableStateOf("EMA") }
    var rand by remember { mutableStateOf(true) }
    var combos by remember { mutableIntStateOf(100_000) }
    var sweeps by remember { mutableIntStateOf(20) }
    var pool by remember { mutableIntStateOf(150) }
    val cfg = { SearchCfg(rand, combos, sweeps, pool, System.currentTimeMillis()) }
    var token by remember { mutableStateOf("ALGO") }
    var applied by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    var tradesTarget by remember { mutableStateOf<Triple<String, String, Int>?>(null) }
    val stamp = { SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) }

    fun writeTo(uri: android.net.Uri?, text: String?, bom: Boolean) {
        if (uri == null) return
        if (text == null) {
            applied = "Export impossible : données absentes (relancez le calcul)"
            return
        }
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { os ->
                if (bom) os.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                os.write(text.toByteArray(Charsets.UTF_8))
            }
        }.isSuccess
        applied = if (ok) "Fichier enregistré" else "Échec de l'enregistrement du fichier"
    }

    val expCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        writeTo(uri, resultsCsv(bt.ui.value.results), true)
    }
    val expJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        writeTo(uri, resultsJson(bt.ui.value.results), false)
    }
    val expTrades = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val tg = tradesTarget
        writeTo(uri, if (tg == null) null else bt.tradesCsv(tg.first, tg.second, tg.third), true)
    }
    val expHistory = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        writeTo(uri, bt.ui.value.historyCsv, true)
    }
    val expAnalysis = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val an = bt.ui.value.analysis
        writeTo(uri, if (an == null) null else analysisCsv(an), true)
    }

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
                    Choice("Stratégie", STRATEGIES, strat, { if (it == "EMA") "EMA7/25 (actuelle)" else "Explosion (nouvelle)" }) { strat = it }
                    Text(
                        if (strat == "EMA") "Logique actuelle : calme des EMA puis écart croissant."
                        else "Explosion : compression de volatilité (ATR faible), puis grosse bougie verte à fort volume qui clôture près de son plus haut, " +
                            "confirmée par l'écart EMA. Stop sous la bougie, risque fixe de 1 % du capital par trade, stop suiveur sur l'ATR. " +
                            "Résultats en R (1 R = le risque pris). En test : pas encore branchée au trading réel.",
                        color = Pal.Muted, fontSize = 12.sp
                    )
                    Choice("Intervalle", TIMEFRAMES, tf, { it }) { tf = it }
                    Choice("Profondeur d'historique", listOf(1000, 2000, 3000, 5000, 10000), depth, { "$it bougies" }) { depth = it }
                    Choice("Nombre de jetons testés", listOf(20, 40, 60), nSym, { "$it jetons" }) { nSym = it }
                    Choice("Sélection des jetons", UNIVERSE_MODES, mode, { it }) { mode = it }
                    Text(
                        "Liquides : les plus échangés. Mouvementés : plus forte amplitude sur 24 h, plus proches de vos exemples INIT et ALGO. Mixte : moitié-moitié.",
                        color = Pal.Muted, fontSize = 12.sp
                    )
                    Choice("Recherche des seuils", listOf(true, false), rand, { if (it) "Aléatoire (balayages)" else "Grille classique" }) { rand = it }
                    if (rand) {
                        Choice("Combinaisons testées", listOf(20_000, 100_000, 250_000, 500_000), combos, { "${it / 1000} k" }) { combos = it }
                        Choice("Balayages (jetons retirés à chacun)", listOf(10, 20, 50), sweeps, { "$it balayages" }) { sweeps = it }
                        Choice("Panier de jetons à tirer", listOf(100, 150, 250), pool, { "$it jetons" }) { pool = it }
                        Text(
                            "Chaque balayage tire au hasard « Nombre de jetons testés » jetons dans le panier et essaie un lot de réglages aléatoires. " +
                                "Les meilleurs sont recontrôlés sur tout le panier puis sur 8 autres tirages (robustesse). " +
                                "Plus il y a de combinaisons, plus le meilleur résultat peut être un coup de chance : fiez-vous à la validation et à la robustesse, pas au score. " +
                                "Le panier est réduit automatiquement si la profondeur est grande (mémoire).",
                            color = Pal.Muted, fontSize = 12.sp
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Button(
                        onClick = { bt.start(listOf(tf), false, depth, nSym, mode, strat) },
                        enabled = !ui.running,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Pal.Calm, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if (strat == "EMA") "Tester les seuils actuels de $tf" else "Tester Explosion en $tf", fontWeight = FontWeight.Bold) }
                    Button(
                        onClick = { bt.start(listOf(tf), true, depth, nSym, mode, strat, cfg()) },
                        enabled = !ui.running,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Pal.Mint, contentColor = Color(0xFF00281D)),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Optimiser $tf", fontWeight = FontWeight.Bold) }
                    OutlinedButton(
                        onClick = { bt.start(TIMEFRAMES, true, depth, nSym, mode, strat, cfg()) },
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
                        "Rejoue la stratégie choisie sur un seul jeton, pour voir quels trades elle aurait pris. " +
                            "Avec 1 000 bougies en 1h, l'historique couvre environ 41 jours.",
                        color = Pal.Muted, fontSize = 13.sp
                    )
                    OutlinedTextField(
                        value = token, onValueChange = { token = it.uppercase() },
                        label = { Text("Jeton (ex. ALGO, INIT)") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = { bt.analyze(token, tf, depth, strat) },
                        enabled = !ui.running && token.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Analyser $token en $tf") }
                    OutlinedButton(
                        onClick = { bt.prepareHistory(token, tf, depth) },
                        enabled = !ui.running && token.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Préparer l'historique de $token en $tf (CSV)") }
                    if (ui.historyCsv != null) {
                        Text("Historique prêt : ${ui.historyInfo}", color = Pal.Mint, fontSize = 13.sp)
                        Button(
                            onClick = { expHistory.launch("historique_${token}_${tf}_${stamp()}.csv") },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Pal.Mint, contentColor = Color(0xFF00281D)),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Enregistrer l'historique (CSV)", fontWeight = FontWeight.Bold) }
                        Text(
                            "Bougies, EMA7/25, écart, ATR, compression, volume, extension, durée de calme, et repères ENTREE/SORTIE de la dernière analyse. " +
                                "Les colonnes hausse_max_12b et perte_max_12b regardent l'avenir : elles servent à étudier, pas à trader.",
                            color = Pal.Muted, fontSize = 12.sp
                        )
                    }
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

        STRATEGIES.forEach { sName ->
            TIMEFRAMES.forEach { k ->
                val r = ui.results["$sName|$k"]
                if (r != null) {
                    item(key = "res-$sName-$k") {
                        ResultCard(
                            r,
                            if (sName == "EMA") { params ->
                                e.store.setProfile(k, params)
                                applied = "Seuils appliqués pour $k" + if (k != s.timeframe) " (actifs quand vous passerez à cet intervalle)" else ""
                            } else null,
                            { rank ->
                                tradesTarget = Triple(sName, k, rank)
                                expTrades.launch("backtest_trades_${sName}_${k}_r${rank}_${stamp()}.csv")
                            },
                            ui.study["$sName|$k"],
                            { bt.calmStudy(sName, k) }
                        )
                    }
                }
            }
        }

        if (ui.results.isNotEmpty() || ui.analysis != null) {
            item {
                AppCard {
                    Text("Exporter pour analyse", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Fichiers à ouvrir dans un tableur ou à renvoyer pour analyse. Dates en UTC.", color = Pal.Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { expCsv.launch("backtest_resultats_${stamp()}.csv") },
                        enabled = ui.results.isNotEmpty(), modifier = Modifier.fillMaxWidth()
                    ) { Text("Résultats et optimisation (CSV)") }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { expJson.launch("backtest_resultats_${stamp()}.json") },
                        enabled = ui.results.isNotEmpty(), modifier = Modifier.fillMaxWidth()
                    ) { Text("Résultats et optimisation (JSON)") }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = { expAnalysis.launch("analyse_jeton_${stamp()}.csv") },
                        enabled = ui.analysis != null, modifier = Modifier.fillMaxWidth()
                    ) { Text("Analyse du jeton (CSV)") }
                    Spacer(Modifier.height(6.dp))
                    Text("Les trades d'un réglage s'exportent depuis sa carte (« Trades CSV »).", color = Pal.Muted, fontSize = 12.sp)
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
private fun ResultCard(
    r: BtTf, onApply: ((com.calmbreakout.Profile) -> Unit)?, onExportTrades: (Int) -> Unit,
    study: List<CalmBucket>?, onStudy: () -> Unit,
) {
    val unit = if (r.strategy == "Explosion") "R" else "%"
    AppCard {
        Text("${r.tf} · ${if (r.strategy == "EMA") "EMA7/25" else "Explosion"} · ${r.symbols} jetons", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("${r.barsPerSymbol} bougies par jeton (≈ ${fmtNum(r.days, 0)} jours)", color = Pal.Muted, fontSize = 12.sp)
        if (r.info.isNotEmpty()) Text(r.info, color = Pal.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))

        Text(if (r.strategy == "EMA") "Seuils actuels" else "Réglages par défaut", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        ParamsText(r.baseline, r.tf)
        StatsText("Période d'optimisation", r.baseline.inSample, unit)
        StatsText("Période de validation", r.baseline.outSample, unit)
        TextButton(onClick = { onExportTrades(0) }) { Text("Exporter les trades (CSV)", color = Pal.Calm) }
        TextButton(onClick = onStudy) { Text("Étudier la durée de calme", color = Pal.Calm) }
        if (study != null) {
            Text("Résultats selon la durée de calme avant la cassure (${if (unit == "R") "en R" else "en % net par trade"})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            study.forEach { b ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(b.label, fontSize = 12.sp, color = Pal.Muted)
                    if (b.trades == 0) {
                        Text("aucun trade", fontSize = 12.sp, color = Pal.Muted)
                    } else {
                        Text(
                            "${b.trades} trades · ${fmtNum(b.winPct, 0)} % gagnants · moy. ${fmtSigned(b.avg, 2)} · total ${fmtSigned(b.total, 1)}",
                            fontSize = 12.sp, color = pnlColor(b.avg)
                        )
                    }
                }
            }
            Text("Si la moyenne monte avec la durée, exiger un calme plus long filtre les trades perdants.", color = Pal.Muted, fontSize = 12.sp)
        }

        if (r.optimized) {
            Spacer(Modifier.height(12.dp))
            if (r.top.isEmpty()) {
                Text(
                    "Aucune combinaison n'atteint 25 trades sur la période. Augmentez la profondeur ou le nombre de jetons.",
                    color = Pal.Waking, fontSize = 13.sp
                )
            } else {
                val best = r.top.firstOrNull { it.validated }
                if (best != null && onApply == null) {
                    Text("Au moins un réglage est rentable sur les deux périodes. Cette stratégie est en test : elle n'est pas encore branchée au trading.", color = Pal.Mint, fontSize = 13.sp)
                } else if (best != null && onApply != null) {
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
                        TextButton(onClick = { onExportTrades(i + 1) }) { Text("Trades CSV", color = Pal.Muted) }
                        if (onApply != null) TextButton(onClick = { onApply(res.params) }) { Text("Appliquer", color = Pal.Calm) }
                    }
                    ParamsText(res, r.tf)
                    if (res.robust >= 0) {
                        Text(
                            "Robustesse : rentable sur ${fmtNum(res.robust * 100, 0)} % des tirages de jetons",
                            fontSize = 12.sp, color = if (res.robust >= 0.7) Pal.Mint else Pal.Waking
                        )
                    }
                    StatsText("Optimisation", res.inSample, unit)
                    StatsText("Validation", res.outSample, unit)
                }
            }
        }
    }
}

@Composable
private fun ParamsText(r: BtResult, tf: String) {
    val ex = r.expl
    val m = tfMinutes(tf)
    Text(if (ex != null) describeExpl(ex, m) else describeProfile(r.params, m), color = Pal.Muted, fontSize = 12.sp)
}

@Composable
private fun AnalysisCard(a: TokenAnalysis) {
    val expl = a.strategy == "Explosion"
    AppCard {
        Text("${a.symbol.removeSuffix("USDT")} /USDT · ${a.tf} · ${if (expl) "Explosion" else "EMA7/25"}", fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Text("${a.bars} bougies (≈ ${fmtNum(a.days, 0)} jours)", color = Pal.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(6.dp))
        Text(a.paramsText, color = Pal.Muted, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        Text(a.summary, fontSize = 13.sp)
        Spacer(Modifier.height(8.dp))
        if (a.trades.isEmpty()) {
            Text(a.hint, color = Pal.Waking, fontSize = 13.sp)
        } else {
            Text(
                "Résultat cumulé : ${fmtSigned(a.total, 2)} ${a.unit}${if (expl) " du capital (risque 1 % par trade)" else " net"} sur ${a.trades.size} trade(s)",
                color = pnlColor(a.total), fontWeight = FontWeight.SemiBold
            )
            a.trades.forEach { t ->
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${fmtDate(t.entryT)} → ${fmtDate(t.exitT)}", fontSize = 13.sp)
                    Text(
                        if (expl) "${fmtSigned(t.rMult, 1)} R" else "${fmtSigned(t.netPct, 2)} %",
                        color = pnlColor(t.netPct), fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    "${fmtPrice(t.entryP)} → ${fmtPrice(t.exitP)} (${fmtSigned(t.netPct, 1)} %) · plus haut +${fmtNum(t.runUpPct, 1)} % · ${t.reason} · calme avant : ${fmtNum(t.calmLen * tfMinutes(a.tf) / 60.0, 0)} h",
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
private fun StatsText(label: String, st: Stats, unit: String = "%") {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 12.sp, color = Pal.Muted)
        if (st.trades == 0) {
            Text("aucun trade", fontSize = 12.sp, color = Pal.Muted)
        } else {
            Text(
                "${st.trades} trades · ${fmtNum(st.winRate, 0)} % gagnants · moy. ${fmtSigned(st.avgPct, 2)} $unit · " +
                    "total ${fmtSigned(st.totalPct, 1)} $unit · FP ${fmtNum(st.profitFactor, 2)} · DD ${fmtNum(st.maxDdPct, 1)} $unit",
                fontSize = 12.sp, color = pnlColor(st.avgPct)
            )
        }
    }
}
