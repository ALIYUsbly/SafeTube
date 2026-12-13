package com.aliyusbly.safetube.data

import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query
import java.util.concurrent.TimeUnit

interface YouTubeApi {
    @GET("search")
    suspend fun search(
        @Query("part") part: String = "snippet",
        @Query("type") type: String = "video",
        @Query("q") query: String,
        @Query("maxResults") maxResults: Int = 15,
        @Query("safeSearch") safeSearch: String = "strict",
        @Query("videoEmbeddable") videoEmbeddable: String = "true",
        @Query("relevanceLanguage") relevanceLanguage: String = "en",
        @Query("regionCode") regionCode: String = "NG",
        @Query("pageToken") pageToken: String? = null,
        @Query("videoDuration") videoDuration: String? = null,
        @Query("key") key: String
    ): SearchResponse

    @GET("videos")
    suspend fun videos(
        @Query("part") part: String = "snippet,contentDetails,status",
        @Query("id") ids: String,
        @Query("key") key: String
    ): VideoResponse

    /** Resolve an @handle to a channel (1 quota unit, result is cached on the phone). */
    @GET("channels")
    suspend fun channels(
        @Query("part") part: String = "snippet,contentDetails",
        @Query("forHandle") handle: String,
        @Query("key") key: String
    ): ChannelListResponse

    /** Newest uploads of a channel (1 quota unit, vs 100 for a search). */
    @GET("playlistItems")
    suspend fun playlistItems(
        @Query("part") part: String = "contentDetails",
        @Query("playlistId") playlistId: String,
        @Query("maxResults") maxResults: Int = 10,
        @Query("pageToken") pageToken: String? = null,
        @Query("key") key: String
    ): PlaylistItemsResponse

    companion object {
        fun create(): YouTubeApi {
            val client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()

            return Retrofit.Builder()
                .baseUrl("https://www.googleapis.com/youtube/v3/")
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(YouTubeApi::class.java)
        }
    }
}

data class SearchResponse(val items: List<SearchItem> = emptyList(), val nextPageToken: String? = null)
data class SearchItem(val id: SearchId, val snippet: SearchSnippet)
data class SearchId(val videoId: String?)
data class SearchSnippet(
    val title: String,
    val description: String,
    val channelTitle: String,
    val thumbnails: Thumbnails
)

data class Thumbnails(val medium: Thumbnail? = null, val high: Thumbnail? = null)
data class Thumbnail(val url: String)

data class VideoResponse(val items: List<VideoItem> = emptyList())
data class VideoItem(
    val id: String,
    val snippet: VideoSnippet,
    val contentDetails: VideoContentDetails? = null,
    val status: VideoStatus? = null
)

data class ChannelListResponse(val items: List<ChannelItem> = emptyList())
data class ChannelItem(
    val id: String,
    val snippet: ChannelSnippet? = null,
    val contentDetails: ChannelContentDetails? = null
)
data class ChannelSnippet(val title: String = "")
data class ChannelContentDetails(val relatedPlaylists: RelatedPlaylists? = null)
data class RelatedPlaylists(val uploads: String? = null)

data class PlaylistItemsResponse(
    val items: List<PlaylistItem> = emptyList(),
    val nextPageToken: String? = null
)
data class PlaylistItem(val contentDetails: PlaylistItemDetails? = null)
data class PlaylistItemDetails(val videoId: String? = null, val videoPublishedAt: String? = null)

data class VideoSnippet(
    val channelId: String? = null,
    val title: String,
    val description: String,
    val channelTitle: String,
    val defaultLanguage: String? = null,
    val defaultAudioLanguage: String? = null,
    val thumbnails: Thumbnails
)

data class VideoContentDetails(
    val duration: String? = null,
    val contentRating: ContentRating? = null
)

/** ytRating = "ytAgeRestricted" when the uploader/YouTube marked the video 18+ */
data class ContentRating(val ytRating: String? = null)

data class VideoStatus(
    val embeddable: Boolean? = null,
    val privacyStatus: String? = null
)

data class SafeVideo(
    val id: String,
    val title: String,
    val description: String,
    val channel: String,
    val thumbnailUrl: String,
    val category: String,
    val duration: String? = null,
    val durationSeconds: Int? = null
)

/** "PT1M30S" -> 90 */
fun parseIsoDurationSeconds(iso: String?): Int? {
    if (iso == null) return null
    val m = Regex("PT(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?").matchEntire(iso) ?: return null
    val (h, mi, s) = m.destructured
    return (h.toIntOrNull() ?: 0) * 3600 + (mi.toIntOrNull() ?: 0) * 60 + (s.toIntOrNull() ?: 0)
}

data class CategoryQuery(val title: String, val query: String)

val safeCategories = listOf(
    CategoryQuery("Movies", "English full movie official family adventure animation comedy -romance -romantic -romcom -love -dating"),
    CategoryQuery("Documentaries", "English documentary full documentary"),
    CategoryQuery("Educational videos", "English educational science history"),
    CategoryQuery("Nature and wildlife", "English wildlife nature documentary"),
    CategoryQuery("Clean Hausa-free storytelling", "English audio drama storytelling")
)

