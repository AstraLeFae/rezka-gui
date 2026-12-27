package io.github.astralefae.rezka.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.github.astralefae.rezka.ui.clock
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val SEEK_MS = 10_000L

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(model: PlayerViewModel, state: PlayerState, inPip: Boolean, onBack: () -> Unit) {
    val player = model.player
    var controls by remember { mutableStateOf(true) }
    var zoom by remember { mutableStateOf(false) }
    var touches by remember { mutableIntStateOf(0) } // restarts the auto-hide timer
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    var dialogOpen by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.coerceAtLeast(0)
            buffered = player.bufferedPosition
            delay(300)
        }
    }
    LaunchedEffect(controls, state.playing, touches, dialogOpen) {
        if (controls && state.playing && !dialogOpen) {
            delay(3_500)
            controls = false
        }
    }
    LaunchedEffect(hint) {
        if (hint != null) {
            delay(800)
            hint = null
        }
    }
    LaunchedEffect(state.notice) {
        if (state.notice != null) {
            delay(3_500)
            model.noticeShown()
        }
    }
    fun seekBy(ms: Long) {
        val end = player.duration.takeIf { it > 0 } ?: return
        player.seekTo((player.currentPosition + ms).coerceIn(0, end))
        hint = if (ms > 0) "+10 с" else "−10 с"
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { PlayerView(it).apply { useController = false }.also(model::attach) },
            update = {
                it.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            },
            onRelease = model::detach,
            modifier = Modifier.fillMaxSize(),
        )
        if (inPip) return@Box
        Gestures(onTap = { controls = !controls }, onSeek = ::seekBy, onHint = { hint = it })
        PlayerControls(
            state, controls, position, duration, buffered, zoom,
            onBack = onBack,
            onPlayPause = { touches++; if (player.isPlaying) player.pause() else player.play() },
            onSeekBy = { touches++; seekBy(it) },
            onSeekTo = { touches++; player.seekTo(it); position = it },
            onPrevious = { model.previous() },
            onNext = { model.next() },
            onZoom = { touches++; zoom = !zoom },
            onQuality = model::setQuality,
            onEnhance = model::setEnhance,
            onSmooth = model::setSmooth,
            onSubtitle = model::setSubtitle,
            onSpeed = model::setSpeed,
            onRetry = model::retry,
            onDialog = { dialogOpen = it },
        )
        (hint ?: state.notice)?.let {
            Text(
                it,
                Modifier.align(Alignment.TopCenter).padding(top = 72.dp)
                    .background(Color.Black.copy(alpha = 0.65f), CircleShape).padding(horizontal = 20.dp, vertical = 10.dp),
                color = Color.White, style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

/** Tap: controls. Double tap: seek. Vertical swipe: brightness on the left half, volume on the right. */
@Composable
private fun Gestures(onTap: () -> Unit, onSeek: (Long) -> Unit, onHint: (String) -> Unit) {
    val activity = LocalActivity.current
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { onSeek(if (it.x < size.width / 2) -SEEK_MS else SEEK_MS) },
                )
            }
            .pointerInput(activity) {
                if (activity == null) return@pointerInput
                val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                var brightness = false
                var ignored = false
                var level = 0f
                detectVerticalDragGestures(
                    onDragStart = {
                        // Leave the top and bottom edges to the system bars.
                        ignored = it.y < size.height * 0.1f || it.y > size.height * 0.9f
                        brightness = it.x < size.width / 2
                        level = if (brightness) activity.brightness() else audio.getStreamVolume(AudioManager.STREAM_MUSIC) / maxVolume.toFloat()
                    },
                ) { change, drag ->
                    if (ignored) return@detectVerticalDragGestures
                    change.consume()
                    level = (level - drag / (size.height * 0.8f)).coerceIn(0f, 1f)
                    if (brightness) {
                        activity.window.attributes = activity.window.attributes.apply { screenBrightness = level.coerceAtLeast(0.01f) }
                        onHint("Яркость ${(level * 100).roundToInt()}%")
                    } else {
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (level * maxVolume).roundToInt(), 0)
                        onHint("Громкость ${(level * 100).roundToInt()}%")
                    }
                }
            },
    )
}

private fun Activity.brightness(): Float = window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f

private enum class Menu { Quality, Enhance, Smooth, Subtitles, Speed }

