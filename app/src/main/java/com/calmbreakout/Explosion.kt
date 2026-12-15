package com.calmbreakout

import kotlin.math.sqrt

/**
 * Stratégie "Explosion" : détecte une cassure de volatilité après une phase de compression.
 *
 *  1. Compression : l'ATR(14) est faible par rapport à sa moyenne sur 100 bougies, pendant N bougies d'affilée.
 *  2. Expansion : une bougie verte d'amplitude >= M x ATR, clôturant près de son plus haut, avec volume élevé.
 *  3. Confirmation : l'écart EMA7/EMA25 devient positif et croissant (l'idée de départ).
 *  4. Risque : stop sous le bas de la bougie de cassure ; la taille de position est calculée pour risquer 1 % du capital.
 *  5. Sortie : stop suiveur "chandelier" (plus haut - m x ATR) et sortie si +1R n'est pas atteint après N bougies.
 */
data class ExplProfile(
    val compRatio: Double,   // compression si ATR(14) <= compRatio x moyenne ATR sur 100 bougies
    val calmBars: Int,       // nombre de bougies comprimées d'affilée
    val rangeMult: Double,   // amplitude de la bougie de cassure >= rangeMult x ATR précédent
    val volMin: Double,      // volume >= volMin x moyenne des 20 précédentes (0 = off)
    val gapMin: Double,      // écart EMA7/EMA25 minimal en % (et croissant)
    val trailMult: Double,   // stop suiveur = plus haut - trailMult x ATR
    val timeStop: Int,       // sortie si +1R non atteint après N bougies (0 = off)
    val maxRiskPct: Double,  // refus si le stop initial est à plus de X % (ajusté à l'intervalle : valeur pour 1h)
) {
    companion object {
        fun default() = ExplProfile(0.7, 6, 2.5, 2.0, 0.2, 3.5, 12, 8.0)
    }
}

internal const val RISK_PCT = 1.0     // risque par trade en % du capital : un résultat de +1 = +1R = +1 % du capital
internal const val MIN_RISK = 0.006   // stop trop serré (< 0,6 %) : les frais mangent tout

internal fun simulateExpl(
    data: List<SymData>, p: ExplProfile, tfMin: Int, split: Long,
    a: Agg, b: Agg, rec: ArrayList<DoubleArray>?,
    detail: ArrayList<TradeDetail>? = null, diag: Diag? = null,
) {
    val riskCap = p.maxRiskPct * sqrt(tfMin / 60.0) / 100.0
    for (d in data) {
        val n = d.c.size
        diag?.alloc(n)
        var calm = 0
        var lastCalm = -1000
        var inPos = false
        var entryP = 0.0
        var stop = 0.0
        var initStop = 0.0
        var risk = 0.0
        var entryI = 0
        var hh = 0.0
        var lastExit = -1000
        var lastStreak = 0
        var entryCalm = 0
        for (i in 1 until n) {
            if (inPos) {
                var exitP = Double.NaN
                var why = ""
                if (d.l[i] <= stop) {
                    exitP = minOf(stop, d.o[i])
                    why = if (stop > initStop * 1.0000001) "Stop suiveur" else "Stop initial"
                } else {
                    if (d.h[i] > hh) hh = d.h[i]
                    val t = hh - p.trailMult * d.atr[i]
                    if (t > stop) stop = t
                    if (p.timeStop > 0 && i - entryI + 1 >= p.timeStop && hh < entryP * (1 + risk)) {
                        exitP = d.c[i]
                        why = "Temps écoulé"
                    }
                }
                if (!exitP.isNaN()) {
                    bookExpl(d, entryI, entryP, i, exitP, why, risk, entryCalm, split, a, b, rec, detail)
                    inPos = false
                    lastExit = i
                }
            }

            // Entrée : cassure juste après une compression (jusqu'à 4 bougies après)
            if (!inPos && i >= 120 && i + 1 < n && i - lastCalm <= 4 && i - lastExit > 2) {
                val range = d.h[i] - d.l[i]
                if (range > 0 && d.c[i] > d.o[i] && range >= p.rangeMult * d.atr[i - 1]) {
                    val cpos = (d.c[i] - d.l[i]) / range
                    val stopLvl = d.l[i] * 0.999
                    val ePrice = d.o[i + 1] * (1 + SLIP)
                    val rf = (ePrice - stopLvl) / ePrice
                    val code = when {
                        cpos < 0.6 -> 5
                        p.volMin > 0 && d.vr[i] < p.volMin -> 2
                        !(d.gap[i] >= p.gapMin && d.gap[i] > d.gap[i - 1]) -> 6
                        rf > riskCap -> 7
                        rf < MIN_RISK -> 8
                        else -> 0
                    }
                    if (code == 0) {
                        inPos = true
                        entryP = ePrice
                        stop = stopLvl
                        initStop = stopLvl
                        risk = rf
                        entryI = i + 1
                        hh = ePrice
                        entryCalm = if (calm > 0) calm else lastStreak
                        lastCalm = -1000
                    } else if (diag != null) {
                        diag.blockArr[i] = code
                        diag.counts[code]++
                    }
                }
            }

            // Compression
            if (d.comp[i] <= p.compRatio) {
                calm++
                if (calm == p.calmBars && diag != null) diag.armedEvents++
            } else {
                if (calm > 0) lastStreak = calm
                calm = 0
            }
            if (calm >= p.calmBars) lastCalm = i
            if (diag != null) {
                diag.armedArr[i] = i - lastCalm <= 4
                diag.calmArr[i] = calm
                diag.inPosArr[i] = inPos
            }
        }
        if (inPos) bookExpl(d, entryI, entryP, n - 1, d.c[n - 1], "Fin des données", risk, entryCalm, split, a, b, rec, detail)
    }
}

