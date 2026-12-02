package io.github.johnfawkes.mediaservarrsync.ui

import io.github.johnfawkes.mediaservarrsync.Fixtures
import io.github.johnfawkes.mediaservarrsync.data.ApiJson
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.Resources
import io.github.johnfawkes.mediaservarrsync.data.ServerStats
import io.github.johnfawkes.mediaservarrsync.data.SyncStats
import io.github.johnfawkes.mediaservarrsync.ui.server.ServerViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ServerViewModelTest {
    @Before fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun reset() = Dispatchers.resetMain()

    private val sync = ApiJson.decodeFromString<SyncStats>(Fixtures.read("stats"))
    private fun stats(cpu: Double) = ServerStats(Resources(hostCpu = cpu, plexCpu = cpu / 2, hostRam = 50.0, plexRam = 20.0))

    @Test fun pullShowsTheIndicatorUntilFreshNumbersArrive() = runTest {
        val gate = CompletableDeferred<Unit>()
        val vm = ServerViewModel({ gate.await(); ApiResult.Ok(stats(40.0)) }, { ApiResult.Ok(sync) })

        vm.pullRefresh()
        assertTrue(vm.state.value.refreshing)
        assertNull(vm.state.value.stats)

        gate.complete(Unit)
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.refreshing)
        assertEquals(40.0, s.stats?.resources?.hostCpu)
        assertEquals(listOf(40f), s.cpuHost)
        assertEquals(sync, s.sync)
    }

    @Test fun aSecondPullWhileOneIsRunningDoesNothing() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val vm = ServerViewModel({ calls++; gate.await(); ApiResult.Ok(stats(10.0)) }, { ApiResult.Ok(sync) })

        vm.pullRefresh(); vm.pullRefresh()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, calls)
        assertEquals(listOf(10f), vm.state.value.cpuHost)
    }

    @Test fun aPullDuringAPollWaitsForItInsteadOfOverlapping() = runTest {
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        var calls = 0; var active = 0; var maxActive = 0
        val vm = ServerViewModel({
            val n = calls++
            active++; maxActive = maxOf(maxActive, active)
            gates[n].await()
            active--
            ApiResult.Ok(stats(10.0 * (n + 1)))
        }, { ApiResult.Ok(sync) })

        val poll = launch { vm.refresh() }
        runCurrent()
        vm.pullRefresh()
        assertEquals("the pull waits for the poll", 1, calls)
        assertTrue(vm.state.value.refreshing)

        gates[0].complete(Unit); runCurrent()
        assertEquals(2, calls)
        assertTrue("still refreshing until the pull's own fetch lands", vm.state.value.refreshing)

        gates[1].complete(Unit); advanceUntilIdle(); poll.join()
        assertEquals(1, maxActive)
        assertFalse(vm.state.value.refreshing)
        assertEquals("one sample per reading", listOf(10f, 20f), vm.state.value.cpuHost)
    }

    @Test fun aFailedPullKeepsTheLastNumbersAndShowsTheError() = runTest {
        var result: ApiResult<ServerStats> = ApiResult.Ok(stats(30.0))
        val vm = ServerViewModel({ result }, { ApiResult.Ok(sync) })
        vm.refresh()

        result = ApiResult.Err("Plex not connected")
        vm.pullRefresh()
        advanceUntilIdle()
        val s = vm.state.value
        assertFalse(s.refreshing)
        assertEquals("Plex not connected", s.error)
        assertEquals(30.0, s.stats?.resources?.hostCpu)
        assertEquals(listOf(30f), s.cpuHost)
    }
}
