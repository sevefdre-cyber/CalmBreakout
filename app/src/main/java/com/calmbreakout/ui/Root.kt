package com.calmbreakout.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector

private data class Tab(val label: String, val icon: ImageVector)

@Composable
fun RootScreen() {
    val tabs = listOf(
        Tab("Scan", Icons.Rounded.Search),
        Tab("Trade", Icons.Rounded.AccountBalanceWallet),
        Tab("Backtest", Icons.Rounded.Tune),
        Tab("Journal", Icons.Rounded.History),
        Tab("Réglages", Icons.Rounded.Settings),
    )
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = Pal.Card) {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Pal.Bg,
                            selectedTextColor = Pal.Mint,
                            indicatorColor = Pal.Mint,
                            unselectedIconColor = Pal.Muted,
                            unselectedTextColor = Pal.Muted,
                        )
                    )
                }
            }
        }
    ) { pad ->
        AnimatedContent(
            targetState = tab,
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(140)) },
            label = "tabs"
        ) { t ->
            when (t) {
                0 -> ScanScreen(pad)
                1 -> TradeScreen(pad)
                2 -> BacktestScreen(pad)
                3 -> JournalScreen(pad)
                else -> SettingsScreen(pad)
            }
        }
    }
}
