import Foundation

// Shapes of the server's /api/v1 JSON, matching the Android app's models.
// Unknown fields are ignored and every optional field has a default, so a
// newer server doesn't break the app. A field of the wrong type falls back to
// its default too, rather than failing the whole response.

extension KeyedDecodingContainer {
    func value<T: Decodable>(_ key: Key, _ fallback: T) -> T {
        (try? decodeIfPresent(T.self, forKey: key)) ?? fallback
    }

    func optional<T: Decodable>(_ key: Key) -> T? {
        (try? decodeIfPresent(T.self, forKey: key)) ?? nil
    }
}

public struct ServerInfo: Decodable, Equatable, Sendable {
    public var app: String
    public var apiVersion: Int
    public var plexSignIn: Bool
    /// The server has an APNs key, so failure alerts can be pushed to this phone.
    public var push: Bool

    enum CodingKeys: String, CodingKey { case app, apiVersion = "api_version", plexSignIn = "plex_sign_in", push }

    public init(app: String = "media-servarr-sync", apiVersion: Int = 1, plexSignIn: Bool = false, push: Bool = false) {
        self.app = app; self.apiVersion = apiVersion; self.plexSignIn = plexSignIn; self.push = push
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        app = c.value(.app, ""); apiVersion = c.value(.apiVersion, 0)
        plexSignIn = c.value(.plexSignIn, false); push = c.value(.push, false)
    }
}

struct LoginRequest: Encodable {
    let username: String
    let password: String
    let deviceName: String
    enum CodingKeys: String, CodingKey { case username, password, deviceName = "device_name" }
}

struct TokenResponse: Decodable {
    let token: String
}

public struct PlexStart: Decodable, Equatable, Sendable {
    public let id: Int
    public let authURL: String
    public let pollSecret: String
    enum CodingKeys: String, CodingKey { case id, authURL = "auth_url", pollSecret = "poll_secret" }

    public init(id: Int, authURL: String, pollSecret: String) {
        self.id = id; self.authURL = authURL; self.pollSecret = pollSecret
    }
}

struct PlexPollRequest: Encodable {
    let id: Int
    let pollSecret: String
    let deviceName: String
    enum CodingKeys: String, CodingKey { case id, pollSecret = "poll_secret", deviceName = "device_name" }
}

struct PlexPollResponse: Decodable {
    let authenticated: Bool
    let token: String?
    enum CodingKeys: String, CodingKey { case authenticated, token }
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        authenticated = c.value(.authenticated, false); token = c.optional(.token)
    }
}

public struct Episode: Decodable, Equatable, Sendable, Hashable {
    public var file: String
    public var quality: String
    public var formats: [String]
    enum CodingKeys: String, CodingKey { case file, quality, formats }

    public init(file: String, quality: String = "", formats: [String] = []) {
        self.file = file; self.quality = quality; self.formats = formats
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        file = c.value(.file, ""); quality = c.value(.quality, ""); formats = c.value(.formats, [])
    }
}

public struct HistoryItem: Decodable, Equatable, Sendable, Identifiable {
    public var id: Int
    public var ts: String
    public var label: String
    public var path: String
    public var status: String
    public var error: String
    public var durationS: Double
    public var episodeDisplay: String
    public var episodes: [Episode]
    public var quality: String
    public var qualityProfile: String
    public var customFormats: [String]
    public var retryOf: Int
    public var retryStatus: String?
    public var retrying: Bool
    /// Queued by the server's auto retry rather than a Retry tap.
    public var autoRetry: Bool
    /// When the server will retry this failure automatically, or nil.
    public var autoRetryAt: String?

    enum CodingKeys: String, CodingKey {
        case id, ts, label, path, status, error, episodes, quality, retrying
        case durationS = "duration_s", episodeDisplay = "episode_display", qualityProfile = "quality_profile"
        case customFormats = "custom_formats", retryOf = "retry_of", retryStatus = "retry_status"
        case autoRetry = "auto_retry", autoRetryAt = "auto_retry_at"
    }

