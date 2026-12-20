package com.github.damontecres.wholphin.ui.discover

import com.github.damontecres.wholphin.api.homemedia.CoreIdentity
import com.github.damontecres.wholphin.api.homemedia.RecentVideo
import com.github.damontecres.wholphin.api.homemedia.latestVideos
import org.junit.Assert.assertEquals
import org.junit.Test

class CoreResumeCardsTest {
    @Test fun latestEpisodeWinsWithoutCombiningMovieAndSeries() {
        val series = CoreIdentity("tv", 4, "Example", 2024)
        val current = RecentVideo("a", "S02E03.mkv", 32000, 80000, false, series)
        val previous = current.copy(key = "b", fileName = "S02E02.mkv")
        val film = current.copy(key = "c", catalogue = series.copy(kind = "movie"))
        assertEquals(listOf(current, film), latestVideos(listOf(current, previous, film)))
        assertEquals(listOf(film), latestVideos(listOf(current.copy(completed = true), previous, film)))
        assertEquals(listOf(current, film), latestVideos(listOf(current, film)))
    }

    @Test fun noGuessedQualityOrEpisode() {
        assertEquals("4K", coreQuality("Title 2160p"))
        assertEquals("1080p", coreQuality("Title [1080P]"))
        assertEquals(null, coreQuality("Example (2024)"))
        assertEquals("21 раздача", coreReleaseCount(21))
        assertEquals("12 раздач", coreReleaseCount(12))
    }
}
