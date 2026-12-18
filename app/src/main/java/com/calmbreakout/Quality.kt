package com.calmbreakout

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Stratégie « Qualité » : très peu de trades, chacun visant une grosse envolée (modèles INIT et ALGO).
 *
 *  1. Boîte de calme : sur les N dernières bougies (durée en heures), le prix reste dans une boîte étroite
 *     (haut − bas ≤ boxPct). C'est la phase plate où EMA7, EMA25 et EMA99 sont enchevêtrées.
 *  2. Cassure : une bougie verte clôture au-dessus du haut de la boîte, avec une amplitude bien supérieure
 *     à celle des bougies de la boîte, un volume élevé et une clôture près de son plus haut.
 *  3. Momentum : la cassure doit être rapide. La clôture a gagné au moins momPct sur les momBars dernières
 *     bougies. C'est le feu vert : sans lui, aucun ordre.
 *  4. Pas de poursuite : on refuse si le prix a déjà trop grimpé au-dessus de la boîte.
 *  5. Risque : stop sous le bas de la bougie de cassure ; résultat mesuré en R (1 R = le risque pris).
 *  6. Sortie : on laisse courir. Dès +1 R, le stop monte et ne rend qu'une fraction du gain maximal.
 *     Si +1 R n'est pas atteint dans le délai, on sort.
 *
 * Les valeurs en % sont données pour 1 h ; elles sont ajustées à l'intervalle (racine du temps).
 */
data class QProfile(
    val name: String,
    val calmHours: Double,   // durée de la boîte de calme
    val boxPct: Double,      // amplitude maximale de la boîte, en %
    val breakPct: Double,    // la clôture dépasse le haut de la boîte d'au moins ce %
    val rangeMult: Double,   // amplitude de la bougie >= rangeMult x amplitude moyenne des bougies de la boîte
    val volMin: Double,      // volume >= volMin x moyenne des 20 bougies précédentes
    val chasePct: Double,    // refus si la clôture est à plus de ce % au-dessus de la boîte
    val maxRiskPct: Double,  // refus si le stop initial est plus loin que ce % de l'entrée
    val giveBack: Double,    // part du gain maximal que la sortie peut rendre (après +1 R)
    val timeStop: Int,       // sortie si +1 R n'est pas atteint après ce nombre de bougies
    val momBars: Int,        // filtre de momentum : nombre de bougies mesurées (0 = désactivé)
    val momPct: Double,      // hausse minimale de la clôture sur ces bougies, en %
) {
    companion object {
        val PRESETS = listOf(
            QProfile("Strict", 24.0, 8.0, 2.0, 4.0, 4.0, 10.0, 8.0, 0.35, 8, 2, 5.0),
            QProfile("Équilibré", 18.0, 11.0, 1.5, 3.0, 3.0, 14.0, 9.0, 0.40, 10, 3, 4.0),
            QProfile("Souple", 12.0, 15.0, 1.0, 2.5, 2.0, 20.0, 10.0, 0.45, 12, 3, 3.0),
        )
    }
}

internal const val FEE_PCT = 0.10      // frais par côté (%)
internal const val SLIP = 0.0005       // glissement par côté (fraction)
internal const val GB_MIN_GAIN = 1.0   // utilisé par le scanner en direct (repli du gain)
private const val MIN_RISK = 0.006     // stop trop serré (< 0,6 %) : les frais mangent tout
private const val COOLDOWN = 6         // bougies d'attente après une sortie

fun tfMinutes(tf: String): Int = when (tf) { "30m" -> 30; "1h" -> 60; else -> 15 }

/** Bougies d'un jeton et ratio de volume (volume / moyenne des 20 précédentes). */
internal class SymData(
    val sym: String, val t: LongArray, val o: DoubleArray, val h: DoubleArray, val l: DoubleArray,
    val c: DoubleArray, val vr: DoubleArray,
)

internal fun toSymData(sym: String, r: RawBars): SymData {
    val n = r.c.size
    val vr = DoubleArray(n)
    var sum = 0.0
    for (i in 0 until n) {
        if (i >= 1) {
            val cnt = min(i, 20)
            vr[i] = if (sum > 0) r.v[i] / (sum / cnt) else 0.0
        }
        sum += r.v[i]
        if (i >= 20) sum -= r.v[i - 20]
    }
    return SymData(sym, r.t, r.o, r.h, r.l, r.c, vr)
}