    public init(id: Int, ts: String = "", label: String = "SONARR", path: String = "", status: String = "ok",
                error: String = "", durationS: Double = 0, episodeDisplay: String = "", episodes: [Episode] = [],
                quality: String = "", qualityProfile: String = "", customFormats: [String] = [], retryOf: Int = 0,
                retryStatus: String? = nil, retrying: Bool = false, autoRetry: Bool = false, autoRetryAt: String? = nil) {
        self.id = id; self.ts = ts; self.label = label; self.path = path; self.status = status; self.error = error
        self.durationS = durationS; self.episodeDisplay = episodeDisplay; self.episodes = episodes
        self.quality = quality; self.qualityProfile = qualityProfile; self.customFormats = customFormats
        self.retryOf = retryOf; self.retryStatus = retryStatus; self.retrying = retrying
        self.autoRetry = autoRetry; self.autoRetryAt = autoRetryAt
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(Int.self, forKey: .id)
        ts = c.value(.ts, ""); label = c.value(.label, ""); path = c.value(.path, ""); status = c.value(.status, "")
        error = c.value(.error, ""); durationS = c.value(.durationS, 0); episodeDisplay = c.value(.episodeDisplay, "")
        episodes = c.value(.episodes, []); quality = c.value(.quality, ""); qualityProfile = c.value(.qualityProfile, "")
        customFormats = c.value(.customFormats, []); retryOf = c.value(.retryOf, 0); retryStatus = c.optional(.retryStatus)
        retrying = c.value(.retrying, false); autoRetry = c.value(.autoRetry, false); autoRetryAt = c.optional(.autoRetryAt)
    }

    public var failed: Bool { status == "error" }
    public var isRetry: Bool { retryOf > 0 }
    /// A failure a later retry fixed.
    public var fixedByRetry: Bool { failed && retryStatus == "ok" }
    /// A failed sync that can still be retried from here.
    public var canRetry: Bool { failed && retryStatus == nil && !retrying }
    /// The last folder of the path: "Dune (2021)".
    public var folderName: String {
        let parts = path.split(separator: "/")
        return parts.last.map(String.init) ?? path
    }
}

public struct HistoryPage: Decodable, Equatable, Sendable {
    public var items: [HistoryItem]
    public var page: Int
    public var perPage: Int
    public var total: Int
    public var totalPages: Int
    public var retentionDays: Int
    enum CodingKeys: String, CodingKey {
        case items, page, total, perPage = "per_page", totalPages = "total_pages", retentionDays = "retention_days"
    }

    public init(items: [HistoryItem] = [], page: Int = 1, perPage: Int = 25, total: Int = 0, totalPages: Int = 0, retentionDays: Int = 7) {
        self.items = items; self.page = page; self.perPage = perPage; self.total = total
        self.totalPages = totalPages; self.retentionDays = retentionDays
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        items = c.value(.items, []); page = c.value(.page, 1); perPage = c.value(.perPage, 25)
        total = c.value(.total, 0); totalPages = c.value(.totalPages, 0); retentionDays = c.value(.retentionDays, 7)
    }
}

public struct MessageResponse: Decodable, Equatable, Sendable {
    public var status: String?
    public var message: String?
    enum CodingKeys: String, CodingKey { case status, message }
    public init(status: String? = nil, message: String? = nil) { self.status = status; self.message = message }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        status = c.optional(.status); message = c.optional(.message)
    }
}

struct ScanRequest: Encodable { let path: String }

public struct Library: Decodable, Equatable, Sendable, Identifiable, Hashable {
    public var id: String
    public var title: String
    public var type: String
    enum CodingKeys: String, CodingKey { case id, title, type }
    public init(id: String, title: String, type: String = "") { self.id = id; self.title = title; self.type = type }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        // The server sends section ids as strings; accept numbers too.
        if let s = try? c.decode(String.self, forKey: .id) { id = s } else { id = String(c.value(.id, 0)) }
        title = c.value(.title, ""); type = c.value(.type, "")
    }
}

struct LibrariesResponse: Decodable {
    let libraries: [Library]
    enum CodingKeys: String, CodingKey { case libraries }
    init(from decoder: Decoder) throws {
        libraries = try decoder.container(keyedBy: CodingKeys.self).value(.libraries, [])
    }
}

public struct LibraryScanResponse: Decodable, Equatable, Sendable {
    public var status: String?
    public var library: String?
    enum CodingKeys: String, CodingKey { case status, library }
    public init(status: String? = nil, library: String? = nil) { self.status = status; self.library = library }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        status = c.optional(.status); library = c.optional(.library)
    }
}

