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
 * prix d'achat (d'un achat au marché au suivant), le momentum baissier la somme des baisses du prix de vente (d'une
 * vente au marché à la suivante). Comparer deux transactions consécutives de sens opposé mesurerait l'écart
 * acheteur/vendeur du carnet (un tick = souvent 0,1 à 0,2 %), pas un mouvement : chaque camp est donc comparé à
 * lui-même, ce qui retire cet écart de la mesure.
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
    private var lastBuyPx = 0.0
    private var lastSellPx = 0.0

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
        if (buyerTaker) {
            if (lastBuyPx > 0.0) {
                val dp = (price / lastBuyPx - 1.0) * 100.0
                if (dp > 0) cur.up += dp
            }
            lastBuyPx = price
            cur.buy += quote
        } else {
            if (lastSellPx > 0.0) {
                val dp = (price / lastSellPx - 1.0) * 100.0
                if (dp < 0) cur.down -= dp
            }
            lastSellPx = price
            cur.sell += quote
        }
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
        val warm = (windowMs * 2).coerceIn(5_000L, 15_000L)
        return Snapshot(nowMs - startMs >= warm, up * buy, down * sell, up, down, buy, sell)
    }

    companion object {
        private const val KEEP_SLOTS = 1_250L // 125 s d'historique au maximum
    }
}

internal fun fmtFpv(x: Double): String =
    if (abs(x) >= 100) String.format(java.util.Locale.US, "%.0f", x) else String.format(java.util.Locale.US, "%.2f", x)
