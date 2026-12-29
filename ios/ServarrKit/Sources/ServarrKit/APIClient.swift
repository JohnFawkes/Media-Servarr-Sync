import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// A failed API call, with a message fit to show the user.
public struct APIError: Error, Equatable, Sendable {
    public static let noResponseCode = -1

    public let message: String
    /// The HTTP status, `noResponseCode` when nothing came back, or 0 for a
    /// reply this app couldn't use.
    public let code: Int

    public init(_ message: String, code: Int = 0) { self.message = message; self.code = code }

    /// The server no longer accepts this device's token.
    public var signedOut: Bool { code == 401 }
    /// Nothing came back: no connection, a timeout, or the app was suspended.
    public var noResponse: Bool { code == APIError.noResponseCode }
}

/// Everything the screens need from the server. `APIClient` is the real one;
/// tests use a fake.
public protocol ServarrAPI: Sendable {
    func info() async throws -> ServerInfo
    func login(username: String, password: String, deviceName: String) async throws -> String
    func plexStart() async throws -> PlexStart
    /// The device token once the PIN is claimed, nil while it isn't yet.
    func plexPoll(_ pin: PlexStart, deviceName: String) async throws -> String?
    func logout() async throws
    func history(page: Int, perPage: Int, status: String?, query: String?, afterID: Int?) async throws -> HistoryPage
    func retry(id: Int) async throws -> MessageResponse
    func scan(path: String) async throws -> MessageResponse
    func libraries() async throws -> [Library]
    func scanLibrary(id: String) async throws -> LibraryScanResponse
    func sessions() async throws -> [PlaySession]
    func serverStats() async throws -> ServerStats
    func syncStats() async throws -> SyncStats
    func invites() async throws -> InvitesResponse
    func createInvite(_ request: CreateInviteRequest) async throws -> Invite
    func revokeInvite(token: String) async throws -> RevokeResponse
    func revokeGrant(id: Int) async throws -> RevokeResponse
    func registerPush(token: String, environment: String) async throws
    func unregisterPush() async throws
    func testPush() async throws -> MessageResponse
}

/// The server's /api/v1 over URLSession. Paths are relative to `baseURL`, so
/// a server behind a reverse-proxy sub-path (https://host/servarr/) works.
public final class APIClient: ServarrAPI, @unchecked Sendable {
    public let baseURL: URL
    public let token: String?
    private let session: URLSession
    /// Called when the server answers 401 to a signed-in request.
    private let onUnauthorized: (@Sendable () -> Void)?

    public init(baseURL: URL, token: String? = nil, session: URLSession = .shared,
                onUnauthorized: (@Sendable () -> Void)? = nil) {
        self.baseURL = baseURL; self.token = token; self.session = session; self.onUnauthorized = onUnauthorized
    }

    // MARK: endpoints

    public func info() async throws -> ServerInfo {
        let info: ServerInfo = try await send("GET", "api/v1/info")
        guard info.app == "media-servarr-sync" else {
            throw APIError("That address isn't a Media Servarr Sync server.")
        }
        return info
    }

    public func login(username: String, password: String, deviceName: String) async throws -> String {
        let r: TokenResponse = try await send("POST", "api/v1/auth/login",
                                              body: LoginRequest(username: username, password: password, deviceName: deviceName))
        return r.token
    }

    public func plexStart() async throws -> PlexStart { try await send("POST", "api/v1/auth/plex/start") }

    public func plexPoll(_ pin: PlexStart, deviceName: String) async throws -> String? {
        let r: PlexPollResponse = try await send("POST", "api/v1/auth/plex/poll",
                                                 body: PlexPollRequest(id: pin.id, pollSecret: pin.pollSecret, deviceName: deviceName))
        guard r.authenticated, let token = r.token, !token.isEmpty else { return nil }
        return token
    }

    public func logout() async throws { let _: MessageResponse = try await send("POST", "api/v1/auth/logout") }

    public func history(page: Int, perPage: Int = 25, status: String? = nil, query: String? = nil,
                        afterID: Int? = nil) async throws -> HistoryPage {
        var q = [URLQueryItem(name: "page", value: String(page)), URLQueryItem(name: "per_page", value: String(perPage))]
        if let status { q.append(URLQueryItem(name: "status", value: status)) }
        if let query, !query.isEmpty { q.append(URLQueryItem(name: "q", value: query)) }
        if let afterID { q.append(URLQueryItem(name: "after_id", value: String(afterID))) }
        return try await send("GET", "api/v1/history", query: q)
    }

    public func retry(id: Int) async throws -> MessageResponse { try await send("POST", "api/v1/history/\(id)/retry") }

    public func scan(path: String) async throws -> MessageResponse {
        try await send("POST", "api/v1/scan", body: ScanRequest(path: path))
    }

    public func libraries() async throws -> [Library] {
        let r: LibrariesResponse = try await send("GET", "api/v1/libraries")
        return r.libraries
    }

    public func scanLibrary(id: String) async throws -> LibraryScanResponse {
        try await send("POST", "api/v1/libraries/\(Self.segment(id))/scan")
    }

    public func sessions() async throws -> [PlaySession] {
        let r: SessionsResponse = try await send("GET", "api/v1/sessions")
        return r.sessions
    }

    public func serverStats() async throws -> ServerStats { try await send("GET", "api/v1/server-stats") }
    public func syncStats() async throws -> SyncStats { try await send("GET", "api/v1/stats") }
    public func invites() async throws -> InvitesResponse { try await send("GET", "api/v1/invites") }

