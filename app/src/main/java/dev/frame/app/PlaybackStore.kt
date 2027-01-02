package dev.frame.app

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

private fun SiteMedia.json() = JSONObject().put("page", page).put("post", post).put("voice", voice)
    .put("season", episode?.season).put("episode", episode?.number).put("quality", quality)
    .put("nextSeason", next?.season).put("nextEpisode", next?.number)

private fun JSONObject.media(): SiteMedia {
    fun pair(s: String, e: String) = if (has(s) && has(e)) Episode(getString(s), getString(e)) else null
    return SiteMedia(getString("page"), getString("post"), getString("voice"),
        pair("season", "episode"), pair("nextSeason", "nextEpisode"), optString("quality"))
}

private fun Video.json() = JSONObject().put("url", url).put("title", title)
    .put("pos", position).put("duration", duration).put("watched", watched)
    .put("saved", downloaded).put("media", media?.json()).put("series", series?.let {
        JSONObject().put("page", it.page).put("title", it.title).put("voice", it.voiceId)
            .put("name", it.voiceName).put("quality", it.quality)
            .put("season", it.episode.season).put("episode", it.episode.number)
    })

private fun JSONObject.video(): Video {
    val plan = optJSONObject("series")?.let {
        EpisodePlan(it.getString("page"), it.getString("title"), it.getString("voice"),
            it.getString("name"), it.getString("quality"), Episode(it.getString("season"), it.getString("episode")))
    }
    val pos = getLong("pos")
    val length = getLong("duration")
    // v0.5 stored both completed and just-started clips at zero. Prefer not to replay credits.
    val done = optBoolean("watched", length > 0 && (pos == 0L || nearEnd(pos, length)))
    return Video(getString("url"), getString("title"), if (done) 0 else pos, length, plan,
        watched = done, downloaded = optBoolean("saved") || getString("url").startsWith("kadr:"),
        media = optJSONObject("media")?.media())
}

class PlaybackStore(context: Context) {
    private val records = context.getSharedPreferences("playback", 0)
    private val sources = context.getSharedPreferences("download_catalog", 0)

    fun load(legacy: String): List<Video> {
        if (!records.contains("migrated")) {
            val old = runCatching { JSONArray(legacy) }.getOrElse { JSONArray() }
            records.edit {
                for (i in old.length() - 1 downTo 0) {
                    val video = runCatching { old.getJSONObject(i).video() }.getOrNull() ?: continue
                    putString(video.historyId, video.json().put("at", old.length() - i).toString())
                }
                putBoolean("migrated", true)
            }
        }
        val entries = records.all.mapNotNull { (key, raw) ->
            if (raw !is String) return@mapNotNull null
            runCatching { JSONObject(raw).let { Triple(key, it.optLong("at"), enrich(it.video())) } }.getOrNull()
        }.sortedByDescending { it.second }
        // Migrate old per-resolution keys atomically. Keep the most recent
        // checkpoint even if it is earlier in the film (or already watched).
        val latest = entries.distinctBy { it.third.historyId }
        if (entries.any { it.first != it.third.historyId }) records.edit {
            entries.forEach { remove(it.first) }
            latest.forEach { (_, at, video) ->
                putString(video.historyId, video.json().put("at", at).toString())
            }
        }
        return latest.map { it.third }
    }

    fun save(video: Video, replaced: Video?) {
        records.edit {
            if (replaced != null && replaced.historyId != video.historyId) remove(replaced.historyId)
            putString(video.historyId, video.json().put("at", System.currentTimeMillis()).toString())
        }
    }

    fun clear() = records.edit { clear(); putBoolean("migrated", true) }
    fun associate(id: String, ref: SiteMedia?) = sources.edit { putString(id, ref?.json()?.toString()) }
    fun enrich(video: Video): Video {
        if (!video.downloaded || video.media != null) return video
        val raw = sources.getString(video.id, null) ?: return video
        return runCatching { video.copy(media = JSONObject(raw).media()) }.getOrDefault(video)
    }
}
