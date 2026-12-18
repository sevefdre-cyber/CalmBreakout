package com.calmbreakout

import org.json.JSONObject
import java.math.BigDecimal

enum class Phase(val label: String) {
    NORMAL("Normal"),
    CALM("Calme"),
    WAKING("Réveil"),
    BREAKOUT("Cassure")
}

val TIMEFRAMES = listOf("15m", "30m", "1h")

data class Settings(
    val apiKey: String = "",
    val apiSecret: String = "",
    val realMarketData: Boolean = true,
    val autoTrade: Boolean = true,
    val timeframe: String = "15m",
    val signalOnClose: Boolean = true,
    val calmGapPct: Double = 0.15,
    val calmBars: Int = 8,
    val entryGapPct: Double = 0.40,
    val exitDropPct: Double = 0.20,
    val stopLossPct: Double = 3.0,
    val quoteAmount: Double = 20.0,
    val maxPositions: Int = 3,
    val cooldownMin: Int = 60,
    val trailPct: Double = 35.0,     // sortie : l'écart peut perdre ce % de son pic (0 = off)
    val breakEvenPct: Double = 2.0,  // stop remonté au prix d'entrée après ce gain en % (0 = off)
    val maxExtPct: Double = 5.0,     // pas d'achat si prix > EMA25 de plus de ce % (0 = off)
    val minVolRatio: Double = 0.0,   // volume de la bougie >= ratio x moyenne des 20 précédentes (0 = off)
    val priceTrailPct: Double = 0.0, // stop suiveur : % sous le plus haut atteint (0 = off)
    val confirmBars: Int = 0,        // nb de bougies consécutives à écart croissant exigées (0 = off, max 3)
    val breakHighBars: Int = 0,      // la clôture doit dépasser les N clôtures précédentes (0 = off, max 6)
    val giveBackPct: Double = 0.0,   // sortie : on rend au plus ce % du gain latent maximal du prix (0 = off)
    val momBars: Int = 3,            // filtre de momentum : nombre de bougies mesurées (0 = off, max 6)
    val momPct: Double = 2.8,        // le prix doit avoir gagné au moins ce % sur ces bougies pour autoriser l'ordre (0 = off)
    val fpvWindowSec: Int = 10,      // sortie FPV : fenêtre glissante en secondes (10 par défaut ; 0 = off, sortie par écart EMA)
    val fpvRatio: Double = 1.3,      // sortie FPV : on ne sort que si FPVv > ratio × FPVa (hystérésis ; 1 = dès que FPVv > FPVa)
    val fpvSmoothN: Int = 5,         // sortie FPV : période de l'EMA appliquée à FPVa et FPVv (0 ou 1 = brut)
    val fpvMinFlowUsdt: Double = 200.0, // sortie FPV : volume minimum (achats + ventes) dans la fenêtre pour que la mesure compte
    val minVolume24h: Double = 200_000.0,
    val minPrice: Double = 0.0,      // 0 = pas de limite
    val maxPrice: Double = 0.0,      // 0 = pas de limite
    val excluded: String = "",       // jetons exclus à la main, séparés par des virgules
    val forced: String = "",         // jetons toujours inclus, même s'ils ressemblent à un stablecoin
)

/** Seuils mémorisés séparément pour chaque intervalle de bougies. */
data class Profile(
    val calmGapPct: Double,
    val calmBars: Int,
    val entryGapPct: Double,
    val exitDropPct: Double,
    val stopLossPct: Double,
    val cooldownMin: Int,
    val trailPct: Double = 35.0,
    val breakEvenPct: Double = 1.0,
    val maxExtPct: Double = 5.0,
    val minVolRatio: Double = 0.0,
    val priceTrailPct: Double = 0.0,
    val confirmBars: Int = 0,
    val breakHighBars: Int = 0,
    val giveBackPct: Double = 0.0,
    val momBars: Int = 3,
    val momPct: Double = 2.8,
)

