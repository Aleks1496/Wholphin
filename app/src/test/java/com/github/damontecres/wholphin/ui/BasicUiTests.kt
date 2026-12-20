package com.github.damontecres.wholphin.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.test.core.app.ApplicationProvider
import com.github.damontecres.wholphin.api.homemedia.CoreCatalogue
import com.github.damontecres.wholphin.api.homemedia.CoreCatalogueGroup
import com.github.damontecres.wholphin.api.homemedia.CoreIdentity
import com.github.damontecres.wholphin.api.homemedia.CoreRelease
import com.github.damontecres.wholphin.api.homemedia.CorePlaybackFile
import com.github.damontecres.wholphin.api.homemedia.HomeMediaApi
import com.github.damontecres.wholphin.ui.discover.CoreCataloguePage
import com.github.damontecres.wholphin.ui.discover.CoreFilePicker
import com.github.damontecres.wholphin.ui.discover.CoreMediaScreen
import com.github.damontecres.wholphin.api.homemedia.HomeMediaHttpException
import com.github.damontecres.wholphin.api.mediarium.MediariumAddResult
import com.github.damontecres.wholphin.api.mediarium.MediariumApi
import com.github.damontecres.wholphin.api.mediarium.MediariumGroupedCatalog
import com.github.damontecres.wholphin.api.mediarium.MediariumHttpException
import com.github.damontecres.wholphin.api.mediarium.MediariumLibraryItem
import com.github.damontecres.wholphin.api.mediarium.MediariumRelease
import com.github.damontecres.wholphin.api.mediarium.MediariumReleaseSearch
import com.github.damontecres.wholphin.api.mediarium.MediariumTitle
import com.github.damontecres.wholphin.ui.discover.HomeMediaCatalogPage
import com.github.damontecres.wholphin.ui.discover.HomeMediaGroupedCatalogSummary
import com.github.damontecres.wholphin.ui.discover.MediariumReleasePicker
import com.github.damontecres.wholphin.services.ScreensaverService
import com.github.damontecres.wholphin.services.ScreensaverState
import com.github.damontecres.wholphin.services.SetupDestination
import com.github.damontecres.wholphin.services.SetupNavigationManager
import com.github.damontecres.wholphin.test.TestActivity
import com.github.damontecres.wholphin.ui.setup.SwitchServerContent
import com.github.damontecres.wholphin.ui.setup.SwitchServerViewModel
import com.github.damontecres.wholphin.ui.theme.WholphinTheme
import com.github.damontecres.wholphin.util.LoadingState
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.configure
import com.github.damontecres.wholphin.util.reset
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.authenticationApi
import org.jellyfin.sdk.api.operations.AuthenticationApi
import org.jellyfin.sdk.discovery.DiscoveryService
import org.jellyfin.sdk.discovery.RecommendedServerInfo
import org.jellyfin.sdk.discovery.RecommendedServerInfoScore
import org.jellyfin.sdk.model.UUID
import org.jellyfin.sdk.model.api.PublicSystemInfo
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import javax.inject.Inject

@HiltAndroidTest
@Config(application = HiltTestApplication::class, sdk = [34])
@RunWith(RobolectricTestRunner::class)
class BasicUiTests {
    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    // From https://github.com/robolectric/robolectric/pull/4736#issuecomment-1831034882
    @get:Rule(order = 1)
    val addActivityToRobolectricRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                super.starting(description)
                val appContext: Application = ApplicationProvider.getApplicationContext()
                val activityInfo =
                    ActivityInfo().apply {
                        name = TestActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 2)
    val composeTestRule = createAndroidComposeRule<TestActivity>()

    @Inject
    lateinit var jellyfin: Jellyfin

    @Inject
    lateinit var api: ApiClient

    @Inject
    lateinit var setupNavigationManager: SetupNavigationManager

    lateinit var screensaverService: ScreensaverService

    lateinit var switchServerViewModel: SwitchServerViewModel

    val discovery: DiscoveryService = mockk()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setup() {
        WholphinDispatchers.configure(TestModule.testDispatcher)

        hiltRule.inject()
        screensaverService = mockk(relaxed = true)
        every { screensaverService.state } returns
            MutableStateFlow(
                ScreensaverState(
                    false,
                    false,
                    false,
                    false,
                ),
            )

        every { jellyfin.createApi(any(), any(), any(), any(), any()) } returns api
        every { jellyfin.discovery } returns discovery
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        WholphinDispatchers.reset()
    }

