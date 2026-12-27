package io.github.astralefae.rezka

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import io.github.astralefae.rezka.data.HistoryStore
import io.github.astralefae.rezka.data.Settings
import io.github.astralefae.rezka.data.Site
import io.github.astralefae.rezka.data.USER_AGENT
import io.github.astralefae.rezka.player.Warm
import java.io.File
import okhttp3.OkHttpClient

class RezkaApp : Application(), SingletonImageLoader.Factory {
    val settings by lazy { Settings(this) }
    val site by lazy { Site(settings) }
    val warm by lazy { Warm(this, site, settings) }
    val history by lazy { HistoryStore(File(filesDir, "history.json")) }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request().newBuilder().header("User-Agent", USER_AGENT)
            site.base?.let { request.header("Referer", it) }
            chain.proceed(request.build())
        }.build()
        return ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { http })) }
            .crossfade(true)
            .build()
    }
}
