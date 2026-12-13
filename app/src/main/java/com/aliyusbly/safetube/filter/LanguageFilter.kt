package com.aliyusbly.safetube.filter

import android.text.Html
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.languageid.LanguageIdentificationOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Conservative metadata filter. It rejects Hausa metadata and text identified as Hausa.
 * It cannot inspect the actual audio/video stream and is not a guarantee of safe content.
 */
class LanguageFilter {
    private val identifier = LanguageIdentification.getClient(
        LanguageIdentificationOptions.Builder().setConfidenceThreshold(0.20f).build()
    )

    suspend fun isAcceptable(
        audioLanguage: String?,
        textLanguage: String?,
        title: String,
        description: String,
        allowUnknownAudio: Boolean? = null
    ): Boolean {
        // Missing audio-language metadata is excluded to avoid silently accepting unknown audio.
        val audio = audioLanguage?.lowercase()?.substringBefore('-')
        if (audio == null && !(allowUnknownAudio ?: ALLOW_ENGLISH_TEXT_WHEN_AUDIO_UNKNOWN)) return false
        if (audio == "ha") return false

        val declaredText = textLanguage?.lowercase()?.substringBefore('-')
        if (declaredText == "ha") return false

        val cleanTitle = decodeHtml(title)
        val cleanDescription = decodeHtml(description.take(1200))
        val combined = listOf(cleanTitle, cleanDescription).joinToString(" ").trim()
        if (combined.length >= 20) {
            val detected = identify(combined)
            if (detected == "ha") return false
            if (audio == null && detected != "en") return false
        } else if (audio == null) {
            return false
        }
        return true
    }

    private suspend fun identify(text: String): String? = suspendCancellableCoroutine { cont ->
        identifier.identifyLanguage(text)
            .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
            .addOnFailureListener { if (cont.isActive) cont.resume(null) }
    }

    private fun decodeHtml(input: String): String =
        Html.fromHtml(input, Html.FROM_HTML_MODE_LEGACY).toString()
}

/**
 * false = strict (same as before): videos with no audio-language metadata are rejected.
 * true  = also accept them when the title/description is confidently detected as English.
 * Flip to true if feeds or Shorts look empty (many uploaders never fill in audio language).
 */
private const val ALLOW_ENGLISH_TEXT_WHEN_AUDIO_UNKNOWN = false
