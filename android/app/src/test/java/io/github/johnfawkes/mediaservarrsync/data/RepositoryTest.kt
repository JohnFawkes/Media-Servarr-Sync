package io.github.johnfawkes.mediaservarrsync.data

import androidx.test.core.app.ApplicationProvider
import io.github.johnfawkes.mediaservarrsync.FakeCipher
import io.github.johnfawkes.mediaservarrsync.Fixtures
import io.github.johnfawkes.mediaservarrsync.TestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class)
class RepositoryTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var store: SessionStore
    private lateinit var repo: Repository

    @Before fun setUp() {
        server.start()
        store = SessionStore(ApplicationProvider.getApplicationContext(), FakeCipher())
        runBlocking { store.signOut() }
        repo = Repository(store, scope)
    }

    @After fun tearDown() { server.close(); scope.cancel() }

    private fun json(name: String) = MockResponse(code = 200, body = Fixtures.read(name))

    @Test fun signInStoresTheTokenEncryptedAndUsesIt() = runBlocking {
        val base = server.url("/")
        server.enqueue(json("info")); server.enqueue(json("login_ok")); server.enqueue(json("history"))
        assertTrue(repo.serverInfo(base) is ApiResult.Ok)
        assertEquals(ApiResult.Ok(Unit), repo.signIn(base, "admin", "s3cret", "Pixel"))
        assertEquals(Session(base.toString(), "test-token-not-real"), store.session.first())

        val page = repo.history(1, "error", null)
        assertTrue(page is ApiResult.Ok)
        server.takeRequest(); val login = server.takeRequest(); val hist = server.takeRequest()
        assertTrue(login.body!!.utf8().contains("\"device_name\":\"Pixel\""))
        assertNull(login.headers["Authorization"])
        assertEquals("Bearer test-token-not-real", hist.headers["Authorization"])
        assertEquals("/api/v1/history?page=1&per_page=25&status=error", hist.target)
    }

    @Test fun aRejectedTokenSignsTheDeviceOut() = runBlocking {
        store.signIn(server.url("/").toString(), "revoked")
        server.enqueue(MockResponse(code = 401, body = Fixtures.read("unauthorized")))
        val r = repo.history(1, null, null)
        assertEquals("Sign in required", (r as ApiResult.Err).message)
        assertNull(store.session.first())
        assertEquals(server.url("/").toString(), store.lastServerUrl.first())   // prefilled for signing back in
    }

    @Test fun wrongServerIsRejected() = runBlocking {
        server.enqueue(MockResponse(code = 200, body = """{"app": "something-else"}"""))
        val r = repo.serverInfo(server.url("/"))
        assertEquals("That address isn't a Media Servarr Sync server.", (r as ApiResult.Err).message)
    }

    @Test fun thumbUrlsStayOnTheServer() = runBlocking {
        store.signIn(server.url("/servarr/").toString(), "t")
        repo.session.first { it != null }
        val url = repo.thumbUrl("/library/metadata/1/thumb/2", 160, 240)
        assertNotNull(url)
        assertEquals(server.url("/servarr/api/v1/thumb?key=%2Flibrary%2Fmetadata%2F1%2Fthumb%2F2&w=160&h=240").toString(), url)
    }

    @Test fun signOutTellsTheServer() = runBlocking {
        store.signIn(server.url("/").toString(), "t")
        server.enqueue(MockResponse(code = 200, body = """{"status": "ok"}"""))
        repo.signOut()
        assertEquals("/api/v1/auth/logout", server.takeRequest().target)
        assertNull(store.session.first())
    }

    @Test fun inviteCallsUseTheirRoutes() = runBlocking {
        val base = server.url("/servarr/")
        server.enqueue(json("login_ok"))
        assertEquals(ApiResult.Ok(Unit), repo.signIn(base, "admin", "s3cret", "Pixel"))
        server.enqueue(json("invites"))
        server.enqueue(MockResponse(code = 201, body = Fixtures.read("invite_created")))
        server.enqueue(json("grant_revoked_warning")); server.enqueue(json("grant_revoked_warning"))

        assertEquals(5, (repo.invites() as ApiResult.Ok).value.invites.size)
        val made = repo.createInvite(CreateInviteRequest("Alex", listOf("1"), false, true, false, 0, 1, 7))
        assertEquals("Alex", (made as ApiResult.Ok).value.invite.label)
        assertTrue(repo.revokeInvite("invite-token-sam") is ApiResult.Ok)
        val g = repo.revokeGrant(4) as ApiResult.Ok
        assertTrue(g.value.warning!!.isNotBlank())

        server.takeRequest()
        val list = server.takeRequest()
        assertEquals("GET /servarr/api/v1/invites", "${list.method} ${list.target}")
        assertEquals("Bearer test-token-not-real", list.headers["Authorization"])
        val create = server.takeRequest()
        assertEquals("POST /servarr/api/v1/invites", "${create.method} ${create.target}")
        assertTrue(create.body!!.utf8().contains("\"section_ids\":[\"1\"]"))
        assertEquals("/servarr/api/v1/invites/invite-token-sam/revoke", server.takeRequest().target)
        assertEquals("/servarr/api/v1/invites/grants/4/revoke", server.takeRequest().target)
    }
}
