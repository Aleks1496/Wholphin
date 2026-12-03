package com.github.damontecres.wholphin.ui.discover

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.api.seerr.model.MediaRequest
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.SeerrItemType
import com.github.damontecres.wholphin.data.model.SeerrAvailability
import com.github.damontecres.wholphin.data.model.SeerrQueueProgress
import com.github.damontecres.wholphin.data.model.SeerrRequestPhase
import com.github.damontecres.wholphin.data.model.SeerrRequestProgress
import com.github.damontecres.wholphin.data.model.SeerrReleaseWindow
import com.github.damontecres.wholphin.data.model.seerrMetadataDate
import com.github.damontecres.wholphin.data.model.seerrRequestProgress
import com.github.damontecres.wholphin.services.BackdropService
import com.github.damontecres.wholphin.services.CurrentSeerr
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.SeerrServerRepository
import com.github.damontecres.wholphin.services.SeerrService
import com.github.damontecres.wholphin.ui.cards.DiscoverItemCard
import com.github.damontecres.wholphin.ui.components.ErrorMessage
import com.github.damontecres.wholphin.ui.components.DialogPopup
import com.github.damontecres.wholphin.ui.components.DialogItem
import com.github.damontecres.wholphin.ui.components.LoadingPage
import com.github.damontecres.wholphin.ui.detail.CardGrid
import com.github.damontecres.wholphin.ui.detail.CardGridItem
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.tryRequestFocus
import com.github.damontecres.wholphin.util.DataLoadingState
import com.github.damontecres.wholphin.util.WholphinDispatchers
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class SeerrRequestsViewModel
    @Inject
    constructor(
        private val seerrServerRepository: SeerrServerRepository,
        private val seerrService: SeerrService,
        val navigationManager: NavigationManager,
        private val backdropService: BackdropService,
    ) : ViewModel() {
        val state = MutableStateFlow(SeerrRequestsState.EMPTY)

        private var lastConnection: CurrentSeerr? = null
        val cancelOwnerId = MutableStateFlow<Int?>(null)
        val connectionEpoch = MutableStateFlow(0L)
        val cancellingId = MutableStateFlow<Int?>(null)
        val cancellationMessage = MutableStateFlow<Int?>(null)

        fun cancelOwnRequest(request: MediaRequest, expectedEpoch: Long) {
            if (connectionEpoch.value != expectedEpoch) return
            val connection = lastConnection ?: return
            val owner = cancelOwnerId.value ?: return
            if (request.requestedBy?.id != owner || request.status !in 1..4) return
            if (!cancellingId.compareAndSet(null, request.id)) return
            cancellationMessage.value = null
            val api = seerrService.api
            viewModelScope.launchIO {
                try {
                    if (connectionEpoch.value != expectedEpoch || seerrServerRepository.current.firstOrNull() != connection) return@launchIO
                    api.requestApi.homeMediaCancelOwnRequest(requestId = request.id.toString())
                    seerrService.markRequestsChanged()
                    if (seerrServerRepository.current.firstOrNull() == connection) {
                        cancellationMessage.value = R.string.seerr_cancel_success
                    }
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    // Do not log request/response payloads, which may contain service information.
                    if (seerrServerRepository.current.firstOrNull() == connection) {
                        cancellationMessage.value = R.string.seerr_cancel_failed
                    }
                } finally {
                    cancellingId.value = null
                }
            }
        }

        init {
            viewModelScope.launchIO {
                backdropService.clearBackdrop()
            }
        }

        // Called only while the Requests tab is composed and its lifecycle is resumed.
        suspend fun observeRequests() {
            combine(seerrServerRepository.current, seerrService.requestRevision) { current, revision ->
                current to revision
            }.collectLatest { (current, _) ->
                if (current != lastConnection) {
                    state.value = SeerrRequestsState.EMPTY
                    lastConnection = current
                    connectionEpoch.update { it + 1 }
                    cancelOwnerId.value = null
                    cancellationMessage.value = null
                    if (current != null) {
                        try {
                            val capability = seerrService.api.requestApi.homeMediaCancelCapability()
                            if (capability.enabled == true && capability.version == 1) {
                                cancelOwnerId.value = current.config.id
                            }
                        } catch (ex: CancellationException) {
                            throw ex
                        } catch (_: Exception) {
                            // Stock Seerr is compatible: the extra action is simply hidden.
                        }
                    }
                }
                if (current == null) {
                    state.value = SeerrRequestsState.EMPTY
                    return@collectLatest
                }
                while (true) {
                    refreshRequests()
                    // The server caches download state for ten seconds. Poll only while this tab is resumed.
                    delay(if (state.value.refreshFailed) 60_000L else 5_000L)
                }
            }
        }

        private suspend fun refreshRequests() {
            val previous =
                (state.value.requests as? DataLoadingState.Success<List<RequestGridItem>>)
                    ?.data.orEmpty().associateBy { it.request.id }
            if (state.value.requests !is DataLoadingState.Success<*>) {
                state.update { it.copy(requests = DataLoadingState.Loading) }
            }
            try {
                val results =
                    withContext(WholphinDispatchers.IO) {
                        val api = seerrService.api
                        val semaphore = Semaphore(3)
                        val mediaRequests = api.requestApi.requestGet().results.orEmpty()
                        coroutineScope {
                            mediaRequests.mapNotNull { request ->
                                val tmdbId = request.media?.tmdbId ?: return@mapNotNull null
                                async {
                                    semaphore.withPermit {
                                        val type = SeerrItemType.fromString(request.type)
                                        if (type != SeerrItemType.MOVIE && type != SeerrItemType.TV) return@withPermit null
                                        val old = previous[request.id]?.takeIf {
                                            it.item.id == tmdbId && it.item.type == type
                                        }
                                        val now = System.currentTimeMillis()
                                        val unchanged =
                                            old != null &&
                                                !old.metadataFailed &&
                                                (now - old.metadataFetchedAt) in 0L until 3_600_000L &&
                                                old.request.status == request.status &&
                                                old.request.media?.status == request.media?.status &&
                                                old.request.media?.status4k == request.media?.status4k &&
                                                old.request.media?.jellyfinMediaId == request.media?.jellyfinMediaId &&
                                                old.request.media?.jellyfinMediaId4k == request.media?.jellyfinMediaId4k
                                        val coolingDown = old != null && old.metadataFailed &&
                                            (now - old.metadataFetchedAt) in 0L until 30_000L
                                        if (unchanged || coolingDown) {
                                            return@withPermit old!!.copy(request = request)
                                        }
                                        try {
                                            var homeRelease = old?.releaseWindow?.homeRelease
                                            val item =
                                                when (type) {
                                                    SeerrItemType.MOVIE ->
                                                        api.moviesApi.movieMovieIdGet(movieId = tmdbId)
                                                            .let { movie ->
                                                                homeRelease = movie.releases?.results.orEmpty()
                                                                    .flatMap { it.releaseDates.orEmpty() }
                                                                    .filter { it.type == 4 || it.type == 5 }
                                                                    .mapNotNull { seerrMetadataDate(it.releaseDate) }
                                                                    .minOrNull()
                                                                seerrService.createDiscoverItem(movie)
                                                            }

                                                    SeerrItemType.TV ->
                                                        api.tvApi.tvTvIdGet(tvId = tmdbId)
                                                            .let { seerrService.createDiscoverItem(it) }

                                                    else -> error("Unsupported request type")
                                                }
                                            RequestGridItem(request, item, SeerrReleaseWindow(item.releaseDate, homeRelease))
                                        } catch (ex: CancellationException) {
                                            throw ex
                                        } catch (ex: Exception) {
                                            // Metadata is optional: never discard the authoritative request or its progress.
                                            Timber.w("Request metadata unavailable for TMDB %s: %s", tmdbId, ex.javaClass.simpleName)
                                            val item = old?.item ?: DiscoverItem(
                                                id = tmdbId,
                                                type = type,
                                                title = "TMDB #$tmdbId",
                                                subtitle = null,
                                                overview = null,
                                                availability = SeerrAvailability.from(request.media?.status)
                                                    ?: SeerrAvailability.UNKNOWN,
                                                releaseDate = null,
                                                posterUrl = null,
                                                backDropUrl = null,
                                                logoUrl = null,
                                                jellyfinItemId = null,
                                            )
                                            RequestGridItem(
                                                request, item, old?.releaseWindow,
                                                metadataFailed = true,
                                            )
                                        }
                                    }
                                }
                            }.awaitAll().filterNotNull()
                        }
                    }
                currentCoroutineContext().ensureActive()
                state.value = SeerrRequestsState(DataLoadingState.Success(results))
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                currentCoroutineContext().ensureActive()
                Timber.e(ex, "Error fetching requests")
                state.update {
                    if (it.requests is DataLoadingState.Success<*>) {
                        it.copy(refreshFailed = true)
                    } else {
                        SeerrRequestsState(DataLoadingState.Error(ex), refreshFailed = true)
                    }
                }
            }
        }

        fun updateBackdrop(item: DiscoverItem?) {
            viewModelScope.launchIO {
                if (item != null) {
                    backdropService.submit("discover_${item.id}", item.backDropUrl)
                }
            }
        }
    }

