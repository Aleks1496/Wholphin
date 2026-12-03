package com.github.damontecres.wholphin.test

import com.github.damontecres.wholphin.util.QueryResult
import com.github.damontecres.wholphin.util.ReleasedPageBuffer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReleasedPageBufferTest {
    @Test fun compactAcrossPages() = runBlocking {
        val pages = listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9))
        val buffer = ReleasedPageBuffer(3, { n: Int -> n % 2 == 0 }, 3)
        val first = buffer.page(0) { QueryResult(pages[it - 1], 9) }
        assertEquals(listOf(2, 4, 6), first.items)
        val second = buffer.page(1) { QueryResult(pages[it - 1], 9) }
        assertEquals(listOf(8), second.items)
        assertEquals(4, second.totalCount)
        assertEquals(first.items, buffer.page(0) { error("must reuse pages") }.items)
    }
    @Test fun emptyAndBounded() = runBlocking {
        var calls = 0
        val buffer = ReleasedPageBuffer(20, { _: Int -> false })
        val result = buffer.page(0) { calls++; QueryResult(List(20) { it }, 10000) }
        assertEquals(0, result.totalCount)
        assertEquals(10, calls)
        assertTrue(result.items.isEmpty())
    }
}
