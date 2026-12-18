package com.calmbreakout

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private const val K7 = 2.0 / 8.0
private const val K25 = 2.0 / 26.0
private const val ARM_BARS = 8
private const val DIP_BARS = 3 // un creux isolé avant la cassure ne désarme plus le signal

fun f(x: Double, d: Int = 4): String = String.format(Locale.US, "%.${d}f", x)

/** Filtre les stablecoins, monnaies fiat et jetons à effet de levier. */
object Universe {
    private val stable = setOf(
        "USDT", "USDC", "FDUSD", "TUSD", "BUSD", "DAI", "USDP", "USDD", "PYUSD", "EURI", "AEUR",
        "UST", "XUSD", "BFUSD", "RLUSD", "SUSD", "GUSD", "LUSD", "IDRT", "BIDR", "VAI",
        "BKRW", "EUR", "GBP", "AUD", "TRY", "BRL", "RUB", "UAH", "PLN", "RON", "CZK", "ARS",
        "JPY", "MXN", "COP", "ZAR", "NGN"
    )
    private val majors = setOf(
        "BTC", "ETH", "BNB", "XRP", "LINK", "ADA", "DOT", "LTC", "EOS", "TRX", "XLM", "SXP",
        "BCH", "XTZ", "FIL", "AAVE", "SUSHI", "1INCH", "UNI", "DOGE", "AVAX", "MATIC", "SOL"
    )

    private val extraStable = setOf("EURC", "EURT", "EURS", "USDX", "USDJ", "CUSD", "ZUSD", "OUSD", "MIM", "MAI", "CRVUSD", "GHO", "TUSDB")

    /** Stablecoin détecté au comportement : prix ≈ 1 $ et amplitude 24 h ≤ 1,2 %. */
    fun looksStable(t: Ticker): Boolean {
        if (t.price <= 0.0 || t.high <= 0.0) return false
        return abs(t.price - 1.0) <= 0.03 && (t.high - t.low) / t.price <= 0.012
    }

    fun parseExcluded(raw: String): Set<String> =
        raw.split(',', ';', ' ', '\n').map { it.trim().uppercase().removeSuffix("USDT") }.filter { it.isNotEmpty() }.toSet()

    /** Jetons en cours de retrait chez Binance : liste intégrée + annonces récupérées au démarrage du scan. */
    val delisted = MutableStateFlow(BUILTIN_DELISTED)

    suspend fun refreshDelistings(api: Api): Int {
        val fetched = try {
            api.delistings()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptySet()
        }
        delisted.value = BUILTIN_DELISTED + fetched
        return fetched.size
    }

    /**
     * Un jeton retiré ou exclu à la main n'est jamais pris. Un jeton « forcé » échappe aux filtres de stablecoins
     * (ex. FRAX, devenu un jeton volatil).
     */
    fun eligible(base: String, excluded: Set<String> = emptySet(), forced: Set<String> = emptySet()): Boolean {
        if (base in excluded || base in delisted.value) return false
        if (base in forced) return true
        if (base in stable || base in extraStable) return false
        if (base.contains("USD")) return false
        val lev = listOf("DOWN", "BULL", "BEAR", "UP").firstOrNull { base.endsWith(it) }
        if (lev != null && base.removeSuffix(lev) in majors) return false
        return true
    }
}

class SymState(val symbol: String) {
    var ema7 = Double.NaN
    var ema25 = Double.NaN
    var gap = 0.0        // écart % à la dernière clôture
    var prevGap = 0.0    // écart % à la clôture précédente
    var liveGap = 0.0    // écart % avec le prix courant
    var price = 0.0
    var volume24h = 0.0
    var calm = 0
    var armed = false
    var sinceCalm = 0
    var bars = 0
    var lastOpenTime = 0L
    var lastTrade = 0L
    var extClosed = 0.0   // % du prix au-dessus de l'EMA25 à la dernière clôture
    var volRatio = 0.0    // volume de la dernière bougie / moyenne des 20 précédentes
    private var dip = 0
    private val gh = DoubleArray(4)   // gh[0] = écart actuel, gh[1] = précédent, ...
    private val ch = DoubleArray(7)   // ch[0] = clôture actuelle, ch[1] = précédente, ...
    private val vols = DoubleArray(20)
    private var volN = 0
    private var volPos = 0
    private var volSum = 0.0