public struct PlaySession: Decodable, Equatable, Sendable, Identifiable {
    public var sessionID: String
    public var type: String
    public var title: String
    public var year: Int?
    public var showTitle: String?
    public var seasonEpisode: String?
    public var thumbKey: String?
    public var progressPct: Double
    public var viewOffsetMs: Int
    public var durationMs: Int
    public var state: String
    public var streamType: String
    public var videoResolution: String?
    public var bitrateKbps: Int?
    public var user: String
    public var playerDevice: String
    public var playerPlatform: String
    public var playerProduct: String
    public var id: String { sessionID }

    enum CodingKeys: String, CodingKey {
        case type, title, year, state, user
        case sessionID = "session_id", showTitle = "show_title", seasonEpisode = "season_episode"
        case thumbKey = "thumb_key", progressPct = "progress_pct", viewOffsetMs = "view_offset_ms"
        case durationMs = "duration_ms", streamType = "stream_type", videoResolution = "video_resolution"
        case bitrateKbps = "bitrate_kbps", playerDevice = "player_device", playerPlatform = "player_platform"
        case playerProduct = "player_product"
    }

    public init(sessionID: String, type: String = "movie", title: String = "", year: Int? = nil, showTitle: String? = nil,
                seasonEpisode: String? = nil, thumbKey: String? = nil, progressPct: Double = 0, viewOffsetMs: Int = 0,
                durationMs: Int = 0, state: String = "playing", streamType: String = "direct play",
                videoResolution: String? = nil, bitrateKbps: Int? = nil, user: String = "", playerDevice: String = "",
                playerPlatform: String = "", playerProduct: String = "") {
        self.sessionID = sessionID; self.type = type; self.title = title; self.year = year; self.showTitle = showTitle
        self.seasonEpisode = seasonEpisode; self.thumbKey = thumbKey; self.progressPct = progressPct
        self.viewOffsetMs = viewOffsetMs; self.durationMs = durationMs; self.state = state; self.streamType = streamType
        self.videoResolution = videoResolution; self.bitrateKbps = bitrateKbps; self.user = user
        self.playerDevice = playerDevice; self.playerPlatform = playerPlatform; self.playerProduct = playerProduct
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        sessionID = c.value(.sessionID, ""); type = c.value(.type, ""); title = c.value(.title, "")
        year = c.optional(.year); showTitle = c.optional(.showTitle); seasonEpisode = c.optional(.seasonEpisode)
        thumbKey = c.optional(.thumbKey); progressPct = c.value(.progressPct, 0); viewOffsetMs = c.value(.viewOffsetMs, 0)
        durationMs = c.value(.durationMs, 0); state = c.value(.state, ""); streamType = c.value(.streamType, "")
        videoResolution = c.optional(.videoResolution); bitrateKbps = c.optional(.bitrateKbps); user = c.value(.user, "")
        playerDevice = c.value(.playerDevice, ""); playerPlatform = c.value(.playerPlatform, "")
        playerProduct = c.value(.playerProduct, "")
    }
}

struct SessionsResponse: Decodable {
    let sessions: [PlaySession]
    enum CodingKeys: String, CodingKey { case sessions }
    init(from decoder: Decoder) throws {
        sessions = try decoder.container(keyedBy: CodingKeys.self).value(.sessions, [])
    }
}

public struct Resources: Decodable, Equatable, Sendable {
    public var hostCPU: Double
    public var plexCPU: Double
    public var hostRAM: Double
    public var plexRAM: Double
    enum CodingKeys: String, CodingKey {
        case hostCPU = "host_cpu_pct", plexCPU = "process_cpu_pct", hostRAM = "host_ram_pct", plexRAM = "process_ram_pct"
    }
    public init(hostCPU: Double = 0, plexCPU: Double = 0, hostRAM: Double = 0, plexRAM: Double = 0) {
        self.hostCPU = hostCPU; self.plexCPU = plexCPU; self.hostRAM = hostRAM; self.plexRAM = plexRAM
    }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        hostCPU = c.value(.hostCPU, 0); plexCPU = c.value(.plexCPU, 0); hostRAM = c.value(.hostRAM, 0); plexRAM = c.value(.plexRAM, 0)
    }
}

