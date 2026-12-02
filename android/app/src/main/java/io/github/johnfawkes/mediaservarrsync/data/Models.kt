package io.github.johnfawkes.mediaservarrsync.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Shapes of the server's /api/v1 JSON. Unknown fields are ignored and every
// optional field has a default, so a newer server doesn't break the app.

@Serializable
data class ServerInfo(
    val app: String = "",
    @SerialName("api_version") val apiVersion: Int = 0,
    @SerialName("plex_sign_in") val plexSignIn: Boolean = false,
)

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    @SerialName("device_name") val deviceName: String,
)

@Serializable
data class TokenResponse(
    val token: String,
    @SerialName("device_id") val deviceId: Long = 0,
)

@Serializable
data class PlexStart(
    val id: Long,
    @SerialName("auth_url") val authUrl: String,
    @SerialName("poll_secret") val pollSecret: String,
)

@Serializable
data class PlexPollRequest(
    val id: Long,
    @SerialName("poll_secret") val pollSecret: String,
    @SerialName("device_name") val deviceName: String,
)

@Serializable
data class PlexPollResponse(
    val authenticated: Boolean = false,
    val token: String? = null,
)

@Serializable
data class Episode(
    val file: String,
    val quality: String = "",
    val formats: List<String> = emptyList(),
)

@Serializable
data class HistoryItem(
    val id: Long,
    val ts: String,
    val label: String,
    val path: String,
    val status: String,
    val error: String = "",
    @SerialName("duration_s") val durationS: Double = 0.0,
    @SerialName("episode_display") val episodeDisplay: String = "",
    val episodes: List<Episode> = emptyList(),
    val quality: String = "",
    @SerialName("quality_profile") val qualityProfile: String = "",
    @SerialName("custom_formats") val customFormats: List<String> = emptyList(),
    @SerialName("retry_of") val retryOf: Long = 0,
    @SerialName("retry_status") val retryStatus: String? = null,
    val retrying: Boolean = false,
) {
    val failed: Boolean get() = status == "error"
    val isRetry: Boolean get() = retryOf > 0
    /** A failure a later retry fixed. */
    val fixedByRetry: Boolean get() = failed && retryStatus == "ok"
    /** A failed sync that can still be retried from here. */
    val canRetry: Boolean get() = failed && retryStatus == null && !retrying
}

@Serializable
data class HistoryPage(
    val items: List<HistoryItem> = emptyList(),
    val page: Int = 1,
    @SerialName("per_page") val perPage: Int = 25,
    val total: Int = 0,
    @SerialName("total_pages") val totalPages: Int = 0,
    @SerialName("retention_days") val retentionDays: Int = 7,
)

@Serializable
data class MessageResponse(
    val status: String? = null,
    val message: String? = null,
)

@Serializable
data class ScanRequest(val path: String)

@Serializable
data class Library(val id: String, val title: String, val type: String = "")

@Serializable
data class LibrariesResponse(val libraries: List<Library> = emptyList())

@Serializable
data class LibraryScanResponse(val status: String? = null, val library: String? = null)

@Serializable
data class PlaySession(
    @SerialName("session_id") val sessionId: String,
    val type: String = "",
    val title: String = "",
    val year: Int? = null,
    @SerialName("show_title") val showTitle: String? = null,
    @SerialName("season_episode") val seasonEpisode: String? = null,
    @SerialName("thumb_key") val thumbKey: String? = null,
    @SerialName("progress_pct") val progressPct: Double = 0.0,
    @SerialName("view_offset_ms") val viewOffsetMs: Long = 0,
    @SerialName("duration_ms") val durationMs: Long = 0,
    val state: String = "",
    @SerialName("stream_type") val streamType: String = "",
    @SerialName("video_resolution") val videoResolution: String? = null,
    @SerialName("bitrate_kbps") val bitrateKbps: Long? = null,
    val user: String = "",
    @SerialName("player_device") val playerDevice: String = "",
    @SerialName("player_platform") val playerPlatform: String = "",
    @SerialName("player_product") val playerProduct: String = "",
)

@Serializable
data class SessionsResponse(val sessions: List<PlaySession> = emptyList())

@Serializable
data class Resources(
    @SerialName("host_cpu_pct") val hostCpu: Double = 0.0,
    @SerialName("process_cpu_pct") val plexCpu: Double = 0.0,
    @SerialName("host_ram_pct") val hostRam: Double = 0.0,
    @SerialName("process_ram_pct") val plexRam: Double = 0.0,
)

@Serializable
data class Bandwidth(
    @SerialName("lan_bytes") val lanBytes: Long = 0,
    @SerialName("wan_bytes") val wanBytes: Long = 0,
    @SerialName("total_bytes") val totalBytes: Long = 0,
)

@Serializable
data class ServerStats(val resources: Resources? = null, val bandwidth: Bandwidth? = null)

@Serializable
data class SyncCounts(
    val total: Int = 0,
    val ok: Int = 0,
    val failed: Int = 0,
    val sonarr: Int = 0,
    val radarr: Int = 0,
    val manual: Int = 0,
    @SerialName("avg_duration_s") val avgDurationS: Double = 0.0,
)

@Serializable
data class QueueState(
    val depth: Int = 0,
    @SerialName("in_flight") val inFlight: Int = 0,
    val deferred: Int = 0,
)

@Serializable
data class WorkerState(val alive: Boolean = true)

@Serializable
data class SyncStats(
    val syncs: SyncCounts = SyncCounts(),
    val queue: QueueState = QueueState(),
    val worker: WorkerState = WorkerState(),
    @SerialName("retention_days") val retentionDays: Int = 7,
)

@Serializable
data class ErrorBody(val error: String? = null)