    public func createInvite(_ request: CreateInviteRequest) async throws -> Invite {
        let r: CreateInviteResponse = try await send("POST", "api/v1/invites", body: request)
        return r.invite
    }

    public func revokeInvite(token: String) async throws -> RevokeResponse {
        try await send("POST", "api/v1/invites/\(Self.segment(token))/revoke")
    }

    public func revokeGrant(id: Int) async throws -> RevokeResponse {
        try await send("POST", "api/v1/invites/grants/\(id)/revoke")
    }

    public func registerPush(token: String, environment: String) async throws {
        let _: MessageResponse = try await send("POST", "api/v1/push/register",
                                                body: PushRegisterRequest(token: token, environment: environment))
    }

    public func unregisterPush() async throws { let _: MessageResponse = try await send("POST", "api/v1/push/unregister") }
    public func testPush() async throws -> MessageResponse { try await send("POST", "api/v1/push/test") }

    /// A request for Plex artwork through the server, with this device's token.
    public func thumbRequest(key: String, width: Int, height: Int) -> URLRequest? {
        guard var c = URLComponents(url: baseURL.appendingPathComponent("api/v1/thumb"), resolvingAgainstBaseURL: false) else {
            return nil
        }
        c.queryItems = [URLQueryItem(name: "key", value: key), URLQueryItem(name: "w", value: String(width)),
                        URLQueryItem(name: "h", value: String(height))]
        guard let url = c.url else { return nil }
        var r = URLRequest(url: url)
        if let token { r.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        return r
    }

    // MARK: plumbing

    private struct Empty: Encodable {}

    private static func segment(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed.subtracting(CharacterSet(charactersIn: "/"))) ?? s
    }

    private func send<T: Decodable>(_ method: String, _ path: String, query: [URLQueryItem] = []) async throws -> T {
        try await send(method, path, query: query, body: Optional<Empty>.none)
    }

    private func send<T: Decodable, B: Encodable>(_ method: String, _ path: String, query: [URLQueryItem] = [],
                                                   body: B?) async throws -> T {
        guard let url = URL(string: path, relativeTo: baseURL),
              var components = URLComponents(url: url, resolvingAgainstBaseURL: true) else {
            throw APIError("Invalid request")
        }
        if !query.isEmpty { components.queryItems = query }
        guard let full = components.url else { throw APIError("Invalid request") }
        var request = URLRequest(url: full, timeoutInterval: 30)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        if let body {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONEncoder().encode(body)
        } else if method == "POST" {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = Data("{}".utf8)
        }

        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await session.data(for: request)
        } catch is CancellationError {
            throw CancellationError()
        } catch let error as URLError where error.code == .cancelled {
            throw CancellationError()
        } catch {
            throw APIError("Can't reach the server. Check the address and your connection.", code: APIError.noResponseCode)
        }
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            let serverMessage = (try? JSONDecoder().decode(ErrorBody.self, from: data))?.error
            if status == 401, token != nil { onUnauthorized?() }
            throw APIError(serverMessage ?? Self.httpMessage(status), code: status)
        }
        do {
            return try JSONDecoder().decode(T.self, from: data.isEmpty ? Data("{}".utf8) : data)
        } catch {
            throw APIError("The server sent a response this app doesn't understand. Is it up to date?")
        }
    }

    static func httpMessage(_ code: Int) -> String {
        switch code {
        case 401: return "Signed out. Sign in again."
        case 403: return "Not allowed."
        case 404: return "Not found. Is this a Media Servarr Sync server, and up to date?"
        case 429: return "Too many attempts. Try again in a few minutes."
        case 500...599: return "The server had a problem (HTTP \(code))."
        default: return "Request failed (HTTP \(code))."
        }
    }
}

public enum ServerURLs {
    /// Normalise what the user typed into a base URL ending in "/". A bare
    /// host gets http://, since self-hosted servers are usually on the LAN.
    public static func normalize(_ input: String) -> URL? {
        var s = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.isEmpty { return nil }
        if !s.contains("://") { s = "http://" + s }
        guard var c = URLComponents(string: s), let scheme = c.scheme?.lowercased(),
              scheme == "http" || scheme == "https", let host = c.host, !host.isEmpty else { return nil }
        c.scheme = scheme
        c.query = nil
        c.fragment = nil
        if !c.path.hasSuffix("/") { c.path += "/" }
        return c.url
    }

    /// True for addresses only reachable on the local network: http:// to
    /// anything else would send the password in the clear.
    public static func isPrivateHost(_ host: String) -> Bool {
        let h = host.lowercased()
        if h == "localhost" || h.hasSuffix(".local") || h.hasSuffix(".lan") || h.hasSuffix(".home.arpa") { return true }
        let parts = h.split(separator: ".").compactMap { Int($0) }
        if parts.count == 4, parts.allSatisfy({ (0...255).contains($0) }) {
            switch (parts[0], parts[1]) {
            case (10, _), (127, _), (192, 168), (169, 254): return true
            case (172, 16...31): return true
            case (100, 64...127): return true      // CGNAT, Tailscale
            default: return false
            }
        }
        // IPv6 literals: loopback, unique local (fc00::/7) and link-local (fe80::/10).
        if h.contains(":") {
            let bare = h.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
            return bare == "::1" || bare.hasPrefix("fc") || bare.hasPrefix("fd") || bare.hasPrefix("fe8")
                || bare.hasPrefix("fe9") || bare.hasPrefix("fea") || bare.hasPrefix("feb")
        }
        return false
    }
}
