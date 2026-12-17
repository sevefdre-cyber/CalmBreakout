package com.calmbreakout

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Exports du backtest et de l'optimisation, pour analyse dans un tableur ou par script. Dates en UTC. */

private fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
internal fun n(x: Double, d: Int = 4) = String.format(Locale.US, "%." + d + "f", x)

internal fun iso(ms: Long): String {
    val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", Locale.US)
    f.timeZone = TimeZone.getTimeZone("UTC")
    return f.format(Date(ms))
}

fun orderedResults(m: Map<String, BtTf>): List<BtTf> =
    STRATEGIES.flatMap { s -> TIMEFRAMES.mapNotNull { tf -> m["$s|$tf"] } }

private val RESULT_HEADER = listOf(
    "strategie", "intervalle", "jetons", "bougies_par_jeton", "jours", "rang", "valide", "unite", "calme_heures",
    "ema_calme_pct", "ema_calme_barres", "ema_entree_pct", "ema_repli_pct", "ema_suivi_pic_pct", "ema_stop_loss_pct",
    "ema_break_even_pct", "ema_stop_suiveur_pct", "ema_extension_max_pct", "ema_volume_min", "ema_hausse_confirmee", "ema_cloture_sup",
    "expl_compression", "expl_calme_bougies", "expl_amplitude_atr", "expl_volume_min", "expl_ecart_ema_min",
    "expl_stop_atr", "expl_temps_bougies", "expl_risque_max_pct",
    "opt_trades", "opt_gagnants_pct", "opt_moy", "opt_total", "opt_pf", "opt_dd",
    "val_trades", "val_gagnants_pct", "val_moy", "val_total", "val_pf", "val_dd", "score", "robustesse"
).joinToString(",")

private fun statsCols(s: Stats) = listOf(
    s.trades.toString(), n(s.winRate, 1), n(s.avgPct), n(s.totalPct, 2), n(s.profitFactor, 2), n(s.maxDdPct, 2)
)

private fun resultRow(r: BtTf, res: BtResult, rank: Int): String {
    val unit = if (r.strategy == "Explosion") "R" else "%"
    val cols = ArrayList<String>()
    val p = res.params
    val e = res.expl
    val calmH = (e?.calmBars ?: p.calmBars) * tfMinutes(r.tf) / 60.0
    cols += listOf(r.strategy, r.tf, r.symbols.toString(), r.barsPerSymbol.toString(), n(r.days, 1), rank.toString(), if (res.validated) "oui" else "non", unit, n(calmH, 1))
    if (e == null) {
        cols += listOf(
            n(p.calmGapPct, 3), p.calmBars.toString(), n(p.entryGapPct, 3), n(p.exitDropPct, 3), n(p.trailPct, 0), n(p.stopLossPct, 2),
            n(p.breakEvenPct, 1), n(p.priceTrailPct, 1), n(p.maxExtPct, 1), n(p.minVolRatio, 1), p.confirmBars.toString(), p.breakHighBars.toString()
        )
        cols += List(8) { "" }
    } else {
        cols += List(12) { "" }
        cols += listOf(
            n(e.compRatio, 2), e.calmBars.toString(), n(e.rangeMult, 2), n(e.volMin, 1), n(e.gapMin, 2),
            n(e.trailMult, 2), e.timeStop.toString(), n(e.maxRiskPct, 1)
        )
    }
    cols += statsCols(res.inSample)
    cols += statsCols(res.outSample)
    cols += n(res.score, 3)
    cols += if (res.robust >= 0) n(res.robust, 2) else ""
    return cols.joinToString(",")
}

/** Une ligne par réglage : le réglage de départ (rang 0) puis le classement (rang 1, 2, ...). */
fun resultsCsv(m: Map<String, BtTf>): String {
    val sb = StringBuilder(RESULT_HEADER).append('\n')
    for (r in orderedResults(m)) {
        sb.append(resultRow(r, r.baseline, 0)).append('\n')
        r.top.forEachIndexed { i, res -> sb.append(resultRow(r, res, i + 1)).append('\n') }
    }
    return sb.toString()
}

private fun statsJson(s: Stats) = JSONObject()
    .put("trades", s.trades).put("gagnants_pct", s.winRate).put("moyenne", s.avgPct)
    .put("total", s.totalPct).put("profit_factor", s.profitFactor).put("repli_max", s.maxDdPct)

