package com.aliyusbly.safetube.data

import android.text.Html
import com.aliyusbly.safetube.filter.ContentGuard
import com.aliyusbly.safetube.filter.LanguageFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException

/** Thrown (without calling YouTube) while we are pausing after a 429. */
class RateLimitedException(val seconds: Int) : Exception("Rate limited, retry in $seconds s")

data class FeedPage(val videos: List<SafeVideo>, val nextToken: String?)

class SafeTubeRepository(
    private val api: YouTubeApi = YouTubeApi.create(),
    private val languageFilter: LanguageFilter = LanguageFilter(),
    private val apiKeyProvider: () -> String
) {
    private val gate = Mutex()
    private var lastCallAt = 0L
    private var blockedUntil = 0L

    private val resolved = mutableMapOf<String, ResolvedChannel>()
    @Volatile
    private var trustedChannelIds: Set<String> = emptySet()

    private fun apiKey(): String = apiKeyProvider().trim().also { key ->
        check(key.isNotBlank()) { "YouTube API key missing. Open Settings and save your YouTube Data API key." }
    }

    /** Every API call goes one at a time with a gap, and is retried politely on 429/503. */
    private suspend fun <T> call(block: suspend () -> T): T {
        val left = blockedUntil - System.currentTimeMillis()
        if (left > 0) throw RateLimitedException((left / 1000).toInt() + 1)
        var wait = 1500L
        for (attempt in 1..3) {
            try {
                return gate.withLock {
                    val gap = lastCallAt + 600 - System.currentTimeMillis()
                    if (gap > 0) delay(gap)
                    try {
                        block()
                    } finally {
                        lastCallAt = System.currentTimeMillis()
                    }
                }
            } catch (e: HttpException) {
                val retryable = e.code() == 429 || e.code() == 503
                if (!retryable || attempt == 3) {
                    // YouTube is unhappy: stop sending anything for 90 seconds
                    if (e.code() == 429) blockedUntil = System.currentTimeMillis() + 90_000
                    throw e
                }
                delay(wait)
                wait *= 2
            }
        }
        error("unreachable")
    }

    // ---------------- trusted channels ----------------

    fun primeResolved(saved: Map<String, ResolvedChannel>) {
        resolved.putAll(saved)
        trustedChannelIds = resolved.values.map { it.channelId }.toSet()
    }

    fun resolvedSnapshot(): Map<String, ResolvedChannel> = resolved.toMap()

    private fun channelKey(handle: String) = normalizeHandle(handle).lowercase()

    private suspend fun resolveChannel(handle: String): ResolvedChannel? {
        val key = channelKey(handle)
        resolved[key]?.let { return it }
        val response = call { api.channels(handle = key, key = apiKey()) }
        val item = response.items.firstOrNull() ?: return null
        val uploads = item.contentDetails?.relatedPlaylists?.uploads ?: return null
        val channel = ResolvedChannel(key, item.id, item.snippet?.title ?: handle, uploads)
        resolved[key] = channel
        trustedChannelIds = trustedChannelIds + item.id
        return channel
    }

    /**
     * Newest uploads of the trusted channels of one tab (about 1 quota unit per channel).
     * Page token = "handle=token;handle=token" so each channel keeps its own place.
     */
    suspend fun fetchTrustedPage(
        category: String,
        channels: List<TrustedChannel>,
        pageToken: String?
    ): FeedPage {
        val mine = channels.filter { it.category == category }
        if (mine.isEmpty()) return FeedPage(emptyList(), null)

        val tokens: Map<String, String> = pageToken?.split(";")?.mapNotNull {
            val p = it.split("=", limit = 2)
            if (p.size == 2) p[0] to p[1] else null
        }?.toMap() ?: emptyMap()

        val found = mutableListOf<Pair<String, String?>>() // videoId to publish time
        val nextTokens = mutableListOf<String>()
        var resolvedAny = false
        val missing = mutableListOf<String>()

        for (c in mine) {
            val key = channelKey(c.handle)
            if (pageToken != null && key !in tokens) continue // this channel has no more pages
            val channel = resolveChannel(c.handle)
            if (channel == null) {
                missing += c.handle
                continue
            }
            resolvedAny = true
            val response = call {
                api.playlistItems(
                    playlistId = channel.uploadsPlaylistId,
                    maxResults = 10,
                    pageToken = tokens[key],
                    key = apiKey()
                )
            }
            for (item in response.items) {
                val d = item.contentDetails ?: continue
                val id = d.videoId ?: continue
                found += id to d.videoPublishedAt
            }
            response.nextPageToken?.let { nextTokens += "$key=$it" }
        }

        if (!resolvedAny) {
            error("Could not find: ${missing.joinToString(", ")}. Check the @handles under Channels.")
        }

        val ids = found.sortedByDescending { it.second ?: "" }.map { it.first }.distinct()
        if (ids.isEmpty()) return FeedPage(emptyList(), nextTokens.joinToString(";").ifEmpty { null })
        val videos = filterVideos(ids, fetchDetails(ids), category, trusted = true)
        return FeedPage(videos, nextTokens.joinToString(";").ifEmpty { null })
    }

    // ---------------- search-based feeds ----------------

    /** One page of results, already run through the safety + language filter. */
    suspend fun fetchPage(
        query: String,
        category: String,
        pageToken: String? = null,
        shortsOnly: Boolean = false
    ): FeedPage {
        val response = call {
            api.search(
                query = query,
                maxResults = if (shortsOnly) 25 else 20,
                pageToken = pageToken,
                videoDuration = if (shortsOnly) "short" else null,
                key = apiKey()
            )
        }
        val ids = response.items.mapNotNull { it.id.videoId }.distinct()
        if (ids.isEmpty()) return FeedPage(emptyList(), response.nextPageToken)

        var videos = filterVideos(ids, fetchDetails(ids), category, lenient = shortsOnly)
        if (shortsOnly) videos = videos.filter { (it.durationSeconds ?: Int.MAX_VALUE) <= 60 }
        return FeedPage(videos, response.nextPageToken)
    }

    suspend fun search(query: String): List<SafeVideo> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return fetchPage(q, "Search").videos
    }

    private suspend fun fetchDetails(ids: List<String>): Map<String, VideoItem> =
        ids.chunked(50).flatMap { chunk ->
            call { api.videos(ids = chunk.joinToString(","), key = apiKey()) }.items
        }.associateBy { it.id }

    private suspend fun filterVideos(
        ids: List<String>,
        details: Map<String, VideoItem>,
        category: String,
        lenient: Boolean = false,
        trusted: Boolean = false
    ): List<SafeVideo> = ids.mapNotNull { id ->
        val item = details[id] ?: return@mapNotNull null
        if (item.status?.embeddable == false) return@mapNotNull null
        if (item.status?.privacyStatus == "private") return@mapNotNull null
        // 18+ videos are never shown, even from trusted channels
        if (item.contentDetails?.contentRating?.ytRating == "ytAgeRestricted") return@mapNotNull null

        val s = item.snippet
        if (ContentGuard.isBlocked(s.title, s.description, s.channelTitle)) return@mapNotNull null
        // Videos from a channel you trust skip the language filter (this is what lets Hausa
        // tafseer, Hausa films and Hausa news through). Everything else is still filtered.
        val fromTrusted = trusted || (s.channelId != null && s.channelId in trustedChannelIds)
        val allowed = fromTrusted || languageFilter.isAcceptable(
            audioLanguage = s.defaultAudioLanguage,
            textLanguage = s.defaultLanguage,
            title = s.title,
            description = s.description,
            allowUnknownAudio = if (lenient) true else null
        )
        if (!allowed) return@mapNotNull null
        SafeVideo(
            id = id,
            title = decodeHtml(s.title),
            description = decodeHtml(s.description),
            channel = decodeHtml(s.channelTitle),
            thumbnailUrl = s.thumbnails.high?.url ?: s.thumbnails.medium?.url.orEmpty(),
            category = category,
            duration = item.contentDetails?.duration,
            durationSeconds = parseIsoDurationSeconds(item.contentDetails?.duration)
        )
    }

    private fun decodeHtml(input: String): String =
        Html.fromHtml(input, Html.FROM_HTML_MODE_LEGACY).toString()
}
