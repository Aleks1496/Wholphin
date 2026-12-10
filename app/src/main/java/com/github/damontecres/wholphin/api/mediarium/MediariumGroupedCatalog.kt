package com.github.damontecres.wholphin.api.mediarium

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Display-only metadata projection. It retains no file references or source links. */
@Serializable
internal data class MediariumCatalogGroup(
    val kind: String,
    val title: String,
    val match: String,
    val releaseCount: Int,
    val tmdbId: Int? = null,
    val year: Int? = null,
    val posterPath: String? = null,
    val overview: String? = null,
    val sourceCounts: Map<String, Int> = emptyMap(),
) {
    /** Convert only the adapter's fixed local artwork path to a canonical TMDB URL. */
    fun posterUrl(): String? {
        val filename = GROUPED_POSTER_PATH.matchEntire(posterPath ?: "")?.groupValues?.get(1) ?: return null
        return "https://image.tmdb.org/t/p/w342/$filename"
    }
}

private val GROUPED_POSTER_PATH = Regex(
    "/api/img/tmdb/w342/([A-Za-z0-9_-]{4,64}\\.(?:jpg|jpeg|png|webp))",
)

@Serializable
private data class GroupedCatalogEnvelope(
    val query: String,
    val groups: List<MediariumCatalogGroup>,
    val resolvedGroups: Int,
    val unresolvedReleases: Int,
)

internal data class MediariumGroupedCatalog(
    val query: String,
    val coverage: MediariumSearchCoverage,
    val titles: List<MediariumCatalogGroup>,
    val unresolvedCount: Int,
) {
    fun summaryLines(): List<String> = coverage.displayLines() + listOf(
        "Определено произведений: ${titles.size}",
        "Записей без точного соответствия: $unresolvedCount",
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Decode metadata from the grouped response; never infer identity for unmatched rows. */
        fun decode(raw: String, expectedQuery: String): MediariumGroupedCatalog {
            val coverage = json.decodeFromString<MediariumSearchCoverage>(raw)
            val envelope = json.decodeFromString<GroupedCatalogEnvelope>(raw)
            require(envelope.query == expectedQuery.trim()) { "Unexpected catalogue query" }
            require(coverage.countsConsistent()) { "Inconsistent catalogue counts" }
            require(envelope.groups.size <= 500 && envelope.groups.all {
                it.releaseCount in 1..500 && it.title.isNotBlank() && it.title.length <= 1024
            }) { "Invalid catalogue groups" }
            require(envelope.groups.sumOf { it.releaseCount.toLong() } == coverage.returnedCount?.toLong()) {
                "Catalogue group count mismatch"
            }
            require(envelope.groups.all { group ->
                (group.posterPath == null || GROUPED_POSTER_PATH.matches(group.posterPath)) &&
                    (group.overview == null || group.overview.length <= 4000) &&
                    group.sourceCounts.size <= 16 &&
                    group.sourceCounts.all { (name, count) -> name.isNotBlank() && name.length <= 80 && count in 1..500 } &&
                    (group.sourceCounts.isEmpty() || group.sourceCounts.values.sum() == group.releaseCount)
            }) { "Invalid catalogue artwork or source counts" }
            val titles = envelope.groups.filter { it.match in setOf("exactTitleYear", "verifiedProductionYearAlias") }
            val unknown = envelope.groups.filter { it.match == "unresolved" }
            require(titles.size + unknown.size == envelope.groups.size) { "Unknown match type" }
            require(titles.all {
                it.kind in setOf("movie", "tv") && (it.tmdbId ?: 0) > 0 && (it.year ?: 0) in 1900..2100
            }) { "Invalid catalogue identity" }
            require(titles.distinctBy { it.kind to it.tmdbId }.size == titles.size) { "Duplicate catalogue identity" }
            require(unknown.all { it.kind == "unknown" && it.tmdbId == null && it.releaseCount == 1 }) {
                "Unexpected unidentified catalogue record"
            }
            require(titles.size == envelope.resolvedGroups && unknown.size == envelope.unresolvedReleases) {
                "Catalogue match count mismatch"
            }
            return MediariumGroupedCatalog(envelope.query, coverage, titles, unknown.size)
        }
    }
}
