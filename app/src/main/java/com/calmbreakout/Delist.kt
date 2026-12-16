package com.calmbreakout

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Jetons dont Binance a annoncé le retrait. Liste intégrée (annonce du 8 décembre 2026 : retrait des paires spot
 * le 22 décembre 2026 à 03:00 UTC) complétée au démarrage par les annonces de délistage de Binance.
 */
val BUILTIN_DELISTED: Set<String> = setOf("GLMR", "GNS", "HEI", "MOVR")

private val NOT_TOKENS = setOf(
    "ALL", "SPOT", "TRADING", "PAIRS", "PAIR", "MARGIN", "FUTURES", "THE", "AND", "TOKEN", "TOKENS", "USDT", "USDC", "UTC", "USD"
)

/** Extrait les symboles de titres du type « Binance Will Delist GLMR, GNS, HEI, MOVR on 2026-12-22 ». */
fun parseDelistings(titles: List<String>, nowMs: Long): Set<String> {
    val out = HashSet<String>()
    val df = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    val dateRx = Regex("\\d{4}-\\d{2}-\\d{2}")
    val tokenRx = Regex("[A-Z0-9]{2,12}")
    for (title in titles) {
        if (!title.contains("delist", ignoreCase = true)) continue
        val date = dateRx.find(title)?.value?.let { s -> try { df.parse(s)?.time } catch (_: Exception) { null } }
        if (date != null && date < nowMs - 2 * 86_400_000L) continue // déjà retiré : n'apparaît plus dans les marchés
        val after = title.substringAfter("Delist", "")
        val list = after.substringBefore(" on ", after)
        tokenRx.findAll(list).map { it.value }.filter { it !in NOT_TOKENS }.forEach { out.add(it) }
    }
    return out
}
