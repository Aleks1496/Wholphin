package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.model.SeerrItemType

private val safePosterPath = Regex("/[A-Za-z0-9_-]{1,120}\\.(jpg|jpeg|png|webp)", RegexOption.IGNORE_CASE)

/** The server takes typed TMDB IDs, not arbitrary external URLs or provider keys. */
internal fun homeMediaPosterUrl(
    serverUrl: String,
    enabled: Boolean,
    type: SeerrItemType,
    tmdbId: Int?,
    posterPath: String?,
): String? {
    if (!enabled || tmdbId == null || tmdbId <= 0) return null
    val kind =
        when (type) {
            SeerrItemType.MOVIE -> "movie"
            SeerrItemType.TV -> "tv"
            else -> return null
        }
    val poster = posterPath?.takeIf(safePosterPath::matches)?.removePrefix("/") ?: "none"
    return serverUrl.trimEnd('/') + "/imageproxy/home-media/$kind/$tmdbId/$poster"
}
