package io.github.johnfawkes.mediaservarrsync.update

import io.github.johnfawkes.mediaservarrsync.Fixtures
import io.github.johnfawkes.mediaservarrsync.data.ApiJson
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UpdateCheckerTest {
    private val server = MockWebServer()

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    // Real GitHub output: three releases without an APK (the signing secrets
    // weren't set yet) and the android-dev pre-release, which has one.
    private val releases = ApiJson.decodeFromString<List<GitHubRelease>>(Fixtures.read("github_releases"))
    private val dev = ApiJson.decodeFromString<GitHubRelease>(Fixtures.read("github_release_dev"))
    private val apk = dev.assets.first { it.name.endsWith(".apk") }

    /** [releases] as they'd be once the release workflow attaches APKs. */
    private fun withApks(vararg tags: String) = releases.map { r ->
        if (r.tag in tags) r.copy(assets = listOf(apk.copy(name = "media-servarr-sync-${r.tag}.apk",
            downloadUrl = "https://github.com/JohnFawkes/Media-Servarr-Sync/releases/download/${r.tag}/media-servarr-sync-${r.tag}.apk"))) else r
    }

    private fun release(version: String) = InstalledApp(version, 1, UpdateChannel.Release)

    @Test fun parsesTheRealReleaseList() {
        assertEquals(listOf("v0.31.1", "v0.31.0", "v0.30.0", "android-dev"), releases.map { it.tag })
        assertTrue(releases.last().prerelease)
        assertEquals(12L, Updates.devBuild(dev))
        assertEquals("76ece79", Updates.devCommit(dev))
        assertEquals(2236382L, apk.size)
        assertEquals("https://github.com/JohnFawkes/Media-Servarr-Sync/releases/download/android-dev/media-servarr-sync-dev.apk", apk.downloadUrl)
    }

    @Test fun versionsCompareNumerically() {
        assertEquals(listOf(0, 31, 1), Updates.semver("v0.31.1"))
        assertEquals(listOf(0, 0, 0), Updates.semver("0.0.0-dev"))
        assertNull(Updates.semver("android-dev"))
        assertTrue(Updates.newer(listOf(0, 31, 10), listOf(0, 31, 9)))
        assertTrue(Updates.newer(listOf(1, 0, 0), listOf(0, 99, 99)))
        assertFalse(Updates.newer(listOf(0, 31, 1), listOf(0, 31, 1)))
    }

    @Test fun noReleaseWithAnApkMeansNothingToDownload() {
        assertEquals(UpdateCheck.NoDownload, Updates.checkRelease(release("0.30.0"), releases))
    }

    @Test fun offersTheNewestReleaseThatHasAnApk() {
        // v0.31.1 has no APK yet, so v0.31.0 is what can be installed.
        val check = Updates.checkRelease(release("0.30.0"), withApks("v0.31.0", "v0.30.0"))
        val update = (check as UpdateCheck.Available).update
        assertEquals("0.31.0", update.version)
        assertEquals("media-servarr-sync-v0.31.0.apk", update.apkName)
        assertTrue(update.apkUrl.endsWith("/v0.31.0/media-servarr-sync-v0.31.0.apk"))
        assertEquals("https://github.com/JohnFawkes/Media-Servarr-Sync/releases/tag/v0.31.0", update.pageUrl)
    }

    @Test fun theDevPreReleaseNeverCountsAsARelease() {
        // android-dev has an APK, but a release build must not pick it up.
        assertEquals(UpdateCheck.NoDownload, Updates.checkRelease(release("0.30.0"), releases))
    }

    @Test fun sameOrOlderIsUpToDate() {
        val list = withApks("v0.31.1")
        assertEquals(UpdateCheck.UpToDate("0.31.1"), Updates.checkRelease(release("0.31.1"), list))
        assertEquals(UpdateCheck.UpToDate("0.31.1"), Updates.checkRelease(release("0.32.0"), list))
    }

    @Test fun devBuildsCompareTheBuildNumber() {
        fun dev(code: Long) = InstalledApp("dev.$code+abcdef0", code, UpdateChannel.Dev)
        val newer = Updates.checkDev(dev(11), this.dev)
        assertEquals("dev build 12", (newer as UpdateCheck.Available).update.version)
        assertEquals("media-servarr-sync-dev.apk", newer.update.apkName)
        assertEquals(UpdateCheck.UpToDate("dev build 12"), Updates.checkDev(dev(12), this.dev))
        assertEquals(UpdateCheck.NoDownload, Updates.checkDev(dev(12), null))
    }

    @Test fun devBuildsFallBackToTheCommitWithoutABuildNumber() {
        val noNumber = dev.copy(body = "Rolling test build")
        assertEquals(UpdateCheck.UpToDate("dev build 76ece79"),
            Updates.checkDev(InstalledApp("dev.12+76ece79", 12, UpdateChannel.Dev), noNumber))
        assertTrue(Updates.checkDev(InstalledApp("dev.9+1234567", 9, UpdateChannel.Dev), noNumber) is UpdateCheck.Available)
    }

    @Test fun buildTypesMapToChannels() {
        assertEquals(UpdateChannel.Release, UpdateChannel.forBuildType("release"))
        assertEquals(UpdateChannel.Dev, UpdateChannel.forBuildType("dev"))
        assertNull(UpdateChannel.forBuildType("debug"))
    }

    // --- over HTTP ---------------------------------------------------------

    private fun checker(installed: InstalledApp) = UpdateChecker(installed, UpdateChecker.create(server.url("/"), OkHttpClient()))

    @Test fun releaseBuildsListTheRepositorysReleases() = runTest {
        server.enqueue(MockResponse(body = Fixtures.read("github_releases")))
        assertEquals(ApiResult.Ok(UpdateCheck.NoDownload), checker(release("0.30.0")).check())
        val request = server.takeRequest()
        assertEquals("/repos/JohnFawkes/Media-Servarr-Sync/releases?per_page=30", request.target)
        assertEquals("application/vnd.github+json", request.headers["Accept"])
        assertNull("nothing about the server goes to GitHub", request.headers["Authorization"])
    }

    @Test fun devBuildsReadTheDevPreRelease() = runTest {
        server.enqueue(MockResponse(body = Fixtures.read("github_release_dev")))
        val r = checker(InstalledApp("dev.5+aaaaaaa", 5, UpdateChannel.Dev)).check()
        assertEquals("dev build 12", ((r as ApiResult.Ok).value as UpdateCheck.Available).update.version)
        assertEquals("/repos/JohnFawkes/Media-Servarr-Sync/releases/tags/android-dev", server.takeRequest().target)
    }

    @Test fun aMissingDevPreReleaseIsNothingToDownload() = runTest {
        // The workflow deletes it just before publishing the next one.
        server.enqueue(MockResponse(code = 404, body = """{"message":"Not Found"}"""))
        assertEquals(ApiResult.Ok(UpdateCheck.NoDownload), checker(InstalledApp("dev.5+a", 5, UpdateChannel.Dev)).check())
    }

    @Test fun rateLimitingSaysSo() = runTest {
        server.enqueue(MockResponse(code = 403, body = """{"message":"API rate limit exceeded"}"""))
        val r = checker(release("0.30.0")).check() as ApiResult.Err
        assertEquals("GitHub is limiting update checks from this network. Try again in an hour.", r.message)
    }

    @Test fun debugBuildsDontCheck() = runTest {
        val r = checker(InstalledApp("0.0.0-dev-debug", 1, null)).check()
        assertTrue(r is ApiResult.Err)
        assertEquals(0, server.requestCount)
    }
}
