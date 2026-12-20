package com.github.damontecres.wholphin.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryPosterTest {
    @Test fun cleanLegacyFileNames() {
        assertEquals("Апгрейд", historyLabel("Апгрейд. 2018. 1080p. HEVC. 10bit. (1).mkv"))
        assertEquals("Example Show", historyLabel("Example.Show.S02E03.1080p.mkv"))
        assertEquals("1917", historyLabel("1917.2019.1080p.mkv"))
    }
}
