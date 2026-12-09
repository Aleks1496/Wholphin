package com.github.damontecres.wholphin.api.mediarium

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Display-only metadata projection. No file references or source links are
 * retained. Incomplete and unidentified records remain visible as counts.
 */
@Serializable
internal data class MediariumCatalogGroup(
    val kind: String,
    val title: String,
    val match: String,
    val releaseCount: Int,
    val tmdbId: Int? = null,
    val year: Int? = null,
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

        /** Decode metadata from an existing grouped response, never request
         * files or infer an identity for an unmatched row.
         */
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
            val titles = envelope.groups.filter { it.match == "exactTitleYear" }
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
