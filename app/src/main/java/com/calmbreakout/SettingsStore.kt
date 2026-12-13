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

    @Synchronized
    fun update(f: (Settings) -> Settings) {
        val n = f(_flow.value)
        _flow.value = n
        save(n)
    }

    private fun dbl(k: String, d: Double) = plain.getString(k, null)?.toDoubleOrNull() ?: d

    private fun load(): Settings {
        val d = Settings()
        // Anciens intervalles (1m, 3m, 5m) supprimés : on repart des seuils par défaut.
        val legacy = plain.getString("timeframe", null)?.let { it !in TIMEFRAMES } ?: false
        fun dbl(k: String, def: Double) = if (legacy) def else this.dbl(k, def)
        val storedKey = secure.getString("apiKey", null)
        val storedSecret = secure.getString("apiSecret", null)
        return Settings(
            // Valeur saisie dans l'app > valeur injectée au build (.env / secrets) > vide
            apiKey = if (storedKey.isNullOrBlank()) BuildConfig.BINANCE_API_KEY else storedKey,
            apiSecret = if (storedSecret.isNullOrBlank()) BuildConfig.BINANCE_API_SECRET else storedSecret,
            realMarketData = plain.getBoolean("realMarketData", d.realMarketData),
            autoTrade = plain.getBoolean("autoTrade", d.autoTrade),
            timeframe = if (legacy) d.timeframe else (plain.getString("timeframe", d.timeframe) ?: d.timeframe),
            signalOnClose = plain.getBoolean("signalOnClose", d.signalOnClose),
            calmGapPct = dbl("calmGapPct", d.calmGapPct),
            calmBars = if (legacy) d.calmBars else plain.getInt("calmBars", d.calmBars),
            entryGapPct = dbl("entryGapPct", d.entryGapPct),
            exitDropPct = dbl("exitDropPct", d.exitDropPct),
            stopLossPct = dbl("stopLossPct", d.stopLossPct),
            quoteAmount = dbl("quoteAmount", d.quoteAmount),
            maxPositions = plain.getInt("maxPositions", d.maxPositions),
            cooldownMin = plain.getInt("cooldownMin", d.cooldownMin),
            minVolume24h = dbl("minVolume24h", d.minVolume24h),
        )
    }

    private fun save(s: Settings) {
        secure.edit().putString("apiKey", s.apiKey).putString("apiSecret", s.apiSecret).apply()
        plain.edit()
            .putBoolean("realMarketData", s.realMarketData)
            .putBoolean("autoTrade", s.autoTrade)
            .putString("timeframe", s.timeframe)
            .putBoolean("signalOnClose", s.signalOnClose)
            .putString("calmGapPct", s.calmGapPct.toString())
            .putInt("calmBars", s.calmBars)
            .putString("entryGapPct", s.entryGapPct.toString())
            .putString("exitDropPct", s.exitDropPct.toString())
            .putString("stopLossPct", s.stopLossPct.toString())
            .putString("quoteAmount", s.quoteAmount.toString())
            .putInt("maxPositions", s.maxPositions)
            .putInt("cooldownMin", s.cooldownMin)
            .putString("minVolume24h", s.minVolume24h.toString())
            .apply()
    }
}
