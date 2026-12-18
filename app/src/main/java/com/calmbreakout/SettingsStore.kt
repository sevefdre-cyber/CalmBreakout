package com.calmbreakout

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class SettingsStore(ctx: Context) {
    private val plain: SharedPreferences = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure: SharedPreferences = try {
        val key = MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            ctx, "secure_keys", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        ctx.getSharedPreferences("secure_fallback", Context.MODE_PRIVATE)
    }

    private val _flow = MutableStateFlow(load())
    val flow: StateFlow<Settings> = _flow

    /** Incrémenté quand les seuils sont remplacés d'office (changement d'intervalle, réinitialisation) : l'UI rafraîchit ses champs. */
    val epoch = MutableStateFlow(0)

    @Synchronized
    fun update(f: (Settings) -> Settings) {
        val old = _flow.value
        var n = f(old)
        if (n.timeframe != old.timeframe) {
            // Les seuils de l'ancien intervalle sont conservés, ceux du nouveau sont chargés
            // (valeurs mémorisées, ou valeurs optimisées par défaut la première fois).
            saveProfile(old.timeframe, old.profile())
            n = n.withProfile(readProfile(n.timeframe) ?: Profiles.defaults(n.timeframe))
            epoch.value = epoch.value + 1
        }
        _flow.value = n
        save(n)
    }

    /** Seuils actuellement mémorisés pour un intervalle (valeurs optimisées par défaut si jamais réglés). */
    fun profileFor(tf: String): Profile =
        if (tf == _flow.value.timeframe) _flow.value.profile() else (readProfile(tf) ?: Profiles.defaults(tf))

    /** Enregistre des seuils pour un intervalle ; s'appliquent tout de suite si c'est l'intervalle actif. */
    @Synchronized
    fun setProfile(tf: String, p: Profile) {
        if (tf == _flow.value.timeframe) {
            val n = _flow.value.withProfile(p)
            _flow.value = n
            save(n)
            epoch.value = epoch.value + 1
        } else {
            saveProfile(tf, p)
        }
    }

    /** Remet les seuils de l'intervalle courant à leurs valeurs optimisées par défaut. */
    @Synchronized
    fun resetProfile() {
        val s = _flow.value
        val n = s.withProfile(Profiles.defaults(s.timeframe))
        _flow.value = n
        save(n)
        epoch.value = epoch.value + 1
    }

    private fun dbl(k: String, d: Double) = plain.getString(k, null)?.toDoubleOrNull() ?: d

    private fun readProfile(tf: String): Profile? {
        if (!plain.contains("p.$tf.calmGapPct")) return null
        val d = Profiles.defaults(tf)
        return Profile(
            calmGapPct = dbl("p.$tf.calmGapPct", d.calmGapPct),
            calmBars = plain.getInt("p.$tf.calmBars", d.calmBars),
            entryGapPct = dbl("p.$tf.entryGapPct", d.entryGapPct),
            exitDropPct = dbl("p.$tf.exitDropPct", d.exitDropPct),
            stopLossPct = dbl("p.$tf.stopLossPct", d.stopLossPct),
            cooldownMin = plain.getInt("p.$tf.cooldownMin", d.cooldownMin),
            trailPct = dbl("p.$tf.trailPct", d.trailPct),
            breakEvenPct = dbl("p.$tf.breakEvenPct", d.breakEvenPct),
            maxExtPct = dbl("p.$tf.maxExtPct", d.maxExtPct),
            minVolRatio = dbl("p.$tf.minVolRatio", d.minVolRatio),
            priceTrailPct = dbl("p.$tf.priceTrailPct", d.priceTrailPct),
            confirmBars = plain.getInt("p.$tf.confirmBars", d.confirmBars),
            breakHighBars = plain.getInt("p.$tf.breakHighBars", d.breakHighBars),
            giveBackPct = dbl("p.$tf.giveBackPct", d.giveBackPct),
            momBars = plain.getInt("p.$tf.momBars", d.momBars),
            momPct = dbl("p.$tf.momPct", d.momPct),
        )
    }

    private fun saveProfile(tf: String, p: Profile) {
        plain.edit()
            .putString("p.$tf.calmGapPct", p.calmGapPct.toString())
            .putInt("p.$tf.calmBars", p.calmBars)
            .putString("p.$tf.entryGapPct", p.entryGapPct.toString())
            .putString("p.$tf.exitDropPct", p.exitDropPct.toString())
            .putString("p.$tf.stopLossPct", p.stopLossPct.toString())
            .putInt("p.$tf.cooldownMin", p.cooldownMin)
            .putString("p.$tf.trailPct", p.trailPct.toString())
            .putString("p.$tf.breakEvenPct", p.breakEvenPct.toString())
            .putString("p.$tf.maxExtPct", p.maxExtPct.toString())
            .putString("p.$tf.minVolRatio", p.minVolRatio.toString())
            .putString("p.$tf.priceTrailPct", p.priceTrailPct.toString())
            .putInt("p.$tf.confirmBars", p.confirmBars)
            .putInt("p.$tf.breakHighBars", p.breakHighBars)
            .putString("p.$tf.giveBackPct", p.giveBackPct.toString())
            .putInt("p.$tf.momBars", p.momBars)
            .putString("p.$tf.momPct", p.momPct.toString())
            .apply() // écriture en arrière-plan
    }

    private fun load(): Settings {
        val d = Settings()
        val rawTf = plain.getString("timeframe", null)
        val legacyTf = rawTf != null && rawTf !in TIMEFRAMES // anciens intervalles 1m/3m/5m
        val tf = if (rawTf == null || legacyTf) d.timeframe else rawTf

        // Priorité : profil mémorisé > anciennes valeurs globales (migration) > valeurs optimisées
        val prof = readProfile(tf) ?: if (!legacyTf && plain.contains("calmGapPct")) {
            Profile(
                dbl("calmGapPct", d.calmGapPct), plain.getInt("calmBars", d.calmBars),
                dbl("entryGapPct", d.entryGapPct), dbl("exitDropPct", d.exitDropPct),
                dbl("stopLossPct", d.stopLossPct), plain.getInt("cooldownMin", d.cooldownMin)
            ).let { old ->
                val dd = Profiles.defaults(tf)
                old.copy(trailPct = dd.trailPct, breakEvenPct = dd.breakEvenPct, maxExtPct = dd.maxExtPct, minVolRatio = dd.minVolRatio)
            }
        } else Profiles.defaults(tf)

        val storedKey = secure.getString("apiKey", null)
        val storedSecret = secure.getString("apiSecret", null)
        return Settings(
            // Valeur saisie dans l'app > valeur injectée au build (.env / secrets) > vide
            apiKey = if (storedKey.isNullOrBlank()) BuildConfig.BINANCE_API_KEY else storedKey,
            apiSecret = if (storedSecret.isNullOrBlank()) BuildConfig.BINANCE_API_SECRET else storedSecret,
            realMarketData = plain.getBoolean("realMarketData", d.realMarketData),
            autoTrade = plain.getBoolean("autoTrade", d.autoTrade),
            timeframe = tf,
            signalOnClose = plain.getBoolean("signalOnClose", d.signalOnClose),
            quoteAmount = dbl("quoteAmount", d.quoteAmount),
            maxPositions = plain.getInt("maxPositions", d.maxPositions),
            fpvWindowSec = plain.getInt("fpvWindowSec", d.fpvWindowSec),
            fpvSmoothN = plain.getInt("fpvSmoothN", d.fpvSmoothN),
            fpvRatio = dbl("fpvRatio", d.fpvRatio),
            fpvMinFlowUsdt = dbl("fpvMinFlowUsdt", d.fpvMinFlowUsdt),
            minVolume24h = dbl("minVolume24h", d.minVolume24h),
            minPrice = dbl("minPrice", d.minPrice),
            maxPrice = dbl("maxPrice", d.maxPrice),
            excluded = plain.getString("excluded", "") ?: "",
            forced = plain.getString("forced", "") ?: "",
        ).withProfile(prof)
    }

    private fun save(s: Settings) {
        secure.edit().putString("apiKey", s.apiKey).putString("apiSecret", s.apiSecret).apply()
        plain.edit()
            .putBoolean("realMarketData", s.realMarketData)
            .putBoolean("autoTrade", s.autoTrade)
            .putString("timeframe", s.timeframe)
            .putBoolean("signalOnClose", s.signalOnClose)
            .putString("quoteAmount", s.quoteAmount.toString())
            .putInt("maxPositions", s.maxPositions)
            .putInt("fpvWindowSec", s.fpvWindowSec)
            .putInt("fpvSmoothN", s.fpvSmoothN)
            .putString("fpvRatio", s.fpvRatio.toString())
            .putString("fpvMinFlowUsdt", s.fpvMinFlowUsdt.toString())
            .putString("minVolume24h", s.minVolume24h.toString())
            .putString("minPrice", s.minPrice.toString())
            .putString("maxPrice", s.maxPrice.toString())
            .putString("excluded", s.excluded)
            .putString("forced", s.forced)
            .apply()
        saveProfile(s.timeframe, s.profile())
    }
}
