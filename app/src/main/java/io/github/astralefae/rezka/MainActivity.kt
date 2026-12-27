package io.github.astralefae.rezka

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import io.github.astralefae.rezka.data.resumeTarget
import io.github.astralefae.rezka.data.startPosition
import io.github.astralefae.rezka.data.titleId
import io.github.astralefae.rezka.player.PlayRequest
import io.github.astralefae.rezka.player.PlayerActivity
import io.github.astralefae.rezka.ui.DetailsScreen
import io.github.astralefae.rezka.ui.DetailsViewModel
import io.github.astralefae.rezka.ui.HistoryScreen
import io.github.astralefae.rezka.ui.HomeScreen
import io.github.astralefae.rezka.ui.HomeViewModel
import io.github.astralefae.rezka.ui.Load
import io.github.astralefae.rezka.ui.RezkaTheme
import io.github.astralefae.rezka.ui.SearchScreen
import io.github.astralefae.rezka.ui.SearchViewModel
import io.github.astralefae.rezka.ui.SettingsScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        setContent { RezkaTheme { Root(application as RezkaApp) } }
    }
}

enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    Home("home", "Главная", Icons.Rounded.Home),
    Search("search", "Поиск", Icons.Rounded.Search),
    History("history", "История", Icons.Rounded.History),
    Settings("settings", "Настройки", Icons.Rounded.Settings),
}

private fun NavHostController.openTab(tab: Tab) = navigate(tab.route) {
    popUpTo(Tab.Home.route) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

@Composable
fun BottomBar(selected: String?, onSelect: (Tab) -> Unit) = NavigationBar {
    Tab.entries.forEach { tab ->
        NavigationBarItem(selected == tab.route, { onSelect(tab) }, { Icon(tab.icon, null) }, label = { Text(tab.label) })
    }
}

@Composable
private fun Root(app: RezkaApp) {
    val nav = rememberNavController()
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    val history by app.history.entries.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val home = viewModel { HomeViewModel(app.site) }
    val open = { url: String -> nav.navigate("title/${Uri.encode(url)}") { launchSingleTop = true } }

    Scaffold(
        bottomBar = { if (Tab.entries.any { it.route == route }) BottomBar(route, nav::openTab) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding: PaddingValues ->
        NavHost(nav, Tab.Home.route) {
            composable(Tab.Home.route) {
                val state by home.state.collectAsStateWithLifecycle()
                HomeScreen(
                    state, history, open, { home.load(refresh = true) }, home::retry, { home.load() },
                    { nav.openTab(Tab.Settings) }, padding,
                )
            }
            composable(Tab.Search.route) {
                val vm = viewModel { SearchViewModel(app.site) }
                val state by vm.state.collectAsStateWithLifecycle()
                SearchScreen(state, vm::type, vm::submit, open, padding)
            }
            composable(Tab.History.route) {
                HistoryScreen(history, open, { entry ->
                    app.history.remove(entry.url)
                    scope.launch {
                        snackbar.currentSnackbarData?.dismiss()
                        if (snackbar.showSnackbar("Удалено из истории", "Вернуть", withDismissAction = true) == SnackbarResult.ActionPerformed) {
                            app.history.restore(entry)
                        }
                    }
                }, padding)
            }
            composable(Tab.Settings.route) {
                SettingsScreen(
                    app.settings.customMirror, app.settings.quality, app.site.base, appVersion(),
                    onMirror = {
                        app.settings.customMirror = it
                        app.site.disconnect()
                        home.load()
                        scope.launch { snackbar.showSnackbar("Адрес сохранён, подключаюсь заново") }
                    },
                    onQuality = { app.settings.quality = it },
                    direct = app.settings.direct,
                    onDirect = {
                        app.settings.direct = it
                        app.site.disconnect()
                        home.load()
                    },
                    padding = padding,
                )
            }
            composable("title/{url}") { backStack ->
                val url = backStack.arguments?.getString("url").orEmpty()
                val vm = viewModel { DetailsViewModel(url, app.site, app.history) }
                val state by vm.state.collectAsStateWithLifecycle()
                val context = LocalContext.current
                // While the page is being read, the episode behind the big button gets ready.
                LaunchedEffect(state.voice, state.seasons) {
                    val voice = state.voice ?: return@LaunchedEffect
                    val seasons = (state.seasons as? Load.Ready)?.value ?: return@LaunchedEffect
                    val entry = app.history.find(url)
                    val key = resumeTarget(entry, seasons)
                    app.warm.prepare(url, voice.index, key, entry.startPosition(key))
                }
                DetailsScreen(
                    state, history.find { titleId(it.url) == titleId(url) },
                    { nav.popBackStack() }, vm::load, vm::selectVoice, vm::selectSeason,
                    onPlay = { key ->
                        val details = (state.details as? Load.Ready)?.value
                        val voice = state.voice
                        if (details != null && voice != null) {
                            PlayerActivity.start(context, PlayRequest(url, details.title, details.cover, voice.index, voice.name, key))
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun appVersion(): String {
    val context = LocalContext.current
    return remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
}