public struct Bandwidth: Decodable, Equatable, Sendable {
    public var lanBytes: Int
    public var wanBytes: Int
    public var totalBytes: Int
    enum CodingKeys: String, CodingKey { case lanBytes = "lan_bytes", wanBytes = "wan_bytes", totalBytes = "total_bytes" }
    public init(lanBytes: Int = 0, wanBytes: Int = 0, totalBytes: Int = 0) {
        self.lanBytes = lanBytes; self.wanBytes = wanBytes; self.totalBytes = totalBytes
    }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        lanBytes = c.value(.lanBytes, 0); wanBytes = c.value(.wanBytes, 0); totalBytes = c.value(.totalBytes, 0)
    }
}

public struct ServerStats: Decodable, Equatable, Sendable {
    public var resources: Resources?
    public var bandwidth: Bandwidth?
    enum CodingKeys: String, CodingKey { case resources, bandwidth }
    public init(resources: Resources? = nil, bandwidth: Bandwidth? = nil) { self.resources = resources; self.bandwidth = bandwidth }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        resources = c.optional(.resources); bandwidth = c.optional(.bandwidth)
    }
}

public struct SyncCounts: Decodable, Equatable, Sendable {
    public var total = 0, ok = 0, failed = 0, sonarr = 0, radarr = 0, manual = 0
    public var avgDurationS: Double = 0
    enum CodingKeys: String, CodingKey { case total, ok, failed, sonarr, radarr, manual, avgDurationS = "avg_duration_s" }
    public init() {}
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        total = c.value(.total, 0); ok = c.value(.ok, 0); failed = c.value(.failed, 0); sonarr = c.value(.sonarr, 0)
        radarr = c.value(.radarr, 0); manual = c.value(.manual, 0); avgDurationS = c.value(.avgDurationS, 0)
    }
}

public struct QueueState: Decodable, Equatable, Sendable {
    public var depth = 0, inFlight = 0, deferred = 0
    enum CodingKeys: String, CodingKey { case depth, deferred, inFlight = "in_flight" }
    public init() {}
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        depth = c.value(.depth, 0); inFlight = c.value(.inFlight, 0); deferred = c.value(.deferred, 0)
    }
}

public struct SyncStats: Decodable, Equatable, Sendable {
    public var syncs = SyncCounts()
    public var queue = QueueState()
    public var workerAlive = true
    public var retentionDays = 7
    enum CodingKeys: String, CodingKey { case syncs, queue, worker, retentionDays = "retention_days" }
    enum WorkerKeys: String, CodingKey { case alive }
    public init() {}
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        syncs = c.value(.syncs, SyncCounts()); queue = c.value(.queue, QueueState())
        workerAlive = (try? c.nestedContainer(keyedBy: WorkerKeys.self, forKey: .worker).value(.alive, true)) ?? true
        retentionDays = c.value(.retentionDays, 7)
    }
}

struct ErrorBody: Decodable { let error: String? }

// MARK: - Invites

public struct InviteGrant: Decodable, Equatable, Sendable, Identifiable {
    public var id: Int
    public var plexUsername: String
    public var acceptedAt: String?
    public var accessExpiresAt: String?
    public var revoked: Bool
    enum CodingKeys: String, CodingKey {
        case id, revoked, plexUsername = "plex_username", acceptedAt = "accepted_at", accessExpiresAt = "access_expires_at"
    }
    public init(id: Int, plexUsername: String, acceptedAt: String? = nil, accessExpiresAt: String? = nil, revoked: Bool = false) {
        self.id = id; self.plexUsername = plexUsername; self.acceptedAt = acceptedAt
        self.accessExpiresAt = accessExpiresAt; self.revoked = revoked
    }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(Int.self, forKey: .id); plexUsername = c.value(.plexUsername, "")
        acceptedAt = c.optional(.acceptedAt); accessExpiresAt = c.optional(.accessExpiresAt); revoked = c.value(.revoked, false)
    }
}

public struct Invite: Decodable, Equatable, Sendable, Identifiable {
    public var id: Int
    public var token: String
    public var url: String
    public var label: String
    public var sectionIDs: [String]
    public var sectionNames: [String]
    public var allowSync: Bool
    public var allowChannels: Bool
    public var homeUser: Bool
    public var durationDays: Int
    public var maxUses: Int
    public var uses: Int
    public var createdAt: String?
    public var linkExpiresAt: String?
    /// active, revoked, expired (the link) or full (no uses left).
    public var state: String
    public var grants: [InviteGrant]

