package io.github.johnfawkes.mediaservarrsync.data

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ApiClientTest {
    private val server = MockWebServer()
    private val other = MockWebServer()

    @Before fun start() { server.start(); other.start() }
    @After fun stop() { server.close(); other.close() }

    @Test fun normalizesAddresses() {
        assertEquals("http://192.168.1.10:5000/", ServerUrls.normalize(" 192.168.1.10:5000 ").toString())
        assertEquals("https://sync.example.com/servarr/", ServerUrls.normalize("https://sync.example.com/servarr").toString())
        assertEquals("https://x.y/", ServerUrls.normalize("https://x.y/?a=1#frag").toString())
        assertNull(ServerUrls.normalize(""))
        assertNull(ServerUrls.normalize("ftp://x.y"))
    }

    @Test fun tokenGoesOnlyToTheConfiguredServer() {
        val base = server.url("/servarr/")
        val client = ApiClient.httpClient { Session(base.toString(), "secret-token") }
        server.enqueue(MockResponse(code = 200)); other.enqueue(MockResponse(code = 200))
        client.newCall(Request(base.resolve("api/v1/history")!!)).execute().close()
        client.newCall(Request(other.url("/thumb.jpg"))).execute().close()
        assertEquals("Bearer secret-token", server.takeRequest().headers["Authorization"])
        assertNull("another host must never see the token", other.takeRequest().headers["Authorization"])
    }

    @Test fun serverErrorMessageIsShown() = runTest {
        server.enqueue(MockResponse(code = 401, body = """{"error": "Invalid username or password"}"""))
        val api = ApiClient.api(server.url("/"), ApiClient.httpClient { null })
        val r = ApiClient.call { api.login(LoginRequest("a", "b", "c")) }
        assertEquals(ApiResult.Err("Invalid username or password", 401), r)
        assertTrue((r as ApiResult.Err).signedOut)
    }

    @Test fun genericMessagesWhenTheBodyHasNone() = runTest {
        val api = ApiClient.api(server.url("/"), ApiClient.httpClient { null })
        server.enqueue(MockResponse(code = 429, body = "<html>slow down</html>"))
        assertEquals("Too many attempts. Try again in a few minutes.", (ApiClient.call { api.info() } as ApiResult.Err).message)
        server.enqueue(MockResponse(code = 404))
        assertTrue((ApiClient.call { api.info() } as ApiResult.Err).message.startsWith("Not found"))
        server.enqueue(MockResponse(code = 200, body = "not json"))
        assertTrue((ApiClient.call { api.info() } as ApiResult.Err).message.contains("doesn't understand"))
    }

    @Test fun unreachableServer() = runTest {
        val dead = "http://127.0.0.1:1/".toHttpUrl()
        val api = ApiClient.api(dead, ApiClient.httpClient { null })
        val err = ApiClient.call { api.info() } as ApiResult.Err
        assertTrue(err.message.startsWith("Can't reach the server"))
        // Plex sign-in keeps waiting through this, and only this, kind of failure.
        assertTrue(err.noResponse)
    }
}
