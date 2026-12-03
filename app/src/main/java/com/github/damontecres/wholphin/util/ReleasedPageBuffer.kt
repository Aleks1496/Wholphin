package com.github.damontecres.wholphin.util

/**
 * Compact sparse source pages into display pages, without leaving dead cards
 * where unreleased titles were removed. RequestPager serializes fetches.
 */
internal class ReleasedPageBuffer<T>(
    private val pageSize: Int,
    private val visible: (T) -> Boolean,
    private val sourcePageSize: Int = 20,
) {
    private val accepted = mutableListOf<T>()
    private var nextPage = 1
    private var exhausted = false

    suspend fun page(
        index: Int,
        fetch: suspend (Int) -> QueryResult<T>,
    ): QueryResult<T> {
        require(index >= 0)
        val start = index * pageSize
        val end = start + pageSize
        var fetched = 0
        while (!exhausted && accepted.size < end) {
            val raw = fetch(nextPage)
            accepted.addAll(raw.items.filter(visible))
            val upstreamEnd = raw.totalCount?.let { nextPage * sourcePageSize >= it } ?: false
            nextPage++
            fetched++
            // Bounded discovery: do not walk hundreds of hidden entries in one UI request.
            exhausted = raw.items.isEmpty() || upstreamEnd || nextPage > 500 || fetched >= 10 && accepted.size < end
        }
        val count = if (exhausted) accepted.size else (accepted.size / pageSize + 1) * pageSize
        return QueryResult(accepted.drop(start).take(pageSize), count)
    }
}