    // Historique des clôtures et volumes : permet de recalculer le calme sans attendre de nouvelles bougies.
    private val hc = ArrayList<Double>()
    private val hv = ArrayList<Double>()
    var catching = false                      // rattrapage des bougies manquées en cours
    val buffer = ArrayList<Candle>()          // bougies clôturées reçues pendant le rattrapage

    /** Rejoue tout l'historique avec les seuils actuels (calme, armement) : aucune attente de nouvelles bougies. */
    fun replay(s: Settings) {
        ema7 = Double.NaN; ema25 = Double.NaN
        calm = 0; armed = false; sinceCalm = 0; bars = 0; dip = 0
        gap = 0.0; prevGap = 0.0; liveGap = 0.0; extClosed = 0.0; volRatio = 0.0
        volN = 0; volPos = 0; volSum = 0.0
        gh.fill(0.0); ch.fill(0.0); vols.fill(0.0)
        for (i in 0 until hc.size) closeBar(hc[i], hv[i], s, false)
    }

    fun closeBar(close: Double, vol: Double, s: Settings, record: Boolean = true) {
        if (record) {
            hc.add(close)
            hv.add(vol)
            if (hc.size > 1500) repeat(300) { hc.removeAt(0); hv.removeAt(0) }
        }
        ema7 = if (ema7.isNaN()) close else close * K7 + ema7 * (1 - K7)
        ema25 = if (ema25.isNaN()) close else close * K25 + ema25 * (1 - K25)
        bars++
        extClosed = (close / ema25 - 1.0) * 100.0
        volRatio = if (volN > 0 && volSum > 0) vol / (volSum / volN) else 0.0
        if (volN == vols.size) volSum -= vols[volPos] else volN++
        vols[volPos] = vol
        volSum += vol
        volPos = (volPos + 1) % vols.size
        prevGap = gap
        gap = (ema7 - ema25) / ema25 * 100.0
        for (k in gh.size - 1 downTo 1) gh[k] = gh[k - 1]
        gh[0] = gap
        for (k in ch.size - 1 downTo 1) ch[k] = ch[k - 1]
        ch[0] = close
        dip = if (gap < -s.calmGapPct) dip + 1 else 0
        if (abs(gap) <= s.calmGapPct) {
            calm++
            sinceCalm = 0
            if (calm >= s.calmBars) armed = true
        } else {
            calm = 0
            if (armed) {
                sinceCalm++
                if (sinceCalm > ARM_BARS || dip >= DIP_BARS) armed = false
            }
        }
        liveGap = gap
    }

    /** Confirmation anti-fausse cassure : écart croissant sur N bougies et/ou clôture au-dessus des N précédentes. */
    fun confirmed(s: Settings): Boolean {
        for (k in 0 until s.confirmBars.coerceIn(0, 3)) if (!(gh[k] > gh[k + 1])) return false
        val n = s.breakHighBars.coerceIn(0, 6)
        if (n > 0) {
            var m = -Double.MAX_VALUE
            for (k in 1..n) if (ch[k] > m) m = ch[k]
            if (!(ch[0] > m)) return false
        }
        return true
    }

    /** Momentum : hausse en % du prix sur les N dernières bougies (en direct, la bougie en cours est incluse). */
    fun momentum(s: Settings, live: Double?): Double {
        val n = s.momBars.coerceIn(1, 6)
        val base = if (live == null) ch[n] else ch[n - 1]
        val last = live ?: ch[0]
        return if (base > 0) (last / base - 1.0) * 100.0 else 0.0
    }

