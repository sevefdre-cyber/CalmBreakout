package com.calmbreakout

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Flux de transactions (aggTrade) pour les seules positions ouvertes : une connexion, abonnements ajoutés et
 * retirés à la volée, reconnexion automatique. Sert à mesurer la force de poussée de volume seconde par seconde.
 * Le champ « m » indique si l'acheteur était le teneur de marché : faux = achat au marché (acheteur agressif).
 */
class FlowStream(
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    private val onTrade: (symbol: String, price: Double, quote: Double, buyerTaker: Boolean) -> Unit,
) {
    @Volatile var connected = false
        private set
    private val wanted = ConcurrentHashMap.newKeySet<String>()
    private val msgId = AtomicInteger(1)
    @Volatile private var ws: WebSocket? = null
    private var job: Job? = null

    @Synchronized
    fun start(url: String) {
        stop()
        job = scope.launch { run(url) }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        ws?.cancel()
        ws = null
        connected = false
    }

    fun add(symbol: String) {
        if (wanted.add(symbol)) send("SUBSCRIBE", listOf(symbol))
    }

    fun remove(symbol: String) {
        if (wanted.remove(symbol)) send("UNSUBSCRIBE", listOf(symbol))
    }

    private fun send(method: String, symbols: List<String>) {
        val w = ws ?: return
        if (!connected || symbols.isEmpty()) return
        val msg = JSONObject()
            .put("method", method)
            .put("params", JSONArray(symbols.map { "${it.lowercase()}@aggTrade" }))
            .put("id", msgId.incrementAndGet())
        w.send(msg.toString())
    }

    private suspend fun run(url: String) {
        var backoff = 2_000L
        while (true) {
            val closed = CompletableDeferred<Unit>()
            val sock = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    backoff = 2_000L
                    ws = webSocket
                    connected = true
                    send("SUBSCRIBE", wanted.toList()) // abonnements à rétablir après une reconnexion
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    parse(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    closed.complete(Unit)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    closed.complete(Unit)
                }
            })
            try {
                closed.await()
            } finally {
                connected = false
                ws = null
                sock.cancel()
            }
            delay(backoff)
            backoff = minOf(backoff * 2, 30_000L)
        }
    }

    private fun parse(text: String) {
        try {
            val d = JSONObject(text).optJSONObject("data") ?: return
            if (d.optString("e") != "aggTrade") return
            val p = d.getString("p").toDouble()
            val q = d.getString("q").toDouble()
            onTrade(d.getString("s"), p, p * q, !d.getBoolean("m"))
        } catch (_: Exception) {
        }
    }
}