/** Cumul de résultats en R. */
internal class QAgg {
    var n = 0
    var w = 0
    var sum = 0.0
    var gain = 0.0
    var loss = 0.0
    var best = 0.0
    fun add(x: Double) {
        n++
        sum += x
        if (x > 0) { w++; gain += x; if (x > best) best = x } else loss -= x
    }
}

/** Raison pour laquelle une bougie de cassure candidate a été refusée (pour l'analyse d'un jeton). */
internal object Why {
    const val NONE = 0
    const val WIDE_BOX = 1
    const val WEAK_BREAK = 2
    const val SMALL_RANGE = 3
    const val LOW_VOLUME = 4
    const val LOW_MOMENTUM = 5
    const val WEAK_CLOSE = 6
    const val CHASE = 7
    const val RISK_BIG = 8
    const val RISK_SMALL = 9
    val LABELS = mapOf(
        WIDE_BOX to "pas de boîte de calme (le prix a trop bougé avant)",
        WEAK_BREAK to "clôture pas assez au-dessus du haut de la boîte",
        SMALL_RANGE to "bougie trop petite par rapport aux bougies de la boîte",
        LOW_VOLUME to "volume insuffisant",
        LOW_MOMENTUM to "momentum insuffisant : cassure trop lente",
        WEAK_CLOSE to "clôture trop loin du plus haut (grosse mèche)",
        CHASE to "prix déjà trop loin au-dessus de la boîte",
        RISK_BIG to "stop trop éloigné (risque trop grand)",
        RISK_SMALL to "stop trop proche (frais trop lourds)",
    )
}

internal class QDiag {
    var blockArr = IntArray(0)
    var inPosArr = BooleanArray(0)
    var boxArr = DoubleArray(0)   // amplitude de la boîte en % avant chaque bougie
    var rangeArr = DoubleArray(0) // amplitude de la bougie / amplitude moyenne de la boîte
    var momArr = DoubleArray(0)   // hausse de la clôture sur les dernières bougies, en %
    val counts = IntArray(10)
    var signals = 0
    fun alloc(n: Int) {
        blockArr = IntArray(n)
        inPosArr = BooleanArray(n)
        boxArr = DoubleArray(n)
        rangeArr = DoubleArray(n)
        momArr = DoubleArray(n)
    }
}

