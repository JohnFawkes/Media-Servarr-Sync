import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest
@testable import ServarrKit

/// Real /api/v1 output, saved from a running server.
enum Fixtures {
    static func data(_ name: String) -> Data {
        guard let url = Bundle.module.url(forResource: name, withExtension: "json", subdirectory: "Fixtures"),
              let d = try? Data(contentsOf: url) else {
            fatalError("missing fixture \(name)")
        }
        return d
    }

    static func decode<T: Decodable>(_ type: T.Type, _ name: String) throws -> T {
        try JSONDecoder().decode(type, from: data(name))
    }
}

/// Answers requests from a queue of canned responses and records what was sent.
final class StubProtocol: URLProtocol, @unchecked Sendable {
    struct Canned { var status: Int; var body: Data; var fail: Bool = false }
    nonisolated(unsafe) static var queue: [Canned] = []
    nonisolated(unsafe) static var requests: [URLRequest] = []
    nonisolated(unsafe) static var bodies: [Data] = []
    private static let lock = NSLock()

    static func reset() { lock.lock(); queue = []; requests = []; bodies = []; lock.unlock() }
    static func enqueue(_ status: Int, _ body: String) { lock.lock(); queue.append(Canned(status: status, body: Data(body.utf8))); lock.unlock() }
    static func enqueue(_ status: Int, fixture: String) { lock.lock(); queue.append(Canned(status: status, body: Fixtures.data(fixture))); lock.unlock() }
    static func enqueueFailure() { lock.lock(); queue.append(Canned(status: 0, body: Data(), fail: true)); lock.unlock() }

    static func session() -> URLSession {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.protocolClasses = [StubProtocol.self]
        return URLSession(configuration: cfg)
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        Self.lock.lock()
        Self.requests.append(request)
        Self.bodies.append(request.httpBody ?? request.httpBodyStream.map(Self.read) ?? Data())
        let canned = Self.queue.isEmpty ? Canned(status: 500, body: Data("{}".utf8)) : Self.queue.removeFirst()
        Self.lock.unlock()
        if canned.fail {
            client?.urlProtocol(self, didFailWithError: URLError(.notConnectedToInternet))
            return
        }
        let response = HTTPURLResponse(url: request.url!, statusCode: canned.status, httpVersion: "HTTP/1.1",
                                       headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: canned.body)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}

    private static func read(_ stream: InputStream) -> Data {
        stream.open(); defer { stream.close() }
        var data = Data()
        var buf = [UInt8](repeating: 0, count: 4096)
        while stream.hasBytesAvailable {
            let n = stream.read(&buf, maxLength: buf.count)
            if n <= 0 { break }
            data.append(buf, count: n)
        }
        return data
    }
}

struct NotStubbed: Error {}

/// A ServarrAPI whose answers each test sets.
final class FakeAPI: ServarrAPI, @unchecked Sendable {
    var infoStub: () async throws -> ServerInfo = { ServerInfo(plexSignIn: true) }
    var login: (String, String, String) async throws -> String = { _, _, _ in "token-1" }
    var plexStartStub: () async throws -> PlexStart = { PlexStart(id: 42, authURL: "https://app.plex.tv/auth#?code=abc", pollSecret: "s") }
    var plexPoll: () async throws -> String? = { nil }
    var history: (Int, String?, String?) async throws -> HistoryPage = { _, _, _ in HistoryPage() }
    var retry: (Int) async throws -> MessageResponse = { _ in MessageResponse(status: "queued", message: "Retry queued") }
    var scan: (String) async throws -> MessageResponse = { _ in MessageResponse(status: "queued", message: "Scan queued") }
    var librariesStub: () async throws -> [Library] = { [Library(id: "1", title: "TV Shows", type: "show")] }
    var scanLibrary: (String) async throws -> LibraryScanResponse = { _ in LibraryScanResponse(status: "ok", library: "TV Shows") }
    var sessionsStub: () async throws -> [PlaySession] = { [] }
    var serverStatsStub: () async throws -> ServerStats = { ServerStats(resources: Resources(hostCPU: 10, plexCPU: 5)) }
    var syncStatsStub: () async throws -> SyncStats = { SyncStats() }
    var invitesStub: () async throws -> InvitesResponse = { InvitesResponse() }
    var createInviteStub: (CreateInviteRequest) async throws -> Invite = { _ in throw NotStubbed() }
    var revokeInvite: (String) async throws -> RevokeResponse = { _ in RevokeResponse() }
    var revokeGrant: (Int) async throws -> RevokeResponse = { _ in RevokeResponse() }
    var registerPush: (String, String) async throws -> Void = { _, _ in }
    var unregisterPushStub: () async throws -> Void = {}
    var testPushStub: () async throws -> MessageResponse = { MessageResponse(status: "ok", message: "Test notification sent") }
    /// Every call, in order. Locked: ServerModel fetches two things at once.
    var calls: [String] { lock.lock(); defer { lock.unlock() }; return log }
    private var log: [String] = []
    private let lock = NSLock()
    private func record(_ call: String) { lock.lock(); log.append(call); lock.unlock() }

    func info() async throws -> ServerInfo { record("info"); return try await infoStub() }
    func login(username: String, password: String, deviceName: String) async throws -> String {
        record("login"); return try await login(username, password, deviceName)
    }
    func plexStart() async throws -> PlexStart { record("plexStart"); return try await plexStartStub() }
    func plexPoll(_ pin: PlexStart, deviceName: String) async throws -> String? { record("plexPoll"); return try await plexPoll() }
    func logout() async throws { record("logout") }
    func history(page: Int, perPage: Int, status: String?, query: String?, afterID: Int?) async throws -> HistoryPage {
        record("history:\(page):\(status ?? "-"):\(query ?? "")"); return try await history(page, status, query)
    }
    func retry(id: Int) async throws -> MessageResponse { record("retry:\(id)"); return try await retry(id) }
    func scan(path: String) async throws -> MessageResponse { record("scan:\(path)"); return try await scan(path) }
    func libraries() async throws -> [Library] { record("libraries"); return try await librariesStub() }
    func scanLibrary(id: String) async throws -> LibraryScanResponse { record("scanLibrary:\(id)"); return try await scanLibrary(id) }
    func sessions() async throws -> [PlaySession] { record("sessions"); return try await sessionsStub() }
    func serverStats() async throws -> ServerStats { record("serverStats"); return try await serverStatsStub() }
    func syncStats() async throws -> SyncStats { record("syncStats"); return try await syncStatsStub() }
    func invites() async throws -> InvitesResponse { record("invites"); return try await invitesStub() }
    func createInvite(_ request: CreateInviteRequest) async throws -> Invite { record("createInvite"); return try await createInviteStub(request) }
    func revokeInvite(token: String) async throws -> RevokeResponse { record("revokeInvite:\(token)"); return try await revokeInvite(token) }
    func revokeGrant(id: Int) async throws -> RevokeResponse { record("revokeGrant:\(id)"); return try await revokeGrant(id) }
    func registerPush(token: String, environment: String) async throws {
        record("registerPush:\(token):\(environment)"); try await registerPush(token, environment)
    }
    func unregisterPush() async throws { record("unregisterPush"); try await unregisterPushStub() }
    func testPush() async throws -> MessageResponse { record("testPush"); return try await testPushStub() }
}

let noAnswer = APIError("Can't reach the server. Check the address and your connection.", code: APIError.noResponseCode)
