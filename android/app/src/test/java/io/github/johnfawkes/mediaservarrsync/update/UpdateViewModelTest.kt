package io.github.johnfawkes.mediaservarrsync.update

import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before fun main() = Dispatchers.setMain(dispatcher)
    @After fun reset() = Dispatchers.resetMain()

    private val update = AppUpdate("0.32.0", "https://example.test/app.apk", "app.apk", 5_000_000, "https://example.test/notes")
    private val installed = InstalledApp("0.31.1", 31001, UpdateChannel.Release)

    /** Plays back a list of statuses, one per poll, then stays on the last. */
    private class FakeDownloads(var statuses: List<DownloadStatus>, var allowed: Boolean = true, var installs: Boolean = true) : ApkDownloads {
        var started = 0
        val cancelled = mutableListOf<Long>()
        val installed = mutableListOf<File>()
        var failStart = false
        private var polls = 0

        override fun start(update: AppUpdate): Long {
            if (failStart) throw java.io.IOException("no storage")
            started++; polls = 0; return 42L
        }
        override fun status(id: Long) = statuses[minOf(polls++, statuses.size - 1)]
        override fun cancel(id: Long) { cancelled += id }
        override fun installAllowed() = allowed
        override fun install(file: File): Boolean { installed += file; return installs }
    }

    private fun TestScope.vm(downloads: ApkDownloads, result: ApiResult<UpdateCheck> = ApiResult.Ok(UpdateCheck.Available(update))) =
        UpdateViewModel(installed, { result }, downloads, pollMillis = 500).also { it.check(); runCurrent() }

    @Test fun checkingShowsProgressThenTheResult() = runTest(dispatcher) {
        val gate = CompletableDeferred<ApiResult<UpdateCheck>>()
        val vm = UpdateViewModel(installed, { gate.await() }, FakeDownloads(emptyList()))
        assertEquals("0.31.1", vm.state.value.installed)
        vm.check(); runCurrent()
        assertEquals(UpdatePhase.Checking, vm.state.value.phase)
        gate.complete(ApiResult.Ok(UpdateCheck.UpToDate("0.31.1")))
        advanceUntilIdle()
        assertEquals(UpdatePhase.UpToDate("0.31.1"), vm.state.value.phase)
    }

    @Test fun aFailedCheckShowsTheMessage() = runTest(dispatcher) {
        val vm = vm(FakeDownloads(emptyList()), ApiResult.Err("Can't reach GitHub"))
        assertEquals(UpdatePhase.CheckFailed("Can't reach GitHub"), vm.state.value.phase)
    }

    @Test fun downloadReportsProgressThenOpensTheInstaller() = runTest(dispatcher) {
        val apk = File("update.apk")
        val downloads = FakeDownloads(listOf(
            DownloadStatus.Running(0, 0),
            DownloadStatus.Running(2_500_000, 5_000_000),
            DownloadStatus.Done(apk),
        ))
        val vm = vm(downloads)
        vm.download(); runCurrent()
        assertEquals(UpdatePhase.Downloading(update, null), vm.state.value.phase)
        advanceTimeBy(501)
        assertEquals(UpdatePhase.Downloading(update, 50), vm.state.value.phase)
        advanceTimeBy(500)
        assertEquals(UpdatePhase.Downloaded(update), vm.state.value.phase)
        assertEquals(listOf(apk), downloads.installed)
        assertFalse(vm.state.value.needsInstallPermission)
    }

    @Test fun tellsTheUserAndroidWillAskForInstallPermission() = runTest(dispatcher) {
        val downloads = FakeDownloads(listOf(DownloadStatus.Done(File("a.apk"))), allowed = false)
        val vm = vm(downloads)
        vm.download(); advanceUntilIdle()
        assertTrue(vm.state.value.needsInstallPermission)
        // Tapping Install opens the installer again.
        downloads.allowed = true
        vm.install()
        assertEquals(2, downloads.installed.size)
        assertFalse(vm.state.value.needsInstallPermission)
    }

    @Test fun aSecondTapWhileDownloadingStartsNothing() = runTest(dispatcher) {
        val downloads = FakeDownloads(listOf(DownloadStatus.Running(1, 10)))
        val vm = vm(downloads)
        vm.download(); vm.download(); runCurrent()
        assertEquals(1, downloads.started)
        vm.cancel()
    }

    @Test fun cancelRemovesTheDownloadAndOffersItAgain() = runTest(dispatcher) {
        val downloads = FakeDownloads(listOf(DownloadStatus.Running(1, 10)))
        val vm = vm(downloads)
        vm.download(); runCurrent()
        vm.cancel()
        assertEquals(listOf(42L), downloads.cancelled)
        assertEquals(UpdatePhase.Available(update), vm.state.value.phase)
        advanceTimeBy(5_000)
        assertEquals("polling stopped", UpdatePhase.Available(update), vm.state.value.phase)
    }

    @Test fun cancellingFromTheNotificationOffersItAgain() = runTest(dispatcher) {
        val vm = vm(FakeDownloads(listOf(DownloadStatus.Running(1, 10), DownloadStatus.Gone)))
        vm.download(); advanceUntilIdle()
        assertEquals(UpdatePhase.Available(update), vm.state.value.phase)
    }

    @Test fun failuresKeepTheUpdateForRetryOrTheBrowser() = runTest(dispatcher) {
        val downloads = FakeDownloads(listOf(DownloadStatus.Failed("There isn't enough free storage for the update.")))
        val vm = vm(downloads)
        vm.download(); advanceUntilIdle()
        assertEquals(UpdatePhase.DownloadFailed(update, "There isn't enough free storage for the update."), vm.state.value.phase)

        downloads.statuses = listOf(DownloadStatus.Done(File("b.apk")))
        vm.download(); advanceUntilIdle()
        assertEquals(2, downloads.started)
        assertEquals(UpdatePhase.Downloaded(update), vm.state.value.phase)
    }

    @Test fun aDownloadThatCantStartSaysSo() = runTest(dispatcher) {
        val downloads = FakeDownloads(emptyList()).apply { failStart = true }
        val vm = vm(downloads)
        vm.download(); runCurrent()
        assertTrue(vm.state.value.phase is UpdatePhase.DownloadFailed)
    }

    @Test fun nothingToInstallWithFallsBackToTheBrowser() = runTest(dispatcher) {
        val vm = vm(FakeDownloads(listOf(DownloadStatus.Done(File("c.apk"))), installs = false))
        vm.download(); advanceUntilIdle()
        val p = vm.state.value.phase as UpdatePhase.DownloadFailed
        assertEquals(update, p.update)
    }

    @Test fun checkingIsIgnoredWhileDownloading() = runTest(dispatcher) {
        val vm = vm(FakeDownloads(listOf(DownloadStatus.Running(1, 10))))
        vm.download(); runCurrent()
        vm.check(); runCurrent()
        assertTrue(vm.state.value.phase is UpdatePhase.Downloading)
        vm.cancel()
    }
}
