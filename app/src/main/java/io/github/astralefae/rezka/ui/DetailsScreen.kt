package io.github.astralefae.rezka.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import io.github.astralefae.rezka.data.Details
import io.github.astralefae.rezka.data.EpisodeKey
import io.github.astralefae.rezka.data.HistoryEntry
import io.github.astralefae.rezka.data.HistoryStore
import io.github.astralefae.rezka.data.Season
import io.github.astralefae.rezka.data.Site
import io.github.astralefae.rezka.data.Voice
import io.github.astralefae.rezka.data.resumeTarget
import io.github.astralefae.rezka.data.startPosition
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DetailsState(
    val details: Load<Details> = Load.Loading,
    val voice: Voice? = null,
    val seasons: Load<List<Season>> = Load.Loading,
    /** null: follow the watch history. */
    val season: Int? = null,
)

class DetailsViewModel(private val url: String, private val site: Site, private val history: HistoryStore) : ViewModel() {
    val state = MutableStateFlow(DetailsState())
    private var job: Job? = null

    init {
        load()
    }

    fun load() {
        job?.cancel()
        state.value = DetailsState()
        job = viewModelScope.launch {
            val details = attempt { site.details(url) }
            state.update { it.copy(details = details) }
            if (details !is Load.Ready) return@launch
            val voices = details.value.voices.filterNot { it.premium }
            val watched = history.find(url)?.voice
            val voice = voices.find { it.name == watched } ?: voices.find { it.default } ?: voices.firstOrNull()
            if (voice == null) {
                state.update { it.copy(seasons = Load.Failed("Нет озвучек, доступных без Premium.")) }
            } else {
                fetchSeasons(voice)
            }
        }
    }

    fun selectVoice(voice: Voice) {
        job?.cancel()
        job = viewModelScope.launch { fetchSeasons(voice) }
    }

    fun selectSeason(number: Int) = state.update { it.copy(season = number) }

    private suspend fun fetchSeasons(voice: Voice) {
        state.update { it.copy(voice = voice, seasons = Load.Loading) }
        val seasons = attempt { site.seasons(url, voice.index) }
        state.update { it.copy(seasons = seasons) }
    }
}

@Composable
fun DetailsScreen(
    state: DetailsState,
    entry: HistoryEntry?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onVoice: (Voice) -> Unit,
    onSeason: (Int) -> Unit,
    onPlay: (EpisodeKey) -> Unit,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box {
            when (val details = state.details) {
                Load.Loading -> LoadingBox()
                is Load.Failed -> MessageBox(Icons.Rounded.CloudOff, "Не удалось открыть", details.message, action = "Повторить", onAction = onRetry)
                is Load.Ready -> DetailsBody(details.value, state, entry, onVoice, onSeason, onPlay)
            }
            IconButton(
                onBack,
                Modifier.statusBarsPadding().padding(8.dp),
                colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Black.copy(alpha = 0.5f), contentColor = Color.White),
            ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад") }
        }
    }
}

