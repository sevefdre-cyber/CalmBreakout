package com.calmbreakout

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Exports du backtest, pour analyse dans un tableur. Dates en UTC. */

private fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
internal fun fx(x: Double, d: Int = 4) = String.format(Locale.US, "%." + d + "f", x)

internal fun iso(ms: Long): String {
    val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", Locale.US)
    f.timeZone = TimeZone.getTimeZone("UTC")
    return f.format(Date(ms))
}

private fun statsCols(s: QStats) = listOf(
    s.trades.toString(), fx(s.winRate, 1), fx(s.totalR, 2), fx(s.avgR, 3), fx(s.profitFactor, 2), fx(s.maxDdR, 2),
    fx(s.avgWinR, 2), fx(s.avgLossR, 2), fx(s.payoff, 2), fx(s.bestR, 2), fx(s.totalWithoutBestR, 2)
)

private val STATS_NAMES = listOf("trades", "gagnants_pct", "total_r", "moy_r", "pf", "repli_max_r", "gain_moy_r", "perte_moy_r", "gain_sur_perte", "meilleur_r", "total_sans_meilleur_r")

/** Une ligne par réglage et par période (optimisation, validation, total). */
fun resultsCsv(run: QRun): String {
    val sb = StringBuilder("intervalle,jetons,bougies_par_jeton,jours,reglage,valide,periode,")
    sb.append(STATS_NAMES.joinToString(",")).append('\n')
    for (r in run.results) {
        for ((label, st) in listOf("optimisation" to r.inSample, "validation" to r.outSample, "total" to r.all)) {
            sb.append(run.tf).append(',').append(run.symbols).append(',').append(run.barsPerSymbol).append(',').append(fx(run.days, 1)).append(',')
                .append(q(r.profile.name)).append(',').append(if (r.validated) "oui" else "non").append(',').append(label).append(',')
                .append(statsCols(st).joinToString(",")).append('\n')
        }
    }
    return sb.toString()
}

/** Trades simulés (tous jetons) pour un réglage donné. */
fun tradesToCsv(trades: List<TradeDetail>, split: Long): String {
    val sb = StringBuilder("symbole,ouverture,cloture,prix_entree,prix_sortie,net_pct,r,risque_pct,plus_haut_pct,raison,periode\n")
    for (t in trades.sortedBy { it.entryT }) {
        sb.append(t.symbol).append(',').append(iso(t.entryT)).append(',').append(iso(t.exitT)).append(',')
            .append(fx(t.entryP, 8)).append(',').append(fx(t.exitP, 8)).append(',').append(fx(t.netPct, 3)).append(',')
            .append(fx(t.rMult, 3)).append(',').append(fx(t.riskPct, 2)).append(',').append(fx(t.runUpPct, 2)).append(',')
            .append(q(t.reason)).append(',').append(if (t.entryT >= split) "validation" else "optimisation").append('\n')
    }
    return sb.toString()
}

/** Analyse d'un jeton : trades puis grosses hausses, dans un seul fichier. */
fun analysisCsv(a: TokenAnalysis): String {
    val sb = StringBuilder("type,jeton,debut,fin,prix_entree,prix_sortie,net_pct,r,plus_haut_pct,pris,detail\n")
    for (t in a.trades) {
        sb.append("trade,").append(a.symbol).append(',').append(iso(t.entryT)).append(',').append(iso(t.exitT)).append(',')
            .append(fx(t.entryP, 8)).append(',').append(fx(t.exitP, 8)).append(',').append(fx(t.netPct, 3)).append(',')
            .append(fx(t.rMult, 3)).append(',').append(fx(t.runUpPct, 2)).append(",oui,").append(q(t.reason)).append('\n')
    }
    for (m in a.moves) {
        sb.append("hausse,").append(a.symbol).append(',').append(iso(m.t)).append(",,,,,,").append(fx(m.runUpPct, 2)).append(',')
            .append(if (m.taken) "oui" else "non").append(',').append(q(m.reason)).append('\n')
    }
    return sb.toString()
}
