package com.calmbreakout

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private const val MOVE_WINDOW = 12
private val MOVE_PCT = mapOf("15m" to 6.0, "30m" to 8.5, "1h" to 12.0) // grosse envolée à repérer

private fun f2(x: Double, d: Int = 2) = String.format(java.util.Locale.US, "%.$d" + "f", x)

fun describeQ(p: QProfile, tfMin: Int = 60): String {
    val sc = sqrt(tfMin / 60.0)
    return "boîte de calme ${f2(p.calmHours, 0)} h, amplitude ≤ ${f2(p.boxPct * sc, 1)} % · clôture ≥ ${f2(p.breakPct * sc, 1)} % au-dessus · " +
        "bougie ≥ ${f2(p.rangeMult, 1)}× celles de la boîte · volume ≥ ${f2(p.volMin, 1)}× · " +
        (if (p.momBars > 0) "momentum ≥ ${f2(p.momPct * sc, 1)} % en ${p.momBars} bougies · " else "") + "pas de poursuite au-delà de ${f2(p.chasePct * sc, 0)} % · " +
        "risque max ${f2(p.maxRiskPct * sc, 0)} % · après +1 R on rend au plus ${f2(p.giveBack * 100, 0)} % du gain · sortie si +1 R absent après ${p.timeStop} bougies"
}

data class QStats(
    val trades: Int, val winRate: Double, val totalR: Double, val avgR: Double, val profitFactor: Double,
    val maxDdR: Double, val avgWinR: Double, val avgLossR: Double, val bestR: Double,
) {
    /** Combien de pertes moyennes un gain moyen compense. */
    val payoff: Double get() = if (avgLossR > 0) avgWinR / avgLossR else 0.0
    /** Combien de pertes moyennes le meilleur trade compense à lui seul. */
    val bestCovers: Double get() = if (avgLossR > 0) bestR / avgLossR else 0.0
    val totalWithoutBestR: Double get() = totalR - bestR
}

data class QResult(val profile: QProfile, val inSample: QStats, val outSample: QStats, val all: QStats) {
    /** Validé = rentable aussi sur la période récente, non utilisée pour choisir les réglages. */
    val validated: Boolean get() = inSample.trades >= 3 && outSample.trades >= 2 && inSample.avgR > 0 && outSample.avgR > 0
}

data class QRun(
    val tf: String, val symbols: Int, val barsPerSymbol: Int, val days: Double, val results: List<QResult>,
)

/** Un trade simulé sur un jeton. */
data class TradeDetail(
    val entryT: Long, val entryP: Double, val exitT: Long, val exitP: Double,
    val netPct: Double, val runUpPct: Double, val reason: String, val rMult: Double = 0.0,
    val riskPct: Double = 0.0, val symbol: String = "", val boxBars: Int = 0,
)

/** Une grosse hausse repérée dans l'historique, prise ou non, avec la raison. */
data class MissedMove(val t: Long, val runUpPct: Double, val taken: Boolean, val reason: String)

data class TokenAnalysis(
    val symbol: String, val tf: String, val preset: String, val bars: Int, val days: Double,
    val paramsText: String, val trades: List<TradeDetail>, val totalR: Double,
    val summary: String, val hint: String, val moves: List<MissedMove>, val moveThresholdPct: Double,
)

data class BtUi(
    val running: Boolean = false,
    val progress: Float = 0f,
    val message: String = "",
    val result: QRun? = null,
    val analysis: TokenAnalysis? = null,
    val error: String? = null,
)

/**
 * Backtest de la stratégie Qualité : trois réglages fixes (Strict, Équilibré, Souple), aucune optimisation.
 * Validation sur les 30 % de données les plus récentes. Résultats en R.
 */
class Backtester(private val api: Api, private val store: SettingsStore) {

    val ui = MutableStateFlow(BtUi())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val cache = HashMap<String, List<SymData>>()

    private class RunCtx(val data: List<SymData>, val tfMin: Int, val split: Long)
    private var lastRun: RunCtx? = null

    fun cancel() {
        job?.cancel()
        ui.update { it.copy(running = false, message = "Annulé") }
    }

