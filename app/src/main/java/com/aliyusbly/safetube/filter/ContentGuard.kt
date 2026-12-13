package com.aliyusbly.safetube.filter

/**
 * Last line of defence. Applied to EVERY video - including videos from trusted channels,
 * which skip the Hausa language filter but never skip this.
 * Checks the title, the channel name and the first part of the description.
 *
 * This list is a starting point. Add any words you know (Hausa or English) - one place, easy to edit.
 */
object ContentGuard {
    private val blockedWords = listOf(
        // English
        "xxx", "porn", "porno", "nude", "nudes", "nudity", "naked", "erotic", "erotica",
        "sexy", "sex", "18+", "adult only", "adults only",
        // romance (not explicit, but not wanted)
        "romance", "romantic", "romcom", "rom-com", "love story", "love triangle", "dating",
        // Hausa (add more you know)
        "batsa", "jima'i", "jima’i", "jimai", "tsiraici", "badala"
    )

    private val patterns: List<Regex> = blockedWords.map {
        Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(it) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    }

    fun isBlocked(title: String?, description: String?, channel: String?): Boolean {
        val text = listOf(title.orEmpty(), channel.orEmpty(), description.orEmpty().take(300))
            .joinToString(" \n ")
        return patterns.any { it.containsMatchIn(text) }
    }
}
