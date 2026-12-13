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
import java.util.concurrent.atomic.AtomicLong

/**
 * Plusieurs connexions WebSocket (150 flux chacune) avec reconnexion automatique
 * et surveillance d'inactivité.
 */
class MarketStream(
    private val client: OkHttpClient,
    private val scope: CoroutineScope,
    private val onCandle: (Candle) -> Unit,
    private val onStatus: (connected: Int, total: Int) -> Unit,
) {
    private val jobs = mutableListOf<Job>()
    private val up = ConcurrentHashMap<Int, Boolean>()
    @Volatile private var total = 0

    @Synchronized
    fun start(url: String, streams: List<String>) {
        stop()
        val chunks = streams.chunked(150)
        total = chunks.size
        onStatus(0, total)
        chunks.forEachIndexed { i, c -> jobs += scope.launch { runConn(i, url, c) } }
    }

    @Synchronized
    fun stop() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        up.clear()
        total = 0
    }

    private fun report() = onStatus(up.values.count { it }, total)

    private suspend fun runConn(id: Int, url: String, streams: List<String>) {
        var backoff = 2_000L
        while (true) {
            val closed = CompletableDeferred<Unit>()
            val last = AtomicLong(System.currentTimeMillis())
            val ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    up[id] = true
                    report()
                    backoff = 2_000L
                    last.set(System.currentTimeMillis())
                    scope.launch {
                        streams.chunked(40).forEachIndexed { n, batch ->
                            val msg = JSONObject()
                                .put("method", "SUBSCRIBE")
                                .put("params", JSONArray(batch))
                                .put("id", id * 100 + n + 1)
                            webSocket.send(msg.toString())
                            delay(300) // limite : 5 messages / seconde
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    last.set(System.currentTimeMillis())
                    parse(text)?.let(onCandle)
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
            val watchdog = scope.launch {
                while (true) {
                    delay(15_000)
                    if (System.currentTimeMillis() - last.get() > 60_000) {
                        ws.cancel()
                        break
                    }
                }
            }
            try {
                closed.await()
            } finally {
                watchdog.cancel()
                up[id] = false
                report()
                ws.cancel()
            }
            delay(backoff)
            backoff = minOf(backoff * 2, 30_000L)
        }
    }

    private fun parse(text: String): Candle? = try {
        val data = JSONObject(text).optJSONObject("data")
        val k = data?.optJSONObject("k")
        if (data == null || k == null) null
        else Candle(
            data.getString("s"), k.getLong("t"), k.getString("c").toDouble(), k.getBoolean("x"),
            k.optString("v", "0").toDoubleOrNull() ?: 0.0
        )
    } catch (e: Exception) {
        null
    }
}
