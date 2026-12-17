package com.calmbreakout

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.random.Random

private const val BK7 = 2.0 / 8.0
private const val BK25 = 2.0 / 26.0
internal const val FEE_PCT = 0.10      // frais par côté (%)
internal const val SLIP = 0.0005       // glissement par côté (fraction)
private const val MIN_TRADES = 25     // en dessous, une combinaison n'est pas jugée
internal const val GB_MIN_GAIN = 1.0  // le repli du gain ne s'active qu'après ce gain latent (%)
private const val DIP = 3             // nb de bougies sous -seuil de calme avant de désarmer
private val TF_MIN = mapOf("15m" to 15, "30m" to 30, "1h" to 60)
private val MOVE_PCT = mapOf("15m" to 4.5, "30m" to 6.0, "1h" to 8.0) // hausse rapide = "mouvement" à repérer
private const val MOVE_WINDOW = 12

val UNIVERSE_MODES = listOf("Liquides", "Mouvementés", "Mixte")
val STRATEGIES = listOf("EMA", "Explosion")

private fun f2(x: Double, d: Int = 2) = String.format(java.util.Locale.US, "%." + d + "f", x)

fun describeProfile(p: Profile, tfMin: Int = 0): String {
    val hrs = if (tfMin > 0) " (≈ ${f2(p.calmBars * tfMin / 60.0, 1)} h)" else ""
    fun opt(v: Double, unit: String, d: Int = 1) = if (v > 0) f2(v, d) + unit else "off"
    return "calme ≤ ${f2(p.calmGapPct, 3)} % pendant ${p.calmBars} barres$hrs · entrée ≥ ${f2(p.entryGapPct, 3)} % · " +
        "repli ${f2(p.exitDropPct, 3)} % · suivi du pic ${opt(p.trailPct, " %", 0)} · stop-loss ${opt(p.stopLossPct, " %", 2)} · " +
        "break-even ${opt(p.breakEvenPct, " %")} · stop suiveur ${opt(p.priceTrailPct, " %")} · repli du gain ${opt(p.giveBackPct, " %", 0)} · extension max ${opt(p.maxExtPct, " %")} · " +
        "volume min ${opt(p.minVolRatio, "×")} · hausse confirmée ${if (p.confirmBars > 0) "${p.confirmBars} barres" else "off"} · " +
        "clôture > ${if (p.breakHighBars > 0) "${p.breakHighBars} clôtures" else "off"}"
}

fun describeExpl(p: ExplProfile, tfMin: Int = 0): String =
    "compression ATR ≤ ${f2(p.compRatio)}× sa moyenne pendant ${p.calmBars} bougies" +
        (if (tfMin > 0) " (≈ ${f2(p.calmBars * tfMin / 60.0, 1)} h)" else "") + " · bougie ≥ ${f2(p.rangeMult, 1)}× ATR · " +
        "volume ≥ ${if (p.volMin > 0) f2(p.volMin, 1) + "×" else "off"} · écart EMA ≥ ${f2(p.gapMin)} % · " +
        "stop suiveur ${f2(p.trailMult, 1)}× ATR · temps ${if (p.timeStop > 0) "${p.timeStop} bougies" else "off"} · risque max ${f2(p.maxRiskPct, 0)} %"

data class Stats(
    val trades: Int, val winRate: Double, val totalPct: Double,
    val avgPct: Double, val profitFactor: Double, val maxDdPct: Double,
)

data class BtResult(
    val params: Profile, val inSample: Stats, val outSample: Stats, val score: Double,
    val expl: ExplProfile? = null,
    /** Part des tirages de jetons au hasard où le réglage reste rentable (−1 = non calculé). */
    val robust: Double = -1.0,
) {
    /** Validé = rentable aussi sur la période non vue pendant l'optimisation. */
    val validated: Boolean get() = outSample.trades >= 8 && outSample.avgPct > 0 && inSample.avgPct > 0
}

data class BtTf(
    val tf: String, val symbols: Int, val barsPerSymbol: Int, val days: Double,
    val baseline: BtResult, val top: List<BtResult>, val optimized: Boolean,
    val strategy: String = "EMA",
    val info: String = "",
)

/** Réglage de la recherche aléatoire : nombre total de combinaisons, balayages (un tirage de jetons chacun) et taille du panier de jetons. */
data class SearchCfg(
    val random: Boolean = false,
    val combos: Int = 100_000,
    val sweeps: Int = 20,
    val pool: Int = 150,
    val seed: Long = 0L,
)

private class Cand<T>(val p: T, val score: Double, val robust: Double)

/** Un trade simulé sur un jeton, avec le potentiel manqué ou capturé. */
data class TradeDetail(
    val entryT: Long, val entryP: Double, val exitT: Long, val exitP: Double,
    val netPct: Double, val runUpPct: Double, val reason: String, val rMult: Double = 0.0,
    val symbol: String = "", val calmLen: Int = 0,
)

/** Une hausse rapide repérée dans l'historique, prise ou non, avec la raison. */
data class MissedMove(val t: Long, val runUpPct: Double, val taken: Boolean, val reason: String)

data class TokenAnalysis(
    val symbol: String, val tf: String, val strategy: String, val bars: Int, val days: Double,
    val paramsText: String, val trades: List<TradeDetail>, val total: Double, val unit: String,
    val summary: String, val hint: String, val moves: List<MissedMove>, val moveThresholdPct: Double,
)

data class BtUi(
    val running: Boolean = false,
    val progress: Float = 0f,
    val message: String = "",
    val results: Map<String, BtTf> = emptyMap(),
    val analysis: TokenAnalysis? = null,
    val study: Map<String, List<CalmBucket>> = emptyMap(),
    val historyCsv: String? = null,
    val historyInfo: String = "",
    val error: String? = null,
)

/** Résultats regroupés par durée de calme avant la cassure. */
data class CalmBucket(val label: String, val trades: Int, val winPct: Double, val avg: Double, val total: Double)

fun tfMinutes(tf: String): Int = when (tf) { "30m" -> 30; "1h" -> 60; else -> 15 }

internal fun bucketize(trades: List<TradeDetail>, tfMin: Int, explosion: Boolean): List<CalmBucket> {
    val edges = listOf(0, 4, 8, 12, 24, 48, Int.MAX_VALUE)
    val out = ArrayList<CalmBucket>()
    for (i in 0 until edges.size - 1) {
        val lo = edges[i]
        val hi = edges[i + 1]
        val sel = trades.filter { val h = it.calmLen * tfMin / 60.0; h >= lo && h < hi }
        val v = sel.map { if (explosion) it.rMult else it.netPct }
        val label = when {
            hi == Int.MAX_VALUE -> "≥ $lo h"
            lo == 0 -> "< $hi h"
            else -> "$lo à $hi h"
        }
        out.add(
            CalmBucket(
                label, sel.size,
                if (sel.isEmpty()) 0.0 else v.count { it > 0 } * 100.0 / sel.size,
                if (sel.isEmpty()) 0.0 else v.sum() / sel.size, v.sum()
            )
        )
    }
    return out
}

internal class SymData(
    val sym: String, val t: LongArray, val o: DoubleArray, val h: DoubleArray, val l: DoubleArray,
    val c: DoubleArray, val gap: DoubleArray, val ext: DoubleArray, val vr: DoubleArray,
    val atr: DoubleArray, val comp: DoubleArray,
)

