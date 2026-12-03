package com.github.damontecres.wholphin.data.model

import java.time.LocalDate

// Only explicit promotional labels, not arbitrary title substrings.
private val promoSuffix = Regex(
    """(?:^|[\s:–—(\[])(?:official\s+|официальн\p{L}*\s+)?(?:trailer|teaser|трейлер|тизер|проморолик|анонс|featurette|sample|семпл|sneak peek)(?:\s*(?:#?\d+|hd|4k|1080p|720p|[)\]]))*\s*$""",
    RegexOption.IGNORE_CASE,
)
private val promoPrefix = Regex(
    """^(?:official\s+|официальн\p{L}*\s+)?(?:trailer|teaser|трейлер|тизер|проморолик|анонс|featurette|sample|семпл)\s*[:–—]""",
    RegexOption.IGNORE_CASE,
)

internal fun DiscoverItem.isReleasedCatalogItem(today: LocalDate = LocalDate.now()): Boolean {
    if (type == SeerrItemType.PERSON) return true
    if (type != SeerrItemType.MOVIE && type != SeerrItemType.TV) return false
    val name = title.orEmpty().trim()
    if (name.isBlank() || promoSuffix.containsMatchIn(name) || promoPrefix.containsMatchIn(name)) return false
    // Do not hide actual available library items because of missing or stale dates.
    if (jellyfinItemId != null ||
        availability == SeerrAvailability.AVAILABLE ||
        availability == SeerrAvailability.PARTIALLY_AVAILABLE
    ) return true
    return releaseDate?.let { !it.isAfter(today) } == true
}

internal fun List<DiscoverItem>.releasedCatalog(today: LocalDate = LocalDate.now()): List<DiscoverItem> =
    filter { it.isReleasedCatalogItem(today) }
