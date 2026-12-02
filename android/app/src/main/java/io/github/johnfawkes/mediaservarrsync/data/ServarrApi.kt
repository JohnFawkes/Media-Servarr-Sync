package io.github.johnfawkes.mediaservarrsync.data

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** The server's companion-app API. Paths are relative so a server behind a
 *  reverse-proxy sub-path (https://host/servarr/) works. */
interface ServarrApi {
    @GET("api/v1/info")
    suspend fun info(): ServerInfo

    @POST("api/v1/auth/login")
    suspend fun login(@Body body: LoginRequest): TokenResponse

    @POST("api/v1/auth/plex/start")
    suspend fun plexStart(): PlexStart

    @POST("api/v1/auth/plex/poll")
    suspend fun plexPoll(@Body body: PlexPollRequest): PlexPollResponse

    @POST("api/v1/auth/logout")
    suspend fun logout(): MessageResponse

    @GET("api/v1/history")
    suspend fun history(
        @Query("page") page: Int = 1,
        @Query("per_page") perPage: Int = 25,
        @Query("status") status: String? = null,
        @Query("q") query: String? = null,
        @Query("after_id") afterId: Long? = null,
    ): HistoryPage

    @POST("api/v1/history/{id}/retry")
    suspend fun retry(@Path("id") id: Long): MessageResponse

    @POST("api/v1/scan")
    suspend fun scan(@Body body: ScanRequest): MessageResponse

    @GET("api/v1/libraries")
    suspend fun libraries(): LibrariesResponse

    @POST("api/v1/libraries/{id}/scan")
    suspend fun scanLibrary(@Path("id") id: String): LibraryScanResponse

    @GET("api/v1/sessions")
    suspend fun sessions(): SessionsResponse

    @GET("api/v1/server-stats")
    suspend fun serverStats(): ServerStats

    @GET("api/v1/stats")
    suspend fun stats(): SyncStats

    @GET("api/v1/invites")
    suspend fun invites(): InvitesResponse

    @POST("api/v1/invites")
    suspend fun createInvite(@Body body: CreateInviteRequest): CreateInviteResponse

    @POST("api/v1/invites/{token}/revoke")
    suspend fun revokeInvite(@Path("token") token: String): RevokeResponse

    @POST("api/v1/invites/grants/{id}/revoke")
    suspend fun revokeGrant(@Path("id") id: Long): RevokeResponse
}
