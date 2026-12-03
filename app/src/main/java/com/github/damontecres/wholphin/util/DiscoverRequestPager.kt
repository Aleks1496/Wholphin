package com.github.damontecres.wholphin.util

import androidx.annotation.StringRes
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.api.seerr.model.MovieResult
import com.github.damontecres.wholphin.api.seerr.model.TvResult
import com.github.damontecres.wholphin.data.filter.DiscoverFilter
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.SeerrItemType
import com.github.damontecres.wholphin.data.model.isReleasedCatalogItem
import com.github.damontecres.wholphin.services.SeerrApi
import com.github.damontecres.wholphin.services.SeerrSearchResult
import com.github.damontecres.wholphin.ui.discover.discoverGenreTitle
import com.github.damontecres.wholphin.ui.util.ResStringProvider
import com.github.damontecres.wholphin.ui.util.StringProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable

/**
 * A [RequestPager] for Seerr server queries
 */
class DiscoverRequestPager<T>(
    private val api: SeerrApi,
    val requestHandler: DiscoverRequestHandler<T>,
    val transform: suspend (T) -> DiscoverItem,
    scope: CoroutineScope,
    pageSize: Int = SEERR_PAGE_SIZE,
    cacheSize: Long = 16,
) : RequestPager<DiscoverItem>(scope, pageSize, cacheSize) {
    private val released = ReleasedPageBuffer(pageSize, { item: DiscoverItem ->
        item.isReleasedCatalogItem()
    })

    override suspend fun init(initialPosition: Int): DiscoverRequestPager<T> =
        super.init(0) as DiscoverRequestPager<T>

    override suspend fun fetchPage(
        pageNumber: Int,
        includeTotalCount: Boolean,
    ): QueryResult<DiscoverItem> {
        val result = released.page(pageNumber) { number ->
            val raw = requestHandler.execute(api, number)
            QueryResult(raw.items.map { transform.invoke(it) }, raw.totalCount)
        }
        // Filtered results are compacted across upstream page boundaries.
        // Expose one additional page while more results may exist.
        totalCount = result.totalCount ?: 0
        return result
    }
}

const val SEERR_PAGE_SIZE = 20

enum class DiscoverRequestType(
    @param:StringRes val stringRes: Int,
) {
    DISCOVER_TV(R.string.discover_tv),
    DISCOVER_MOVIES(R.string.discover_movies),
    TRENDING(R.string.trending),
    UPCOMING_TV(R.string.upcoming_tv),
    UPCOMING_MOVIES(R.string.upcoming_movies),
    UNKNOWN(R.string.unknown),
}

@Serializable
sealed interface DiscoverPagerType {
    val title: StringProvider

    @Serializable
    data class RequestType(
        val type: DiscoverRequestType,
    ) : DiscoverPagerType {
        override val title: StringProvider = ResStringProvider(type.stringRes)
    }

    @Serializable
    data class Genre(
        val genreId: Int,
        val name: String,
        val type: SeerrItemType,
    ) : DiscoverPagerType {
        override val title: StringProvider = discoverGenreTitle(name, type)
    }
}

/**
 * Specifies how a [RequestPager] should prepare and execute API calls
 */
interface DiscoverRequestHandler<T> {
    suspend fun execute(
        api: SeerrApi,
        pageNumber: Int,
    ): QueryResult<T>
}

class DiscoverTvRequestHandler(
    val filter: DiscoverFilter = DiscoverFilter(),
) : DiscoverRequestHandler<TvResult> {
    override suspend fun execute(
        api: SeerrApi,
        pageNumber: Int,
    ): QueryResult<TvResult> =
        filter.discoverTv(api.api.searchApi, pageNumber).let {
            QueryResult(it.results.orEmpty(), it.totalResults ?: 0)
        }
}

class DiscoverMovieRequestHandler(
    val filter: DiscoverFilter = DiscoverFilter(),
) : DiscoverRequestHandler<MovieResult> {
    override suspend fun execute(
        api: SeerrApi,
        pageNumber: Int,
    ): QueryResult<MovieResult> =
        filter.discoverMovies(api.api.searchApi, pageNumber).let {
            QueryResult(it.results.orEmpty(), it.totalResults ?: 0)
        }
}

val TrendingRequestHandler =
    object : DiscoverRequestHandler<SeerrSearchResult> {
        override suspend fun execute(
            api: SeerrApi,
            pageNumber: Int,
        ): QueryResult<SeerrSearchResult> =
            api.api.searchApi.discoverTrendingGet(page = pageNumber).let {
                QueryResult(it.results.orEmpty(), it.totalResults ?: 0)
            }
    }

val UpcomingTvRequestHandler =
    object : DiscoverRequestHandler<TvResult> {
        override suspend fun execute(
            api: SeerrApi,
            pageNumber: Int,
        ): QueryResult<TvResult> =
            QueryResult(emptyList(), 0)
    }

val UpcomingMovieRequestHandler =
    object : DiscoverRequestHandler<MovieResult> {
        override suspend fun execute(
            api: SeerrApi,
            pageNumber: Int,
        ): QueryResult<MovieResult> =
            QueryResult(emptyList(), 0)
    }
