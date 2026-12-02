package io.github.johnfawkes.mediaservarrsync.ui

import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.HistoryItem
import io.github.johnfawkes.mediaservarrsync.data.HistoryPage
import io.github.johnfawkes.mediaservarrsync.data.MessageResponse
import io.github.johnfawkes.mediaservarrsync.ui.history.HistorySource
import io.github.johnfawkes.mediaservarrsync.ui.history.HistoryViewModel
import io.github.johnfawkes.mediaservarrsync.ui.history.StatusFilter
import io.github.johnfawkes.mediaservarrsync.ui.login.isPrivateHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModelTest {
    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun reset() = Dispatchers.resetMain()

    private fun item(id: Long, status: String = "error", retryStatus: String? = null) =
        HistoryItem(id = id, ts = "2026-12-01T10:00:00+00:00", label = "SONARR", path = "/tv/$id/", status = status, retryStatus = retryStatus)

    private class FakeSource(var pages: Map<Pair<Int, String?>, HistoryPage>) : HistorySource {
        val calls = mutableListOf<Pair<Int, String?>>()
        var retryResult: ApiResult<MessageResponse> = ApiResult.Ok(MessageResponse("queued", "Retry queued"))
        val retried = mutableListOf<Long>()
        override suspend fun history(page: Int, status: String?, query: String?): ApiResult<HistoryPage> {
            calls += page to status
            return pages[page to status]?.let { ApiResult.Ok(it) } ?: ApiResult.Err("boom")
        }
        override suspend fun retry(id: Long): ApiResult<MessageResponse> { retried += id; return retryResult }
    }

    private fun page(n: Int, total: Int, vararg ids: Long) = HistoryPage(ids.map { item(it) }, page = n, total = total, totalPages = 2)

    @Test fun loadsFiltersAndPagesWithoutDuplicates() = runTest {
        val src = FakeSource(mapOf((1 to null) to page(1, 4, 9, 8), (2 to null) to page(2, 4, 8, 7), (1 to "error") to page(1, 1, 9)))
        val vm = HistoryViewModel(src)
        assertEquals(listOf(9L, 8L), vm.state.value.items.map { it.id })
        assertTrue(vm.state.value.canLoadMore)
        vm.loadMore()
        assertEquals(listOf(9L, 8L, 7L), vm.state.value.items.map { it.id })
        vm.setFilter(StatusFilter.FAILED)
        assertEquals(listOf(9L), vm.state.value.items.map { it.id })
        assertEquals(listOf(1 to null, 2 to null, 1 to "error"), src.calls)
    }

    @Test fun retryShowsRetryingThenTheResult() = runTest {
        val src = FakeSource(mapOf((1 to null) to page(1, 1, 5)))
        val vm = HistoryViewModel(src)
        vm.retry(vm.state.value.items.single())
        assertEquals(listOf(5L), src.retried)
        assertTrue(vm.state.value.items.single().retrying)
        assertEquals("Retry queued", vm.messages.first())
        vm.retry(vm.state.value.items.single())                  // no double-click
        assertEquals(listOf(5L), src.retried)
        // Next refresh: the server reports the retry fixed it.
        src.pages = mapOf((1 to null) to HistoryPage(listOf(item(6, "ok"), item(5, retryStatus = "ok")), 1, total = 2, totalPages = 1))
        vm.silentRefresh(); advanceUntilIdle()
        val fixed = vm.state.value.items.first { it.id == 5L }
        assertTrue(fixed.fixedByRetry)
        assertFalse(5L in vm.state.value.retryRequested)
    }

    @Test fun aFailedRetryRequestCanBeTriedAgain() = runTest {
        val src = FakeSource(mapOf((1 to null) to page(1, 1, 5)))
        src.retryResult = ApiResult.Err("Can't retry: no section mapping", 409)
        val vm = HistoryViewModel(src)
        vm.retry(vm.state.value.items.single())
        assertEquals("Can't retry: no section mapping", vm.messages.first())
        assertFalse(5L in vm.state.value.retryRequested)
        assertTrue(vm.state.value.items.single().canRetry)
    }

    @Test fun silentRefreshKeepsRowsAlreadyScrolledTo() = runTest {
        val src = FakeSource(mapOf((1 to null) to page(1, 4, 9, 8), (2 to null) to page(2, 4, 7, 6)))
        val vm = HistoryViewModel(src)
        vm.loadMore()
        src.pages = src.pages + ((1 to null) to page(1, 5, 10, 9))
        vm.silentRefresh()
        assertEquals(listOf(10L, 9L, 8L, 7L, 6L), vm.state.value.items.map { it.id })
    }

    @Test fun errorStateWhenNothingLoads() = runTest {
        val vm = HistoryViewModel(FakeSource(emptyMap()))
        assertEquals("boom", vm.state.value.error)
        assertFalse(vm.state.value.loading)
    }

    @Test fun lanAddressesAreRecognised() {
        listOf("192.168.1.10", "10.0.0.5", "172.20.1.1", "127.0.0.1", "100.101.102.103", "nas.local", "server.lan", "localhost")
            .forEach { assertTrue(it, isPrivateHost(it)) }
        listOf("8.8.8.8", "sync.example.com", "100.200.1.1").forEach { assertFalse(it, isPrivateHost(it)) }
    }
}