internal fun simulateQ(
    data: List<SymData>, p: QProfile, tfMin: Int, split: Long,
    a: QAgg, b: QAgg, rec: ArrayList<DoubleArray>?,
    detail: ArrayList<TradeDetail>? = null, diag: QDiag? = null,
) {
    val sc = sqrt(tfMin / 60.0)
    val boxMax = p.boxPct * sc / 100.0
    val breakMin = p.breakPct * sc / 100.0
    val chaseMax = p.chasePct * sc / 100.0
    val riskCap = p.maxRiskPct * sc / 100.0
    val momMin = p.momPct * sc / 100.0
    val nBox = max(4, ceil(p.calmHours * 60.0 / tfMin).toInt())
    val momN = p.momBars.coerceIn(0, 6).coerceAtMost(nBox)
    for (d in data) {
        val n = d.c.size
        diag?.alloc(n)
        var inPos = false
        var entryP = 0.0
        var stop = 0.0
        var initStop = 0.0
        var risk = 0.0
        var entryI = 0
        var hh = 0.0
        var lastExit = -1000
        var boxBars = 0
        for (i in 1 until n) {
            if (inPos) {
                var exitP = Double.NaN
                var why = ""
                if (d.l[i] <= stop) {
                    exitP = min(stop, d.o[i])
                    why = if (stop > initStop * 1.0000001) "Repli du gain" else "Stop initial"
                } else {
                    if (d.h[i] > hh) hh = d.h[i]
                    if (hh >= entryP * (1 + risk)) {
                        val t = max(entryP * 1.001, hh - p.giveBack * (hh - entryP))
                        if (t > stop) stop = t
                    } else if (p.timeStop > 0 && i - entryI + 1 >= p.timeStop) {
                        exitP = d.c[i]
                        why = "Temps écoulé"
                    }
                }
                if (!exitP.isNaN()) {
                    bookQ(d, entryI, entryP, i, exitP, why, risk, boxBars, split, a, b, rec, detail)
                    inPos = false
                    lastExit = i
                }
            }
            if (diag != null) diag.inPosArr[i] = inPos

            // Bougie de cassure candidate : verte et clôturant au-dessus de l'ouverture
            if (inPos || i < nBox + 1 || i + 1 >= n || i - lastExit <= COOLDOWN) continue
            val range = d.h[i] - d.l[i]
            if (range <= 0 || d.c[i] <= d.o[i]) continue

            var hi = -Double.MAX_VALUE
            var lo = Double.MAX_VALUE
            var rangeSum = 0.0
            for (k in i - nBox until i) {
                if (d.h[k] > hi) hi = d.h[k]
                if (d.l[k] < lo) lo = d.l[k]
                rangeSum += d.h[k] - d.l[k]
            }
            val box = (hi - lo) / lo
            val avgRange = rangeSum / nBox
            val rMult = if (avgRange > 0) range / avgRange else 0.0
            val cpos = (d.c[i] - d.l[i]) / range
            val above = d.c[i] / hi - 1.0
            val mom = if (momN > 0) d.c[i] / d.c[i - momN] - 1.0 else 0.0
            if (diag != null) { diag.boxArr[i] = box * 100.0; diag.rangeArr[i] = rMult; diag.momArr[i] = mom * 100.0 }
            val stopLvl = d.l[i] * 0.999
            val ePrice = d.o[i + 1] * (1 + SLIP)
            val rf = (ePrice - stopLvl) / ePrice
            val code = when {
                box > boxMax -> Why.WIDE_BOX
                above < breakMin -> Why.WEAK_BREAK
                rMult < p.rangeMult -> Why.SMALL_RANGE
                d.vr[i] < p.volMin -> Why.LOW_VOLUME
                momN > 0 && mom < momMin -> Why.LOW_MOMENTUM
                cpos < 0.6 -> Why.WEAK_CLOSE
                above > chaseMax -> Why.CHASE
                rf > riskCap -> Why.RISK_BIG
                rf < MIN_RISK -> Why.RISK_SMALL
                else -> Why.NONE
            }
            if (code == Why.NONE) {
                inPos = true
                entryP = ePrice
                stop = stopLvl
                initStop = stopLvl
                risk = rf
                entryI = i + 1
                hh = ePrice
                boxBars = nBox
                if (diag != null) diag.signals++
            } else if (diag != null) {
                diag.blockArr[i] = code
                diag.counts[code]++
            }
        }
        if (inPos) bookQ(d, entryI, entryP, n - 1, d.c[n - 1], "Fin des données", risk, boxBars, split, a, b, rec, detail)
    }
}

private fun bookQ(
    d: SymData, ei: Int, entry: Double, xi: Int, exitRaw: Double, why: String, risk: Double, boxBars: Int, split: Long,
    a: QAgg, b: QAgg, rec: ArrayList<DoubleArray>?, detail: ArrayList<TradeDetail>?,
) {
    val exit = exitRaw * (1 - SLIP)
    val net = exit / entry - 1.0 - 2 * FEE_PCT / 100.0
    val r = net / risk
    val entryT = d.t[ei]
    val exitT = d.t[xi]
    val oos = entryT >= split
    if (oos) b.add(r) else a.add(r)
    rec?.add(doubleArrayOf(exitT.toDouble(), r, if (oos) 1.0 else 0.0))
    if (detail != null) {
        var hi = entry
        val end = min(d.c.size - 1, xi + 24)
        for (k in ei..end) if (d.h[k] > hi) hi = d.h[k]
        detail.add(TradeDetail(entryT, entry, exitT, exit, net * 100.0, (hi / entry - 1.0) * 100.0, why, r, risk * 100.0, d.sym, boxBars))
    }
}
