package io.github.astralefae.rezka.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.astralefae.rezka.data.HistoryEntry
import io.github.astralefae.rezka.data.Site
import io.github.astralefae.rezka.data.Title
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

data class Shelf(val name: String, val genre: String, val filter: String, val items: Load<List<Title>> = Load.Loading)

data class HomeState(val shelves: List<Shelf>, val refreshing: Boolean = false)

class HomeViewModel(private val site: Site) : ViewModel() {
    val state = MutableStateFlow(HomeState(SHELVES))
    private var job: Job? = null

    init {
        load()
    }

    fun load(refresh: Boolean = false) {
        job?.cancel()
        state.update { if (refresh) it.copy(refreshing = true) else HomeState(SHELVES) }
        job = viewModelScope.launch {
            // Probe the mirrors once instead of once per shelf.
            val failure = attempt { site.connect() } as? Load.Failed
            if (failure != null) {
                state.value = HomeState(SHELVES.map { it.copy(items = failure) })
                return@launch
            }
            SHELVES.map { launch { fill(it) } }.joinAll()
            state.update { it.copy(refreshing = false) }
        }
    }

    fun retry(shelf: Shelf) {
        put(shelf.copy(items = Load.Loading))
        viewModelScope.launch { fill(shelf) }
    }

    private suspend fun fill(shelf: Shelf) {
        val items = attempt { site.browse(shelf.genre, shelf.filter) }
        put(shelf.copy(items = items))
    }

    private fun put(shelf: Shelf) = state.update { s ->
        s.copy(shelves = s.shelves.map { if (it.name == shelf.name) shelf else it })
    }

    private companion object {
        val SHELVES = listOf(
            Shelf("Сейчас смотрят", "", "watching"),
            Shelf("Новые фильмы", "films", "last"),
            Shelf("Новые серии", "series", "last"),
            Shelf("Популярное", "", "popular"),
            Shelf("Мультфильмы", "cartoons", "watching"),
            Shelf("Аниме", "animation", "watching"),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeState,
    history: List<HistoryEntry>,
    onOpen: (String) -> Unit,
    onRefresh: () -> Unit,
    onRetry: (Shelf) -> Unit,
    onReload: () -> Unit,
    onSettings: () -> Unit,
    padding: PaddingValues,
) {
    val offline = state.shelves.all { it.items is Load.Failed }
    if (offline && history.isEmpty()) {
        MessageBox(
            Icons.Rounded.CloudOff, "Не удалось загрузить", (state.shelves.first().items as Load.Failed).message,
            Modifier.padding(padding), "Повторить", onReload, "Настроить зеркало", onSettings,
        )
        return
    }
    PullToRefreshBox(state.refreshing, onRefresh, Modifier.padding(bottom = padding.calculateBottomPadding())) {
        LazyColumn(contentPadding = PaddingValues(top = padding.calculateTopPadding() + 12.dp, bottom = 24.dp)) {
            if (history.isNotEmpty()) item(key = "history") {
                Header("Продолжить просмотр")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(history.take(12), key = { it.url }) { ContinueCard(it) { onOpen(it.url) } }
                }
            }
            if (offline) item(key = "offline") {
                MessageBox(
                    Icons.Rounded.CloudOff, "Не удалось загрузить", (state.shelves.first().items as Load.Failed).message,
                    Modifier.height(360.dp), "Повторить", onReload, "Настроить зеркало", onSettings,
                )
            } else items(state.shelves, key = { it.name }) { shelf ->
                Header(shelf.name)
                ShelfRow(shelf, onOpen, onRetry)
            }
        }
    }
}

@Composable
private fun Header(text: String) = Text(
    text,
    Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
    style = MaterialTheme.typography.titleLarge,
    fontWeight = FontWeight.Bold,
)

@Composable
private fun ShelfRow(shelf: Shelf, onOpen: (String) -> Unit, onRetry: (Shelf) -> Unit) = when (val items = shelf.items) {
    Load.Loading -> Box(Modifier.fillMaxWidth().height(240.dp), Alignment.Center) { CircularProgressIndicator() }
    is Load.Failed -> Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(items.message, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton({ onRetry(shelf) }) { Text("Повторить") }
    }
    is Load.Ready -> LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(items.value) { TitleCard(it, { onOpen(it.url) }, Modifier.width(128.dp)) }
    }
}

@Composable
private fun ContinueCard(entry: HistoryEntry, onClick: () -> Unit) {
    Card(
        Modifier.width(290.dp).clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(Modifier.height(116.dp)) {
            Poster(entry.cover, Modifier.height(116.dp).aspectRatio(2f / 3f))
            Column(Modifier.padding(12.dp)) {
                Text(
                    entry.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOf(entry.last.short, entry.voice).filter { it.isNotEmpty() }.joinToString(" · "),
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Box(Modifier.weight(1f))
                ProgressLine(entry)
            }
        }
    }
}

@Composable
fun ProgressLine(entry: HistoryEntry) {
    val p = entry.lastProgress
    Text(
        if (p.finished) "Просмотрено" else "${clock(p.positionMs)} из ${clock(p.durationMs)}",
        Modifier.padding(bottom = 6.dp),
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    LinearProgressIndicator({ p.fraction }, Modifier.fillMaxWidth().height(4.dp), drawStopIndicator = {})
}