    fun updateLive(p: Double) {
        if (ema25.isNaN()) return
        val e7 = p * K7 + ema7 * (1 - K7)
        val e25 = p * K25 + ema25 * (1 - K25)
        liveGap = (e7 - e25) / e25 * 100.0
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class Engine(private val app: Context) {

    // ---- État observable par l'UI
    val running = MutableStateFlow(false)
    val status = MutableStateFlow("Arrêté")
    val conn = MutableStateFlow(0 to 0)
    val symbols = MutableStateFlow<List<SymbolView>>(emptyList())
    val positions = MutableStateFlow<List<PositionView>>(emptyList())
    val journal = MutableStateFlow<List<TradeRecord>>(emptyList())
    val logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val balance = MutableStateFlow<Double?>(null)
    val batteryIgnored = MutableStateFlow(true)

    val store = SettingsStore(app)
    private val files = Files(app)

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val wsClient = client.newBuilder().readTimeout(0, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build()
    private val api = Api(client)
    val backtester = Backtester(api, store)

    // Toute la logique d'état tourne sur un seul thread : pas de verrous nécessaires.
    private val loop = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + loop)
    private val candles = Channel<Candle>(Channel.UNLIMITED)
    private val stream = MarketStream(wsClient, scope, { candles.trySend(it) }, { c, t -> conn.value = c to t })

    private val states = HashMap<String, SymState>()
    private var rules: Map<String, SymbolRule> = emptyMap()
    private val open = LinkedHashMap<String, Position>()
    private val buying = HashSet<String>()
    private val selling = HashSet<String>()
    private val retryAt = HashMap<String, Long>()
    private val fpv = java.util.concurrent.ConcurrentHashMap<String, FpvTracker>()
    private val tradeFlow = FlowStream(wsClient, scope) { sym, price, quote, buyerTaker ->
        fpv[sym]?.onTrade(System.currentTimeMillis(), price, quote, buyerTaker)
    }
    private var keyWarned = false
    private var job: Job? = null

    private var exclRaw = ""
    private var exclSet: Set<String> = emptySet()
    private fun excluded(s: Settings): Set<String> {
        if (s.excluded != exclRaw) {
            exclRaw = s.excluded
            exclSet = Universe.parseExcluded(s.excluded)
        }
        return exclSet
    }

    private var forcedRaw = ""
    private var forcedSet: Set<String> = emptySet()
    private fun forced(s: Settings): Set<String> {
        if (s.forced != forcedRaw) {
            forcedRaw = s.forced
            forcedSet = Universe.parseExcluded(s.forced)
        }
        return forcedSet
    }

    private fun baseOf(symbol: String) = symbol.removeSuffix("USDT")

    private fun priceOk(p: Double, s: Settings) =
        (s.minPrice <= 0.0 || p >= s.minPrice) && (s.maxPrice <= 0.0 || p <= s.maxPrice)

    private fun passes(st: SymState, s: Settings): Boolean {
        return priceOk(st.price, s) && Universe.eligible(baseOf(st.symbol), excluded(s), forced(s))
    }

    init {
        // Changer d'intervalle ou de source de données redémarre le scan : les seuils et les bougies doivent concorder.
        scope.launch {
            store.flow.map { it.timeframe to it.realMarketData }.distinctUntilChanged().drop(1).collect {
                if (running.value) restart()
            }
        }
        // Seuils de calme modifiés : on recalcule l'état de chaque jeton depuis l'historique déjà chargé.
        scope.launch {
            store.flow.map { it.calmGapPct to it.calmBars }.distinctUntilChanged().drop(1).collect {
                if (running.value && states.isNotEmpty()) {
                    val cur = store.flow.value
                    states.values.forEach { st -> st.replay(cur) }
                    log("Seuils de calme modifiés : état recalculé depuis l'historique (${states.size} jetons)")
                }
            }
        }
        files.loadPositions().forEach { open[it.symbol] = it }
        journal.value = files.loadTrades().reversed()
        publishPositions()
    }

    // ---- Contrôle
    fun start() {
        if (job?.isActive == true) return
        running.value = true
        job = scope.launch {
            try {
                runEngine()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Erreur : ${e.message}")
                status.value = "Erreur : ${e.message}"
                stream.stop()
                tradeFlow.stop()
                running.value = false
            }
        }
    }

    private fun restart() {
        scope.launch {
            log("Intervalle ou source modifié : redémarrage du scan")
            val j = job
            job = null
            j?.cancelAndJoin()
            stream.stop()
            tradeFlow.stop()
            start()
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        stream.stop()
        tradeFlow.stop()
        running.value = false
        status.value = "Arrêté"
        conn.value = 0 to 0
        symbols.value = emptyList()
    }

    fun manualClose(symbol: String) {
        scope.launch {
            val p = open[symbol] ?: return@launch
            retryAt.remove(symbol)
            closePosition(p, "Manuel")
        }
    }

    fun refreshBalance() {
        scope.launch { loadBalance() }
    }

    suspend fun testConnection(): String {
        val s = store.flow.value
        val k = s.apiKey
        val sec = s.apiSecret
        if (k.isBlank() || sec.isBlank()) return "Échec : clé API ou clé secrète vide."
        if (sec.contains("BEGIN") || sec.contains("PRIVATE")) {
            return "Échec : une clé privée Ed25519 a été détectée. L'app utilise des clés HMAC_SHA256 : " +
                "sur demo.binance.com (Demo Trading → Gestion des API), choisissez « Generate HMAC_SHA256 Key »."
        }
        if (k == sec) return "Échec : la clé API et la clé secrète sont identiques."
        return try {
            api.syncTime()
            val b = api.usdtBalance(s)
            balance.value = b
            "Connexion réussie · solde ${f(b, 2)} USDT"
        } catch (e: Exception) {
            val m = e.message ?: "erreur inconnue"
            if (m.contains("-2015") || m.contains("Invalid API-key", ignoreCase = true)) {
                "Échec : clé refusée par demo-api.binance.com ($m).\n" +
                    "Vérifiez : 1) clés créées sur demo.binance.com (Demo Trading, pas le compte réel binance.com, ni testnet.binance.vision, ni Futures) ; " +
                    "2) type HMAC_SHA256, pas Ed25519 ; 3) clé et secret non inversés, sans espace ni retour à la ligne. " +
                    "Longueurs actuelles : ${k.length} / ${sec.length} (attendu : 64 / 64)."
            } else {
                "Échec : $m"
            }
        }
    }

    fun csv(): String = files.toCsv(journal.value)

    fun clearJournal() {
        files.clearTrades()
        journal.value = emptyList()
    }

    // ---- Cycle principal
    private suspend fun runEngine() {
        val s = store.flow.value
        states.clear()
        while (candles.tryReceive().isSuccess) { /* vider */ }

        status.value = "Synchronisation du mode Demo…"
        api.syncTime()
        rules = api.demoRules()
        log("Demo : ${rules.size} paires USDT négociables")

        val rest = if (s.realMarketData) Api.REAL_REST else Api.DEMO_REST
        status.value = "Chargement des marchés…"
        val nDel = Universe.refreshDelistings(api)
        log("Délistages exclus : ${Universe.delisted.value.sorted().joinToString(", ")}" + if (nDel > 0) " ($nDel lus sur Binance)" else " (liste intégrée)")
        val excl = Universe.parseExcluded(s.excluded)
        val forcedSet = Universe.parseExcluded(s.forced)
        val candidates = api.tickers(rest).filter { t ->
            val base = baseOf(t.symbol)
            t.symbol.endsWith("USDT") && base.isNotEmpty() &&
                Universe.eligible(base, excl, forcedSet) && (base in forcedSet || !Universe.looksStable(t)) &&
                t.quoteVolume >= s.minVolume24h && priceOk(t.price, s)
        }
        // Vérification d'existence : seuls les jetons réellement négociables sur demo.binance.com sont scannés.
        val universe = if (rules.isEmpty()) candidates else candidates.filter { it.symbol in rules }
        val absent = candidates.size - universe.size
        if (absent > 0) {
            val names = candidates.filter { it.symbol !in rules }.sortedByDescending { it.quoteVolume }
                .take(8).joinToString(", ") { baseOf(it.symbol) }
            log("$absent jetons absents de Demo ignorés (ex. $names)")
        }
        if (universe.isEmpty()) {
            status.value = "Aucun jeton éligible : élargissez le volume minimum ou l'intervalle de prix"
            running.value = false
            return
        }
        universe.forEach { t ->
            states[t.symbol] = SymState(t.symbol).also { it.price = t.price; it.volume24h = t.quoteVolume }
        }
        log("${states.size} jetons vérifiés sur Demo et surveillés (${if (s.realMarketData) "marché réel" else "demo"}, ${s.timeframe})")

        seed(universe.map { it.symbol }, s, rest)

        status.value = "Connexion WebSocket…"
        val wsUrl = if (s.realMarketData) Api.REAL_WS else Api.DEMO_WS
        stream.start(wsUrl, states.keys.map { "${it.lowercase()}@kline_${s.timeframe}" })
        status.value = "Scan actif · ${states.size} jetons"
        // Flux de transactions pour la sortie FPV : positions déjà ouvertes reprises au démarrage comprises
        tradeFlow.start(wsUrl)
        open.keys.forEach { sym ->
            fpv.getOrPut(sym) { FpvTracker(System.currentTimeMillis()) }
            tradeFlow.add(sym)
        }

        coroutineScope {
            launch { while (true) { publish(); delay(1000) } }
            launch { while (true) { loadBalance(); delay(30_000) } }
            launch { while (true) { fpvTick(); delay(1000) } }
            for (c in candles) handle(c)
        }
    }

    /**
     * Sortie FPV, évaluée chaque seconde pour chaque position ouverte : on garde tant que FPVa >= FPVv, on clôture
     * dès que FPVa < FPVv. Sans flux de transactions, la sortie par écart EMA prend le relais (voir manage).
     */
    private fun fpvTick() {
        val s = store.flow.value
        if (s.fpvWindowSec <= 0 || !tradeFlow.connected) return
        val now = System.currentTimeMillis()
        for (sym in open.keys.toList()) {
            val p = open[sym] ?: continue
            if (sym in selling || (retryAt[sym] ?: 0L) > now) continue
            val snap = fpv[sym]?.snapshot(now, s.fpvWindowSec * 1000L) ?: continue
            // Lissage : EMA sur FPVa et FPVv, mise à jour à chaque seconde même quand le volume est insuffisant
            val sm = fpv[sym]?.smooth(snap, s.fpvSmoothN) ?: continue
            // Filtre de volume : sous le minimum (achats + ventes dans la fenêtre), le signal de sortie n'est pas validé
            if (snap.ready && sm.ready && snap.buyQuote + snap.sellQuote >= s.fpvMinFlowUsdt && sm.fpvV > s.fpvRatio * sm.fpvA) {
                log("FPV $sym : FPVv ${fmtFpv(sm.fpvV)} > ${f(s.fpvRatio, 2)} × FPVa ${fmtFpv(sm.fpvA)}${if (s.fpvSmoothN > 1) " (EMA ${s.fpvSmoothN}) · brut ${fmtFpv(snap.fpvA)} / ${fmtFpv(snap.fpvV)}" else ""} · hausse ${f(snap.upPct, 3)} % / baisse ${f(snap.downPct, 3)} % · achats ${f(snap.buyQuote, 0)} / ventes ${f(snap.sellQuote, 0)} USDT")
                closePosition(p, "Force vendeuse > acheteuse")
            }
        }
    }

    /** Nombre de bougies d'historique à charger : la durée de calme exigée + de quoi chauffer les EMA. */
    private fun seedBars(s: Settings) = (s.calmBars + 150).coerceIn(250, 1000)

    /**
     * Charge l'historique de chaque jeton et le rejoue bougie par bougie : le calme déjà atteint dans le passé
     * (et l'armement) est connu dès le démarrage, sans attendre de nouvelles bougies.
     */
    private suspend fun seed(symbols: List<String>, s: Settings, rest: String) = coroutineScope {
        val sem = Semaphore(6)
        val depth = seedBars(s)
        var done = 0
        var failed = 0
        symbols.map { sym ->
            async {
                sem.withPermit {
                    var ks: List<Candle>? = null
                    for (attempt in 0..1) {
                        try {
                            ks = api.closedKlines(rest, sym, s.timeframe, depth)
                            break
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            if (attempt == 0) delay(800)
                        }
                    }
                    val st = states[sym]
                    if (ks == null) failed++
                    else if (st != null) for (k in ks) {
                        st.closeBar(k.close, k.vol, s)
                        st.lastOpenTime = k.openTime
                        st.price = k.close
                    }
                    done++
                    if (done % 20 == 0 || done == symbols.size) status.value = "Initialisation… $done/${symbols.size}"
                }
            }
        }.awaitAll()
        val ready = states.values.filter { it.bars > 0 }
        log(
            "Historique rejoué : ${ready.size}/${symbols.size} jetons sur $depth bougies · calme déjà atteint (≥ ${s.calmBars} barres) : " +
                "${ready.count { it.calm >= s.calmBars }} · armés : ${ready.count { it.armed }}" +
                if (failed > 0) " · $failed jeton(s) sans historique (rattrapage au fil des bougies)" else ""
        )
    }

    /** Récupère par REST les bougies manquées (coupure réseau, veille, écart entre le chargement et le flux) puis applique celles reçues entre-temps. */
    private fun catchUp(st: SymState) {
        scope.launch {
            try {
                val s = store.flow.value
                val rest = if (s.realMarketData) Api.REAL_REST else Api.DEMO_REST
                val tfMs = tfMinutes(s.timeframe) * 60_000L
                val first = st.buffer.firstOrNull()
                val need = if (st.lastOpenTime == 0L || first == null) seedBars(s)
                else ((first.openTime - st.lastOpenTime) / tfMs).toInt() + 2
                val ks = api.closedKlines(rest, st.symbol, s.timeframe, need.coerceIn(2, 1000))
                for (k in ks) if (k.openTime > st.lastOpenTime) {
                    st.closeBar(k.close, k.vol, s)
                    st.lastOpenTime = k.openTime
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // réseau indisponible : on applique les bougies reçues, avec un trou possible
            } finally {
                val s = store.flow.value
                val pending = st.buffer.toList()
                st.buffer.clear()
                st.catching = false
                var applied = false
                for (c in pending) if (c.openTime > st.lastOpenTime) {
                    st.lastOpenTime = c.openTime
                    st.closeBar(c.close, c.vol, s)
                    applied = true
                }
                if (applied) {
                    st.updateLive(st.price)
                    manage(st, true, s)
                }
            }
        }
    }

    private fun handle(c: Candle) {
        val st = states[c.symbol] ?: return
        val s = store.flow.value
        st.price = c.close
        if (st.catching) {
            if (c.closed && c.openTime > st.lastOpenTime) st.buffer.add(c)
            return
        }
        if (c.closed) {
            if (c.openTime <= st.lastOpenTime) return
            val tfMs = tfMinutes(s.timeframe) * 60_000L
            if (st.lastOpenTime == 0L || c.openTime - st.lastOpenTime > tfMs) {
                // Bougie(s) manquée(s) : on rattrape l'historique avant de continuer le calcul.
                st.catching = true
                st.buffer.add(c)
                catchUp(st)
                return
            }
            st.lastOpenTime = c.openTime
            st.closeBar(c.close, c.vol, s)
        }
        st.updateLive(c.close)
        manage(st, c.closed, s)
    }

    // ---- Stratégie : divergence EMA7 / EMA25
    private fun manage(st: SymState, closedBar: Boolean, s: Settings) {
        val sym = st.symbol
        val now = System.currentTimeMillis()
        val evalNow = !s.signalOnClose || closedBar
        val g = if (s.signalOnClose) st.gap else st.liveGap
        val prev = if (s.signalOnClose) st.prevGap else st.gap

        val pos = open[sym]
        if (pos != null) {
            if (sym in selling || (retryAt[sym] ?: 0L) > now) return
            var p = pos
            val ref = if (p.peakPrice > 0) p.peakPrice else p.entryPrice
            val beActive = s.breakEvenPct > 0 && ref >= p.entryPrice * (1 + s.breakEvenPct / 100.0)
            val newGapPeak = evalNow && g > p.peakGap
            if (st.price > ref || newGapPeak) {
                p = p.copy(peakGap = if (newGapPeak) g else p.peakGap, peakPrice = maxOf(ref, st.price))
                open[sym] = p
            }
            var stopLevel = 0.0
            var stopWhy = ""
            if (s.stopLossPct > 0) { stopLevel = p.entryPrice * (1 - s.stopLossPct / 100.0); stopWhy = "Stop-loss" }
            if (beActive) {
                val l = p.entryPrice * 1.001
                if (l > stopLevel) { stopLevel = l; stopWhy = "Break-even" }
            }
            if (s.priceTrailPct > 0) {
                val l = ref * (1 - s.priceTrailPct / 100.0)
                if (l > stopLevel) { stopLevel = l; stopWhy = "Stop suiveur" }
            }
            if (s.giveBackPct > 0 && ref >= p.entryPrice * (1 + GB_MIN_GAIN / 100.0)) {
                val l = ref - (ref - p.entryPrice) * s.giveBackPct / 100.0
                if (l > stopLevel) { stopLevel = l; stopWhy = "Repli du gain" }
            }
            // Le repli toléré grandit avec le pic : on laisse courir les grosses envolées.
            val drop = maxOf(s.exitDropPct, p.peakGap * s.trailPct / 100.0)
            // Sortie FPV : décidée chaque seconde par fpvTick. Tant qu'elle est active, la sortie par écart EMA est suspendue ;
            // si le flux de transactions est coupé, elle reprend.
            val fpvDecides = s.fpvWindowSec > 0 && tradeFlow.connected && fpv.containsKey(sym)
            val reason: String? = when {
                stopLevel > 0 && st.price <= stopLevel -> stopWhy
                fpvDecides -> null
                evalNow && g < p.peakGap && (g <= 0.0 || g <= p.peakGap - drop) -> "Écart EMA décroissant"
                else -> null
            }
            if (reason != null) closePosition(p, reason)
            return
        }

        if (!evalNow || !s.autoTrade) return
        if (!st.armed || g < s.entryGapPct || g <= prev) return
        // Filtres anti-poursuite et confirmation par le volume
        val ext = if (s.signalOnClose) st.extClosed else (st.price / st.ema25 - 1.0) * 100.0
        if (s.maxExtPct > 0 && ext > s.maxExtPct) return
        if (s.minVolRatio > 0 && st.volRatio < s.minVolRatio) return
        if (!st.confirmed(s)) return
        // Filtre de momentum : feu vert obligatoire, la cassure doit être rapide
        if (s.momBars > 0 && s.momPct > 0 && st.momentum(s, if (s.signalOnClose) null else st.price) < s.momPct) return
        if (sym in buying || open.size + buying.size >= s.maxPositions) return
        if (now - st.lastTrade < s.cooldownMin * 60_000L) return
        if (st.volume24h < s.minVolume24h || st.bars < 30 || !passes(st, s)) return
        openPosition(st, g, s)
    }

    private fun openPosition(st: SymState, gap: Double, s: Settings) {
        val sym = st.symbol
        st.lastTrade = System.currentTimeMillis()
        val rule = rules[sym]
        if (rule == null) {
            log("Cassure détectée sur $sym : jeton absent du mode Demo, aucun ordre")
            Notifier.trade(app, 100 + abs(sym.hashCode() % 1000), "Signal · $sym", "Cassure détectée, mais $sym n'existe pas sur le mode Demo : aucun ordre passé.")
            return
        }
        if (s.apiKey.isBlank() || s.apiSecret.isBlank()) {
            if (!keyWarned) {
                keyWarned = true
                log("Signal sur $sym ignoré : clés API Demo absentes")
            }
            return
        }
        if (s.quoteAmount < rule.minNotional) {
            log("$sym : montant ${f(s.quoteAmount, 2)} inférieur au minimum ${f(rule.minNotional, 2)} USDT")
            return
        }
        buying.add(sym)
        if (s.fpvWindowSec > 0) tradeFlow.add(sym) // le flux de transactions est prêt avant l'exécution
        log("Cassure détectée sur $sym · écart ${f(gap, 3)} %")
        scope.launch {
            try {
                val r = api.marketBuy(s, sym, rule.base, s.quoteAmount)
                val entry = r.quote / r.grossQty
                open[sym] = Position(sym, r.netQty, entry, r.quote, System.currentTimeMillis(), gap, entry)
                fpv[sym] = FpvTracker(System.currentTimeMillis()) // la mesure FPV repart de zéro à l'ouverture
                files.savePositions(open.values)
                st.armed = false
                publishPositions()
                log("ACHAT $sym à ${f(entry, 6)} · ${f(r.quote, 2)} USDT")
                Notifier.trade(app, 100 + abs(sym.hashCode() % 1000), "Position ouverte · $sym", "Entrée ${f(entry, 6)} · écart EMA ${f(gap, 3)} %")
                loadBalance()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Achat $sym refusé : ${e.message}")
            } finally {
                buying.remove(sym)
                if (sym !in open) tradeFlow.remove(sym)
            }
        }
    }

    private fun closePosition(p: Position, reason: String) {
        if (!selling.add(p.symbol)) return
        scope.launch {
            try {
                val s = store.flow.value
                val rule = rules[p.symbol] ?: api.demoRules().also { rules = it }[p.symbol]
                    ?: throw IllegalStateException("paire introuvable sur le mode Demo")
                val qty = BigDecimal.valueOf(p.qty).divide(rule.step, 0, RoundingMode.DOWN).multiply(rule.step)
                require(qty.signum() > 0 && qty >= rule.minQty) { "quantité trop faible pour être vendue" }
                val r = api.marketSell(s, p.symbol, rule.base, qty)
                val exit = r.quote / r.grossQty
                // Le pas de quantité peut laisser un reliquat invendu : le PnL ne compte que la part réellement vendue
                val soldFrac = if (p.qty > 0) (r.grossQty / p.qty).coerceIn(0.0, 1.0) else 1.0
                val costSold = p.cost * soldFrac
                val pnl = r.quote - costSold
                if (soldFrac < 0.999) log("Reliquat non vendu sur ${p.symbol} : ${f(p.qty - r.grossQty, 6)} ${rule.base} (pas de quantité ${rule.step.toPlainString()})")
                val rec = TradeRecord(
                    p.symbol, r.grossQty, p.entryPrice, exit, costSold, r.quote, pnl,
                    pnl / costSold * 100.0, p.openedAt, System.currentTimeMillis(), reason
                )
                open.remove(p.symbol)
                fpv.remove(p.symbol)
                tradeFlow.remove(p.symbol)
                files.savePositions(open.values)
                files.appendTrade(rec)
                journal.value = listOf(rec) + journal.value
                states[p.symbol]?.lastTrade = System.currentTimeMillis()
                publishPositions()
                log("VENTE ${p.symbol} à ${f(exit, 6)} · PnL ${f(pnl, 3)} USDT (${reason})")
                Notifier.trade(
                    app, 100 + abs(p.symbol.hashCode() % 1000), "Position clôturée · ${p.symbol}",
                    "$reason · PnL ${f(pnl, 3)} USDT (${f(rec.pnlPct, 2)} %)"
                )
                loadBalance()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                retryAt[p.symbol] = System.currentTimeMillis() + 60_000L
                log("Vente ${p.symbol} échouée : ${e.message}")
            } finally {
                selling.remove(p.symbol)
            }
        }
    }

    // ---- Publication vers l'UI
    private fun publish() {
        val s = store.flow.value
        val list = states.values.filter { it.price > 0 && !it.ema25.isNaN() && (it.symbol in open || passes(it, s)) }.map { st ->
            val g = st.liveGap
            val phase = when {
                st.symbol in open || (st.armed && g >= s.entryGapPct) -> Phase.BREAKOUT
                st.armed && g > s.calmGapPct -> Phase.WAKING
                st.calm >= s.calmBars -> Phase.CALM
                else -> Phase.NORMAL
            }
            SymbolView(st.symbol, st.price, g, phase, st.calm, st.volume24h)
        }
        symbols.value = list.sortedWith(
            compareBy<SymbolView>(
                { -it.phase.ordinal },
                { if (it.phase == Phase.CALM) -it.calmBars.toDouble() else -abs(it.gapPct) }
            )
        )
        publishPositions()
    }

    private fun publishPositions() {
        positions.value = open.values.map { p ->
            val st = states[p.symbol]
            val price = st?.price ?: 0.0
            PositionView(p, price, if (price > 0) (price / p.entryPrice - 1) * 100.0 else 0.0, st?.liveGap ?: 0.0)
        }
    }

    private suspend fun loadBalance() {
        val s = store.flow.value
        if (s.apiKey.isBlank() || s.apiSecret.isBlank()) return
        try {
            balance.value = api.usdtBalance(s)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private fun log(msg: String) {
        Log.d("CalmBreakout", msg)
        logs.update { (listOf(LogEntry(System.currentTimeMillis(), msg)) + it).take(300) }
    }
}
