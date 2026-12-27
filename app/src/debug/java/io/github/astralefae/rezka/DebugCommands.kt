package io.github.astralefae.rezka

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.util.EventLogger
import io.github.astralefae.rezka.data.EpisodeKey
import io.github.astralefae.rezka.player.Enhance
import io.github.astralefae.rezka.player.PlayRequest
import io.github.astralefae.rezka.player.PlayerActivity
import io.github.astralefae.rezka.player.PlayerViewModel
import io.github.astralefae.rezka.player.Smooth

/**
 * Debug builds only: drives the player from a computer, since taps can't be aimed at a moving picture.
 * adb shell am broadcast -a rezka.DO -p <package> --es quality 480p | --el seek 1500000 | --ez play false | --es url ... --ei season 1 --ei episode 1
 */
@OptIn(UnstableApi::class)
class DebugCommands : ContentProvider() {
    private var model: PlayerViewModel? = null

    override fun onCreate(): Boolean {
        val app = context!!.applicationContext as? Application ?: return false
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity !is PlayerActivity) return
                val found = ViewModelProvider(activity)[PlayerViewModel::class.java]
                if (found !== model) found.player.addAnalyticsListener(EventLogger())
                model = found
            }
            override fun onActivityDestroyed(activity: Activity) { if (activity is PlayerActivity && activity.isFinishing) model = null }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = run(context, intent)
        }
        // Only the shell holds this permission.
        ContextCompat.registerReceiver(app, receiver, IntentFilter("rezka.DO"), "android.permission.DUMP", null, ContextCompat.RECEIVER_EXPORTED)
        return true
    }

    private fun run(context: Context, intent: Intent) {
        intent.getStringExtra("url")?.let { url ->
            val key = EpisodeKey(intent.getIntExtra("season", 0), intent.getIntExtra("episode", 0))
            val request = PlayRequest(url, "Проверка", "", intent.getIntExtra("voice", 0), "", key)
            context.startActivity(request.put(Intent(context, PlayerActivity::class.java)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        val now = model ?: return
        intent.getStringExtra("quality")?.let(now::setQuality)
        intent.getStringExtra("enhance")?.let { now.setEnhance(Enhance.of(it)) }
        intent.getStringExtra("smooth")?.let { now.setSmooth(Smooth.of(it)) }
        if (intent.hasExtra("seek")) now.player.seekTo(intent.getLongExtra("seek", 0))
        if (intent.hasExtra("play")) now.player.playWhenReady = intent.getBooleanExtra("play", true)
        val counters = now.player.videoDecoderCounters
        Log.i("RezkaDebug", "at=${now.player.currentPosition} buffered=${now.player.bufferedPosition} playing=${now.player.isPlaying} " +
            "quality=${now.state.value.quality}/${now.state.value.playingQuality} size=${now.player.videoSize.width}x${now.player.videoSize.height} " +
            "enhance=${now.state.value.enhance} smooth=${now.state.value.smooth} state=${now.player.playbackState} ${now.pictureReport} " +
            "shown=${counters?.renderedOutputBufferCount} dropped=${counters?.droppedBufferCount}")
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}
