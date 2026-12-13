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

private const val BK7 = 2.0 / 8.0
private const val BK25 = 2.0 / 26.0
private const val FEE_PCT = 0.10      // frais par côté (%)
private const val SLIP = 0.0005       // glissement par côté (fraction)
private const val MIN_TRADES = 25     // en dessous, une combinaison n'est pas jugée
private val TF_MIN = mapOf("15m" to 15, "30m" to 30, "1h" to 60)

data class Stats(
    val trades: Int, val winRate: Double, val totalPct: Double,
    val avgPct: Double, val profitFactor: Double, val maxDdPct: Double,
)

data class BtResult(val params: Profile, val inSample: Stats, val outSample: Stats, val score: Double) {
    /** Validé = rentable aussi sur la période non vue pendant l'optimisation. */
    val validated: Boolean get() = outSample.trades >= 8 && outSample.avgPct > 0 && inSample.avgPct > 0
}

data class BtTf(
    val tf: String, val symbols: Int, val barsPerSymbol: Int, val days: Double,
    val baseline: BtResult, val top: List<BtResult>, val optimized: Boolean,
)

/** Un trade simulé sur un jeton, avec le potentiel manqué ou capturé. */
data class TradeDetail(
    val entryT: Long, val entryP: Double, val exitT: Long, val exitP: Double,
    val netPct: Double, val runUpPct: Double, val reason: String,
)

data class TokenAnalysis(
    val symbol: String, val tf: String, val bars: Int, val days: Double, val params: Profile,
    val trades: List<TradeDetail>, val totalNetPct: Double,
    val calmPhases: Int, val maxGapPct: Double, val blockedExt: Int, val blockedVol: Int,
)

data class BtUi(
    val running: Boolean = false,
    val progress: Float = 0f,
    val message: String = "",
    val results: Map<String, BtTf> = emptyMap(),
    val analysis: TokenAnalysis? = null,
    val error: String? = null,
)

private class SymData(
    val sym: String, val t: LongArray, val o: DoubleArray, val h: DoubleArray, val l: DoubleArray,
    val c: DoubleArray, val gap: DoubleArray, val ext: DoubleArray, val vr: DoubleArray,
)

private class Agg {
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

private class Diag {
    var armedEvents = 0
    var maxGap = 0.0
    var blockedExt = 0
    var blockedVol = 0
}

/**
 * Backtest de la stratégie EMA7/EMA25 (mêmes règles que le scanner) et optimisation des seuils :
 * grille étendue, affinage local, puis réglage des options de sortie/filtres, avec validation hors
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

    fun start(tfs: List<String>, optimize: Boolean, depth: Int, nSymbols: Int) {
        if (job?.isActive == true) return
        ui.update { it.copy(running = true, progress = 0f, message = "Préparation…", error = null) }
        job = scope.launch {
            try {
                tfs.forEachIndexed { i, tf -> runTf(tf, optimize, depth, nSymbols, i, tfs.size) }
                ui.update { it.copy(running = false, progress = 1f, message = "Terminé") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(running = false, error = e.message ?: "Erreur inconnue") }
            }
        }
    }

    /** Rejoue la stratégie sur un seul jeton avec les seuils actuels de l'intervalle. */
    fun analyze(symbolRaw: String, tf: String, depth: Int) {
        if (job?.isActive == true) return
        ui.update { it.copy(running = true, progress = 0.1f, message = "Téléchargement de l'historique…", error = null, analysis = null) }
        job = scope.launch {
            try {
                val base = symbolRaw.trim().uppercase().replace("/", "")
                require(base.isNotEmpty()) { "Saisissez un jeton (ex. ALGO)" }
                val sym = if (base.endsWith("USDT")) base else base + "USDT"
                val rest = if (store.flow.value.realMarketData) Api.REAL_REST else Api.TEST_REST
                val raw = api.history(rest, sym, tf, depth)
                require(raw.c.size >= 100) { "Historique insuffisant pour $sym en $tf" }
                ui.update { it.copy(progress = 0.7f, message = "Simulation…") }

                val tfMin = TF_MIN[tf] ?: 15
                val d = toSym(sym, raw)
                val p = store.profileFor(tf)
                val agg = Agg()
                val other = Agg()
                val det = ArrayList<TradeDetail>()
                val diag = Diag()
                simulate(listOf(d), p, tfMin, Long.MAX_VALUE, agg, other, null, det, diag)
                val res = TokenAnalysis(
                    sym, tf, raw.c.size, raw.c.size * tfMin / 1440.0, p, det, agg.sum,
                    diag.armedEvents, diag.maxGap, diag.blockedExt, diag.blockedVol
                )
                ui.update { it.copy(running = false, progress = 1f, message = "Analyse de $sym terminée", analysis = res) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(running = false, error = e.message ?: "Erreur inconnue") }
            }
        }
    }

