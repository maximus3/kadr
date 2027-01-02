@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.frame.app

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.util.UUID

internal fun playbackBuilder(context: Context): ExoPlayer.Builder {
    // Keep a short compressed back buffer on devices with enough heap. Longer
    // rewinds use disk so a high-bitrate movie can't pin minutes of RAM on a TV.
    val backMs = if (Runtime.getRuntime().maxMemory() >= 256L * 1024 * 1024) 12_000 else 0
    return ExoPlayer.Builder(context).setLoadControl(DefaultLoadControl.Builder()
        .setBackBuffer(backMs, true).build())
}

private fun cachedBytes(cache: Cache, network: DataSource.Factory): DataSource.Factory {
    // Never serve bytes from an earlier login, invitation or playback of a
    // mutable URL. Only cache media, not live playlists or encryption keys.
    val session = UUID.randomUUID().toString()
    val disk = CacheDataSource.Factory().setCache(cache)
        .setCacheKeyFactory { UUID.nameUUIDFromBytes((session + (it.key ?: it.uri.toString())).toByteArray()).toString() }
        .setUpstreamDataSourceFactory(network)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    return ResolvingDataSource.Factory(disk) { spec ->
        // Commit bounded fragments even for a single open-ended MP4 request.
        spec.buildUpon().setFlags(spec.flags or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build()
    }
}

internal fun bufferedSource(cache: Cache?, network: DataSource.Factory, url: String, room: Boolean = false): MediaSource {
    val buffered = cache?.let { cachedBytes(it, network) } ?: network
    val item = MediaItem.fromUri(url)
    return when {
        item.localConfiguration!!.uri.lastPathSegment?.endsWith(".m3u8",true) == true ->
            HlsMediaSource.Factory(HlsDataSourceFactory { type ->
                when (type) {
                    C.DATA_TYPE_MEDIA, C.DATA_TYPE_MEDIA_INITIALIZATION -> buffered.createDataSource()
                    else -> network.createDataSource()
                }
            }).createMediaSource(item)
        room -> ProgressiveMediaSource.Factory(buffered).createMediaSource(item)
        else -> DefaultMediaSourceFactory(buffered).createMediaSource(item)
    }
}
