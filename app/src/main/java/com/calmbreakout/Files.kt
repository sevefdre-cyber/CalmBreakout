package com.calmbreakout

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Persistance simple : positions ouvertes (JSON) et journal des trades (JSON lines). */
class Files(ctx: Context) {
    private val posFile = File(ctx.filesDir, "positions.json")
    private val tradeFile = File(ctx.filesDir, "journal.jsonl")

    @Synchronized
    fun loadPositions(): List<Position> = try {
        val a = JSONArray(posFile.readText())
        List(a.length()) { Position.fromJson(a.getJSONObject(it)) }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun savePositions(list: Collection<Position>) {
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        posFile.writeText(a.toString())
    }

    @Synchronized
    fun loadTrades(): List<TradeRecord> = try {
        tradeFile.readLines().filter { it.isNotBlank() }.map { TradeRecord.fromJson(JSONObject(it)) }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun appendTrade(t: TradeRecord) {
        tradeFile.appendText(t.toJson().toString() + "\n")
    }

    @Synchronized
    fun clearTrades() {
        tradeFile.delete()
    }

    fun toCsv(list: List<TradeRecord>): String {
        val iso = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder("ouverture,cloture,symbole,quantite,prix_entree,prix_sortie,cout_usdt,produit_usdt,pnl_usdt,pnl_pct,raison\n")
        list.forEach { t ->
            sb.append(iso.format(Date(t.openedAt))).append(',')
                .append(iso.format(Date(t.closedAt))).append(',')
                .append(t.symbol).append(',')
                .append(t.qty).append(',').append(t.entryPrice).append(',').append(t.exitPrice).append(',')
                .append(t.cost).append(',').append(t.proceeds).append(',')
                .append(t.pnl).append(',').append(t.pnlPct).append(',')
                .append(t.reason).append('\n')
        }
        return sb.toString()
    }
}