    // ---------- Orchestration ----------
    private suspend fun runTf(tf: String, optimize: Boolean, depth: Int, nSym: Int, idx: Int, count: Int) {
        val tfMin = TF_MIN[tf] ?: 15
        fun rep(base: Float, span: Float, frac: Float, msg: String) {
            ui.update { it.copy(progress = ((idx + base + span * frac) / count).coerceIn(0f, 1f), message = "$tf · $msg") }
        }

        val data = load(tf, depth, nSym) { f, m -> rep(0f, 0.30f, f, m) }
        var tMin = Long.MAX_VALUE
        var tMax = Long.MIN_VALUE
        data.forEach { tMin = minOf(tMin, it.t.first()); tMax = maxOf(tMax, it.t.last()) }
        val split = tMin + ((tMax - tMin) * 0.7).toLong()
        val bars = data.map { it.c.size }.average().toInt()
        val days = bars * tfMin / 1440.0

        rep(0.30f, 0.05f, 1f, "Test des seuils actuels…")
        val baseline = detailed(data, store.profileFor(tf), tfMin, split)
        if (!optimize) {
            publish(BtTf(tf, data.size, bars, days, baseline, emptyList(), false))
            return
        }

        val grid = grid(tf)
        val coarse = evaluateAll(data, grid, tfMin, split) { f ->
            rep(0.35f, 0.35f, f, "Grille : ${(f * 100).toInt()} % (${grid.size} combinaisons)")
        }
        val seeds = coarse.filter { it.second > -500 }.sortedByDescending { it.second }.take(3).map { it.first }
        val fine = if (seeds.isEmpty()) emptyList() else {
            val nb = seeds.flatMap { neighbors(it) }.distinct()
            evaluateAll(data, nb, tfMin, split) { f -> rep(0.70f, 0.15f, f, "Affinage : ${(f * 100).toInt()} %") }
        }
        val seeds2 = (coarse + fine).filter { it.second > -500 }.sortedByDescending { it.second }
            .distinctBy { it.first }.take(3).map { it.first }
        val extra = if (seeds2.isEmpty()) emptyList() else {
            val ex = seeds2.flatMap { extras(it, tf) }.distinct()
            evaluateAll(data, ex, tfMin, split) { f -> rep(0.85f, 0.10f, f, "Sortie et filtres : ${(f * 100).toInt()} %") }
        }
        val best = (coarse + fine + extra).filter { it.second > -500 }
            .distinctBy { it.first }.sortedByDescending { it.second }.take(8)

        rep(0.95f, 0.05f, 1f, "Calcul des statistiques…")
        val top = best.map { detailed(data, it.first, tfMin, split) }
        publish(BtTf(tf, data.size, bars, days, baseline, top, true))
    }

    private fun publish(r: BtTf) = ui.update { it.copy(results = it.results + (r.tf to r)) }

