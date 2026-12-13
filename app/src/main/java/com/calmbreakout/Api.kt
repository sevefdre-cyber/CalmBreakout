package com.calmbreakout

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class Api(private val client: OkHttpClient) {

    companion object {
        const val REAL_REST = "https://api.binance.com"
        const val REAL_WS = "wss://stream.binance.com:9443/stream"
        const val TEST_REST = "https://testnet.binance.vision"
        const val TEST_WS = "wss://stream.testnet.binance.vision/stream"
    }

    private var timeOffset = 0L
    private var synced = false

    private suspend fun exec(req: Request): String = withContext(Dispatchers.IO) {
        client.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val j = runCatching { JSONObject(body) }.getOrNull()
                val msg = j?.optString("msg").orEmpty()
                val code = j?.optInt("code", 0) ?: 0
                throw IOException(
                    if (msg.isNotBlank()) (if (code != 0) "[$code] $msg" else msg) else "HTTP ${r.code}"
                )
            }
            body
        }
    }

    private suspend fun get(url: String): String = exec(Request.Builder().url(url).build())

    suspend fun syncTime() {
        val t = JSONObject(get("$TEST_REST/api/v3/time")).getLong("serverTime")
        timeOffset = t - System.currentTimeMillis()
        synced = true
    }

    suspend fun tickers(rest: String): List<Ticker> {
        val arr = JSONArray(get("$rest/api/v3/ticker/24hr"))
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Ticker(
                o.getString("symbol"),
                o.optString("lastPrice", "0").toDoubleOrNull() ?: 0.0,
                o.optString("quoteVolume", "0").toDoubleOrNull() ?: 0.0,
                o.optString("highPrice", "0").toDoubleOrNull() ?: 0.0,
                o.optString("lowPrice", "0").toDoubleOrNull() ?: 0.0
            )
        }
    }

    /** Règles de trading de la testnet (paires USDT en statut TRADING). */
    suspend fun testnetRules(): Map<String, SymbolRule> {
        val arr = JSONObject(get("$TEST_REST/api/v3/exchangeInfo")).getJSONArray("symbols")
        val out = HashMap<String, SymbolRule>()
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            if (s.optString("status") != "TRADING" || s.optString("quoteAsset") != "USDT") continue
            var step = BigDecimal("0.00000001")
            var minQty = BigDecimal.ZERO
            var minNotional = 0.0
            val f = s.getJSONArray("filters")
            for (j in 0 until f.length()) {
                val x = f.getJSONObject(j)
                when (x.optString("filterType")) {
                    "LOT_SIZE" -> {
                        val st = BigDecimal(x.getString("stepSize"))
                        if (st.signum() > 0) step = st
                        minQty = BigDecimal(x.getString("minQty"))
                    }
                    "NOTIONAL", "MIN_NOTIONAL" ->
                        minNotional = x.optString("minNotional", "0").toDoubleOrNull() ?: 0.0
                }
            }
            out[s.getString("symbol")] = SymbolRule(s.getString("symbol"), s.getString("baseAsset"), step, minQty, minNotional)
        }
        return out
    }

    /** Bougies clôturées uniquement (la bougie en cours est exclue). */
    suspend fun closedKlines(rest: String, symbol: String, interval: String, limit: Int): List<Candle> {
        val arr = JSONArray(get("$rest/api/v3/klines?symbol=$symbol&interval=$interval&limit=$limit"))
        val now = System.currentTimeMillis()
        val out = ArrayList<Candle>()
        for (i in 0 until arr.length()) {
            val k = arr.getJSONArray(i)
            if (k.getLong(6) < now) out.add(Candle(symbol, k.getLong(0), k.getString(4).toDouble(), true))
        }
        return out
    }

    private fun hmac(data: String, secret: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return mac.doFinal(data.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private suspend fun signed(method: String, path: String, params: Map<String, String>, s: Settings): String {
        require(s.apiKey.isNotBlank() && s.apiSecret.isNotBlank()) { "Clés API testnet manquantes" }
        if (!synced) runCatching { syncTime() }
        val ts = System.currentTimeMillis() + timeOffset
        val q = (params + mapOf("recvWindow" to "10000", "timestamp" to ts.toString()))
            .entries.joinToString("&") { "${it.key}=${it.value}" }
        val url = "$TEST_REST/api/v3/$path?$q&signature=${hmac(q, s.apiSecret)}"
        val b = Request.Builder().url(url).header("X-MBX-APIKEY", s.apiKey)
        val req = if (method == "POST") b.post("".toRequestBody()).build() else b.get().build()
        return exec(req)
    }

    private fun parseOrder(r: JSONObject, base: String): OrderResult {
        val gross = r.optString("executedQty", "0").toDoubleOrNull() ?: 0.0
        val quote = r.optString("cummulativeQuoteQty", "0").toDoubleOrNull() ?: 0.0
        var fee = 0.0
        r.optJSONArray("fills")?.let { f ->
            for (i in 0 until f.length()) {
                val x = f.getJSONObject(i)
                if (x.optString("commissionAsset") == base) fee += x.optString("commission", "0").toDoubleOrNull() ?: 0.0
            }
        }
        require(gross > 0) { "Ordre non exécuté" }
        return OrderResult(gross, gross - fee, quote)
    }

    suspend fun marketBuy(s: Settings, symbol: String, base: String, quoteAmount: Double): OrderResult {
        val r = JSONObject(
            signed(
                "POST", "order",
                mapOf(
                    "symbol" to symbol, "side" to "BUY", "type" to "MARKET",
                    "quoteOrderQty" to BigDecimal.valueOf(quoteAmount).toPlainString(),
                    "newOrderRespType" to "FULL"
                ), s
            )
        )
        return parseOrder(r, base)
    }

    suspend fun marketSell(s: Settings, symbol: String, base: String, qty: BigDecimal): OrderResult {
        val r = JSONObject(
            signed(
                "POST", "order",
                mapOf(
                    "symbol" to symbol, "side" to "SELL", "type" to "MARKET",
                    "quantity" to qty.stripTrailingZeros().toPlainString(),
                    "newOrderRespType" to "FULL"
                ), s
            )
        )
        return parseOrder(r, base)
    }

    suspend fun usdtBalance(s: Settings): Double {
        val b = JSONObject(signed("GET", "account", emptyMap(), s)).getJSONArray("balances")
        for (i in 0 until b.length()) {
            val x = b.getJSONObject(i)
            if (x.getString("asset") == "USDT") return x.optString("free", "0").toDoubleOrNull() ?: 0.0
        }
        return 0.0
    }
}