private fun resJson(r: BtTf, res: BtResult, rank: Int): JSONObject {
    val o = JSONObject()
    o.put("rang", rank).put("valide", res.validated).put("score", res.score)
    if (res.robust >= 0) o.put("robustesse", res.robust)
    val e = res.expl
    if (e == null) {
        val p = res.params
        o.put(
            "reglages", JSONObject()
                .put("calme_pct", p.calmGapPct).put("calme_barres", p.calmBars).put("entree_pct", p.entryGapPct)
                .put("repli_pct", p.exitDropPct).put("suivi_pic_pct", p.trailPct).put("stop_loss_pct", p.stopLossPct)
                .put("break_even_pct", p.breakEvenPct).put("stop_suiveur_pct", p.priceTrailPct)
                .put("extension_max_pct", p.maxExtPct).put("volume_min", p.minVolRatio)
                .put("hausse_confirmee", p.confirmBars).put("cloture_sup", p.breakHighBars).put("repli_gain_pct", p.giveBackPct)
        )
    } else {
        o.put(
            "reglages", JSONObject()
                .put("compression", e.compRatio).put("calme_bougies", e.calmBars).put("amplitude_atr", e.rangeMult)
                .put("volume_min", e.volMin).put("ecart_ema_min", e.gapMin).put("stop_atr", e.trailMult)
                .put("temps_bougies", e.timeStop).put("risque_max_pct", e.maxRiskPct)
        )
    }
    o.put("optimisation", statsJson(res.inSample)).put("validation", statsJson(res.outSample))
    return o
}

fun resultsJson(m: Map<String, BtTf>): String {
    val root = JSONObject()
    root.put("exporte_le", iso(System.currentTimeMillis()))
    root.put("note", "Unite : % du prix pour la strategie EMA, R (risque fixe 1 % du capital) pour Explosion. Dates en UTC.")
    val arr = JSONArray()
    for (r in orderedResults(m)) {
        val o = JSONObject()
        o.put("strategie", r.strategy).put("intervalle", r.tf).put("jetons", r.symbols)
        o.put("bougies_par_jeton", r.barsPerSymbol).put("jours", r.days).put("optimise", r.optimized)
        if (r.info.isNotEmpty()) o.put("recherche", r.info)
        o.put("depart", resJson(r, r.baseline, 0))
        val top = JSONArray()
        r.top.forEachIndexed { i, res -> top.put(resJson(r, res, i + 1)) }
        o.put("classement", top)
        arr.put(o)
    }
    root.put("resultats", arr)
    return root.toString(2)
}

/** Trades simulés (tous jetons) pour un réglage donné. */
fun tradesToCsv(strategy: String, trades: List<TradeDetail>, split: Long, tfMin: Int): String {
    val sb = StringBuilder("symbole,ouverture,cloture,prix_entree,prix_sortie,net_pct,r,plus_haut_pct,raison,periode,calme_barres,calme_heures\n")
    for (t in trades.sortedBy { it.entryT }) {
        sb.append(t.symbol).append(',').append(iso(t.entryT)).append(',').append(iso(t.exitT)).append(',')
            .append(n(t.entryP, 8)).append(',').append(n(t.exitP, 8)).append(',').append(n(t.netPct, 3)).append(',')
            .append(if (strategy == "Explosion") n(t.rMult, 3) else "").append(',').append(n(t.runUpPct, 2)).append(',')
            .append(q(t.reason)).append(',').append(if (t.entryT >= split) "validation" else "optimisation").append(',')
            .append(t.calmLen).append(',').append(n(t.calmLen * tfMin / 60.0, 1)).append('\n')
    }
    return sb.toString()
}

/** Analyse d'un jeton : trades puis hausses rapides, dans un seul fichier. */
fun analysisCsv(a: TokenAnalysis): String {
    val sb = StringBuilder("type,jeton,debut,fin,prix_entree,prix_sortie,net_pct,r,plus_haut_pct,pris,detail,calme_heures\n")
    val mins = tfMinutes(a.tf)
    for (t in a.trades) {
        sb.append("trade,").append(a.symbol).append(',').append(iso(t.entryT)).append(',').append(iso(t.exitT)).append(',')
            .append(n(t.entryP, 8)).append(',').append(n(t.exitP, 8)).append(',').append(n(t.netPct, 3)).append(',')
            .append(if (a.strategy == "Explosion") n(t.rMult, 3) else "").append(',').append(n(t.runUpPct, 2)).append(",oui,")
            .append(q(t.reason)).append(',').append(n(t.calmLen * mins / 60.0, 1)).append('\n')
    }
    for (m in a.moves) {
        sb.append("hausse,").append(a.symbol).append(',').append(iso(m.t)).append(",,,,,,").append(n(m.runUpPct, 2)).append(',')
            .append(if (m.taken) "oui" else "non").append(',').append(q(m.reason)).append(",\n")
    }
    return sb.toString()
}