    // ---------- Données ----------
    private suspend fun load(tf: String, depth: Int, nSym: Int, onProgress: (Float, String) -> Unit): List<SymData> {
        val s = store.flow.value
        val key = "$tf|$depth|$nSym|${s.realMarketData}|${s.minPrice}|${s.maxPrice}|${s.excluded}|${s.minVolume24h}"
        cache[key]?.let { return it }

        val rest = if (s.realMarketData) Api.REAL_REST else Api.TEST_REST
        onProgress(0f, "Sélection des jetons…")
        val rules = api.testnetRules()
        val excl = Universe.parseExcluded(s.excluded)
        val picks = api.tickers(rest).filter { t ->
            val r = rules[t.symbol]
            r != null && Universe.eligible(r.base, excl) && !Universe.looksStable(t) &&
                t.quoteVolume >= s.minVolume24h &&
                (s.minPrice <= 0.0 || t.price >= s.minPrice) && (s.maxPrice <= 0.0 || t.price <= s.maxPrice)
        }.sortedByDescending { it.quoteVolume }.take(nSym)
        require(picks.isNotEmpty()) { "Aucun jeton éligible avec ces filtres (volume, prix, exclusions)" }

        val sem = Semaphore(4)
        val done = AtomicInteger(0)
        val out = coroutineScope {
            picks.map { t ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val d = try {
                            api.history(rest, t.symbol, tf, depth)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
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
        return SymData(sym, r.t, r.o, r.h, r.l, r.c, gap, ext, vr)
    }

    // ---------- Simulation (mêmes règles que Engine.manage) ----------
    private fun simulate(
        data: List<SymData>, p: Profile, tfMin: Int, split: Long,
        a: Agg, b: Agg, rec: ArrayList<DoubleArray>?,
        detail: ArrayList<TradeDetail>? = null, diag: Diag? = null,
    ) {
        val coolBars = ceil(p.cooldownMin.toDouble() / tfMin).toInt()
        for (d in data) {
            val n = d.c.size
            var calm = 0
            var armed = false
            var since = 0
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
                    val be = p.breakEvenPct > 0 && peakP >= entry * (1 + p.breakEvenPct / 100.0)
                    val stopLvl = when {
                        be -> entry * 1.001
                        p.stopLossPct > 0 -> entry * (1 - p.stopLossPct / 100.0)
                        else -> 0.0
                    }
                    if (stopLvl > 0 && d.l[i] <= stopLvl) {
                        exitP = minOf(stopLvl, d.o[i])
                        why = if (be) "Break-even" else "Stop-loss"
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
                        book(d, entryI, entry, xi, exitP, why, split, a, b, rec, detail)
                        inPos = false
                        lastExit = i
                    }
                }
                if (abs(g) <= p.calmGapPct) {
                    calm++
                    since = 0
                    if (calm >= p.calmBars) {
                        if (!armed && diag != null) diag.armedEvents++
                        armed = true
                    }
                } else {
                    calm = 0
                    if (armed) {
                        since++
                        if (since > 8 || g < -p.calmGapPct) armed = false
                    }
                }
                if (!inPos && i >= 30 && i + 1 < n && armed && g >= p.entryGapPct &&
                    g > d.gap[i - 1] && i - lastExit > coolBars
                ) {
                    val extBad = p.maxExtPct > 0 && d.ext[i] > p.maxExtPct
                    val volBad = p.minVolRatio > 0 && d.vr[i] < p.minVolRatio
                    if (extBad) {
                        diag?.let { it.blockedExt++ }
                    } else if (volBad) {
                        diag?.let { it.blockedVol++ }
                    } else {
                        entry = d.o[i + 1] * (1 + SLIP)
                        inPos = true
                        peak = g
                        peakP = entry
                        entryI = i + 1
                        armed = false
                    }
                }
            }
            if (inPos) book(d, entryI, entry, n - 1, d.c[n - 1], "Fin des données", split, a, b, rec, detail)
        }
    }

    private fun book(
        d: SymData, ei: Int, entry: Double, xi: Int, exitRaw: Double, why: String, split: Long,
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
            detail.add(TradeDetail(entryT, entry, exitT, exit, net, (hi / entry - 1.0) * 100.0, why))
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
    private suspend fun evaluateAll(
        data: List<SymData>, combos: List<Profile>, tfMin: Int, split: Long, onProgress: (Float) -> Unit,
    ): List<Pair<Profile, Double>> = coroutineScope {
        if (combos.isEmpty()) return@coroutineScope emptyList<Pair<Profile, Double>>()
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
                    simulate(data, p, tfMin, split, a, b, null)
                    val c = done.incrementAndGet()
                    if (c % 20 == 0) onProgress(c.toFloat() / total)
                    p to score(a)
                }
            }
        }.awaitAll().flatten()
    }

    private fun r3(x: Double) = Math.round(x * 1000.0) / 1000.0

    /** Grille étendue autour des valeurs de référence de l'intervalle (≈ 1 500 combinaisons). */
    private fun grid(tf: String): List<Profile> {
        val b = Profiles.defaults(tf)
        val calms = listOf(0.5, 0.75, 1.0, 1.5, 2.0).map { b.calmGapPct * it }
        val bars = listOf(4, 6, 8, 12)
        val entries = listOf(0.6, 0.8, 1.0, 1.25, 1.6, 2.0).map { b.entryGapPct * it }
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
        for (a in f) for (nb in listOf(p.calmBars - 1, p.calmBars, p.calmBars + 1)) for (b in f) for (c in f) for (d in f) {
            if (nb < 2) continue
            val calm = r3(p.calmGapPct * a)
            val entry = r3(p.entryGapPct * b)
            if (entry < calm * 1.5) continue
            val stop = if (p.stopLossPct == 0.0) 0.0 else r3(p.stopLossPct * d)
            out.add(p.copy(calmGapPct = calm, calmBars = nb, entryGapPct = entry, exitDropPct = r3(p.exitDropPct * c), stopLossPct = stop))
        }
        return out
    }

    /** Variantes des options de sortie (suivi du pic, break-even) et des filtres (extension, volume). */
    private fun extras(p: Profile, tf: String): List<Profile> {
        val b = Profiles.defaults(tf)
        val out = ArrayList<Profile>()
        for (t in listOf(0.0, 25.0, 35.0, 50.0)) for (be in listOf(0.0, b.breakEvenPct, b.breakEvenPct * 2)) {
            for (ex in listOf(0.0, b.maxExtPct, b.maxExtPct * 1.5)) for (v in listOf(0.0, 1.5, 2.5)) {
                out.add(p.copy(trailPct = t, breakEvenPct = be, maxExtPct = ex, minVolRatio = v))
            }
        }
        return out
    }
}