private fun bookExpl(
    d: SymData, ei: Int, entry: Double, xi: Int, exitRaw: Double, why: String, risk: Double, calmLen: Int, split: Long,
    a: Agg, b: Agg, rec: ArrayList<DoubleArray>?, detail: ArrayList<TradeDetail>?,
) {
    val exit = exitRaw * (1 - SLIP)
    val net = exit / entry - 1.0 - 2 * FEE_PCT / 100.0
    val rMult = net / risk
    val eq = rMult * RISK_PCT            // contribution au capital, en %
    val entryT = d.t[ei]
    val exitT = d.t[xi]
    val oos = entryT >= split
    if (oos) b.add(eq) else a.add(eq)
    rec?.add(doubleArrayOf(exitT.toDouble(), eq, if (oos) 1.0 else 0.0))
    if (detail != null) {
        var hi = entry
        val end = minOf(d.c.size - 1, xi + 24)
        for (k in ei..end) if (d.h[k] > hi) hi = d.h[k]
        detail.add(TradeDetail(entryT, entry, exitT, exit, net * 100.0, (hi / entry - 1.0) * 100.0, why, rMult, d.sym, calmLen))
    }
}

internal fun explGrid(tfMin: Int): List<ExplProfile> {
    val out = ArrayList<ExplProfile>()
    val barsList = listOf(4, 8, 12, 24, 48).map { h -> maxOf(3, h * 60 / tfMin) }.distinct()
    for (c in listOf(0.5, 0.7, 0.9)) for (k in barsList) for (m in listOf(2.0, 3.0, 4.0)) {
        for (v in listOf(0.0, 2.0, 3.0)) for (t in listOf(2.5, 3.5, 5.0)) for (ts in listOf(0, 12)) for (mr in listOf(6.0, 10.0)) {
            out.add(ExplProfile(c, k, m, v, 0.2, t, ts, mr))
        }
    }
    return out
}

internal fun explNeighbors(p: ExplProfile): List<ExplProfile> {
    val f = listOf(0.85, 1.0, 1.15)
    val out = ArrayList<ExplProfile>()
    for (a in f) for (b in f) for (c in f) for (g in listOf(0.0, 0.2, 0.5)) {
        out.add(p.copy(compRatio = Math.round(p.compRatio * a * 100) / 100.0, rangeMult = Math.round(p.rangeMult * b * 100) / 100.0,
            trailMult = Math.round(p.trailMult * c * 100) / 100.0, gapMin = g))
    }
    return out
}