@Composable
fun PlayerControls(
    state: PlayerState,
    visible: Boolean,
    position: Long,
    duration: Long,
    buffered: Long,
    zoom: Boolean,
    onBack: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onZoom: () -> Unit,
    onQuality: (String) -> Unit,
    onEnhance: (Enhance) -> Unit,
    onSmooth: (Smooth) -> Unit,
    onSubtitle: (String?) -> Unit,
    onSpeed: (Float) -> Unit,
    onRetry: () -> Unit,
    onDialog: (Boolean) -> Unit,
) {
    var menu by remember { mutableStateOf<Menu?>(null) }
    val show = { value: Menu? -> menu = value; onDialog(value != null) }

    Box(Modifier.fillMaxSize()) {
        if (state.loading && state.error == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(72.dp), strokeWidth = 3.dp)
        }
        AnimatedVisibility(visible || state.error != null, enter = fadeIn(), exit = fadeOut()) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.75f), 0.35f to Color.Black.copy(alpha = 0.25f),
                        0.6f to Color.Black.copy(alpha = 0.25f), 1f to Color.Black.copy(alpha = 0.85f),
                    ),
                ).windowInsetsPadding(WindowInsets.displayCutout).padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", tint = Color.White) }
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(
                            state.title, color = Color.White, style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (!state.key.isFilm) Text(state.key.label, color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (state.error != null) {
                    Column(
                        Modifier.align(Alignment.Center).padding(horizontal = 64.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(state.error, color = Color.White, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                        Button(onRetry) { Text("Повторить") }
                    }
                } else {
                    Row(
                        Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RoundButton(Icons.Rounded.SkipPrevious, "Предыдущая серия", 52, state.hasPrevious, onPrevious)
                        RoundButton(Icons.Rounded.Replay10, "Назад на 10 секунд", 52) { onSeekBy(-SEEK_MS) }
                        // The loading ring is drawn in the same place.
                        if (state.loading) Box(Modifier.size(76.dp)) else RoundButton(
                            if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (state.playing) "Пауза" else "Смотреть", 76, onClick = onPlayPause,
                        )
                        RoundButton(Icons.Rounded.Forward10, "Вперёд на 10 секунд", 52) { onSeekBy(SEEK_MS) }
                        RoundButton(Icons.Rounded.SkipNext, "Следующая серия", 52, state.hasNext, onNext)
                    }
                }
                Column(Modifier.align(Alignment.BottomStart)) {
                    SeekBar(position, duration, buffered, onSeekTo, onDialog)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${clock(position)} / ${clock(duration)}", color = Color.White, style = MaterialTheme.typography.labelLarge)
                        Box(Modifier.weight(1f))
                        if (state.qualities.isNotEmpty()) MenuButton(Icons.Rounded.HighQuality, qualityLabel(state)) { show(Menu.Quality) }
                        MenuButton(Icons.Rounded.AutoAwesome, if (state.enhance == Enhance.Off) "Улучшить" else state.enhance.title) { show(Menu.Enhance) }
                        MenuButton(Icons.Rounded.Animation, if (state.smooth == Smooth.Off) "Плавность" else state.smooth.title) { show(Menu.Smooth) }
                        if (state.subtitles.isNotEmpty()) MenuButton(Icons.Rounded.ClosedCaption, state.subtitle ?: "Субтитры") { show(Menu.Subtitles) }
                        MenuButton(Icons.Rounded.Speed, speedLabel(state.speed)) { show(Menu.Speed) }
                        MenuButton(Icons.Rounded.AspectRatio, if (zoom) "Заполнить" else "Вписать", onZoom)
                    }
                }
            }
        }
    }
    when (menu) {
        Menu.Quality -> Choice("Качество", state.qualities, state.quality, { it }, onQuality) { show(null) }
        Menu.Enhance -> Choice("Улучшение картинки", Enhance.entries, state.enhance, { it.title }, onEnhance, { it.about }) { show(null) }
        Menu.Smooth -> Choice("Плавность (эксперимент)", Smooth.entries, state.smooth, { it.title }, onSmooth, { it.about }) { show(null) }
        Menu.Subtitles -> Choice("Субтитры", listOf(null) + state.subtitles, state.subtitle, { it ?: "Выключены" }, onSubtitle) { show(null) }
        Menu.Speed -> Choice("Скорость", listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f), state.speed, ::speedLabel, onSpeed) { show(null) }
        null -> Unit
    }
}

private fun qualityLabel(state: PlayerState) =
    if (state.quality == Warm.AUTO && state.playingQuality.isNotEmpty()) "${Warm.AUTO} · ${state.playingQuality}" else state.quality

private fun speedLabel(speed: Float) = "${speed.toString().removeSuffix(".0")}×"

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SeekBar(position: Long, duration: Long, buffered: Long, onSeekTo: (Long) -> Unit, onDragging: (Boolean) -> Unit) {
    var dragged by remember { mutableStateOf(false) }
    var target by remember { mutableFloatStateOf(0f) }
    val total = duration.coerceAtLeast(1).toFloat()
    Column {
        if (dragged) Text(clock(target.toLong()), Modifier.align(Alignment.CenterHorizontally), color = Color.White, style = MaterialTheme.typography.titleLarge)
        val value = if (dragged) target else position.toFloat().coerceIn(0f, total)
        val accent = MaterialTheme.colorScheme.primary
        val slider = remember(total) { SliderState(value, trackRange = 0f..total) }
        slider.value = value
        Slider(
            state = slider,
            onValueChange = { if (!dragged) onDragging(true); dragged = true; target = it },
            onValueChangeFinished = { onSeekTo(target.toLong()); dragged = false; onDragging(false) },
            enabled = duration > 0,
            thumb = { Box(Modifier.size(18.dp).background(accent, CircleShape)) },
            track = {
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    fun bar(color: Color, fraction: Float) = drawRoundRect(
                        color, size = Size(size.width * fraction.coerceIn(0f, 1f), size.height), cornerRadius = CornerRadius(size.height),
                    )
                    bar(Color.White.copy(alpha = 0.25f), 1f)
                    bar(Color.White.copy(alpha = 0.35f), buffered / total)
                    bar(accent, value / total)
                }
            },
        )
    }
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, size: Int, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick, Modifier.size(size.dp).background(Color.Black.copy(alpha = 0.35f), CircleShape), enabled) {
        Icon(icon, label, Modifier.size((size * 0.62f).dp), tint = Color.White.copy(alpha = if (enabled) 1f else 0.3f))
    }
}

@Composable
private fun MenuButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    TextButton(onClick) {
        Icon(icon, null, Modifier.size(20.dp), tint = Color.White)
        Text(label, Modifier.padding(start = 6.dp), color = Color.White, maxLines = 1)
    }
}

@Composable
private fun <T> Choice(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, about: (T) -> String? = { null }, onClose: () -> Unit) {
    AlertDialog(
        onClose, confirmButton = { TextButton(onClose) { Text("Закрыть") } },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSelect(option); onClose() }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(option == selected, null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(label(option), style = MaterialTheme.typography.bodyLarge)
                            about(option)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
        },
    )
}