internal class Agg {
    var n = 0
    var w = 0
    var sum = 0.0
    var gain = 0.0
    var loss = 0.0
    fun add(x: Double) {
        n++
        sum += x
        if (x > 0) { w++; gain += x } else loss -= x
    }
}

internal class Diag {
    var armedEvents = 0
    var maxGap = 0.0
    var blockedExt = 0
    var blockedVol = 0
    var blockedConf = 0
    var blockedCool = 0
    var blockArr = IntArray(0)   // 1 extension, 2 volume, 3 confirmation, 4 pause, 5-8 : codes Explosion
    val counts = IntArray(10)
    var armedArr = BooleanArray(0)
    var calmArr = IntArray(0)
    var inPosArr = BooleanArray(0)
    fun alloc(n: Int) {
        armedArr = BooleanArray(n)
        calmArr = IntArray(n)
        inPosArr = BooleanArray(n)
        blockArr = IntArray(n)
    }
}

/**
 * Backtest de la stratégie EMA7/EMA25 (mêmes règles que le scanner) et optimisation des seuils :
 * grille étendue, affinage local, puis réglage des sorties et des filtres, avec validation hors
 * échantillon (70 % / 30 % du temps).
 */
class Backtester(private val api: Api, private val store: SettingsStore) {

    val ui = MutableStateFlow(BtUi())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val cache = HashMap<String, List<SymData>>()

    fun cancel() {
        job?.cancel()
        ui.update { it.copy(running = false, message = "Annulé") }
    }

    fun start(tfs: List<String>, optimize: Boolean, depth: Int, nSymbols: Int, mode: String, strategy: String, cfg: SearchCfg = SearchCfg()) {
        if (job?.isActive == true) return
        ui.update { it.copy(running = true, progress = 0f, message = "Préparation…", error = null) }
        job = scope.launch {
            try {
                tfs.forEachIndexed { i, tf -> runTf(tf, optimize, depth, nSymbols, mode, strategy, i, tfs.size, cfg) }
                ui.update { it.copy(running = false, progress = 1f, message = "Terminé") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(running = false, error = e.message ?: "Erreur inconnue") }
            }
        }
    }

    private val lastExpl = HashMap<String, ExplProfile>()

