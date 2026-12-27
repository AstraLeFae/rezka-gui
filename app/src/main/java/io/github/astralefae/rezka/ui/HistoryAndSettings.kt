package io.github.astralefae.rezka.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.astralefae.rezka.player.Warm
import io.github.astralefae.rezka.data.HistoryEntry
import io.github.astralefae.rezka.data.Settings

@Composable
fun HistoryScreen(entries: List<HistoryEntry>, onOpen: (String) -> Unit, onRemove: (HistoryEntry) -> Unit, padding: PaddingValues) {
    if (entries.isEmpty()) {
        MessageBox(Icons.Rounded.History, "История пуста", "Здесь появится всё, что вы начнёте смотреть.", Modifier.padding(padding))
        return
    }
    LazyColumn(Modifier.padding(padding), contentPadding = PaddingValues(vertical = 12.dp)) {
        item { ScreenTitle("История") }
        items(entries, key = { it.url }) { entry ->
            Row(
                Modifier.animateItem().fillMaxWidth().clickable { onOpen(entry.url) }.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Poster(entry.cover, Modifier.height(96.dp).aspectRatio(2f / 3f).clip(MaterialTheme.shapes.small))
                Column(Modifier.weight(1f).padding(start = 14.dp, end = 4.dp)) {
                    Text(
                        entry.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        listOf(entry.last.label, entry.voice).filter { it.isNotEmpty() }.joinToString(" · "),
                        Modifier.padding(top = 2.dp, bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    ProgressLine(entry)
                }
                IconButton({ onRemove(entry) }) {
                    Icon(Icons.Rounded.DeleteOutline, "Удалить из истории", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun ScreenTitle(text: String) = Text(
    text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    mirror: String,
    quality: String,
    connectedTo: String?,
    version: String,
    onMirror: (String) -> Unit,
    onQuality: (String) -> Unit,
    direct: Boolean,
    onDirect: (Boolean) -> Unit,
    padding: PaddingValues,
) {
    var text by rememberSaveable { mutableStateOf(mirror) }
    var selected by remember { mutableStateOf(quality) }
    val normalized = Settings.normalizeMirror(text)
    Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
    ) {
        ScreenTitle("Настройки")
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Зеркало", style = MaterialTheme.typography.titleMedium)
            Text(
                connectedTo?.let { "Сейчас используется $it" } ?: "Соединения с сайтом пока нет.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth(),
                label = { Text("Свой адрес") },
                placeholder = { Text("https://…") },
                supportingText = {
                    Text(if (normalized == null) "Нужен HTTPS-адрес сайта" else "Пустое поле: выбирать автоматически")
                },
                isError = normalized == null,
                singleLine = true,
            )
            Button({ normalized?.let { text = it; onMirror(it) } }, enabled = normalized != null && normalized != mirror) {
                Text("Сохранить")
            }
            var without by remember { mutableStateOf(direct) }
            Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) {
                    Text("Работать без VPN", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Если провайдер не пускает на сайт, приложение попробует пройти само. Помогает не у всех провайдеров, тогда нужен VPN.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(without, { without = it; onDirect(it) })
            }
            Text("Качество по умолчанию", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleMedium)
            Text(
                "«Авто» подстраивается под скорость интернета, остальные не меняются сами. Если выбранного нет, включится ближайшее ниже.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(Warm.AUTO, "360p", "480p", "720p", "1080p", "1080p Ultra", "2K", "4K").forEach { name ->
                    FilterChip(selected == name, { selected = name; onQuality(name) }, { Text(name) })
                }
            }
            Text(
                "Rezka $version", Modifier.padding(top = 28.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
