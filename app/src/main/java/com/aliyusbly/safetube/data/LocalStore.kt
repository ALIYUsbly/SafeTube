package com.aliyusbly.safetube.data

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

data class CachedFeed(val videos: List<SafeVideo>, val nextToken: String?, val savedAt: Long)
data class HistoryItem(val video: SafeVideo, val watchedAt: Long)

/** Tiny JSON-file storage (no extra libraries): saved feeds + watch history. Call off the main thread. */
class LocalStore(private val dir: File) {
    private val gson = Gson()
    private val lock = Any()

    private fun fileFor(name: String) = File(dir, "safetube_" + name.replace(Regex("[^A-Za-z0-9]"), "_") + ".json")

    private fun <T> read(name: String, type: java.lang.reflect.Type): T? = synchronized(lock) {
        try {
            val f = fileFor(name)
            if (!f.exists()) null else gson.fromJson<T>(f.readText(), type)
        } catch (e: Exception) {
            null
        }
    }

    private fun write(name: String, value: Any) = synchronized(lock) {
        try {
            fileFor(name).writeText(gson.toJson(value))
        } catch (e: Exception) {
        }
    }

    fun loadFeed(key: String): CachedFeed? = read<CachedFeed>("feed_$key", CachedFeed::class.java)

    fun saveFeed(key: String, feed: CachedFeed) = write("feed_$key", feed)

    fun loadHistory(): List<HistoryItem> =
        read<List<HistoryItem>>("history", object : TypeToken<List<HistoryItem>>() {}.type)
            ?.filter { it != null && it.video != null } ?: emptyList()

    /** Newest first, no duplicates, max 200. Returns the updated list. */
    fun addHistory(video: SafeVideo): List<HistoryItem> = synchronized(lock) {
        val updated = (listOf(HistoryItem(video, System.currentTimeMillis())) +
            loadHistory().filter { it.video.id != video.id }).take(200)
        write("history", updated)
        updated
    }

    /** null = the user never edited the list, so the app uses defaultTrustedChannels. */
    fun loadTrusted(): List<TrustedChannel>? =
        read<List<TrustedChannel>>("trusted", object : TypeToken<List<TrustedChannel>>() {}.type)

    fun saveTrusted(list: List<TrustedChannel>) = write("trusted", list)

    fun loadResolved(): Map<String, ResolvedChannel> =
        read<Map<String, ResolvedChannel>>("resolved", object : TypeToken<Map<String, ResolvedChannel>>() {}.type)
            ?: emptyMap()

    fun saveResolved(map: Map<String, ResolvedChannel>) = write("resolved", map)

    /** Stored in app-private internal storage; never committed to source control. */
    fun loadApiKey(): String = try {
        val file = File(dir, "safetube_api_key")
        if (file.exists()) file.readText().trim() else ""
    } catch (_: Exception) { "" }

    fun saveApiKey(key: String) {
        synchronized(lock) {
            try { File(dir, "safetube_api_key").writeText(key.trim()) } catch (_: Exception) { }
        }
    }

    fun clearApiKey() {
        synchronized(lock) {
            try { File(dir, "safetube_api_key").delete() } catch (_: Exception) { }
        }
    }

    fun clearHistory() = write("history", emptyList<HistoryItem>())
}
