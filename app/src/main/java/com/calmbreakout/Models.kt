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
    val minVolume24h: Double = 200_000.0,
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
) {
    fun toJson(): JSONObject = JSONObject()
        .put("symbol", symbol).put("qty", qty).put("entryPrice", entryPrice)
        .put("cost", cost).put("openedAt", openedAt).put("peakGap", peakGap)

    companion object {
        fun fromJson(o: JSONObject) = Position(
            o.getString("symbol"), o.getDouble("qty"), o.getDouble("entryPrice"),
            o.getDouble("cost"), o.getLong("openedAt"), o.optDouble("peakGap", 0.0)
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

data class Candle(val symbol: String, val openTime: Long, val close: Double, val closed: Boolean)

data class SymbolRule(
    val symbol: String,
    val base: String,
    val step: BigDecimal,
    val minQty: BigDecimal,
    val minNotional: Double,
)

data class Ticker(val symbol: String, val price: Double, val quoteVolume: Double)

data class OrderResult(val grossQty: Double, val netQty: Double, val quote: Double)