@Composable
private fun DetailsBody(
    details: Details,
    state: DetailsState,
    entry: HistoryEntry?,
    onVoice: (Voice) -> Unit,
    onSeason: (Int) -> Unit,
    onPlay: (EpisodeKey) -> Unit,
) {
    val background = MaterialTheme.colorScheme.background
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        Box(Modifier.fillMaxWidth()) {
            AsyncImage(details.cover, null, Modifier.matchParentSize().alpha(0.35f), contentScale = ContentScale.Crop)
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, background))))
            Row(
                Modifier.statusBarsPadding().padding(start = 16.dp, end = 16.dp, top = 72.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Poster(details.cover, Modifier.width(132.dp).aspectRatio(2f / 3f).clip(MaterialTheme.shapes.medium))
                Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(details.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    if (details.originalTitle.isNotEmpty()) {
                        Text(details.originalTitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        listOf(details.year, details.duration, details.age.takeWhile { it != ' ' })
                            .filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (details.imdb > 0) Rating("IMDb", details.imdb)
                        if (details.kinopoisk > 0) Rating("КП", details.kinopoisk)
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val seasons = (state.seasons as? Load.Ready)?.value
            val target = seasons?.let { resumeTarget(entry, it) }
            Button(
                { target?.let(onPlay) },
                Modifier.fillMaxWidth().height(54.dp),
                enabled = target != null,
            ) {
                Icon(Icons.Rounded.PlayArrow, null)
                Text(playLabel(target, entry), Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            state.voice?.let { VoicePicker(it, details.voices, onVoice) }
        }
        when (val seasons = state.seasons) {
            Load.Loading -> Box(Modifier.fillMaxWidth().height(96.dp), Alignment.Center) { CircularProgressIndicator() }
            is Load.Failed -> Column(Modifier.padding(horizontal = 16.dp)) {
                Text(seasons.message, color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.voice?.let { voice -> TextButton({ onVoice(voice) }) { Text("Повторить") } }
            }
            is Load.Ready -> if (seasons.value.isNotEmpty()) Episodes(seasons.value, state.season, entry, onSeason, onPlay)
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (details.genres.isNotEmpty()) {
                Text(
                    (details.genres + details.countries).joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary,
                )
            }
            Text(details.description, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

private fun playLabel(target: EpisodeKey?, entry: HistoryEntry?): String {
    if (target == null) return "Смотреть"
    val start = entry.startPosition(target)
    val verb = if (start > 0) "Продолжить" else "Смотреть"
    return listOf(verb, target.short, if (start > 0) clock(start) else "").filter { it.isNotEmpty() }.joinToString("  ")
}

@Composable
private fun Rating(name: String, score: Double) = Row(verticalAlignment = Alignment.Bottom) {
    Text("%.1f".format(score), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.secondary)
    Text(name, Modifier.padding(start = 4.dp, bottom = 2.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoicePicker(selected: Voice, voices: List<Voice>, onVoice: (Voice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Surface(
        { open = true }, Modifier.fillMaxWidth(), enabled = voices.size > 1,
        shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.RecordVoiceOver, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text("Озвучка", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(selected.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (voices.size > 1) Icon(Icons.Rounded.ExpandMore, null)
        }
    }
    if (open) ModalBottomSheet({ open = false }) {
        Text("Озвучка", Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            voices.forEach { voice ->
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !voice.premium) { open = false; onVoice(voice) }
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(voice.index == selected.index, null, Modifier.padding(12.dp), enabled = !voice.premium)
                    Text(
                        voice.name, Modifier.weight(1f),
                        color = if (voice.premium) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
                    )
                    if (voice.premium) Icon(Icons.Rounded.Lock, "Нужен Premium", Modifier.padding(end = 12.dp).size(18.dp), tint = MaterialTheme.colorScheme.outline)
                }
            }
        }
    }
}

private const val EPISODE_COLUMNS = 5

@Composable
private fun Episodes(seasons: List<Season>, chosen: Int?, entry: HistoryEntry?, onSeason: (Int) -> Unit, onPlay: (EpisodeKey) -> Unit) {
    val target = resumeTarget(entry, seasons)
    val season = seasons.find { it.number == chosen } ?: seasons.find { it.number == target.season } ?: seasons.first()
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(seasons, key = { it.number }) {
            FilterChip(it.number == season.number, { onSeason(it.number) }, { Text("Сезон ${it.number}") })
        }
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        season.episodes.chunked(EPISODE_COLUMNS).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { number ->
                    val key = EpisodeKey(season.number, number)
                    EpisodeTile(key, key == target, entry?.episodes?.get(key)?.fraction ?: 0f, { onPlay(key) }, Modifier.weight(1f))
                }
                // Keep the tiles of an incomplete last row the same width.
                repeat(EPISODE_COLUMNS - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun EpisodeTile(key: EpisodeKey, current: Boolean, fraction: Float, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick, modifier.height(52.dp), shape = MaterialTheme.shapes.small,
        color = if (current) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (current) colors.onPrimaryContainer else colors.onSurface,
    ) {
        Box {
            Text("${key.episode}", Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
            if (fraction > 0f) LinearProgressIndicator(
                { fraction }, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp), drawStopIndicator = {},
            )
        }
    }
}
