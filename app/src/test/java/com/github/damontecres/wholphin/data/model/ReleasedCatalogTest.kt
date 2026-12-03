package com.github.damontecres.wholphin.data.model

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ReleasedCatalogTest {
    private val today = LocalDate.of(2026, 12, 3)
    private fun item(title: String = "Movie", date: LocalDate? = today, type: SeerrItemType = SeerrItemType.MOVIE,
                     availability: SeerrAvailability = SeerrAvailability.UNKNOWN) =
        DiscoverItem(1, type, title, null, null, availability, date, null, null, null, null)

    @Test fun releaseBoundary() {
        assertTrue(item().isReleasedCatalogItem(today))
        assertTrue(item(date = today.minusDays(1)).isReleasedCatalogItem(today))
        assertFalse(item(date = today.plusDays(1)).isReleasedCatalogItem(today))
        assertFalse(item(date = null).isReleasedCatalogItem(today))
        assertFalse(item(date = today.plusDays(1), type = SeerrItemType.TV).isReleasedCatalogItem(today))
    }

    @Test fun availableAndPeople() {
        assertTrue(item(date = null, availability = SeerrAvailability.AVAILABLE).isReleasedCatalogItem(today))
        assertTrue(item(date = null, availability = SeerrAvailability.PARTIALLY_AVAILABLE).isReleasedCatalogItem(today))
        assertTrue(item(date = null, type = SeerrItemType.PERSON).isReleasedCatalogItem(today))
        assertFalse(item(type = SeerrItemType.UNKNOWN).isReleasedCatalogItem(today))
    }

    @Test fun promotionalTitles() {
        for (title in listOf("Movie: Official Trailer", "Фильм (тизер)", "Фильм — трейлер 2", "Teaser: Movie", "Movie - featurette")) {
            assertFalse(title, item(title = title).isReleasedCatalogItem(today))
        }
        assertTrue(item(title = "Trailer Park Boys").isReleasedCatalogItem(today))
        assertTrue(item(title = "Short Film").isReleasedCatalogItem(today))
    }
}