    /**
     * Tests successfully entering and submitting a server URL
     */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun test_enter_server_url_success() {
        coEvery { discovery.getRecommendedServers("localhost") } returns
            listOf(
                RecommendedServerInfo(
                    address = "localhost",
                    responseTime = 50,
                    score = RecommendedServerInfoScore.GREAT,
                    issues = emptyList(),
                    systemInfo =
                        Result.success(
                            PublicSystemInfo(
                                id = UUID.randomUUID().toString(),
                                startupWizardCompleted = true,
                            ),
                        ),
                ),
            )
        val quickConnectApi = mockk<AuthenticationApi>()
        every { api.authenticationApi } returns quickConnectApi
        coEvery { quickConnectApi.getQuickConnectEnabled() } returns successResponse(true)

        composeTestRule.setContent {
            WholphinTheme {
                switchServerViewModel = hiltViewModel()
                SwitchServerContent(
                    modifier = Modifier.fillMaxSize(),
                    viewModel = switchServerViewModel,
                )
            }
        }

        TestModule.testDispatcher.scheduler.advanceUntilIdle()

        composeTestRule.onNodeWithText("Add Server").assertIsDisplayed()
        composeTestRule.onNodeWithTag("add_server").performKeyInput {
            pressKey(Key.DirectionDown) // TODO fix focus
        }
        composeTestRule
            .onNodeWithTag("add_server")
            .assertIsFocused()
            .performClickEnter()

        composeTestRule.onNodeWithText("Discovered Servers").assertIsDisplayed()
        composeTestRule.onNodeWithText("Enter server address").performClickEnter()
        composeTestRule.onNodeWithText("Enter Server IP or URL").assertIsDisplayed()

        composeTestRule.onNodeWithTag("server_url_text").performTextInput("localhost")
        composeTestRule
            .onNodeWithText("Submit")
            .assertIsEnabled()
            .requestFocus()
            .performClickEnter()

        TestModule.testDispatcher.scheduler.advanceUntilIdle()

        switchServerViewModel.state.value.addServerState.let {
            if (it is LoadingState.Error) throw it.exception ?: Exception(it.message)
        }

//        coVerify(exactly = 1) { discovery.getRecommendedServers("localhost") }
        Assert.assertEquals(1, setupNavigationManager.backStack.size)
        Assert.assertTrue(setupNavigationManager.backStack.last() is SetupDestination.UserList)
    }

