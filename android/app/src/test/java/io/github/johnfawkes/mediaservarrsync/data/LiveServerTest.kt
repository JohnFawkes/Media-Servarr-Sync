package io.github.johnfawkes.mediaservarrsync.data

import androidx.test.core.app.ApplicationProvider
import io.github.johnfawkes.mediaservarrsync.FakeCipher
import io.github.johnfawkes.mediaservarrsync.TestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End to end against a running Media Servarr Sync server. Skipped unless
 * SERVARR_LIVE_URL, SERVARR_LIVE_USER and SERVARR_LIVE_PASS are set, and
 * SERVARR_LIVE_SCAN_PATH names a path the server maps to a library.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class)
class LiveServerTest {
    private val env = System.getenv()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var store: SessionStore
    private lateinit var repo: Repository
    private lateinit var base: HttpUrl

    @Before fun setUp() {
        assumeTrue("set SERVARR_LIVE_URL to run", !env["SERVARR_LIVE_URL"].isNullOrBlank())
        base = ServerUrls.normalize(env["SERVARR_LIVE_URL"]!!)!!
        store = SessionStore(ApplicationProvider.getApplicationContext(), FakeCipher())
        runBlocking { store.signOut() }
        repo = Repository(store, scope)
    }

    @After fun tearDown() { scope.cancel() }

    private suspend fun <T> ok(r: ApiResult<T>): T {
        assertTrue("expected success, got $r", r is ApiResult.Ok)
        return (r as ApiResult.Ok).value
    }

    private suspend fun waitFor(what: String, check: suspend () -> Boolean) {
        repeat(150) { if (check()) return; delay(200) }
        throw AssertionError("timed out waiting for $what")
    }

    @Test fun fullFlow() = runBlocking {
        val info = ok(repo.serverInfo(base))
        assertEquals(1, info.apiVersion)

        val bad = repo.signIn(base, env["SERVARR_LIVE_USER"]!!, "definitely-wrong", "Live test")
        assertEquals("Invalid username or password", (bad as ApiResult.Err).message)
        assertNull(store.session.first())

        ok(repo.signIn(base, env["SERVARR_LIVE_USER"]!!, env["SERVARR_LIVE_PASS"]!!, "Live test device"))
        repo.session.first { it != null }

        val path = env["SERVARR_LIVE_SCAN_PATH"]!!
        assertEquals("queued", ok(repo.scanPath(path)).status)
        lateinit var failed: HistoryItem
        waitFor("the scan to fail (Plex is down)") {
            val items = ok(repo.history(1, "error", null)).items
            items.firstOrNull { it.label == "MANUAL" && it.canRetry }?.also { failed = it } != null
        }
        assertTrue(failed.error.isNotBlank())
        assertTrue(ok(repo.failuresAfter(0)).items.any { it.id == failed.id })

        assertEquals("Retry queued", ok(repo.retry(failed.id)).message)
        waitFor("the retry to be recorded") {
            ok(repo.history(1, null, null)).items.first { it.id == failed.id }.retryStatus != null
        }
        val retried = ok(repo.history(1, null, null)).items
        assertTrue(retried.any { it.retryOf == failed.id })
        val again = repo.retry(failed.id) as ApiResult.Err
        assertEquals(409, again.code)

        val unmapped = repo.scanPath("/nowhere/at/all") as ApiResult.Err
        assertTrue(unmapped.message, unmapped.message.contains("no section mapping"))

        val stats = ok(repo.syncStats())
        assertTrue(stats.syncs.total >= 2)
        val sessions = repo.sessions()
        assertTrue("Plex is down on the test server: $sessions", sessions is ApiResult.Err && sessions.code == 503)

        val made = ok(repo.createInvite(CreateInviteRequest("Live test", emptyList(), false, true, false, 0, 1, 7))).invite
        assertTrue(made.url, made.url.endsWith("/invite/${made.token}"))
        assertTrue(ok(repo.invites()).invites.any { it.id == made.id && it.isActive })
        ok(repo.revokeInvite(made.token))
        assertEquals("revoked", ok(repo.invites()).invites.first { it.id == made.id }.state)
        assertEquals(404, (repo.revokeInvite("no-such-token") as ApiResult.Err).code)

        repo.signOut()
        assertNull(store.session.first())
        assertEquals("Not signed in", (repo.history(1, null, null) as ApiResult.Err).message)
    }
}
