package io.github.astralefae.rezka.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.astralefae.rezka.data.Site
import io.github.astralefae.rezka.data.Title
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** [results] is null until something has been searched. */
data class SearchState(val query: String = "", val results: Load<List<Title>>? = null)

class SearchViewModel(private val site: Site) : ViewModel() {
    val state = MutableStateFlow(SearchState())
    private var job: Job? = null

    fun type(query: String) {
        state.update { it.copy(query = query) }
        run(debounceMs = 600)
    }

    fun submit() = run(debounceMs = 0)

    private fun run(debounceMs: Long) {
        job?.cancel()
        val query = state.value.query.trim()
        if (query.length < 2) {
            state.update { it.copy(results = null) }
            return
        }
        job = viewModelScope.launch {
            delay(debounceMs)
            state.update { it.copy(results = Load.Loading) }
            val results = attempt { site.search(query) }
            state.update { it.copy(results = results) }
        }
    }
}

@Composable
fun SearchScreen(
    state: SearchState,
    onType: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpen: (String) -> Unit,
    padding: PaddingValues,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    Column(Modifier.padding(padding)) {
        TextField(
            state.query, onType,
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            placeholder = { Text("Фильм, сериал, аниме…") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = {
                if (state.query.isNotEmpty()) IconButton({ onType("") }) { Icon(Icons.Rounded.Close, "Очистить") }
            },
            singleLine = true,
            shape = CircleShape,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onSubmit() }),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        when (val results = state.results) {
            null -> MessageBox(Icons.Rounded.Search, "Что посмотрим?", "Введите название, хотя бы две буквы.")
            Load.Loading -> LoadingBox()
            is Load.Failed -> MessageBox(Icons.Rounded.CloudOff, "Поиск не удался", results.message, action = "Повторить", onAction = onSubmit)
            is Load.Ready -> if (results.value.isEmpty()) {
                MessageBox(Icons.Rounded.SearchOff, "Ничего не найдено", "Попробуйте другое название.")
            } else {
                LazyVerticalGrid(
                    GridCells.Adaptive(108.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(results.value) { TitleCard(it, { onOpen(it.url) }) }
                }
            }
        }
    }
}