    /**
     * Tests entering and submitting a server URL that returns an error
     */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun test_enter_server_url_error() {
        coEvery { discovery.getRecommendedServers("localhost") } returns
            listOf(
                RecommendedServerInfo(
                    address = "localhost",
                    responseTime = 50,
                    score = RecommendedServerInfoScore.GREAT,
                    issues = emptyList(),
                    systemInfo =
                        Result.success(
                            PublicSystemInfo(
                                id = null, // Invalid
                                startupWizardCompleted = false,
                            ),
                        ),
                ),
            )
        val quickConnectApi = mockk<AuthenticationApi>()
        every { api.authenticationApi } returns quickConnectApi
        coEvery { quickConnectApi.getQuickConnectEnabled() } returns successResponse(true)

        composeTestRule.setContent {
            WholphinTheme {
                switchServerViewModel = hiltViewModel()
                SwitchServerContent(
                    modifier = Modifier.fillMaxSize(),
                    viewModel = switchServerViewModel,
                )
            }
        }

        TestModule.testDispatcher.scheduler.advanceUntilIdle()

        composeTestRule.onNodeWithText("Add Server").assertIsDisplayed()
        composeTestRule.onNodeWithTag("add_server").performKeyInput {
            pressKey(Key.DirectionDown) // TODO fix focus
        }
        composeTestRule
            .onNodeWithTag("add_server")
            .assertIsFocused()
            .performClickEnter()

        composeTestRule.onNodeWithText("Discovered Servers").assertIsDisplayed()
        composeTestRule.onNodeWithText("Enter server address").performClickEnter()
        composeTestRule.onNodeWithText("Enter Server IP or URL").assertIsDisplayed()

        composeTestRule.onNodeWithTag("server_url_text").performTextInput("localhost")
        composeTestRule
            .onNodeWithText("Submit")
            .assertIsEnabled()
            .requestFocus()
            .performClickEnter()

        TestModule.testDispatcher.scheduler.advanceUntilIdle()

        Assert.assertTrue(switchServerViewModel.state.value.addServerState is LoadingState.Error)

        composeTestRule.onNodeWithText("Server returned invalid response").assertIsDisplayed()
    }


    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun groupedCatalogueSearchOpensTitleDetailsAndReleasePicker() {
        val catalog = mockk<MediariumApi>()
        coEvery { catalog.library() } returns emptyList()
        coEvery { catalog.groupedCatalog("Open example") } returns MediariumGroupedCatalog.decode(
            """{"query":"Open example","returnedCount":3,"eligibleCount":4,"omittedCount":1,"truncated":true,
                "resolvedGroups":1,"unresolvedReleases":1,"groups":[
                {"kind":"movie","tmdbId":42,"title":"Open example film","year":2020,"match":"exactTitleYear","releaseCount":2},
                {"kind":"unknown","title":"Unidentified example","match":"unresolved","releaseCount":1}]}""",
            "Open example",
        )
        coEvery { catalog.moviePremiere(any()) } returns MediariumTitle("movie", 42, "Open example film", 2020)
        coEvery { catalog.posterForTitle(any()) } returns null
        coEvery { catalog.prepareTitle(any()) } returns MediariumAddResult(id = 7L, status = "missing")
        coEvery { catalog.releases("movie", 7L, null, null, null) } returns MediariumReleaseSearch()

        composeTestRule.setContent {
            WholphinTheme {
                HomeMediaCatalogPage(catalog, Modifier.fillMaxSize().padding(start = 80.dp))
            }
        }
        composeTestRule.onNodeWithText("Загрузки").assertIsFocused()
        composeTestRule.onNodeWithText("Проверка каталога").assertDoesNotExist()
        composeTestRule.onNodeWithText("Найти").assertIsEnabled().requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.onNodeWithText("Введите название фильма или сериала.").assertIsDisplayed()
        coVerify(exactly = 0) { catalog.groupedCatalog(any()) }

        composeTestRule.onNodeWithTag("home_catalog_query").performTextInput("Open example")
        composeTestRule.onNodeWithText("Найти").assertIsEnabled().requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Open example film").fetchSemanticsNodes().isNotEmpty()
        }
        coVerify(exactly = 1) { catalog.groupedCatalog("Open example") }
        composeTestRule.onNodeWithText("Определено произведений: 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Раздач: 2", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Записей без точного соответствия: 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Не показано из-за лимита: 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Полнота поисковой выдачи не подтверждена").assertIsDisplayed()

        // Selecting a grouped result must open the detail page for that exact TMDB identity.
        composeTestRule.onNodeWithTag("grouped_catalog_item_movie-42")
            .assertIsEnabled()
            .requestFocus()
            .assertIsFocused()
            .performClickEnter()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Выбрать раздачу").fetchSemanticsNodes().isNotEmpty()
        }
        coVerify(exactly = 1) {
            catalog.moviePremiere(MediariumTitle("movie", 42, "Open example film", 2020))
        }
        composeTestRule.onNodeWithText("Выбрать раздачу").assertIsEnabled().requestFocus().performClickEnter()

