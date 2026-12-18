package com.calmbreakout.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calmbreakout.BuildConfig
import com.calmbreakout.Settings
import com.calmbreakout.TIMEFRAMES
import com.calmbreakout.Universe
import com.calmbreakout.tfMinutes
import com.calmbreakout.TradingApp
import kotlinx.coroutines.launch
import java.math.BigDecimal

@Composable
fun SettingsScreen(pad: PaddingValues) {
    val e = TradingApp.engine
    val s by e.store.flow.collectAsState()
    val epoch by e.store.epoch.collectAsState()
    var excl by remember { mutableStateOf(s.excluded) }
    var forcedTxt by remember { mutableStateOf(s.forced) }
    val delisted by Universe.delisted.collectAsState()
    val scope = rememberCoroutineScope()
    fun upd(f: (Settings) -> Settings) = e.store.update(f)

    var key by remember { mutableStateOf(s.apiKey) }
    var secret by remember { mutableStateOf(s.apiSecret) }
    var showSecret by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(pad),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { ScreenTitle("Réglages", "Les clés sont chiffrées sur l'appareil") }

        item {
            Section("API Demo Binance", "Clés HMAC_SHA256 créées sur demo.binance.com (Demo Trading)") {
                if (BuildConfig.BINANCE_API_KEY.isNotBlank()) {
                    Text(
                        "Clés fournies au build (.env). Un champ saisi ici les remplace ; vide, elles redeviennent actives.",
                        color = Pal.Waking, fontSize = 12.sp
                    )
                }
                OutlinedTextField(
                    value = key, onValueChange = { v -> val c = v.filter { ch -> !ch.isWhitespace() }; key = c; upd { s -> s.copy(apiKey = c) } },
                    label = { Text("Clé API") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = secret, onValueChange = { v -> val c = v.filter { ch -> !ch.isWhitespace() }; secret = c; upd { s -> s.copy(apiSecret = c) } },
                    label = { Text("Clé secrète") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showSecret = !showSecret }) {
                            Icon(if (showSecret) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null)
                        }
                    }
                )
                Button(
                    onClick = {
                        testing = true
                        testMsg = null
                        scope.launch { testMsg = e.testConnection(); testing = false }
                    },
                    enabled = !testing && key.isNotBlank() && secret.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Pal.Mint, contentColor = Color(0xFF00281D)),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (testing) "Test en cours…" else "Tester la connexion", fontWeight = FontWeight.Bold) }
                testMsg?.let {
                    Text(it, color = if (it.startsWith("Échec")) Pal.Red else Pal.Mint, fontSize = 13.sp)
                }
            }
        }

        item {
            Section("Source des données", "Un changement redémarre le scan automatiquement") {
                ToggleRow(
                    "Marché réel (flux public)",
                    "Signaux calculés sur les vrais cours Binance, ordres envoyés à Binance Demo",
                    s.realMarketData
                ) { v -> upd { it.copy(realMarketData = v) } }
            }
        }

        item {
            Section("Stratégie EMA7 / EMA25", "Écart = (EMA7 − EMA25) / EMA25, en pourcentage") {
              key(epoch) {
                Text("Intervalle des bougies (15 min, 30 min ou 1 h)", color = Pal.Muted, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TIMEFRAMES.forEach { tf ->
                        FilterChip(
                            selected = s.timeframe == tf, onClick = { upd { it.copy(timeframe = tf) } },
                            label = { Text(tf) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = Pal.Mint.copy(alpha = 0.18f), selectedLabelColor = Pal.Mint
                            )
                        )
                    }
                }
                PairRow(
                    { NumField("Écart de calme ≤", s.calmGapPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(calmGapPct = v) } } },
                    { NumField("Durée de calme", s.calmBars * tfMinutes(s.timeframe) / 60.0, "h", Modifier.weight(1f)) { v -> upd { it.copy(calmBars = Math.round(v * 60.0 / tfMinutes(it.timeframe)).toInt().coerceAtLeast(1)) } } },
                )
                PairRow(
                    { NumField("Écart d'entrée ≥", s.entryGapPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(entryGapPct = v) } } },
                    { NumField("Repli de sortie", s.exitDropPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(exitDropPct = v) } } },
                )
                Text(
                    "Durée de calme : le temps pendant lequel les EMA restent collées avant qu'une cassure soit acceptée. " +
                        "Actuellement ${s.calmBars} barres de ${s.timeframe}. Plus elle est longue, moins il y a de trades, mais plus ils sont sélectifs.",
                    color = Pal.Muted, fontSize = 12.sp
                )
                PairRow(
                    { NumField("Suivi du pic", s.trailPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(trailPct = v.coerceAtLeast(0.0)) } } },
                    { NumField("Break-even dès", s.breakEvenPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(breakEvenPct = v.coerceAtLeast(0.0)) } } },
                )
                PairRow(
                    { NumField("Extension max", s.maxExtPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(maxExtPct = v.coerceAtLeast(0.0)) } } },
                    { NumField("Volume min", s.minVolRatio, "×", Modifier.weight(1f)) { v -> upd { it.copy(minVolRatio = v.coerceAtLeast(0.0)) } } },
                )
                PairRow(
                    { NumField("Stop suiveur", s.priceTrailPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(priceTrailPct = v.coerceAtLeast(0.0)) } } },
                    { NumField("Hausse confirmée", s.confirmBars.toDouble(), "barres", Modifier.weight(1f), int = true) { v -> upd { it.copy(confirmBars = v.toInt().coerceIn(0, 3)) } } },
                )
                PairRow(
                    { NumField("Clôture > plus haut des", s.breakHighBars.toDouble(), "clôtures", Modifier.weight(1f), int = true) { v -> upd { it.copy(breakHighBars = v.toInt().coerceIn(0, 6)) } } },
                    { NumField("Repli du gain max", s.giveBackPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(giveBackPct = v.coerceIn(0.0, 90.0)) } } },
                )
                PairRow(
                    { NumField("Momentum sur", s.momBars.toDouble(), "barres", Modifier.weight(1f), int = true) { v -> upd { it.copy(momBars = v.toInt().coerceIn(0, 6)) } } },
                    { NumField("Momentum min", s.momPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(momPct = v.coerceAtLeast(0.0)) } } },
                )
                Text(
                    "Momentum : feu vert indispensable avant tout ordre. Le prix doit avoir gagné au moins ce pourcentage sur les N dernières bougies, donc la cassure doit être rapide ; une cassure lente est ignorée. 0 = désactivé. " +
                        "Suivi du pic : la sortie attend que l'écart perde ce pourcentage de son maximum, ce qui laisse courir les grosses envolées. " +
                        "Break-even : après ce gain, le stop remonte au prix d'entrée. Extension max : pas d'achat si le prix est déjà plus de X % au-dessus de l'EMA25. " +
                        "Volume min : la bougie doit dépasser X fois la moyenne des 20 précédentes. Stop suiveur : sortie si le prix recule de X % depuis son plus haut. " +
                        "Hausse confirmée : l'écart doit croître sur N bougies de suite (max 3). Clôture > plus haut : la clôture doit dépasser les N précédentes (max 6). Repli du gain max : sortie quand le prix a rendu ce % de son gain maximal (ex. 20 % : après +10 %, sortie à +8 %), actif dès +1 %. 0 = désactivé.",
                    color = Pal.Muted, fontSize = 12.sp
                )
                Text(
                    "Les seuils sont mémorisés pour chaque intervalle. Changer d'intervalle charge ceux de l'intervalle choisi (valeurs optimisées la première fois).",
                    color = Pal.Muted, fontSize = 12.sp
                )
                OutlinedButton(onClick = { e.store.resetProfile() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Rétablir les seuils optimisés pour ${s.timeframe}")
                }
                ToggleRow(
                    "Signaux à la clôture de bougie",
                    "Plus fiable. Désactivé : réaction à chaque tick, plus rapide mais plus bruyant",
                    s.signalOnClose
                ) { v -> upd { it.copy(signalOnClose = v) } }
              }
            }
        }

        item {
            Section("Risque", "Chaque position est ouverte au marché") {
              key(epoch) {
                PairRow(
                    { NumField("Montant par trade", s.quoteAmount, "USDT", Modifier.weight(1f)) { v -> upd { it.copy(quoteAmount = v) } } },
                    { NumField("Positions max", s.maxPositions.toDouble(), "", Modifier.weight(1f), int = true) { v -> upd { it.copy(maxPositions = v.toInt().coerceAtLeast(1)) } } },
                )
                PairRow(
                    { NumField("Stop-loss (0 = off)", s.stopLossPct, "%", Modifier.weight(1f)) { v -> upd { it.copy(stopLossPct = v) } } },
                    { NumField("Pause par jeton", s.cooldownMin.toDouble(), "min", Modifier.weight(1f), int = true) { v -> upd { it.copy(cooldownMin = v.toInt().coerceAtLeast(0)) } } },
                )
                NumField("Sortie FPV : fenêtre glissante (0 = off)", s.fpvWindowSec.toDouble(), "s", Modifier.fillMaxWidth(), int = true) { v -> upd { it.copy(fpvWindowSec = v.toInt().coerceIn(0, 120)) } }
                Text(
                    "Sortie FPV : après l'ouverture, chaque seconde, on compare la poussée des acheteurs (FPVa = momentum haussier × volume acheteur ajouté à la bougie) " +
                        "à celle des vendeurs (FPVv = momentum baissier × volume vendeur ajouté à la bougie) sur une fenêtre glissante (10 s par défaut, conseillé 10 à 15 ; 1 = dernière seconde, très bruité ; " +
                        "plus grand = plus lissé). On garde la position tant que FPVv ne dépasse pas le seuil × FPVa ; au-delà on sort. Elle remplace la sortie « écart EMA décroissant » ; " +
                        "stop-loss, break-even et stops suiveurs restent actifs. 0 = désactivée. Le volume minimum évite de décider sur quelques petites transactions : en dessous, la FPV ne dit rien et la position est gardée.",
                    color = Pal.Muted, fontSize = 12.sp
                )
                NumField("Sortie FPV : lissage EMA de FPVa/FPVv (0 = brut)", s.fpvSmoothN.toDouble(), "s", Modifier.fillMaxWidth(), int = true) { v -> upd { it.copy(fpvSmoothN = v.toInt().coerceIn(0, 30)) } }
                Text(
                    "Lissage : FPVa et FPVv passent dans une moyenne mobile exponentielle (5 ou 9 par exemple, une évaluation par seconde) pour qu'un seul gros ordre isolé ne déclenche pas la sortie. " +
                        "La sortie n'est évaluée qu'après autant de secondes que la période. 0 ou 1 = valeurs brutes.",
                    color = Pal.Muted, fontSize = 12.sp
                )
                NumField("Sortie FPV : seuil FPVv / FPVa (hystérésis)", s.fpvRatio, "×", Modifier.fillMaxWidth()) { v -> upd { it.copy(fpvRatio = v.coerceIn(1.0, 5.0)) } }
                Text(
                    "Hystérésis : on ne sort que si FPVv dépasse FPVa d'au moins ce facteur (1,3 = 30 % de plus), pour ne pas sortir sur un 50,1 % contre 49,9 %. 1 = dès que FPVv > FPVa.",
                    color = Pal.Muted, fontSize = 12.sp
                )
                NumField("Sortie FPV : volume minimum dans la fenêtre", s.fpvMinFlowUsdt, "USDT", Modifier.fillMaxWidth()) { v -> upd { it.copy(fpvMinFlowUsdt = v.coerceAtLeast(0.0)) } }
                NumField("Volume minimum sur 24 h", s.minVolume24h, "USDT", Modifier.fillMaxWidth()) { v -> upd { it.copy(minVolume24h = v) } }
              }
            }
        }

        item {
            Section("Filtre des jetons", "Les stablecoins sont toujours exclus automatiquement") {
                PairRow(
                    { NumField("Prix min", s.minPrice, "USDT", Modifier.weight(1f)) { v -> upd { it.copy(minPrice = v.coerceAtLeast(0.0)) } } },
                    { NumField("Prix max", s.maxPrice, "USDT", Modifier.weight(1f)) { v -> upd { it.copy(maxPrice = v.coerceAtLeast(0.0)) } } },
                )
                Text("0 = pas de limite. Exemple : 0,01 à 5 pour viser les petits prix.", color = Pal.Muted, fontSize = 12.sp)
                OutlinedTextField(
                    value = excl, onValueChange = { excl = it; upd { s -> s.copy(excluded = it) } },
                    label = { Text("Jetons exclus (ex. SHIB, PEPE)") }, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = forcedTxt, onValueChange = { forcedTxt = it; upd { s -> s.copy(forced = it) } },
                    label = { Text("Jetons toujours inclus (ex. FRAX)") }, modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Un jeton « toujours inclus » échappe au filtre des stablecoins (utile si un jeton à prix variable porte un nom de stablecoin). " +
                        "Tous les jetons USDT du marché sont scannés ; au démarrage du scan, seuls ceux qui existent sur demo.binance.com sont gardés.",
                    color = Pal.Muted, fontSize = 12.sp
                )
                Text(
                    "Retraits Binance exclus automatiquement : ${delisted.sorted().joinToString(", ")}. " +
                        "Liste intégrée (retrait le 22 décembre 2026) complétée par les annonces Binance au démarrage du scan.",
                    color = Pal.Waking, fontSize = 12.sp
                )
            }
        }

        item {
            Text(
                "L'intervalle et la source redémarrent le scan automatiquement. Le volume minimum s'applique au prochain démarrage. Seuils, risque et filtre de prix s'appliquent immédiatement.",
                color = Pal.Muted, fontSize = 12.sp
            )
        }
    }
}

@Composable
private fun Section(title: String, subtitle: String, content: @Composable () -> Unit) {
    AppCard {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Text(subtitle, color = Pal.Muted, fontSize = 13.sp)
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun PairRow(a: @Composable RowScope.() -> Unit, b: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        a()
        b()
    }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(subtitle, color = Pal.Muted, fontSize = 12.sp)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Pal.Mint, checkedThumbColor = Pal.Bg)
        )
    }
}

@Composable
private fun NumField(
    label: String, value: Double, suffix: String, modifier: Modifier = Modifier,
    int: Boolean = false, onValue: (Double) -> Unit
) {
    var text by remember {
        mutableStateOf(if (int) value.toLong().toString() else BigDecimal.valueOf(value).stripTrailingZeros().toPlainString())
    }
    OutlinedTextField(
        value = text,
        onValueChange = { t ->
            text = t
            t.replace(',', '.').toDoubleOrNull()?.let(onValue)
        },
        label = { Text(label, maxLines = 1) },
        suffix = if (suffix.isNotEmpty()) ({ Text(suffix) }) else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (int) KeyboardType.Number else KeyboardType.Decimal),
        modifier = modifier
    )
}