    fun start(tf: String, depth: Int, nSymbols: Int) {
        if (job?.isActive == true) return
        ui.update { it.copy(running = true, progress = 0f, message = "Préparation…", error = null) }
        job = scope.launch {
            try {
                val tfMin = tfMinutes(tf)
                val data = load(tf, depth, nSymbols) { f, m -> ui.update { it.copy(progress = f * 0.8f, message = m) } }
                var tMin = Long.MAX_VALUE
                var tMax = Long.MIN_VALUE
                data.forEach { tMin = min(tMin, it.t.first()); tMax = max(tMax, it.t.last()) }
                val split = tMin + ((tMax - tMin) * 0.7).toLong()
                val bars = data.map { it.c.size }.average().toInt()
                lastRun = RunCtx(data, tfMin, split)
                ui.update { it.copy(progress = 0.85f, message = "Simulation des 3 réglages…") }
                val results = QProfile.PRESETS.map { detailed(data, it, tfMin, split) }
                ui.update {
                    it.copy(
                        running = false, progress = 1f, message = "Terminé",
                        result = QRun(tf, data.size, bars, bars * tfMin / 1440.0, results)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(running = false, error = e.message ?: "Erreur inconnue") }
            }
        }
    }

    /** CSV des trades d'un réglage, à partir des données déjà téléchargées. */
    fun tradesCsv(presetIndex: Int): String? {
        val ctx = lastRun ?: return null
        val p = QProfile.PRESETS.getOrNull(presetIndex) ?: return null
        val det = ArrayList<TradeDetail>()
        simulateQ(ctx.data, p, ctx.tfMin, ctx.split, QAgg(), QAgg(), null, det, null)
        return tradesToCsv(det, ctx.split)
    }

    /** Rejoue un réglage sur un seul jeton et explique, pour chaque grosse hausse, pourquoi elle a été prise ou ratée. */
    fun analyze(symbolRaw: String, tf: String, depth: Int, presetIndex: Int) {
        if (job?.isActive == true) return
        ui.update { it.copy(running = true, progress = 0.1f, message = "Téléchargement de l'historique…", error = null, analysis = null) }
        job = scope.launch {
            try {
                val base = symbolRaw.trim().uppercase().replace("/", "")
                require(base.isNotEmpty()) { "Saisissez un jeton (ex. INIT)" }
                val sym = if (base.endsWith("USDT")) base else base + "USDT"
                val rest = if (store.flow.value.realMarketData) Api.REAL_REST else Api.DEMO_REST
                val raw = api.history(rest, sym, tf, depth)
                require(raw.c.size >= 200) { "Historique insuffisant pour $sym en $tf" }
                ui.update { it.copy(progress = 0.7f, message = "Simulation…") }

                val p = QProfile.PRESETS[presetIndex.coerceIn(0, QProfile.PRESETS.size - 1)]
                val tfMin = tfMinutes(tf)
                val d = toSymData(sym, raw)
                val agg = QAgg()
                val det = ArrayList<TradeDetail>()
                val diag = QDiag()
                simulateQ(listOf(d), p, tfMin, Long.MAX_VALUE, agg, QAgg(), null, det, diag)
                val thr = MOVE_PCT[tf] ?: 12.0
                val moves = findMoves(d, det, diag, p, thr, tfMin)
                val c = diag.counts
                val summary = "${diag.signals} signal(s) · cassures candidates refusées : boîte trop large ${c[Why.WIDE_BOX]}, " +
                    "clôture trop basse ${c[Why.WEAK_BREAK]}, bougie trop petite ${c[Why.SMALL_RANGE]}, volume ${c[Why.LOW_VOLUME]}, momentum ${c[Why.LOW_MOMENTUM]}, " +
                    "mèche haute ${c[Why.WEAK_CLOSE]}, poursuite ${c[Why.CHASE]}, risque ${c[Why.RISK_BIG] + c[Why.RISK_SMALL]}"
                val hint = if (diag.signals == 0) "Aucun trade avec le réglage « ${p.name} » : voir les raisons ci-dessous pour chaque grosse hausse."
                else ""
                val res = TokenAnalysis(
                    sym, tf, p.name, raw.c.size, raw.c.size * tfMin / 1440.0, describeQ(p, tfMin), det, agg.sum, summary, hint, moves, thr
                )
                ui.update { it.copy(running = false, progress = 1f, message = "Analyse de $sym terminée", analysis = res) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(running = false, error = e.message ?: "Erreur inconnue") }
            }
        }
    }

    private fun findMoves(d: SymData, trades: List<TradeDetail>, diag: QDiag, p: QProfile, thr: Double, tfMin: Int): List<MissedMove> {
        val out = ArrayList<MissedMove>()
        val n = d.c.size
        val sc = sqrt(tfMin / 60.0)
        var i = 30
        while (i < n - MOVE_WINDOW) {
            var hi = d.c[i]
            for (k in i + 1..i + MOVE_WINDOW) if (d.h[k] > hi) hi = d.h[k]
            val up = (hi / d.c[i] - 1.0) * 100.0
            if (up >= thr) {
                val t0 = d.t[max(0, i - 3)]
                val t1 = d.t[i + MOVE_WINDOW]
                val taken = trades.firstOrNull { it.entryT in t0..t1 }
                val reason: String
                if (taken != null) {
                    reason = "Trade pris : ${f2(taken.rMult, 1)} R (${f2(taken.netPct, 1)} % net, risque ${f2(taken.riskPct, 1)} %)"
                } else if (diag.inPosArr[i]) {
                    reason = "Position déjà ouverte"
                } else {
                    // On retient la condition la plus avancée atteinte par une bougie candidate autour du départ.
                    var code = 0
                    var at = i + 1
                    for (k in max(1, i - 2)..min(n - 1, i + 4)) {
                        if (diag.blockArr[k] > code) { code = diag.blockArr[k]; at = k }
                    }
                    reason = when (code) {
                        Why.WIDE_BOX -> "Pas de boîte de calme : amplitude de ${f2(diag.boxArr[at], 1)} % avant la bougie (max ${f2(p.boxPct * sc, 1)} % sur ${f2(p.calmHours, 0)} h)"
                        Why.SMALL_RANGE -> "Bougie seulement ${f2(diag.rangeArr[at], 1)}× celles de la boîte (min ${f2(p.rangeMult, 1)}×)"
                        Why.LOW_VOLUME -> "Volume ${f2(d.vr[at], 1)}× la moyenne (min ${f2(p.volMin, 1)}×)"
                        Why.LOW_MOMENTUM -> "Cassure trop lente : +${f2(diag.momArr[at], 1)} % en ${p.momBars} bougies (min ${f2(p.momPct * sc, 1)} %)"
                        0 -> "Aucune bougie verte de cassure exploitable au départ de la hausse"
                        else -> (Why.LABELS[code] ?: "refusée").replaceFirstChar { it.uppercase() }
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

    /** Jetons les plus échangés : pas de tri sur l'amplitude du jour, qui favoriserait les jetons déjà partis. */
    private suspend fun load(tf: String, depth: Int, nSym: Int, onProgress: (Float, String) -> Unit): List<SymData> {
        val s = store.flow.value
        val key = "$tf|$depth|$nSym|${s.realMarketData}|${s.minPrice}|${s.maxPrice}|${s.excluded}|${s.forced}|${s.minVolume24h}"
        cache[key]?.let { return it }

        val rest = if (s.realMarketData) Api.REAL_REST else Api.DEMO_REST
        onProgress(0f, "Sélection des jetons…")
        Universe.refreshDelistings(api)
        val excl = Universe.parseExcluded(s.excluded)
        val forcedSet = Universe.parseExcluded(s.forced)
        val picks = api.tickers(rest).filter { t ->
            val base = t.symbol.removeSuffix("USDT")
            t.symbol.endsWith("USDT") && base.isNotEmpty() &&
                Universe.eligible(base, excl, forcedSet) && (base in forcedSet || !Universe.looksStable(t)) &&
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
                        val d = fetchHistory(rest, t.symbol, tf, depth)
                        val k = done.incrementAndGet()
                        onProgress(k.toFloat() / picks.size, "Téléchargement de l'historique $k/${picks.size}")
                        d?.takeIf { it.c.size >= 200 }?.let { toSymData(t.symbol, it) }
                    }
                }
            }.awaitAll()
        }.filterNotNull()
        require(out.isNotEmpty()) { "Historique indisponible (réseau ?)" }

        if (cache.size >= 3) cache.clear()
        cache[key] = out
        return out
    }

    // ---------- Statistiques ----------
    private fun stats(a: QAgg, dd: Double) = QStats(
        trades = a.n,
        winRate = if (a.n == 0) 0.0 else a.w * 100.0 / a.n,
        totalR = a.sum,
        avgR = if (a.n == 0) 0.0 else a.sum / a.n,
        profitFactor = if (a.loss > 0) a.gain / a.loss else if (a.gain > 0) 99.0 else 0.0,
        maxDdR = dd,
        avgWinR = if (a.w == 0) 0.0 else a.gain / a.w,
        avgLossR = if (a.n - a.w == 0) 0.0 else a.loss / (a.n - a.w),
        bestR = a.best,
    )

    private fun drawdown(rec: List<DoubleArray>, flag: Double?): Double {
        var eq = 0.0
        var pk = 0.0
        var mdd = 0.0
        for (x in rec.filter { flag == null || it[2] == flag }.sortedBy { it[0] }) {
            eq += x[1]
            if (eq > pk) pk = eq
            mdd = max(mdd, pk - eq)
        }
        return mdd
    }

    private fun detailed(data: List<SymData>, p: QProfile, tfMin: Int, split: Long): QResult {
        val a = QAgg()
        val b = QAgg()
        val rec = ArrayList<DoubleArray>()
        simulateQ(data, p, tfMin, split, a, b, rec)
        val all = QAgg().also {
            it.n = a.n + b.n; it.w = a.w + b.w; it.sum = a.sum + b.sum
            it.gain = a.gain + b.gain; it.loss = a.loss + b.loss; it.best = max(a.best, b.best)
        }
        return QResult(p, stats(a, drawdown(rec, 0.0)), stats(b, drawdown(rec, 1.0)), stats(all, drawdown(rec, null)))
    }
}
