package io.github.astralefae.rezka

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.astralefae.rezka.data.Details
import io.github.astralefae.rezka.data.EpisodeKey
import io.github.astralefae.rezka.data.HistoryEntry
import io.github.astralefae.rezka.data.Progress
import io.github.astralefae.rezka.data.Season
import io.github.astralefae.rezka.data.Title
import io.github.astralefae.rezka.data.Voice
import io.github.astralefae.rezka.player.PlayerControls
import io.github.astralefae.rezka.player.PlayerState
import io.github.astralefae.rezka.ui.DetailsScreen
import io.github.astralefae.rezka.ui.DetailsState
import io.github.astralefae.rezka.ui.HistoryScreen
import io.github.astralefae.rezka.ui.HomeScreen
import io.github.astralefae.rezka.ui.HomeState
import io.github.astralefae.rezka.ui.Load
import io.github.astralefae.rezka.ui.RezkaTheme
import io.github.astralefae.rezka.ui.SearchScreen
import io.github.astralefae.rezka.ui.SearchState
import io.github.astralefae.rezka.ui.SettingsScreen
import io.github.astralefae.rezka.ui.Shelf
import kotlinx.coroutines.Dispatchers
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Renders every screen with made-up titles into build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "ru-w412dp-h892dp-port-notnight-420dpi", application = android.app.Application::class)
class ScreenshotTest {
    private val names = listOf("Северный маяк", "Последний поезд", "Тихая гавань", "Код рассвета", "Дом у озера", "Лунный патруль")
    private val titles = names.mapIndexed { i, n -> Title(n, "https://x.tv/films/$i.html", "https://x.tv/$i.jpg", "202$i, Драма", if (i % 2 == 0) "${i + 1} сезон, 4 серия" else "") }
    private val seasons = listOf(Season(1, (1..10).toList()), Season(2, (1..8).toList()))
    private val history = names.take(3).mapIndexed { i, n ->
        val key = if (i == 1) EpisodeKey.Film else EpisodeKey(2, 3)
        HistoryEntry("https://x.tv/series/$i.html", n, "https://x.tv/$i.jpg", "Дубляж", key, 9L - i, mapOf(key to Progress(1_520_000, 2_900_000), EpisodeKey(2, 2) to Progress(99, 100)))
    }

    /** Draws a gradient instead of downloading a cover. */
    @Before
    fun fakeCovers() = SingletonImageLoader.setUnsafe { context ->
        ImageLoader.Builder(context).coroutineContext(Dispatchers.Unconfined).components {
            add(Interceptor { chain ->
                val hue = chain.request.data.toString().hashCode().mod(360).toFloat()
                val colors = intArrayOf(hsv(hue, 0.55f, 0.75f), hsv((hue + 50) % 360, 0.7f, 0.3f))
                val bitmap = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)
                Canvas(bitmap).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 200f, 300f, colors, null, Shader.TileMode.CLAMP) })
                SuccessResult(bitmap.asImage(), chain.request, DataSource.MEMORY)
            })
        }.build()
    }

    private fun hsv(h: Float, s: Float, v: Float) = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))

    @OptIn(ExperimentalRoborazziApi::class)
    private fun shot(name: String, content: @Composable () -> Unit) =
        captureRoboImage("build/screenshots/$name.png") { RezkaTheme(content) }

    private fun tab(name: String, tab: Tab, content: @Composable (PaddingValues) -> Unit) =
        shot(name) { Scaffold(bottomBar = { BottomBar(tab.route) {} }) { content(it) } }

    @Test
    fun home() = tab("home", Tab.Home) {
        HomeScreen(HomeState(listOf(Shelf("Сейчас смотрят", "", "", Load.Ready(titles)), Shelf("Новые фильмы", "", "", Load.Ready(titles.reversed())))), history, {}, {}, {}, {}, {}, it)
    }

    @Test
    fun offline() = tab("offline", Tab.Home) {
        HomeScreen(HomeState(listOf(Shelf("Сейчас смотрят", "", "", Load.Failed("Ни одно зеркало не отвечает. Проверьте интернет, VPN или адрес зеркала.")))), emptyList(), {}, {}, {}, {}, {}, it)
    }

    @Test
    fun search() = tab("search", Tab.Search) { SearchScreen(SearchState("маяк", Load.Ready(titles)), {}, {}, {}, it) }

    @Test
    fun historyList() = tab("history", Tab.History) { HistoryScreen(history, {}, {}, it) }

    @Test
    fun settings() = tab("settings", Tab.Settings) { SettingsScreen("", "1080p", "https://example.tv/", "0.1.0", {}, {}, true, {}, it) }

    @Test
    fun details() = shot("details") {
        val voice = Voice(0, "Дубляж")
        DetailsScreen(
            DetailsState(
                Load.Ready(
                    Details(
                        "https://x.tv/series/0.html", "Северный маяк", "The North Light", cover = "https://x.tv/0.jpg", description = "Смотритель маяка находит на берегу дневник, в котором описаны события завтрашнего дня.",
                        year = "2024", duration = "48 мин.", age = "16+", genres = listOf("Драмы", "Детективы"), countries = listOf("Норвегия"),
                        imdb = 8.1, kinopoisk = 7.8, voices = listOf(voice, Voice(1, "Оригинал")),
                    ),
                ),
                voice, Load.Ready(seasons),
            ),
            history[0], {}, {}, {}, {}, {},
        )
    }

    @Test
    @Config(qualifiers = "ru-w892dp-h412dp-land-notnight-420dpi")
    fun player() = shot("player") {
        Box(Modifier.fillMaxSize().background(Color(0xFF33475B))) {
            PlayerControls(
                PlayerState("Северный маяк", EpisodeKey(2, 3), loading = false, playing = true, qualities = listOf("1080p"), quality = "1080p", subtitles = listOf("Русские"), hasPrevious = true, hasNext = true),
                true, 1_520_000, 2_900_000, 1_800_000, false, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
            )
        }
    }
}
