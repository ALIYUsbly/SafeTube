package com.aliyusbly.safetube.data

/** Tabs that are fed from channels you trust instead of from YouTube search. */
val TRUSTED_CATEGORIES = listOf("Tafseer", "Hausa Movies", "Hausa News")

/** handle like "@VOAHausa". Videos from trusted channels skip the Hausa language filter. */
data class TrustedChannel(val handle: String, val category: String)

data class ResolvedChannel(
    val handle: String,
    val channelId: String,
    val title: String,
    val uploadsPlaylistId: String
)

/**
 * Starting list. Edit it inside the app (Channels button) - nothing here is a promise that every
 * video on these channels is suitable, so review them yourself. No Tafseer channel is pre-filled:
 * add the scholars/channels you trust.
 */
val defaultTrustedChannels = listOf(
    TrustedChannel("@BBCHausaOfficial", "Hausa News"),
    TrustedChannel("@VOAHausa", "Hausa News"),
    TrustedChannel("@RFI_Ha", "Hausa News"),
    TrustedChannel("@AREWA24", "Hausa Movies")
)

/** Accepts "VOAHausa", "@VOAHausa" or a pasted youtube.com/@VOAHausa link. */
fun normalizeHandle(raw: String): String {
    var t = raw.trim().substringBefore('?')
    if ('/' in t) t = t.trimEnd('/').substringAfterLast('/')
    return "@" + t.removePrefix("@")
}