    enum CodingKeys: String, CodingKey {
        case id, token, url, label, uses, state, grants
        case sectionIDs = "section_ids", sectionNames = "section_names", allowSync = "allow_sync"
        case allowChannels = "allow_channels", homeUser = "home_user", durationDays = "duration_days"
        case maxUses = "max_uses", createdAt = "created_at", linkExpiresAt = "link_expires_at"
    }

    public init(id: Int, token: String, url: String, label: String = "", sectionIDs: [String] = [], sectionNames: [String] = [],
                allowSync: Bool = false, allowChannels: Bool = true, homeUser: Bool = false, durationDays: Int = 0,
                maxUses: Int = 1, uses: Int = 0, createdAt: String? = nil, linkExpiresAt: String? = nil,
                state: String = "active", grants: [InviteGrant] = []) {
        self.id = id; self.token = token; self.url = url; self.label = label; self.sectionIDs = sectionIDs
        self.sectionNames = sectionNames; self.allowSync = allowSync; self.allowChannels = allowChannels
        self.homeUser = homeUser; self.durationDays = durationDays; self.maxUses = maxUses; self.uses = uses
        self.createdAt = createdAt; self.linkExpiresAt = linkExpiresAt; self.state = state; self.grants = grants
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(Int.self, forKey: .id); token = c.value(.token, ""); url = c.value(.url, "")
        label = c.value(.label, ""); sectionIDs = c.value(.sectionIDs, []); sectionNames = c.value(.sectionNames, [])
        allowSync = c.value(.allowSync, false); allowChannels = c.value(.allowChannels, false)
        homeUser = c.value(.homeUser, false); durationDays = c.value(.durationDays, 0); maxUses = c.value(.maxUses, 0)
        uses = c.value(.uses, 0); createdAt = c.optional(.createdAt); linkExpiresAt = c.optional(.linkExpiresAt)
        state = c.value(.state, "active"); grants = c.value(.grants, [])
    }

    public var isActive: Bool { state == "active" }
}

public struct InvitesResponse: Decodable, Equatable, Sendable {
    public var invites: [Invite]
    public var publicURL: String?
    public var plexError: String?
    enum CodingKeys: String, CodingKey { case invites, publicURL = "public_url", plexError = "plex_error" }
    public init(invites: [Invite] = [], publicURL: String? = nil, plexError: String? = nil) {
        self.invites = invites; self.publicURL = publicURL; self.plexError = plexError
    }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        invites = c.value(.invites, []); publicURL = c.optional(.publicURL); plexError = c.optional(.plexError)
    }
}

public struct CreateInviteRequest: Encodable, Equatable, Sendable {
    public var label: String
    public var sectionIDs: [String]
    public var allowSync: Bool
    public var allowChannels: Bool
    public var homeUser: Bool
    public var durationDays: Int
    public var maxUses: Int
    public var linkExpiresDays: Int
    enum CodingKeys: String, CodingKey {
        case label, sectionIDs = "section_ids", allowSync = "allow_sync", allowChannels = "allow_channels"
        case homeUser = "home_user", durationDays = "duration_days", maxUses = "max_uses", linkExpiresDays = "link_expires_days"
    }
    public init(label: String, sectionIDs: [String], allowSync: Bool, allowChannels: Bool, homeUser: Bool,
                durationDays: Int, maxUses: Int, linkExpiresDays: Int) {
        self.label = label; self.sectionIDs = sectionIDs; self.allowSync = allowSync; self.allowChannels = allowChannels
        self.homeUser = homeUser; self.durationDays = durationDays; self.maxUses = maxUses; self.linkExpiresDays = linkExpiresDays
    }
}

struct CreateInviteResponse: Decodable { let invite: Invite }

public struct RevokeResponse: Decodable, Equatable, Sendable {
    public var status: String?
    public var warning: String?
    enum CodingKeys: String, CodingKey { case status, warning }
    public init(status: String? = "ok", warning: String? = nil) { self.status = status; self.warning = warning }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        status = c.optional(.status); warning = c.optional(.warning)
    }
}

struct PushRegisterRequest: Encodable {
    let token: String
    let environment: String
}
