package com.calmbreakout

import java.util.ArrayDeque
import kotlin.math.abs

/**
 * Force de poussée de volume (FPV) d'une position ouverte, mesurée chaque seconde sur la bougie en cours.
 *
 *   FPVa = momentum haussier × volume acheteur ajouté à la bougie pendant la dernière seconde
 *   FPVv = momentum baissier × volume vendeur ajouté à la bougie pendant la dernière seconde
 *
 * Chaque transaction fait varier le volume de la bougie : si l'acheteur a pris la liquidité (achat au marché),
 * le volume ajouté est acheteur, sinon il est vendeur (en USDT). Le momentum haussier est la somme des hausses du
 * prix d'une transaction à l'autre pendant la dernière seconde, le momentum baissier la somme des baisses. Avec un
 * seul momentum commun aux deux camps il s'annulerait dans la comparaison ; séparer le sens fait compter la
 * distance que chaque camp fait parcourir au prix.
 *
 * Seules les toutes dernières valeurs comptent (la fenêtre est de 1 s par défaut, réglable). Tant que
 * FPVa >= FPVv on garde la position ; dès que FPVa < FPVv, c'est le moment de sortir.
 */
class FpvTracker(private val startMs: Long) {
    /** Tranche de 100 ms : variations cumulées pendant cette tranche. */
    private class Slot(val slot: Long, var up: Double, var down: Double, var buy: Double, var sell: Double)

    class Snapshot(
        val ready: Boolean,   // chauffe terminée : assez de temps écoulé depuis l'ouverture pour décider
        val fpvA: Double,
        val fpvV: Double,
        val upPct: Double,
        val downPct: Double,
        val buyQuote: Double,
        val sellQuote: Double,
    )

    private val slots = ArrayDeque<Slot>()
    private var lastPrice = 0.0

    /** FPVa et FPVv lissées (moyenne mobile exponentielle sur les évaluations successives, une par seconde). */
    class Smoothed(val fpvA: Double, val fpvV: Double, val ready: Boolean)

    private var emaA = 0.0
    private var emaV = 0.0
    private var ticks = 0

    /**
     * À appeler une fois par seconde avec la mesure brute : EMA de période [period] (ex. 5 ou 9) sur FPVa et FPVv,
     * pour qu'un seul gros ordre isolé ne déclenche pas la sortie. Prête après [period] évaluations.
     * period <= 1 : pas de lissage (valeurs brutes).
     */
    @Synchronized
    fun smooth(snap: Snapshot, period: Int): Smoothed {
        if (period <= 1) return Smoothed(snap.fpvA, snap.fpvV, true)
        val k = 2.0 / (period + 1)
        if (ticks == 0) {
            emaA = snap.fpvA; emaV = snap.fpvV
        } else {
            emaA += k * (snap.fpvA - emaA)
            emaV += k * (snap.fpvV - emaV)
        }
        ticks++
        return Smoothed(emaA, emaV, ticks >= period)
    }

    /** Une transaction : prix, montant en USDT, vrai si l'acheteur a pris la liquidité (achat au marché). */
    @Synchronized
    fun onTrade(nowMs: Long, price: Double, quote: Double, buyerTaker: Boolean) {
        if (price <= 0.0) return
        val id = nowMs / 100
        var cur = slots.peekLast()
        if (cur == null || cur.slot != id) {
            cur = Slot(id, 0.0, 0.0, 0.0, 0.0)
            slots.addLast(cur)
            while (slots.isNotEmpty() && slots.peekFirst().slot < id - KEEP_SLOTS) slots.removeFirst()
        }
        if (lastPrice > 0.0) {
            val dp = (price / lastPrice - 1.0) * 100.0
            if (dp > 0) cur.up += dp else cur.down -= dp
        }
        lastPrice = price
        if (buyerTaker) cur.buy += quote else cur.sell += quote
    }

    /** Valeurs sur les [windowMs] dernières millisecondes (1 000 = la dernière seconde). */
    @Synchronized
    fun snapshot(nowMs: Long, windowMs: Long): Snapshot {
        var up = 0.0
        var down = 0.0
        var buy = 0.0
        var sell = 0.0
        val from = (nowMs - windowMs) / 100
        val it = slots.descendingIterator()
        while (it.hasNext()) {
            val k = it.next()
            if (k.slot < from) break
            up += k.up; down += k.down; buy += k.buy; sell += k.sell
        }
        val warm = (windowMs * 2).coerceIn(2_000L, 10_000L)
        return Snapshot(nowMs - startMs >= warm, up * buy, down * sell, up, down, buy, sell)
    }

    companion object {
        private const val KEEP_SLOTS = 1_250L // 125 s d'historique au maximum
    }
}

internal fun fmtFpv(x: Double): String =
    if (abs(x) >= 100) String.format(java.util.Locale.US, "%.0f", x) else String.format(java.util.Locale.US, "%.2f", x)
