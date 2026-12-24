package io.github.astralefae.rezka.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.astralefae.rezka.RezkaApp
import io.github.astralefae.rezka.ui.RezkaTheme

class PlayerActivity : ComponentActivity() {
    private lateinit var model: PlayerViewModel
    private var inPip by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        WindowCompat.getInsetsController(window, window.decorView).run {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val factory = viewModelFactory {
            initializer { PlayerViewModel(application as RezkaApp, PlayRequest.from(intent)) }
        }
        model = ViewModelProvider(this, factory)[PlayerViewModel::class.java]
        setContent {
            val state by model.state.collectAsStateWithLifecycle()
            LaunchedEffect(state.finished) { if (state.finished) finish() }
            LaunchedEffect(state.playing) { updatePip(state.playing) }
            RezkaTheme { PlayerScreen(model, state, inPip, ::finish) }
        }
    }

    /** singleTask: opening another title while this one is in picture-in-picture lands here. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModelStore.clear() // saves the progress and releases the old player
        recreate()
    }

    private fun pipParams(playing: Boolean) = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).apply {
        if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(playing)
    }.build()

    private fun updatePip(playing: Boolean) {
        if (Build.VERSION.SDK_INT >= 31) runCatching { setPictureInPictureParams(pipParams(playing)) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31 && model.player.isPlaying) runCatching { enterPictureInPictureMode(pipParams(true)) }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        // The window was dismissed rather than expanded.
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) finish()
    }

    override fun onStop() {
        super.onStop()
        model.saveProgress()
        model.player.pause()
    }

    companion object {
        fun start(context: Context, request: PlayRequest) =
            context.startActivity(request.put(Intent(context, PlayerActivity::class.java)))
    }
}