object Profiles {
    /** Valeurs de départ optimisées : l'amplitude d'une bougie croît ~ racine du temps (×1,4 pour 30 m, ×2 pour 1 h). */
    fun defaults(tf: String): Profile = when (tf) {
        // Momentum : hausse minimale en N bougies (4 % pour 1 h, ajusté en racine du temps)
        "30m" -> Profile(0.21, 8, 0.57, 0.28, 4.0, 120, 35.0, 3.0, 7.0, 0.0, momBars = 3, momPct = 2.8)
        "1h" -> Profile(0.30, 6, 0.80, 0.40, 5.0, 240, 35.0, 5.0, 10.0, 0.0, momBars = 3, momPct = 4.0)
        else -> Profile(0.15, 8, 0.40, 0.20, 3.0, 60, 35.0, 2.0, 5.0, 0.0, momBars = 3, momPct = 2.0)
    }
}

fun Settings.profile() = Profile(
    calmGapPct, calmBars, entryGapPct, exitDropPct, stopLossPct, cooldownMin,
    trailPct, breakEvenPct, maxExtPct, minVolRatio, priceTrailPct, confirmBars, breakHighBars, giveBackPct, momBars, momPct
)

fun Settings.withProfile(p: Profile) = copy(
    calmGapPct = p.calmGapPct, calmBars = p.calmBars, entryGapPct = p.entryGapPct,
    exitDropPct = p.exitDropPct, stopLossPct = p.stopLossPct, cooldownMin = p.cooldownMin,
    trailPct = p.trailPct, breakEvenPct = p.breakEvenPct, maxExtPct = p.maxExtPct, minVolRatio = p.minVolRatio,
    priceTrailPct = p.priceTrailPct, confirmBars = p.confirmBars, breakHighBars = p.breakHighBars, giveBackPct = p.giveBackPct,
    momBars = p.momBars, momPct = p.momPct
)

data class SymbolView(
    val symbol: String,
    val price: Double,
    val gapPct: Double,
    val phase: Phase,
    val calmBars: Int,
    val volume24h: Double,
)

data class Position(
    val symbol: String,
    val qty: Double,
    val entryPrice: Double,
    val cost: Double,
    val openedAt: Long,
    val peakGap: Double,
    val peakPrice: Double = 0.0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("symbol", symbol).put("qty", qty).put("entryPrice", entryPrice)
        .put("cost", cost).put("openedAt", openedAt).put("peakGap", peakGap).put("peakPrice", peakPrice)

    companion object {
        fun fromJson(o: JSONObject) = Position(
            o.getString("symbol"), o.getDouble("qty"), o.getDouble("entryPrice"),
            o.getDouble("cost"), o.getLong("openedAt"), o.optDouble("peakGap", 0.0),
            o.optDouble("peakPrice", 0.0)
        )
    }
}

data class PositionView(val pos: Position, val price: Double, val pnlPct: Double, val gapPct: Double)

data class TradeRecord(
    val symbol: String,
    val qty: Double,
    val entryPrice: Double,
    val exitPrice: Double,
    val cost: Double,
    val proceeds: Double,
    val pnl: Double,
    val pnlPct: Double,
    val openedAt: Long,
    val closedAt: Long,
    val reason: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("symbol", symbol).put("qty", qty).put("entryPrice", entryPrice)
        .put("exitPrice", exitPrice).put("cost", cost).put("proceeds", proceeds)
        .put("pnl", pnl).put("pnlPct", pnlPct).put("openedAt", openedAt)
        .put("closedAt", closedAt).put("reason", reason)

    companion object {
        fun fromJson(o: JSONObject) = TradeRecord(
            o.getString("symbol"), o.getDouble("qty"), o.getDouble("entryPrice"),
            o.getDouble("exitPrice"), o.getDouble("cost"), o.getDouble("proceeds"),
            o.getDouble("pnl"), o.getDouble("pnlPct"), o.getLong("openedAt"),
            o.getLong("closedAt"), o.optString("reason", "")
        )
    }
}

data class LogEntry(val ts: Long, val msg: String)

data class Candle(val symbol: String, val openTime: Long, val close: Double, val closed: Boolean, val vol: Double = 0.0)

data class SymbolRule(
    val symbol: String,
    val base: String,
    val step: BigDecimal,
    val minQty: BigDecimal,
    val minNotional: Double,
)

data class Ticker(val symbol: String, val price: Double, val quoteVolume: Double, val high: Double, val low: Double)

class RawBars(val t: LongArray, val o: DoubleArray, val h: DoubleArray, val l: DoubleArray, val c: DoubleArray, val v: DoubleArray)

data class OrderResult(val grossQty: Double, val netQty: Double, val quote: Double)