        // Details lead to the existing release picker; no download starts until a release is chosen.
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Найдено: 0").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Подходящих раздач не найдено.").assertIsDisplayed()
        coVerify(exactly = 1) {
            catalog.prepareTitle(MediariumTitle("movie", 42, "Open example film", 2020))
        }
        coVerify(exactly = 1) { catalog.releases("movie", 7L, null, null, null) }
        coVerify(exactly = 0) { catalog.grab(any(), any(), any(), any(), any()) }

        composeTestRule.onNodeWithText("Назад").assertIsEnabled().requestFocus().performClickEnter()
        composeTestRule.onNodeWithText("Выбрать раздачу").assertIsDisplayed()
        composeTestRule.onNodeWithText("Назад").assertIsEnabled().requestFocus().performClickEnter()
        composeTestRule.onNodeWithText("Определено произведений: 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Загрузки").requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.onNodeWithText("Активных загрузок нет").assertIsDisplayed()
        composeTestRule.onNodeWithText("Open example film").assertDoesNotExist()
        coVerify(exactly = 1) { catalog.groupedCatalog("Open example") }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun groupedCatalogueAlreadyAvailableMovieDoesNotOfferDownload() {
        val catalog = mockk<MediariumApi>()
        coEvery { catalog.library() } returns listOf(
            MediariumLibraryItem(8, "tv", 42, "Different series", "missing"),
            MediariumLibraryItem(7, "movie", 42, "Open example film", "available", year = 2020),
        )
        coEvery { catalog.posterForTitle(any()) } returns null
        coEvery { catalog.moviePremiere(any()) } answers { firstArg<MediariumTitle>() }
        coEvery { catalog.groupedCatalog("Open example") } returns MediariumGroupedCatalog.decode(
            """{"query":"Open example","returnedCount":1,"eligibleCount":1,"omittedCount":0,"truncated":false,
                "resolvedGroups":1,"unresolvedReleases":0,"groups":[
                {"kind":"movie","tmdbId":42,"title":"Open example film","year":2020,"match":"exactTitleYear","releaseCount":1}]}""",
            "Open example",
        )
        composeTestRule.setContent {
            WholphinTheme {
                HomeMediaCatalogPage(catalog, Modifier.fillMaxSize().padding(start = 80.dp))
            }
        }
        composeTestRule.onNodeWithTag("home_catalog_query").performTextInput("Open example")
        composeTestRule.onNodeWithText("Найти").requestFocus().performClickEnter()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Open example film", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("grouped_catalog_item_movie-42").requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Дата премьеры неизвестна").fetchSemanticsNodes().isNotEmpty()
        }
        Assert.assertTrue(composeTestRule.onAllNodesWithText("Загрузка завершена", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty())
        composeTestRule.onNodeWithText("Выбрать раздачу").assertDoesNotExist()
        coVerify(exactly = 0) { catalog.prepareTitle(any()) }
        coVerify(exactly = 0) { catalog.grab(any(), any(), any(), any(), any()) }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun groupedCatalogueSearchScreenShowsPermissionErrorInsteadOfEmptyResult() {
        val catalog = mockk<MediariumApi>()
        coEvery { catalog.library() } returns emptyList()
        coEvery { catalog.groupedCatalog("Open example") } throws MediariumHttpException(403)
        composeTestRule.setContent {
            WholphinTheme {
                HomeMediaCatalogPage(catalog, Modifier.fillMaxSize().padding(start = 80.dp))
            }
        }
        composeTestRule.onNodeWithTag("home_catalog_query").performTextInput("Open example")
        composeTestRule.onNodeWithText("Найти").assertIsEnabled().requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.waitForIdle()
        coVerify(exactly = 1) { catalog.groupedCatalog("Open example") }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Каталог пока недоступен для этого профиля.").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Каталог пока недоступен для этого профиля.").assertIsDisplayed()
        composeTestRule.onNodeWithText("В полученной выдаче записей нет").assertDoesNotExist()
        composeTestRule.onNodeWithText("Результаты каталога").assertDoesNotExist()
        coVerify(exactly = 1) { catalog.groupedCatalog("Open example") }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun groupedCatalogSummaryShowsTypedTitlesAndUnknownCoverage() {
        val snapshot = MediariumGroupedCatalog.decode(
            """{"query":"Example","returnedCount":5,"eligibleCount":5,"omittedCount":0,"truncated":false,
              "resolvedGroups":3,"unresolvedReleases":1,"groups":[
              {"kind":"movie","tmdbId":42,"title":"Example film","year":2020,"match":"exactTitleYear","releaseCount":2,
               "posterPath":"/api/img/tmdb/w342/example.jpg","overview":"A short example synopsis",
               "sourceCounts":{"NoNaMe Club":1,"RuTor":1}},
              {"kind":"movie","tmdbId":144336,"title":"Саботаж","year":2014,"match":"verifiedProductionYearAlias","releaseCount":1},
              {"kind":"tv","tmdbId":42,"title":"Example show","year":2020,"match":"exactTitleYear","releaseCount":1},
              {"kind":"unknown","title":"Unidentified example","match":"unresolved","releaseCount":1}]}""",
            "Example",
        )
        Assert.assertEquals("verifiedProductionYearAlias", snapshot.titles[1].match)
        Assert.assertEquals("tv", snapshot.titles[2].kind)
        val catalog = mockk<MediariumApi>()
        coEvery { catalog.poster(any()) } returns null
        val selectedTmdbId = mutableStateOf(0)
        composeTestRule.setContent {
            WholphinTheme {
                HomeMediaGroupedCatalogSummary(
                    snapshot,
                    catalog,
                    Modifier.fillMaxSize().padding(24.dp),
                    onSelect = { selectedTmdbId.value = it.tmdbId ?: 0 },
                )
            }
        }
        composeTestRule.onNodeWithText("Определено произведений: 3").assertIsDisplayed()
        composeTestRule.onNodeWithText("Записей без точного соответствия: 1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Полнота поисковой выдачи не подтверждена").assertIsDisplayed()
        composeTestRule.onNodeWithText("Example film", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("Фильм · 2020", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Раздач: 2", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Источники: NoNaMe Club: 1 · RuTor: 1", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("A short example synopsis", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("grouped_catalog_item_unknown-null").assertDoesNotExist()
        composeTestRule.onNodeWithTag("grouped_catalog_item_movie-42")
            .performScrollTo()
            .requestFocus()
            .assertIsFocused()
            .performClickEnter()
        composeTestRule.runOnIdle { Assert.assertEquals(42, selectedTmdbId.value) }
        composeTestRule.waitForIdle()
        coVerify(exactly = 1) { catalog.poster("https://image.tmdb.org/t/p/w342/example.jpg") }
        composeTestRule.onNodeWithText("Скачать").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun catalogueSessionSwitchRefreshesActivityAndRestoresFocus() {
        val first = mockk<MediariumApi>()
        val second = mockk<MediariumApi>()
        coEvery { first.library() } returns listOf(MediariumLibraryItem(1, "movie", 41, "First profile item", "missing"))
        coEvery { second.library() } returns listOf(MediariumLibraryItem(2, "movie", 42, "Second profile item", "missing"))
        coEvery { first.posterForTitle(any()) } returns null
        coEvery { second.posterForTitle(any()) } returns null
        val useSecond = mutableStateOf(false)
        composeTestRule.setContent {
            WholphinTheme {
                HomeMediaCatalogPage(if (useSecond.value) second else first, Modifier.fillMaxSize().padding(start = 80.dp))
            }
        }
        composeTestRule.onNodeWithText("Загрузки").assertIsDisplayed().assertIsFocused()
        composeTestRule.onAllNodesWithText("First profile item").fetchSemanticsNodes().also {
            Assert.assertTrue("First profile activity must be visible", it.isNotEmpty())
        }
        composeTestRule.runOnIdle { useSecond.value = true }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Second profile item").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Загрузки").assertIsDisplayed().assertIsFocused()
        Assert.assertTrue(composeTestRule.onAllNodesWithText("First profile item").fetchSemanticsNodes().isEmpty())
        coVerify(atLeast = 1) { second.library() }
        coVerify(exactly = 0) { second.groupedCatalog(any()) }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun catalogueDownloadCardShowsSwarmAndNoPeerReason() {
        val catalog = mockk<MediariumApi>()
        coEvery { catalog.library() } returns listOf(
            MediariumLibraryItem(1, "movie", 42, "Fixture", "downloading",
                progressPct = 0.0, seeds = 0, peers = 0, downloadReason = "Нет подключённых пиров"),
        )
        coEvery { catalog.posterForTitle(any()) } returns null
        composeTestRule.setContent {
            WholphinTheme {
                HomeMediaCatalogPage(catalog, Modifier.fillMaxSize().padding(start = 80.dp))
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Сиды: 0 · Пиры: 0").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Сиды: 0 · Пиры: 0").assertExists()
        composeTestRule.onNodeWithText("Нет подключённых пиров").assertExists()
        composeTestRule.onNodeWithText("Загружается · 0%").assertExists()
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun catalogueInitiallyFocusesDownloadsAndLoadsActivity() {
        val catalog = mockk<MediariumApi>()
        coEvery { catalog.library() } returns emptyList()
        composeTestRule.setContent {
            WholphinTheme {
                HomeMediaCatalogPage(catalog, Modifier.fillMaxSize().padding(start = 80.dp))
            }
        }
        composeTestRule.onNodeWithText("Загрузки").assertIsDisplayed().assertIsEnabled().assertIsFocused()
        composeTestRule.onNodeWithText("Активных загрузок нет").assertIsDisplayed()
        composeTestRule.onNodeWithText("Найти").assertIsDisplayed()
        composeTestRule.onNodeWithText("Проверка каталога").assertDoesNotExist()
        coVerify(exactly = 0) { catalog.groupedCatalog(any()) }
        coVerify(atLeast = 1) { catalog.library() }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun releasePickerRespectsDrawerInsetAndMeasuresLongRows() {
        val catalog = mockk<MediariumApi>()
        val movie = MediariumTitle("movie", 42, "Test movie")
        val longTitle = "Long release title " + "extra metadata and language details ".repeat(12)
        val first = MediariumRelease(
            longTitle, "rel_" + "a".repeat(32), "torrent",
            indexerName = "Test source", sizeBytes = 1073741824L,
            seeders = 12, resolution = "1080p", best = true,
        )
        val second = first.copy(title = "Second release", downloadUrl = "rel_" + "b".repeat(32), seeders = 5, best = false)
        coEvery { catalog.prepareTitle(movie) } returns MediariumAddResult(id = 7L, status = "missing")
        coEvery { catalog.releases("movie", 7L, null, null, null) } returns
            MediariumReleaseSearch(results = listOf(first, second))
        composeTestRule.setContent {
            WholphinTheme {
                MediariumReleasePicker(
                    api = catalog,
                    title = movie,
                    modifier = Modifier.fillMaxSize().padding(start = 80.dp),
                    onClose = {},
                    onQueued = { error("Unexpected download") },
                )
            }
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Найдено: 2").fetchSemanticsNodes().isNotEmpty()
        }
        val header = composeTestRule.onNodeWithText("Test movie").assertIsDisplayed()
        val left = composeTestRule.onRoot().fetchSemanticsNode().boundsInRoot.left
        Assert.assertTrue(header.fetchSemanticsNode().boundsInRoot.left >= left + with(composeTestRule.density) { 80.dp.toPx() })
        val titleNode = composeTestRule.onNodeWithText(longTitle, useUnmergedTree = true).assertIsDisplayed()
        val metaNode = composeTestRule.onNodeWithText("Сиды: 12", substring = true, useUnmergedTree = true).assertIsDisplayed()
        val noteNode = composeTestRule.onNodeWithText("Рекомендуется сервером", useUnmergedTree = true).assertIsDisplayed()
        val nextNode = composeTestRule.onNodeWithText("Second release", useUnmergedTree = true).assertIsDisplayed()
        Assert.assertTrue(titleNode.fetchSemanticsNode().boundsInRoot.bottom <= metaNode.fetchSemanticsNode().boundsInRoot.top)
        Assert.assertTrue(metaNode.fetchSemanticsNode().boundsInRoot.bottom <= noteNode.fetchSemanticsNode().boundsInRoot.top)
        Assert.assertTrue(noteNode.fetchSemanticsNode().boundsInRoot.bottom < nextNode.fetchSemanticsNode().boundsInRoot.top)
        val headerAction = composeTestRule.onNodeWithTag("release_picker_back_or_cancel")
        headerAction.assertIsDisplayed().assertTextContains("Назад")
        val originalActionBounds = headerAction.fetchSemanticsNode().boundsInRoot
        val row = composeTestRule.onNodeWithTag("release_picker_row_0")
        row.assertIsDisplayed().assertIsEnabled().requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithText("Отмена").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()
        println("Confirmation semantics:\n" + composeTestRule.onRoot(useUnmergedTree = true).printToString())
        headerAction.assertTextContains("Отмена").assertIsDisplayed().assertIsFocused()
        val cancelBounds = headerAction.fetchSemanticsNode().boundsInRoot
        Assert.assertEquals(originalActionBounds.top, cancelBounds.top, 2f)
        Assert.assertEquals(originalActionBounds.left, cancelBounds.left, 2f)
        composeTestRule.onNodeWithText("Скачать").assertIsDisplayed()
        headerAction.performClickEnter()
        composeTestRule.onNodeWithText("Найдено: 2").assertIsDisplayed()
        coVerify(exactly = 0) { catalog.grab(any(), any(), any(), any(), any()) }
    }


    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun coreCatalogueRequiresExplicitWatchConfirmation() {
        val core = mockk<HomeMediaApi>()
        val release = CoreRelease("hm_" + "a".repeat(48), "fixture", "Fixture", "Open example release", 1000000, null)
        coEvery { core.poster(any()) } returns null
        coEvery { core.search("Open example", "all") } returns CoreCatalogue(
            "answered",
            listOf(CoreCatalogueGroup(CoreIdentity("movie", 42, "Open example", 2020), listOf(release))),
            emptyList(), emptyList(), 600,
        )
        var watched: CoreRelease? = null
        var saved: CoreRelease? = null
        composeTestRule.setContent {
            WholphinTheme { CoreCataloguePage(core, { watched = it }, Modifier.fillMaxSize(), onSave = { saved = it }) }
        }
        composeTestRule.onNodeWithTag("core_catalog_query").performTextInput("Open example")
        composeTestRule.onNodeWithText("Найти").assertIsEnabled().requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("core_group_0").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("core_group_0").assertIsDisplayed()
            .assertTextContains("Open example")
            .assertTextContains("2020", substring = true)
            .assertTextContains("1 раздача")
            .requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.onNodeWithTag("core_release_0").requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.onNodeWithText("Смотреть онлайн").assertIsDisplayed()
        Assert.assertNull(watched)
        Assert.assertNull(saved)
        composeTestRule.onNodeWithText("Сохранить для последующего просмотра").assertIsEnabled().requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.runOnIdle { Assert.assertEquals(release, saved); Assert.assertNull(watched) }
        composeTestRule.onNodeWithText("Смотреть онлайн").requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.runOnIdle { Assert.assertEquals(release, watched) }
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land")
    fun coreFilePickerReturnsExactServerFileId() {
        var selected: Int? = null
        composeTestRule.setContent {
            WholphinTheme {
                CoreFilePicker(
                    listOf(CorePlaybackFile(2, "Episode 1.mkv", 1000000), CorePlaybackFile(7, "Episode 2.mkv", 2000000)),
                    { selected = it }, Modifier.fillMaxSize(),
                )
            }
        }
        composeTestRule.onNodeWithTag("core_file_7").requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.runOnIdle { Assert.assertEquals(7, selected) }
    }

    @Test
    @androidx.media3.common.util.UnstableApi
    @Config(qualifiers = "w960dp-h540dp-land")
    fun coreScreenReturnsToCatalogueWhenPlaybackUnavailable() {
        val core = mockk<HomeMediaApi>()
        val release = CoreRelease("hm_" + "a".repeat(48), "fixture", "Fixture", "Open example release", 1000000, null)
        coEvery { core.poster(any()) } returns null
        coEvery { core.search("Open example", "all") } returns CoreCatalogue(
            "answered",
            listOf(CoreCatalogueGroup(CoreIdentity("movie", 42, "Open example", 2020), listOf(release))),
            emptyList(), emptyList(), 600,
        )
        coEvery { core.openStream(release.releaseRef) } throws HomeMediaHttpException(503)
        composeTestRule.setContent {
            WholphinTheme {
                CoreMediaScreen(core, createPlayer = { error("Player must not be created") })
            }
        }
        composeTestRule.onNodeWithTag("core_catalog_query").performTextInput("Open example")
        composeTestRule.onNodeWithText("Найти").requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithTag("core_group_0").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("core_group_0").assertIsDisplayed()
            .assertTextContains("Open example")
            .assertTextContains("2020", substring = true)
            .assertTextContains("1 раздача")
            .requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.onNodeWithTag("core_release_0").requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.onNodeWithText("Смотреть онлайн").requestFocus().assertIsFocused().performClickEnter()
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            TestModule.testDispatcher.scheduler.runCurrent()
            composeTestRule.onAllNodesWithText("Потоковый сервис пока недоступен.").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("core_catalog_query").assertIsDisplayed()
        coVerify(exactly = 1) { core.openStream(release.releaseRef) }
    }
}