data class SeerrRequestsState(
    val requests: DataLoadingState<List<RequestGridItem>>,
    val refreshFailed: Boolean = false,
) {
    companion object {
        val EMPTY = SeerrRequestsState(DataLoadingState.Pending)
    }
}

data class RequestGridItem(
    val request: MediaRequest,
    val item: DiscoverItem,
    val releaseWindow: SeerrReleaseWindow? = null,
    val metadataFetchedAt: Long = System.currentTimeMillis(),
    val metadataFailed: Boolean = false,
) : CardGridItem {
    override val gridId: String = request.id.toString()
    override val playable: Boolean = false
    override val sortName: String = request.updatedAt ?: "0000"
}

@Composable
fun SeerrRequestsPage(
    focusRequesterOnEmpty: FocusRequester?,
    positionCallback: (columns: Int, position: Int) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SeerrRequestsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.state.collectAsState(SeerrRequestsState.EMPTY)
    val cancelOwnerId by viewModel.cancelOwnerId.collectAsState()
    val cancellingId by viewModel.cancellingId.collectAsState()
    val cancellationMessage by viewModel.cancellationMessage.collectAsState()
    val connectionEpoch by viewModel.connectionEpoch.collectAsState()
    var cancelCandidate by remember(connectionEpoch, cancelOwnerId) { mutableStateOf<Pair<Long, RequestGridItem>?>(null) }
    cancelCandidate?.let { (epoch, candidate) ->
        DialogPopup(
            showDialog = true,
            title = stringResource(R.string.seerr_cancel_confirm, candidate.item.title.orEmpty()),
            dialogItems = listOf(
                DialogItem(text = stringResource(R.string.seerr_cancel_keep), onClick = {}),
                DialogItem(text = stringResource(R.string.seerr_cancel_own), onClick = {
                    viewModel.cancelOwnRequest(candidate.request, epoch)
                }),
            ),
            onDismissRequest = { cancelCandidate = null },
            waitToLoad = true,
        )
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.observeRequests()
        }
    }
    val columns = 6

    when (val state = uiState.requests) {
        is DataLoadingState.Error -> {
            ErrorMessage(state.message, state.exception, modifier.focusable())
        }

        DataLoadingState.Loading,
        DataLoadingState.Pending,
        -> {
            LoadingPage(modifier.focusable())
        }

        is DataLoadingState.Success<List<RequestGridItem>> -> {
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                if (state.data.isNotEmpty()) {
                    focusRequester.tryRequestFocus()
                } else {
                    focusRequesterOnEmpty?.tryRequestFocus()
                }
            }
            Column(modifier = modifier) {
                if (cancelOwnerId != null && state.data.any {
                        it.request.requestedBy?.id == cancelOwnerId && it.request.status in 1..4
                    }
                ) {
                    Text(
                        text = stringResource(R.string.seerr_cancel_hint),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (cancellingId != null) {
                    Text(text = stringResource(R.string.seerr_cancel_busy))
                }
                cancellationMessage?.let { message ->
                    Text(text = stringResource(message))
                }
                if (state.data.any { it.metadataFailed }) {
                    Text(
                        text = stringResource(R.string.seerr_requests_metadata_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (uiState.refreshFailed) {
                    Text(
                        text = stringResource(R.string.seerr_requests_refresh_failed),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
//                Text(
//                    text = stringResource(R.string.request),
//                    style = MaterialTheme.typography.displaySmall,
//                    color = MaterialTheme.colorScheme.onBackground,
//                    textAlign = TextAlign.Center,
//                    modifier = Modifier.fillMaxWidth(),
//                )
                if (state.data.isEmpty()) {
                    Text(
                        text = stringResource(R.string.no_results),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    CardGrid(
                        pager = state.data,
                        onClickItem = { index: Int, item: RequestGridItem ->
                            viewModel.navigationManager.navigateTo(Destination.DiscoveredItem(item.item))
                        },
                        onLongClickItem = { _: Int, item: RequestGridItem ->
                            if (cancelOwnerId != null && cancellingId == null &&
                                item.request.requestedBy?.id == cancelOwnerId && item.request.status in 1..4
                            ) {
                                cancelCandidate = connectionEpoch to item
                            }
                        },
                        onClickPlay = { _, item ->
                        },
                        letterPosition = { c: Char -> 0 },
                        gridFocusRequester = focusRequester,
                        showJumpButtons = false,
                        showLetterButtons = false,
                        spacing = 16.dp,
                        cardContent = @Composable { (item, index, onClick, onLongClick, widthPx, mod) ->
                            val progress = item?.request?.let { request ->
                                val media = request.media
                                val downloads =
                                    (if (request.is4k == true) media?.downloadStatus4k else media?.downloadStatus).orEmpty()
                                seerrRequestProgress(
                                    request.status,
                                    if (request.is4k == true) media?.status4k else media?.status,
                                    downloads.map {
                                        SeerrQueueProgress(
                                            it.downloadId, it.totalBytes, it.sizeLeft, it.status,
                                            it.trackedDownloadStatus, it.trackedDownloadState,
                                        )
                                    },
                                    item?.releaseWindow,
                                )
                            }
                            DiscoverItemCard(
                                item = item?.item,
                                onClick = onClick,
                                onLongClick = onLongClick,
                                showOverlay = true,
                                modifier = mod,
                                requestStatusText = progress?.let { requestStatusText(it) },
                                requestProgressPercent = progress?.percent,
                            )
                        },
                        columns = columns,
                        positionCallback = positionCallback,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun requestStatusText(progress: SeerrRequestProgress): String {
    val label =
        stringResource(
            when (progress.phase) {
                SeerrRequestPhase.APPROVAL -> R.string.seerr_request_approval
                SeerrRequestPhase.DECLINED -> R.string.seerr_request_declined
                SeerrRequestPhase.FAILED -> R.string.seerr_request_failed
                SeerrRequestPhase.AVAILABLE -> R.string.seerr_request_available
                SeerrRequestPhase.PARTIAL -> R.string.seerr_request_partial
                SeerrRequestPhase.WAITING -> R.string.seerr_request_waiting
                SeerrRequestPhase.AWAITING_PREMIERE -> R.string.seerr_request_awaiting_premiere
                SeerrRequestPhase.AWAITING_RELEASE -> R.string.seerr_request_awaiting_release
                SeerrRequestPhase.IMPORT_ERROR -> R.string.seerr_request_import_error
                SeerrRequestPhase.DOWNLOADING -> R.string.seerr_request_downloading
                SeerrRequestPhase.PAUSED -> R.string.seerr_request_paused
                SeerrRequestPhase.WARNING -> R.string.seerr_request_warning
                SeerrRequestPhase.PREPARING -> R.string.seerr_request_preparing
                SeerrRequestPhase.DELETED -> R.string.seerr_request_deleted
                SeerrRequestPhase.UNKNOWN -> R.string.seerr_request_unknown
            },
        )
    return progress.percent?.let { stringResource(R.string.seerr_request_status_with_progress, label, it) } ?: label
}
