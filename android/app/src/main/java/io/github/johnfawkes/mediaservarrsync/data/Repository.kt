package io.github.johnfawkes.mediaservarrsync.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** What the sign-in screen needs; [Repository] in the app, a fake in tests. */
interface SignInSource {
    suspend fun serverInfo(base: HttpUrl): ApiResult<ServerInfo>
    suspend fun signIn(base: HttpUrl, username: String, password: String, device: String): ApiResult<Unit>
    suspend fun plexStart(base: HttpUrl): ApiResult<PlexStart>

    /** Ok(true) once signed in, Ok(false) while the PIN isn't claimed yet. */
    suspend fun plexPoll(base: HttpUrl, pin: PlexStart, device: String): ApiResult<Boolean>
}

/**
 * Everything the screens and background work need from the server. Holds the
 * one OkHttpClient (shared with image loading) and rebuilds the Retrofit
 * service when the server address changes.
 */
class Repository(
    private val sessions: SessionStore,
    scope: CoroutineScope,
    clientFactory: (() -> Session?) -> OkHttpClient = ApiClient::httpClient,
) : SignInSource {
    val session: StateFlow<Session?> = sessions.session.stateIn(scope, SharingStarted.Eagerly, null)

    val httpClient: OkHttpClient = clientFactory { session.value }

    private var cached: Pair<HttpUrl, ServarrApi>? = null

    private fun apiFor(base: HttpUrl): ServarrApi =
        cached?.takeIf { it.first == base }?.second
            ?: ApiClient.api(base, httpClient).also { cached = base to it }

    private suspend fun signedInApi(): ServarrApi? =
        (session.value ?: sessions.current())?.serverUrl?.toHttpUrlOrNull()?.let(::apiFor)

    private suspend fun <T> authed(block: suspend ServarrApi.() -> T): ApiResult<T> {
        val api = signedInApi() ?: return ApiResult.Err("Not signed in", 401)
        val result = ApiClient.call { api.block() }
        if (result is ApiResult.Err && result.signedOut) sessions.signOut()
        return result
    }

    // --- sign-in (no token yet) -------------------------------------------

    override suspend fun serverInfo(base: HttpUrl): ApiResult<ServerInfo> = ApiClient.call {
        val info = apiFor(base).info()
        require(info.app == "media-servarr-sync") { "That address isn't a Media Servarr Sync server." }
        info
    }

    override suspend fun signIn(base: HttpUrl, username: String, password: String, device: String): ApiResult<Unit> {
        val r = ApiClient.call { apiFor(base).login(LoginRequest(username, password, device)) }
        if (r is ApiResult.Ok) sessions.signIn(base.toString(), r.value.token)
        return when (r) { is ApiResult.Ok -> ApiResult.Ok(Unit); is ApiResult.Err -> r }
    }

    override suspend fun plexStart(base: HttpUrl): ApiResult<PlexStart> = ApiClient.call { apiFor(base).plexStart() }

    /** Ok(true) once signed in, Ok(false) while the PIN isn't claimed yet. */
    override suspend fun plexPoll(base: HttpUrl, pin: PlexStart, device: String): ApiResult<Boolean> {
        val r = ApiClient.call { apiFor(base).plexPoll(PlexPollRequest(pin.id, pin.pollSecret, device)) }
        if (r !is ApiResult.Ok) return r as ApiResult.Err
        val token = r.value.token
        if (!r.value.authenticated || token.isNullOrEmpty()) return ApiResult.Ok(false)
        sessions.signIn(base.toString(), token)
        return ApiResult.Ok(true)
    }

    suspend fun signOut() {
        signedInApi()?.let { api -> ApiClient.call { api.logout() } }   // best effort
        sessions.signOut()
    }

    // --- data ---------------------------------------------------------------

    suspend fun history(page: Int, status: String?, query: String?, perPage: Int = 25) =
        authed { history(page = page, perPage = perPage, status = status, query = query?.ifBlank { null }) }

    suspend fun failuresAfter(afterId: Long) =
        authed { history(page = 1, perPage = 50, status = "error", afterId = afterId) }

    suspend fun latestId() = authed { history(page = 1, perPage = 1) }

    suspend fun retry(id: Long) = authed { retry(id) }
    suspend fun scanPath(path: String) = authed { scan(ScanRequest(path)) }
    suspend fun libraries() = authed { libraries() }
    suspend fun scanLibrary(id: String) = authed { scanLibrary(id) }
    suspend fun sessions() = authed { sessions() }
    suspend fun serverStats() = authed { serverStats() }
    suspend fun syncStats() = authed { stats() }
    suspend fun invites() = authed { invites() }
    suspend fun createInvite(request: CreateInviteRequest) = authed { createInvite(request) }
    suspend fun revokeInvite(token: String) = authed { revokeInvite(token) }
    suspend fun revokeGrant(id: Long) = authed { revokeGrant(id) }

    /** Artwork URL for Coil; the auth interceptor adds the token. */
    fun thumbUrl(key: String, width: Int, height: Int): String? {
        val base = session.value?.serverUrl?.toHttpUrlOrNull() ?: return null
        return base.newBuilder().addPathSegments("api/v1/thumb")
            .addQueryParameter("key", key)
            .addQueryParameter("w", width.toString())
            .addQueryParameter("h", height.toString())
            .build().toString()
    }
}