    /** Télécharge l'historique d'un jeton et prépare un CSV (bougies + indicateurs + repères de l'analyse) pour l'étudier hors de l'app. */
    fun prepareHistory(symbolRaw: String, tf: String, depth: Int) {
        if (job?.isActive == true) return
        ui.update { it.copy(running = true, progress = 0.1f, message = "Téléchargement de l'historique…", error = null, historyCsv = null) }
        job = scope.launch {
            try {
                val base = symbolRaw.trim().uppercase().replace("/", "")
                require(base.isNotEmpty()) { "Saisissez un jeton (ex. INIT)" }
                val sym = if (base.endsWith("USDT")) base else base + "USDT"
                val rest = if (store.flow.value.realMarketData) Api.REAL_REST else Api.DEMO_REST
                val raw = api.history(rest, sym, tf, depth)
                require(raw.c.size >= 50) { "Historique insuffisant pour $sym en $tf" }
                ui.update { it.copy(progress = 0.7f, message = "Calcul des indicateurs…") }
                val csv = historyCsv(sym, tf, raw)
                ui.update {
                    it.copy(
                        running = false, progress = 1f, message = "Historique de $sym prêt",
                        historyCsv = csv, historyInfo = "$sym · $tf · ${raw.c.size} bougies (≈ ${f2(raw.c.size * (TF_MIN[tf] ?: 15) / 1440.0, 0)} jours)"
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(running = false, error = e.message ?: "Erreur inconnue") }
            }
        }
    }

    private fun historyCsv(sym: String, tf: String, raw: RawBars): String {
        val tfMin = TF_MIN[tf] ?: 15
        val d = toSym(sym, raw)
        val n = raw.c.size
        val e7 = DoubleArray(n)
        val e25 = DoubleArray(n)
        var a = raw.c[0]
        var b = raw.c[0]
        for (i in 0 until n) {
            if (i > 0) {
                a = raw.c[i] * BK7 + a * (1 - BK7)
                b = raw.c[i] * BK25 + b * (1 - BK25)
            }
            e7[i] = a
            e25[i] = b
        }
        val calmThr = store.profileFor(tf).calmGapPct
        val marks = HashMap<Long, String>()
        ui.value.analysis?.takeIf { it.symbol == sym && it.tf == tf }?.trades?.forEach {
            marks[it.entryT] = "ENTREE"
            marks[it.exitT] = (marks[it.exitT]?.let { m -> "$m+" } ?: "") + "SORTIE"
        }
        val sb = StringBuilder(
            "ouverture_utc,open,high,low,close,volume,ema7,ema25,ecart_ema_pct,atr14,atr_pct,compression_atr,volume_ratio," +
                "extension_pct,amplitude_atr,calme_ema_barres,calme_ema_heures,compression_barres,compression_heures," +
                "hausse_max_12b_pct,perte_max_12b_pct,marqueur\n"
        )
        var cs = 0
        var ks = 0
        for (i in 0 until n) {
            cs = if (abs(d.gap[i]) <= calmThr) cs + 1 else 0
            ks = if (d.comp[i] <= 0.7) ks + 1 else 0
            var up = ""
            var dn = ""
            if (i + MOVE_WINDOW < n) {
                var hi = raw.c[i]
                var lo = raw.c[i]
                for (k in i + 1..i + MOVE_WINDOW) {
                    if (raw.h[k] > hi) hi = raw.h[k]
                    if (raw.l[k] < lo) lo = raw.l[k]
                }
                up = n((hi / raw.c[i] - 1.0) * 100.0, 2)
                dn = n((lo / raw.c[i] - 1.0) * 100.0, 2)
            }
            val ampl = if (i >= 1 && d.atr[i - 1] > 0) n((raw.h[i] - raw.l[i]) / d.atr[i - 1], 2) else ""
            sb.append(iso(raw.t[i])).append(',')
                .append(n(raw.o[i], 8)).append(',').append(n(raw.h[i], 8)).append(',').append(n(raw.l[i], 8)).append(',')
                .append(n(raw.c[i], 8)).append(',').append(n(raw.v[i], 2)).append(',')
                .append(n(e7[i], 8)).append(',').append(n(e25[i], 8)).append(',').append(n(d.gap[i], 3)).append(',')
                .append(n(d.atr[i], 8)).append(',').append(n(d.atr[i] / raw.c[i] * 100.0, 3)).append(',')
                .append(if (d.comp[i] >= 9.9) "" else n(d.comp[i], 3)).append(',').append(n(d.vr[i], 2)).append(',')
                .append(n(d.ext[i], 2)).append(',').append(ampl).append(',')
                .append(cs).append(',').append(n(cs * tfMin / 60.0, 1)).append(',')
                .append(ks).append(',').append(n(ks * tfMin / 60.0, 1)).append(',')
                .append(up).append(',').append(dn).append(',').append(marks[raw.t[i]] ?: "").append('\n')
        }
        return sb.toString()
    }

    /** Regroupe les trades du réglage actuel (durée de calme minimale abaissée) par durée de calme avant la cassure. */
    fun calmStudy(strategy: String, tf: String) {
        val ctx = lastRun["$strategy|$tf"] ?: return
        scope.launch {
            val det = ArrayList<TradeDetail>()
            if (strategy == "Explosion") {
                simulateExpl(ctx.data, ExplProfile.default().copy(calmBars = 2), ctx.tfMin, ctx.split, Agg(), Agg(), null, det, null)
            } else {
                simulate(ctx.data, store.profileFor(tf).copy(calmBars = 2), ctx.tfMin, ctx.split, Agg(), Agg(), null, det, null)
            }
            val buckets = bucketize(det, ctx.tfMin, strategy == "Explosion")
            ui.update { it.copy(study = it.study + ("$strategy|$tf" to buckets)) }
        }
    }

    private class RunCtx(val data: List<SymData>, val tfMin: Int, val split: Long)
    private val lastRun = HashMap<String, RunCtx>()

    /** CSV des trades d'un réglage (rang 0 = réglage de départ, 1.. = classement), à partir des données déjà téléchargées. */
    fun tradesCsv(strategy: String, tf: String, rank: Int): String? {
        val ctx = lastRun["$strategy|$tf"] ?: return null
        val r = ui.value.results["$strategy|$tf"] ?: return null
        val res = (if (rank == 0) r.baseline else r.top.getOrNull(rank - 1)) ?: return null
        val det = ArrayList<TradeDetail>()
        if (strategy == "Explosion") {
            val e = res.expl ?: return null
            simulateExpl(ctx.data, e, ctx.tfMin, ctx.split, Agg(), Agg(), null, det, null)
        } else {
            simulate(ctx.data, res.params, ctx.tfMin, ctx.split, Agg(), Agg(), null, det, null)
        }
        return tradesToCsv(strategy, det, ctx.split, ctx.tfMin)
    }

    /** Rejoue la stratégie choisie sur un seul jeton. */
    fun analyze(symbolRaw: String, tf: String, depth: Int, strategy: String) {
        if (job?.isActive == true) return
        ui.update { it.copy(running = true, progress = 0.1f, message = "Téléchargement de l'historique…", error = null, analysis = null) }
        job = scope.launch {
            try {
                val base = symbolRaw.trim().uppercase().replace("/", "")
                require(base.isNotEmpty()) { "Saisissez un jeton (ex. ALGO)" }
                val sym = if (base.endsWith("USDT")) base else base + "USDT"
                val rest = if (store.flow.value.realMarketData) Api.REAL_REST else Api.DEMO_REST
                val raw = api.history(rest, sym, tf, depth)
                require(raw.c.size >= 200) { "Historique insuffisant pour $sym en $tf" }
                ui.update { it.copy(progress = 0.7f, message = "Simulation…") }

                val tfMin = TF_MIN[tf] ?: 15
                val d = toSym(sym, raw)
                val agg = Agg()
                val other = Agg()
                val det = ArrayList<TradeDetail>()
                val diag = Diag()
                val thr = MOVE_PCT[tf] ?: 5.0
                val res: TokenAnalysis
                if (strategy == "Explosion") {
                    val p = lastExpl[tf] ?: ExplProfile.default()
                    simulateExpl(listOf(d), p, tfMin, Long.MAX_VALUE, agg, other, null, det, diag)
                    val c = diag.counts
                    val summary = "${diag.armedEvents} phase(s) de compression · cassures candidates refusées : clôture faible ${c[5]}, " +
                        "volume ${c[2]}, écart EMA ${c[6]}, risque trop grand ${c[7]}, risque trop petit ${c[8]}"
                    val hint = if (diag.armedEvents == 0) "Aucune compression de volatilité détectée : essayez un ratio de compression plus élevé ou moins de bougies."
                    else "La compression existe, mais aucune bougie de cassure n'a rempli toutes les conditions : voir les raisons ci-dessous."
                    res = TokenAnalysis(
                        sym, tf, strategy, raw.c.size, raw.c.size * tfMin / 1440.0, describeExpl(p, tfMin), det, agg.sum, "R",
                        summary, hint, findMovesExpl(d, det, diag, p, thr, tfMin), thr
                    )
                } else {
                    val p = store.profileFor(tf)
                    simulate(listOf(d), p, tfMin, Long.MAX_VALUE, agg, other, null, det, diag)
                    val blocked = diag.blockedExt + diag.blockedVol + diag.blockedConf + diag.blockedCool
                    val summary = "${diag.armedEvents} phase(s) de calme · écart EMA maximal ${fmtPct(diag.maxGap)} · achats bloqués : " +
                        "${diag.blockedExt} par l'extension, ${diag.blockedVol} par le volume, ${diag.blockedConf} par la confirmation, ${diag.blockedCool} par la pause"
                    val hint = when {
                        diag.armedEvents == 0 -> "Aucune phase de calme détectée : élargissez « Écart de calme » ou réduisez le nombre de barres de calme."
                        diag.maxGap < p.entryGapPct -> "L'écart n'a jamais atteint le seuil d'entrée : baissez « Écart d'entrée »."
                        blocked > 0 -> "Le calme et la cassure existent, mais $blocked achat(s) ont été refusés par un filtre ou la pause (détail ci-dessous)."
                        else -> "Aucun filtre ni la pause n'a refusé d'achat. Quand l'écart a franchi le seuil d'entrée, le signal n'était pas armé (calme interrompu, creux prolongé ou délai dépassé)."
                    }
                    res = TokenAnalysis(
                        sym, tf, strategy, raw.c.size, raw.c.size * tfMin / 1440.0, describeProfile(p, tfMin), det, agg.sum, "%",
                        summary, hint, findMoves(d, det, diag, p, thr), thr
                    )
                }
                ui.update { it.copy(running = false, progress = 1f, message = "Analyse de $sym terminée", analysis = res) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(running = false, error = e.message ?: "Erreur inconnue") }
            }
        }
    }

    /** Hausses rapides (stratégie Explosion) : raison précise pour chaque mouvement pris ou manqué. */
    private fun findMovesExpl(d: SymData, trades: List<TradeDetail>, diag: Diag, p: ExplProfile, thr: Double, tfMin: Int): List<MissedMove> {
        val out = ArrayList<MissedMove>()
        val n = d.c.size
        val riskCap = p.maxRiskPct * sqrt(tfMin / 60.0)
        var i = 120
        while (i < n - MOVE_WINDOW) {
            var hi = d.c[i]
            for (k in i + 1..i + MOVE_WINDOW) if (d.h[k] > hi) hi = d.h[k]
            val up = (hi / d.c[i] - 1.0) * 100.0
            if (up >= thr) {
                val t0 = d.t[i]
                val t1 = d.t[i + MOVE_WINDOW]
                val taken = trades.firstOrNull { it.entryT in t0..t1 }
                val reason: String
                if (taken != null) {
                    reason = "Trade pris : ${f2(taken.rMult, 1)} R (${fmtPct(taken.netPct)} net)"
                } else if (diag.inPosArr[i]) {
                    reason = "Position déjà ouverte"
                } else {
                    val last = minOf(n - 1, i + 3)
                    var code = 0
                    var at = i
                    var armedAny = false
                    var bestMult = 0.0
                    for (k in i..last) {
                        if (diag.armedArr[k]) armedAny = true
                        val m = if (d.atr[k - 1] > 0) (d.h[k] - d.l[k]) / d.atr[k - 1] else 0.0
                        if (m > bestMult) bestMult = m
                        if (code == 0 && diag.blockArr[k] != 0) { code = diag.blockArr[k]; at = k }
                    }
                    var calmMax = 0
                    var minComp = 1e9
                    for (k in max(0, i - 12)..i) {
                        if (diag.calmArr[k] > calmMax) calmMax = diag.calmArr[k]
                        if (d.comp[k] < minComp) minComp = d.comp[k]
                    }
                    reason = when {
                        code == 5 -> "Bougie de cassure à clôture faible (grosse mèche haute)"
                        code == 2 -> "Volume insuffisant : ${f2(d.vr[at], 1)}× la moyenne (min ${f2(p.volMin, 1)}×)"
                        code == 6 -> "Écart EMA7/EMA25 insuffisant ou non croissant (${fmtPct(d.gap[at])}, min ${fmtPct(p.gapMin)})"
                        code == 7 -> "Risque trop grand : stop à ${fmtPct((d.o[at + 1] - d.l[at] * 0.999) / d.o[at + 1] * 100.0)} sous l'entrée (max ${fmtPct(riskCap)})"
                        code == 8 -> "Risque trop petit : stop trop proche de l'entrée"
                        !armedAny -> "Pas de compression juste avant : ATR/ATR moyen minimal ${f2(minComp)} (max ${f2(p.compRatio)}), compression max $calmMax/${p.calmBars} bougies"
                        else -> "Compression présente, mais amplitude de la bougie seulement ${f2(bestMult, 1)}× l'ATR (min ${f2(p.rangeMult, 1)}×)"
                    }
                }
                out.add(MissedMove(d.t[i + 1], up, taken != null, reason))
                i += MOVE_WINDOW + 6
            } else {
                i++
            }
        }
        return out
    }

    /** Repère les hausses rapides et explique pourquoi chacune a été prise ou ratée. */
    private fun findMoves(d: SymData, trades: List<TradeDetail>, diag: Diag, p: Profile, thr: Double): List<MissedMove> {
        val out = ArrayList<MissedMove>()
        val n = d.c.size
        var i = 30
        while (i < n - MOVE_WINDOW) {
            var hi = d.c[i]
            for (k in i + 1..i + MOVE_WINDOW) if (d.h[k] > hi) hi = d.h[k]
            val up = (hi / d.c[i] - 1.0) * 100.0
            if (up >= thr) {
                val t0 = d.t[i]
                val t1 = d.t[i + MOVE_WINDOW]
                val taken = trades.firstOrNull { it.entryT in t0..t1 }
                val reason: String
                if (taken != null) {
                    reason = "Trade pris : ${fmtPct(taken.netPct)} net"
                } else if (diag.inPosArr[i]) {
                    reason = "Position déjà ouverte"
                } else {
                    val last = minOf(n - 1, i + 3)
                    var armedAny = false
                    var maxG = -1e9
                    for (k in i..last) {
                        if (diag.armedArr[k]) armedAny = true
                        if (d.gap[k] > maxG) maxG = d.gap[k]
                    }
                    var calmMax = 0
                    var minG = 1e9
                    for (k in max(0, i - 12)..i) {
                        if (diag.calmArr[k] > calmMax) calmMax = diag.calmArr[k]
                        if (k >= i - 8 && d.gap[k] < minG) minG = d.gap[k]
                    }
                    reason = when {
                        !armedAny && calmMax >= p.calmBars ->
                            "Désarmé avant la cassure (calme atteint puis délai dépassé ou creux prolongé ; écart min ${fmtPct(minG)})"
                        !armedAny ->
                            "Pas armé : calme max $calmMax/${p.calmBars} barres avant le départ, écart min ${fmtPct(minG)}"
                        maxG < p.entryGapPct ->
                            "Armé, mais l'écart n'a atteint que ${fmtPct(maxG)} (seuil d'entrée ${fmtPct(p.entryGapPct)})"
                        else -> {
                            var code = 0
                            var at = i
                            for (k in i..last) if (diag.blockArr[k] != 0) { code = diag.blockArr[k]; at = k; break }
                            when (code) {
                                1 -> "Refusé par l'extension : prix ${fmtPct(d.ext[at])} au-dessus de l'EMA25 (max ${fmtPct(p.maxExtPct)})"
                                2 -> "Refusé par le volume : ${String.format(java.util.Locale.US, "%.1f", d.vr[at])}× la moyenne (min ${p.minVolRatio}×)"
                                3 -> "Refusé par la confirmation (hausse confirmée ou clôture au-dessus des précédentes)"
                                4 -> "Refusé par la pause après un trade (${p.cooldownMin} min)"
                                else -> "Armé et seuil atteint, mais aucune entrée possible (fin des données)"
                            }
                        }
                    }
                }
                out.add(MissedMove(d.t[i + 1], up, taken != null, reason))
                i += MOVE_WINDOW + 6
            } else {
                i++
            }
        }
        return out
    }

    private fun fmtPct(x: Double) = String.format(java.util.Locale.US, "%.2f %%", x)

    // ---------- Orchestration ----------
    private suspend fun runTf(tf: String, optimize: Boolean, depth: Int, nSym: Int, mode: String, strategy: String, idx: Int, count: Int, cfg: SearchCfg) {
        val tfMin = TF_MIN[tf] ?: 15
        fun rep(base: Float, span: Float, frac: Float, msg: String) {
            ui.update { it.copy(progress = ((idx + base + span * frac) / count).coerceIn(0f, 1f), message = "$tf · $msg") }
        }

        // Recherche aléatoire : on télécharge un panier plus grand (limité en mémoire), chaque balayage y tire ses jetons.
        val poolN = if (cfg.random && optimize) max(nSym, minOf(cfg.pool, 800_000 / max(depth, 1))) else nSym
        val data = load(tf, depth, poolN, mode) { f, m -> rep(0f, 0.30f, f, m) }
        var tMin = Long.MAX_VALUE
        var tMax = Long.MIN_VALUE
        data.forEach { tMin = minOf(tMin, it.t.first()); tMax = maxOf(tMax, it.t.last()) }
        val split = tMin + ((tMax - tMin) * 0.7).toLong()
        val bars = data.map { it.c.size }.average().toInt()
        val days = bars * tfMin / 1440.0
        lastRun["$strategy|$tf"] = RunCtx(data, tfMin, split)

        if (strategy == "Explosion") {
            runExpl(tf, optimize, data, tfMin, split, bars, days, idx, count, nSym, cfg)
            return
        }

        rep(0.30f, 0.05f, 1f, "Test des seuils actuels…")
        val baseline = detailed(data, store.profileFor(tf), tfMin, split)
        if (!optimize) {
            publish(BtTf(tf, data.size, bars, days, baseline, emptyList(), false))
            return
        }

        if (cfg.random) {
            val perSweep = max(100, cfg.combos / max(1, cfg.sweeps))
            val bp = Profiles.defaults(tf)
            val cands = randomSweep(
                data, nSym, cfg.sweeps, perSweep, Random(cfg.seed), { r -> randProfile(bp, tfMin, r) },
                { p, sub, a, bb -> simulate(sub, p, tfMin, split, a, bb, null) }
            ) { f, m -> rep(0.35f, 0.60f, f, m) }
            rep(0.95f, 0.05f, 1f, "Calcul des statistiques…")
            val top = cands.take(8).map { detailed(data, it.p, tfMin, split).copy(robust = it.robust) }
            publish(BtTf(tf, data.size, bars, days, baseline, top, true, "EMA", randInfo(cfg, perSweep, nSym, data.size)))
            return
        }

        val grid = grid(tf)
        val sim = { p: Profile, a: Agg, b: Agg -> simulate(data, p, tfMin, split, a, b, null) }
        val coarse = evaluateAll(grid, { f -> rep(0.35f, 0.30f, f, "Grille : ${(f * 100).toInt()} % (${grid.size} combinaisons)") }, sim)
        fun topSeeds(vararg lists: List<Pair<Profile, Double>>): List<Profile> =
            lists.flatMap { it }.filter { it.second > -500 }.sortedByDescending { it.second }
                .distinctBy { it.first }.take(3).map { it.first }

        val fine = topSeeds(coarse).let { seeds ->
            if (seeds.isEmpty()) emptyList<Pair<Profile, Double>>() else {
                val nb = seeds.flatMap { neighbors(it) }.distinct()
                evaluateAll(nb, { f -> rep(0.65f, 0.15f, f, "Affinage : ${(f * 100).toInt()} %") }, sim)
            }
        }
        val exits = topSeeds(coarse, fine).let { seeds ->
            if (seeds.isEmpty()) emptyList<Pair<Profile, Double>>() else {
                val ex = seeds.flatMap { exitVariants(it, tf) }.distinct()
                evaluateAll(ex, { f -> rep(0.80f, 0.07f, f, "Sorties : ${(f * 100).toInt()} %") }, sim)
            }
        }
        val filters = topSeeds(coarse, fine, exits).let { seeds ->
            if (seeds.isEmpty()) emptyList<Pair<Profile, Double>>() else {
                val fl = seeds.flatMap { filterVariants(it, tf) }.distinct()
                evaluateAll(fl, { f -> rep(0.87f, 0.08f, f, "Filtres : ${(f * 100).toInt()} %") }, sim)
            }
        }
        val best = (coarse + fine + exits + filters).filter { it.second > -500 }
            .distinctBy { it.first }.sortedByDescending { it.second }.take(8)

        rep(0.95f, 0.05f, 1f, "Calcul des statistiques…")
        val top = best.map { detailed(data, it.first, tfMin, split) }
        publish(BtTf(tf, data.size, bars, days, baseline, top, true))
    }

    private suspend fun runExpl(
        tf: String, optimize: Boolean, data: List<SymData>, tfMin: Int, split: Long,
        bars: Int, days: Double, idx: Int, count: Int, nSym: Int, cfg: SearchCfg,
    ) {
        fun rep(base: Float, span: Float, frac: Float, msg: String) {
            ui.update { it.copy(progress = ((idx + base + span * frac) / count).coerceIn(0f, 1f), message = "$tf · Explosion · $msg") }
        }
        rep(0.30f, 0.05f, 1f, "Test des réglages par défaut…")
        val baseline = detailedExpl(data, ExplProfile.default(), tfMin, split)
        if (!optimize) {
            publish(BtTf(tf, data.size, bars, days, baseline, emptyList(), false, "Explosion"))
            return
        }
        if (cfg.random) {
            val perSweep = max(100, cfg.combos / max(1, cfg.sweeps))
            val cands = randomSweep(
                data, nSym, cfg.sweeps, perSweep, Random(cfg.seed), { r -> randExpl(tfMin, r) },
                { p, sub, a, bb -> simulateExpl(sub, p, tfMin, split, a, bb, null) }
            ) { f, m -> rep(0.35f, 0.60f, f, m) }
            rep(0.95f, 0.05f, 1f, "Calcul des statistiques…")
            val top = cands.take(8).map { detailedExpl(data, it.p, tfMin, split).copy(robust = it.robust) }
            top.firstOrNull { it.validated }?.expl?.let { lastExpl[tf] = it }
            publish(BtTf(tf, data.size, bars, days, baseline, top, true, "Explosion", randInfo(cfg, perSweep, nSym, data.size)))
            return
        }
        val sim = { p: ExplProfile, a: Agg, b: Agg -> simulateExpl(data, p, tfMin, split, a, b, null) }
        val grid = explGrid(tfMin)
        val coarse = evaluateAll(grid, { f -> rep(0.35f, 0.40f, f, "Grille : ${(f * 100).toInt()} % (${grid.size} combinaisons)") }, sim)
        val seeds = coarse.filter { it.second > -500 }.sortedByDescending { it.second }.take(3).map { it.first }
        val fine = if (seeds.isEmpty()) emptyList<Pair<ExplProfile, Double>>() else {
            val nb = seeds.flatMap { explNeighbors(it) }.distinct()
            evaluateAll(nb, { f -> rep(0.75f, 0.20f, f, "Affinage : ${(f * 100).toInt()} %") }, sim)
        }
        val best = (coarse + fine).filter { it.second > -500 }.distinctBy { it.first }.sortedByDescending { it.second }.take(8)
        rep(0.95f, 0.05f, 1f, "Calcul des statistiques…")
        val top = best.map { detailedExpl(data, it.first, tfMin, split) }
        top.firstOrNull { it.validated }?.expl?.let { lastExpl[tf] = it }
        publish(BtTf(tf, data.size, bars, days, baseline, top, true, "Explosion"))
    }

    private fun detailedExpl(data: List<SymData>, p: ExplProfile, tfMin: Int, split: Long): BtResult {
        val a = Agg()
        val b = Agg()
        val rec = ArrayList<DoubleArray>()
        simulateExpl(data, p, tfMin, split, a, b, rec)
        return BtResult(Profiles.defaults(if (tfMin >= 60) "1h" else if (tfMin >= 30) "30m" else "15m"),
            stats(a, drawdown(rec, 0.0)), stats(b, drawdown(rec, 1.0)), score(a), p)
    }

    private fun publish(r: BtTf) = ui.update { it.copy(results = it.results + ("${r.strategy}|${r.tf}" to r)) }

    // ---------- Données ----------
    private suspend fun fetchHistory(rest: String, sym: String, tf: String, depth: Int): RawBars? = try {
        api.history(rest, sym, tf, depth)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        delay(1500) // limite de débit Binance : une seule nouvelle tentative
        try {
            api.history(rest, sym, tf, depth)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun load(tf: String, depth: Int, nSym: Int, mode: String, onProgress: (Float, String) -> Unit): List<SymData> {
        val s = store.flow.value
        val key = "$tf|$depth|$nSym|$mode|${s.realMarketData}|${s.minPrice}|${s.maxPrice}|${s.excluded}|${s.forced}|${s.minVolume24h}"
        cache[key]?.let { return it }

        val rest = if (s.realMarketData) Api.REAL_REST else Api.DEMO_REST
        onProgress(0f, "Sélection des jetons…")
        Universe.refreshDelistings(api)
        val excl = Universe.parseExcluded(s.excluded)
        val forcedSet = Universe.parseExcluded(s.forced)
        val pool = api.tickers(rest).filter { t ->
            val base = t.symbol.removeSuffix("USDT")
            t.symbol.endsWith("USDT") && base.isNotEmpty() &&
                Universe.eligible(base, excl, forcedSet) && (base in forcedSet || !Universe.looksStable(t)) &&
                t.quoteVolume >= s.minVolume24h &&
                (s.minPrice <= 0.0 || t.price >= s.minPrice) && (s.maxPrice <= 0.0 || t.price <= s.maxPrice)
        }
        val liquid = pool.sortedByDescending { it.quoteVolume }
        val movers = pool.sortedByDescending { (it.high - it.low) / max(it.price, 1e-12) }
        val picks = when (mode) {
            "Mouvementés" -> movers.take(nSym)
            "Mixte" -> (liquid.take(nSym / 2) + movers).distinctBy { it.symbol }.take(nSym)
            else -> liquid.take(nSym)
        }
        require(picks.isNotEmpty()) { "Aucun jeton éligible avec ces filtres (volume, prix, exclusions)" }

        val sem = Semaphore(4)
        val done = AtomicInteger(0)
        val out = coroutineScope {
            picks.map { t ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val d = fetchHistory(rest, t.symbol, tf, depth)
                        val k = done.incrementAndGet()
                        onProgress(k.toFloat() / picks.size, "Téléchargement de l'historique $k/${picks.size}")
                        d?.takeIf { it.c.size >= 200 }?.let { toSym(t.symbol, it) }
                    }
                }
            }.awaitAll()
        }.filterNotNull()
        require(out.isNotEmpty()) { "Historique indisponible (réseau ?)" }

        if (cache.size >= 3) cache.clear()
        cache[key] = out
        return out
    }

    private fun toSym(sym: String, r: RawBars): SymData {
        val n = r.c.size
        val gap = DoubleArray(n)
        val ext = DoubleArray(n)
        val vr = DoubleArray(n)
        var e7 = r.c[0]
        var e25 = r.c[0]
        for (i in 0 until n) {
            if (i > 0) {
                e7 = r.c[i] * BK7 + e7 * (1 - BK7)
                e25 = r.c[i] * BK25 + e25 * (1 - BK25)
            }
            gap[i] = (e7 - e25) / e25 * 100.0
            ext[i] = (r.c[i] / e25 - 1.0) * 100.0
            if (i >= 1) {
                val from = max(0, i - 20)
                var sum = 0.0
                for (k in from until i) sum += r.v[k]
                val avg = sum / (i - from)
                vr[i] = if (avg > 0) r.v[i] / avg else 0.0
            }
        }
        // ATR(14) et rapport de compression ATR / moyenne des 100 dernières valeurs
        val atr = DoubleArray(n)
        val comp = DoubleArray(n) { 9.9 }
        val tr = DoubleArray(n)
        for (i in 0 until n) {
            tr[i] = if (i == 0) r.h[0] - r.l[0] else maxOf(r.h[i] - r.l[i], abs(r.h[i] - r.c[i - 1]), abs(r.l[i] - r.c[i - 1]))
        }
        var s14 = 0.0
        for (i in 0 until n) {
            s14 += tr[i]
            if (i >= 14) s14 -= tr[i - 14]
            atr[i] = if (i >= 13) s14 / 14.0 else tr[i]
        }
        var s100 = 0.0
        for (i in 0 until n) {
            s100 += atr[i]
            if (i >= 100) s100 -= atr[i - 100]
            if (i >= 113 && s100 > 0) comp[i] = atr[i] / (s100 / 100.0)
        }
        return SymData(sym, r.t, r.o, r.h, r.l, r.c, gap, ext, vr, atr, comp)
    }

    // ---------- Simulation (mêmes règles que Engine.manage) ----------
    private fun simulate(
        data: List<SymData>, p: Profile, tfMin: Int, split: Long,
        a: Agg, b: Agg, rec: ArrayList<DoubleArray>?,
        detail: ArrayList<TradeDetail>? = null, diag: Diag? = null,
    ) {
        val coolBars = ceil(p.cooldownMin.toDouble() / tfMin).toInt()
        val conf = p.confirmBars.coerceIn(0, 3)
        val bh = p.breakHighBars.coerceIn(0, 6)
        for (d in data) {
            val n = d.c.size
            diag?.alloc(n)
            var calm = 0
            var armed = false
            var since = 0
            var dip = 0
            var lastStreak = 0
            var entryCalm = 0
            var inPos = false
            var entry = 0.0
            var peak = 0.0
            var peakP = 0.0
            var entryI = 0
            var lastExit = -1_000_000
            for (i in 1 until n) {
                val g = d.gap[i]
                if (diag != null && i >= 30 && g > diag.maxGap) diag.maxGap = g
                if (inPos) {
                    var exitP = Double.NaN
                    var why = ""
                    var stopLvl = 0.0
                    var stopWhy = ""
                    if (p.stopLossPct > 0) { stopLvl = entry * (1 - p.stopLossPct / 100.0); stopWhy = "Stop-loss" }
                    if (p.breakEvenPct > 0 && peakP >= entry * (1 + p.breakEvenPct / 100.0)) {
                        val l = entry * 1.001
                        if (l > stopLvl) { stopLvl = l; stopWhy = "Break-even" }
                    }
                    if (p.priceTrailPct > 0) {
                        val l = peakP * (1 - p.priceTrailPct / 100.0)
                        if (l > stopLvl) { stopLvl = l; stopWhy = "Stop suiveur" }
                    }
                    if (p.giveBackPct > 0 && peakP >= entry * (1 + GB_MIN_GAIN / 100.0)) {
                        val l = peakP - (peakP - entry) * p.giveBackPct / 100.0
                        if (l > stopLvl) { stopLvl = l; stopWhy = "Repli du gain" }
                    }
                    if (stopLvl > 0 && d.l[i] <= stopLvl) {
                        exitP = minOf(stopLvl, d.o[i])
                        why = stopWhy
                    }
                    var xi = i
                    if (exitP.isNaN()) {
                        if (g > peak) peak = g
                        val drop = max(p.exitDropPct, peak * p.trailPct / 100.0)
                        if (g < peak && (g <= 0.0 || g <= peak - drop)) {
                            if (i + 1 < n) { exitP = d.o[i + 1]; xi = i + 1 } else exitP = d.c[i]
                            why = "Écart EMA décroissant"
                        }
                    }
                    if (d.h[i] > peakP) peakP = d.h[i]
                    if (!exitP.isNaN()) {
                        book(d, entryI, entry, xi, exitP, why, entryCalm, split, a, b, rec, detail)
                        inPos = false
                        lastExit = i
                    }
                }
                dip = if (g < -p.calmGapPct) dip + 1 else 0
                if (abs(g) <= p.calmGapPct) {
                    calm++
                    since = 0
                    if (calm >= p.calmBars) {
                        if (!armed && diag != null) diag.armedEvents++
                        armed = true
                    }
                } else {
                    if (calm > 0) lastStreak = calm
                    calm = 0
                    if (armed) {
                        since++
                        if (since > 8 || dip >= DIP) armed = false
                    }
                }
                if (diag != null) {
                    diag.armedArr[i] = armed
                    diag.calmArr[i] = calm
                    diag.inPosArr[i] = inPos
                }
                if (!inPos && i >= 30 && i + 1 < n && armed && g >= p.entryGapPct && g > d.gap[i - 1]) {
                    if (i - lastExit <= coolBars) {
                        if (diag != null) { diag.blockedCool++; diag.blockArr[i] = 4 }
                    } else {
                        val extBad = p.maxExtPct > 0 && d.ext[i] > p.maxExtPct
                        val volBad = p.minVolRatio > 0 && d.vr[i] < p.minVolRatio
                        var confBad = false
                        for (k in 0 until conf) if (!(d.gap[i - k] > d.gap[i - k - 1])) confBad = true
                        if (bh > 0) {
                            var m = -Double.MAX_VALUE
                            for (k in 1..bh) if (d.c[i - k] > m) m = d.c[i - k]
                            if (!(d.c[i] > m)) confBad = true
                        }
                        if (extBad) {
                            if (diag != null) { diag.blockedExt++; diag.blockArr[i] = 1 }
                        } else if (volBad) {
                            if (diag != null) { diag.blockedVol++; diag.blockArr[i] = 2 }
                        } else if (confBad) {
                            if (diag != null) { diag.blockedConf++; diag.blockArr[i] = 3 }
                        } else {
                            entry = d.o[i + 1] * (1 + SLIP)
                            inPos = true
                            peak = g
                            peakP = entry
                            entryI = i + 1
                            entryCalm = lastStreak
                            armed = false
                        }
                    }
                }
            }
            if (inPos) book(d, entryI, entry, n - 1, d.c[n - 1], "Fin des données", entryCalm, split, a, b, rec, detail)
        }
    }

    private fun book(
        d: SymData, ei: Int, entry: Double, xi: Int, exitRaw: Double, why: String, calmLen: Int, split: Long,
        a: Agg, b: Agg, rec: ArrayList<DoubleArray>?, detail: ArrayList<TradeDetail>?,
    ) {
        val exit = exitRaw * (1 - SLIP)
        val net = (exit / entry - 1.0) * 100.0 - 2 * FEE_PCT
        val entryT = d.t[ei]
        val exitT = d.t[xi]
        val oos = entryT >= split
        if (oos) b.add(net) else a.add(net)
        rec?.add(doubleArrayOf(exitT.toDouble(), net, if (oos) 1.0 else 0.0))
        if (detail != null) {
            var hi = entry
            val end = minOf(d.c.size - 1, xi + 24)
            for (k in ei..end) if (d.h[k] > hi) hi = d.h[k]
            detail.add(TradeDetail(entryT, entry, exitT, exit, net, (hi / entry - 1.0) * 100.0, why, symbol = d.sym, calmLen = calmLen))
        }
    }

    /** Note d'une combinaison : espérance par trade × √(nombre de trades), pour ne pas favoriser un coup de chance. */
    private fun score(a: Agg): Double =
        if (a.n < MIN_TRADES) -1000.0 + a.n * 0.01 else (a.sum / a.n) * sqrt(a.n.toDouble())

    private fun stats(a: Agg, dd: Double) = Stats(
        trades = a.n,
        winRate = if (a.n == 0) 0.0 else a.w * 100.0 / a.n,
        totalPct = a.sum,
        avgPct = if (a.n == 0) 0.0 else a.sum / a.n,
        profitFactor = if (a.loss > 0) a.gain / a.loss else if (a.gain > 0) 99.0 else 0.0,
        maxDdPct = dd,
    )

    private fun drawdown(rec: List<DoubleArray>, flag: Double): Double {
        var eq = 0.0
        var pk = 0.0
        var mdd = 0.0
        for (x in rec.filter { it[2] == flag }.sortedBy { it[0] }) {
            eq += x[1]
            if (eq > pk) pk = eq
            mdd = max(mdd, pk - eq)
        }
        return mdd
    }

    private fun detailed(data: List<SymData>, p: Profile, tfMin: Int, split: Long): BtResult {
        val a = Agg()
        val b = Agg()
        val rec = ArrayList<DoubleArray>()
        simulate(data, p, tfMin, split, a, b, rec)
        return BtResult(p, stats(a, drawdown(rec, 0.0)), stats(b, drawdown(rec, 1.0)), score(a))
    }

    // ---------- Optimisation ----------
    private suspend fun <T> evaluateAll(
        combos: List<T>, onProgress: (Float) -> Unit, run: (T, Agg, Agg) -> Unit,
    ): List<Pair<T, Double>> = coroutineScope {
        if (combos.isEmpty()) return@coroutineScope emptyList<Pair<T, Double>>()
        val done = AtomicInteger(0)
        val total = combos.size
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val chunk = max(1, total / (cores * 4))
        combos.chunked(chunk).map { part ->
            async(Dispatchers.Default) {
                part.map { p ->
                    currentCoroutineContext().ensureActive()
                    val a = Agg()
                    val b = Agg()
                    run(p, a, b)
                    val c = done.incrementAndGet()
                    if (c % 20 == 0) onProgress(c.toFloat() / total)
                    p to score(a)
                }
            }
        }.awaitAll().flatten()
    }

    private fun r3(x: Double) = Math.round(x * 1000.0) / 1000.0

    // ---------- Recherche aléatoire : réglages tirés au hasard, jetons retirés à chaque balayage ----------
    private fun randInfo(cfg: SearchCfg, perSweep: Int, k: Int, poolSize: Int) =
        "Recherche aléatoire : ${cfg.sweeps * perSweep} combinaisons en ${cfg.sweeps} balayages ; chaque balayage tire " +
            "${minOf(k, poolSize)} jetons au hasard parmi $poolSize (graine ${cfg.seed}). Les meilleures sont ensuite recontrôlées " +
            "sur tous les jetons puis sur 8 autres tirages de jetons (robustesse)."

    private fun ru(r: Random, lo: Double, hi: Double) = lo + r.nextDouble() * (hi - lo)
    private fun rl(r: Random, lo: Double, hi: Double) = Math.exp(ru(r, Math.log(lo), Math.log(hi)))
    private fun r2(x: Double) = Math.round(x * 100.0) / 100.0

    /** Plages larges et absolues (indépendantes des valeurs par défaut) : calmes de 0,1 % à 4 % d'écart EMA, de 2 h à 4 jours. */
    private fun randProfile(b: Profile, tfMin: Int, r: Random): Profile {
        // Moitié des tirages dans la zone observée sur INIT (calmes de 0,8 à 3 % d'écart, 24 à 96 h), moitié sur toute la plage.
        val focus = r.nextBoolean()
        val calm = r3(if (focus) ru(r, 0.8, 3.0) else rl(r, 0.1, 4.0))
        val entry = r3(minOf(15.0, calm * rl(r, 1.5, 8.0)))
        val bars = max(2, Math.round((if (focus) ru(r, 24.0, 96.0) else rl(r, 2.0, 96.0)) * 60.0 / tfMin).toInt())
        val stop = if (r.nextInt(5) == 0) 0.0 else r3(rl(r, 1.0, 12.0))
        val priceTrail = if (r.nextInt(3) == 0) 0.0 else r3(rl(r, 1.0, 12.0))
        return b.copy(
            calmGapPct = calm, calmBars = bars, entryGapPct = entry,
            exitDropPct = r3(rl(r, 0.15, 6.0)), stopLossPct = stop,
            trailPct = listOf(0.0, 15.0, 20.0, 25.0, 35.0, 50.0, 70.0)[r.nextInt(7)],
            giveBackPct = listOf(0.0, 0.0, 10.0, 15.0, 20.0, 25.0, 30.0)[r.nextInt(7)],
            breakEvenPct = listOf(0.0, 1.0, 2.0, 3.0, 5.0)[r.nextInt(5)],
            priceTrailPct = priceTrail,
            maxExtPct = listOf(0.0, 3.0, 5.0, 8.0, 12.0)[r.nextInt(5)],
            minVolRatio = listOf(0.0, 1.5, 2.5, 4.0)[r.nextInt(4)],
            confirmBars = listOf(0, 2, 3)[r.nextInt(3)],
            breakHighBars = listOf(0, 3, 6)[r.nextInt(3)],
        )
    }

    private fun randExpl(tfMin: Int, r: Random) = ExplProfile(
        compRatio = r2(ru(r, 0.4, 1.0)),
        calmBars = max(3, Math.round(rl(r, 2.0, 96.0) * 60.0 / tfMin).toInt()),
        rangeMult = r2(ru(r, 1.5, 5.0)),
        volMin = listOf(0.0, 1.5, 2.0, 3.0, 4.0)[r.nextInt(5)],
        gapMin = listOf(0.0, 0.1, 0.2, 0.5)[r.nextInt(4)],
        trailMult = r2(ru(r, 2.0, 6.0)),
        timeStop = listOf(0, 8, 12, 24)[r.nextInt(4)],
        maxRiskPct = r2(ru(r, 4.0, 12.0)),
    )

    /**
     * Balayages : chacun tire un nouveau sous-ensemble de jetons et évalue un lot de réglages aléatoires dessus.
     * Les meilleurs de chaque balayage sont recontrôlés sur tout le panier (période d'optimisation seulement),
     * puis testés sur 8 autres tirages de jetons pour mesurer la robustesse. La période de validation reste intacte.
     */
    private suspend fun <T> randomSweep(
        pool: List<SymData>, kSub: Int, sweeps: Int, perSweep: Int, rnd: Random,
        gen: (Random) -> T,
        run: (T, List<SymData>, Agg, Agg) -> Unit,
        rep: (Float, String) -> Unit,
    ): List<Cand<T>> {
        val k = kSub.coerceIn(1, pool.size)
        val seeds = LinkedHashSet<T>()
        for (s in 0 until sweeps) {
            currentCoroutineContext().ensureActive()
            val sub = pool.shuffled(rnd).take(k)
            val combos = HashSet<T>()
            var tries = 0
            while (combos.size < perSweep && tries < perSweep * 3) { combos.add(gen(rnd)); tries++ }
            val res = evaluateAll(combos.toList(), { f ->
                rep(((s + f) / sweeps) * 0.80f, "Balayage ${s + 1}/$sweeps · ${sub.size} jetons tirés au hasard · ${(f * 100).toInt()} %")
            }) { p, a, b -> run(p, sub, a, b) }
            res.filter { it.second > -500 }.sortedByDescending { it.second }.take(40).forEach { seeds.add(it.first) }
        }
        if (seeds.isEmpty()) return emptyList()
        val glob = evaluateAll(seeds.toList(), { f -> rep(0.80f + 0.10f * f, "Contrôle sur tous les jetons : ${(f * 100).toInt()} %") }) { p, a, b ->
            run(p, pool, a, b)
        }
        val fin = glob.filter { it.second > -500 }.sortedByDescending { it.second }.take(30)
        val subs = List(8) { pool.shuffled(rnd).take(k) }
        val out = ArrayList<Cand<T>>()
        for ((i, f) in fin.withIndex()) {
            currentCoroutineContext().ensureActive()
            var ok = 0
            for (sub in subs) {
                val a = Agg()
                val b = Agg()
                run(f.first, sub, a, b)
                if (a.n >= 8 && a.sum / a.n > 0) ok++
            }
            val rob = ok / subs.size.toDouble()
            // Note ajustée : un bon score ne compte que s'il tient sur d'autres tirages de jetons.
            out.add(Cand(f.first, if (f.second > 0) f.second * (0.25 + 0.75 * rob) else f.second, rob))
            rep(0.90f + 0.10f * (i + 1) / fin.size, "Robustesse : ${i + 1}/${fin.size}")
        }
        return out.sortedByDescending { it.score }
    }

    /** Grille étendue autour des valeurs de référence de l'intervalle (≈ 1 500 combinaisons). */
    private fun grid(tf: String): List<Profile> {
        val b = Profiles.defaults(tf)
        val calms = listOf(0.5, 1.0, 2.0).map { b.calmGapPct * it } + listOf(1.0, 2.0, 3.0)
        val tfMin = TF_MIN[tf] ?: 15
        val bars = listOf(4, 12, 24, 48, 72).map { h -> max(2, h * 60 / tfMin) }.distinct()
        val entries = listOf(0.6, 1.0, 1.6, 2.0).map { b.entryGapPct * it } + listOf(2.0, 3.0, 5.0, 8.0)
        val exits = listOf(0.5, 0.75, 1.0, 1.5).map { b.exitDropPct * it }
        val stops = listOf(0.0, 0.67, 1.0, 1.5).map { b.stopLossPct * it }
        val out = ArrayList<Profile>()
        for (c in calms) for (nb in bars) for (e in entries) for (x in exits) for (s in stops) {
            if (e < c * 1.5) continue
            out.add(b.copy(calmGapPct = r3(c), calmBars = nb, entryGapPct = r3(e), exitDropPct = r3(x), stopLossPct = r3(s)))
        }
        return out
    }

    /** Voisinage fin d'une combinaison (±15 % sur chaque seuil, ±1 barre). */
    private fun neighbors(p: Profile): List<Profile> {
        val f = listOf(0.85, 1.0, 1.15)
        val out = ArrayList<Profile>()
        for (a in f) for (nb in listOf(max(2, Math.round(p.calmBars * 0.75).toInt()), p.calmBars, Math.round(p.calmBars * 1.25).toInt())) for (b in f) for (c in f) for (d in f) {
            if (nb < 2) continue
            val calm = r3(p.calmGapPct * a)
            val entry = r3(p.entryGapPct * b)
            if (entry < calm * 1.5) continue
            val stop = if (p.stopLossPct == 0.0) 0.0 else r3(p.stopLossPct * d)
            out.add(p.copy(calmGapPct = calm, calmBars = nb, entryGapPct = entry, exitDropPct = r3(p.exitDropPct * c), stopLossPct = stop))
        }
        return out
    }

    /** Étape sorties : suivi du pic, break-even, stop suiveur sur le prix (108 variantes). */
    private fun exitVariants(p: Profile, tf: String): List<Profile> {
        val b = Profiles.defaults(tf)
        val out = ArrayList<Profile>()
        for (t in listOf(0.0, 20.0, 35.0, 50.0)) for (be in listOf(0.0, b.breakEvenPct, b.breakEvenPct * 2)) {
            for (pt in listOf(0.0, b.stopLossPct * 0.8, b.stopLossPct * 1.2)) for (gb in listOf(0.0, 15.0, 20.0)) {
                out.add(p.copy(trailPct = t, breakEvenPct = be, priceTrailPct = r3(pt), giveBackPct = gb))
            }
        }
        return out
    }

    /** Étape filtres : extension, volume, hausse confirmée, cassure des clôtures (108 variantes). */
    private fun filterVariants(p: Profile, tf: String): List<Profile> {
        val b = Profiles.defaults(tf)
        val out = ArrayList<Profile>()
        for (ex in listOf(0.0, b.maxExtPct * 0.5, b.maxExtPct, b.maxExtPct * 1.5)) for (v in listOf(0.0, 1.5, 2.5)) {
            for (cf in listOf(0, 2, 3)) for (bh in listOf(0, 3, 6)) {
                out.add(p.copy(maxExtPct = ex, minVolRatio = v, confirmBars = cf, breakHighBars = bh))
            }
        }
        return out
    }
}
