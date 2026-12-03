package io.github.johnfawkes.mediaservarrsync.ui

import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.PlexStart
import io.github.johnfawkes.mediaservarrsync.data.ServerInfo
import io.github.johnfawkes.mediaservarrsync.data.SignInSource
import io.github.johnfawkes.mediaservarrsync.ui.login.LoginViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.HttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun main() = Dispatchers.setMain(dispatcher)
    @After fun reset() = Dispatchers.resetMain()

    private val noAnswer = ApiResult.Err("Can't reach the server. Check the address and your connection.", ApiResult.Err.NO_RESPONSE)
    private val pin = PlexStart(42, "https://app.plex.tv/auth#?code=abc", "secret")

    /** Answers polls from [polls] in order, repeating the last one. */
    private class FakeServer(var polls: List<ApiResult<Boolean>>) : SignInSource {
        var pollCount = 0
        override suspend fun serverInfo(base: HttpUrl) = ApiResult.Ok(ServerInfo("media-servarr-sync", 1, plexSignIn = true))
        override suspend fun signIn(base: HttpUrl, username: String, password: String, device: String) = ApiResult.Ok(Unit)
        override suspend fun plexStart(base: HttpUrl): ApiResult<PlexStart> =
            ApiResult.Ok(PlexStart(42, "https://app.plex.tv/auth#?code=abc", "secret"))
        override suspend fun plexPoll(base: HttpUrl, pin: PlexStart, device: String) = polls[minOf(pollCount++, polls.size - 1)]
    }

    /** A view model connected to a server, with Plex sign-in started and the tab opened. */
    private fun TestScope.waitingForPlex(server: FakeServer): Pair<LoginViewModel, MutableList<String>> {
        val vm = LoginViewModel(server, "http://192.168.1.10:5000", deviceName = "Pixel 7")
        val opened = mutableListOf<String>()
        backgroundScope.launch { vm.openUrl.collect { opened += it } }
        vm.connect(); runCurrent()
        vm.signInWithPlex(); runCurrent()
        assertTrue(vm.state.value.waitingForPlex)
        return vm to opened
    }

    @Test fun opensThePlexPageAndSignsInOnceThePinIsClaimed() = runTest(dispatcher) {
        val server = FakeServer(listOf(ApiResult.Ok(false), ApiResult.Ok(true)))
        val (vm, opened) = waitingForPlex(server)
        assertEquals(listOf(pin.authUrl), opened)
        advanceUntilIdle()
        assertFalse(vm.state.value.waitingForPlex)
        assertNull(vm.state.value.error)
        assertEquals(2, server.pollCount)
    }

    @Test fun noAnswerWhileInTheBackgroundKeepsWaiting() = runTest(dispatcher) {
        // Android freezes the app or cuts its network while the Plex tab is open.
        val server = FakeServer(listOf(noAnswer, noAnswer, noAnswer, ApiResult.Ok(true)))
        val (vm, _) = waitingForPlex(server)
        advanceTimeBy(6_500)
        assertTrue("still waiting after three failed polls", vm.state.value.waitingForPlex)
        assertNull(vm.state.value.error)
        advanceUntilIdle()
        assertFalse(vm.state.value.waitingForPlex)
        assertNull(vm.state.value.error)
    }

    @Test fun comingBackToTheAppChecksStraightAway() = runTest(dispatcher) {
        val server = FakeServer(listOf(ApiResult.Ok(true)))
        val (vm, _) = waitingForPlex(server)
        advanceTimeBy(500)
        assertEquals("no poll before the interval", 0, server.pollCount)
        vm.onResume(); runCurrent()
        assertEquals(1, server.pollCount)
        assertFalse(vm.state.value.waitingForPlex)
    }

    @Test fun aRefusalFromTheServerStopsWaiting() = runTest(dispatcher) {
        val server = FakeServer(listOf(ApiResult.Err("This Plex account doesn't match the server owner", 403)))
        val (vm, _) = waitingForPlex(server)
        advanceUntilIdle()
        assertFalse(vm.state.value.waitingForPlex)
        assertEquals("This Plex account doesn't match the server owner", vm.state.value.error)
        assertEquals(1, server.pollCount)
    }

    @Test fun aReplyTheAppCantReadStopsWaiting() = runTest(dispatcher) {
        val server = FakeServer(listOf(ApiResult.Err("The server sent a response this app doesn't understand. Is it up to date?")))
        val (vm, _) = waitingForPlex(server)
        advanceUntilIdle()
        assertFalse(vm.state.value.waitingForPlex)
        assertEquals(1, server.pollCount)
    }

    @Test fun givesUpAfterAboutFiveMinutesOfPolling() = runTest(dispatcher) {
        val server = FakeServer(listOf(ApiResult.Ok(false)))
        val (vm, _) = waitingForPlex(server)
        advanceUntilIdle()
        assertEquals(LoginViewModel.PLEX_POLLS, server.pollCount)
        assertEquals("Plex sign-in timed out. Try again.", vm.state.value.error)
    }

    @Test fun thePlexPageCanBeOpenedAgain() = runTest(dispatcher) {
        val (vm, opened) = waitingForPlex(FakeServer(listOf(ApiResult.Ok(false))))
        vm.reopenPlex(); runCurrent()
        assertEquals(listOf(pin.authUrl, pin.authUrl), opened)
        vm.cancelPlex()
        vm.reopenPlex(); runCurrent()
        assertEquals("nothing to reopen after cancelling", 2, opened.size)
    }

    @Test fun resumingWhenNotWaitingDoesNothing() = runTest(dispatcher) {
        val server = FakeServer(listOf(ApiResult.Ok(true)))
        val vm = LoginViewModel(server, "http://192.168.1.10:5000", deviceName = "Pixel 7")
        vm.onResume()
        vm.connect(); runCurrent()
        vm.signInWithPlex(); runCurrent()
        advanceTimeBy(500)
        assertEquals("a poke from before sign-in started is dropped", 0, server.pollCount)
        advanceUntilIdle()
        assertEquals(1, server.pollCount)
        assertTrue(vm.openUrl.first().isNotEmpty())
    }
}
