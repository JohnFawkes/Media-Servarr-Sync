import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest
@testable import ServarrKit

final class ParsingTests: XCTestCase {
    func testHistoryFromARealServer() throws {
        let page = try Fixtures.decode(HistoryPage.self, "history")
        XCTAssertEqual(page.items.map(\.id), [4, 3, 2, 1])
        let dune = page.items[0]
        XCTAssertEqual(dune.label, "RADARR")
        XCTAssertEqual(dune.folderName, "Dune (2021)")
        XCTAssertTrue(dune.failed && dune.canRetry)
        XCTAssertEqual(dune.error, "Plex is not reachable, no scan was performed")
        XCTAssertNotNil(Format.parse(dune.ts), "microsecond timestamps parse")
        XCTAssertTrue(page.items[1].isRetry)
        XCTAssertTrue(page.items[2].fixedByRetry && !page.items[2].canRetry)
        XCTAssertEqual(page.retentionDays, 7)
    }

    func testInfoAndStats() throws {
        let info = try Fixtures.decode(ServerInfo.self, "info")
        XCTAssertEqual(info, ServerInfo(app: "media-servarr-sync", apiVersion: 1, plexSignIn: true, push: false))
        let stats = try Fixtures.decode(SyncStats.self, "stats")
        XCTAssertEqual(stats.syncs.total, 5)
        XCTAssertEqual(stats.syncs.failed, 3)
        XCTAssertEqual(stats.syncs.sonarr, 3)
        XCTAssertTrue(stats.workerAlive)
    }

    func testInvitesInEveryState() throws {
        let r = try Fixtures.decode(InvitesResponse.self, "invites")
        XCTAssertEqual(r.invites.map(\.state), ["full", "active", "revoked", "active", "expired"])
        XCTAssertEqual(r.publicURL, "https://sync.example.com")
        XCTAssertEqual(r.invites[1].grants.count, 2)
        XCTAssertFalse(r.invites[0].isActive)
    }

    func testMissingAndWrongTypedFieldsFallBackToDefaults() throws {
        let item = try JSONDecoder().decode(HistoryItem.self, from: Data(#"{"id": 9, "duration_s": "slow", "new_field": 1}"#.utf8))
        XCTAssertEqual(item.id, 9)
        XCTAssertEqual(item.durationS, 0)
        XCTAssertEqual(item.status, "")
        XCTAssertNil(item.autoRetryAt)
    }

    func testCreateInviteUsesTheServersFieldNames() throws {
        let req = CreateInviteRequest(label: "Alex", sectionIDs: ["1", "2"], allowSync: true, allowChannels: true,
                                      homeUser: false, durationDays: 30, maxUses: 0, linkExpiresDays: 0)
        let json = try JSONSerialization.jsonObject(with: JSONEncoder().encode(req)) as? [String: Any]
        XCTAssertEqual(Set(json?.keys ?? [:].keys), ["label", "section_ids", "allow_sync", "allow_channels", "home_user",
                                                     "duration_days", "max_uses", "link_expires_days"])
    }
}

final class APIClientTests: XCTestCase {
    override func setUp() { StubProtocol.reset() }

    private func client(_ base: String = "http://192.168.1.10:5000/", token: String? = nil,
                        onUnauthorized: (@Sendable () -> Void)? = nil) -> APIClient {
        APIClient(baseURL: URL(string: base)!, token: token, session: StubProtocol.session(), onUnauthorized: onUnauthorized)
    }

    func testSignInSendsTheDeviceNameAndNoToken() async throws {
        StubProtocol.enqueue(200, fixture: "login_ok")
        let token = try await client().login(username: "admin", password: "pw", deviceName: "iPhone 16")
        XCTAssertEqual(token, "test-token-not-real")
        let req = StubProtocol.requests[0]
        XCTAssertEqual(req.httpMethod, "POST")
        XCTAssertEqual(req.url?.absoluteString, "http://192.168.1.10:5000/api/v1/auth/login")
        XCTAssertNil(req.value(forHTTPHeaderField: "Authorization"))
        let body = try JSONSerialization.jsonObject(with: StubProtocol.bodies[0]) as? [String: String]
        XCTAssertEqual(body, ["username": "admin", "password": "pw", "device_name": "iPhone 16"])
    }

    func testSignedInRequestsCarryTheTokenAndWorkUnderASubPath() async throws {
        StubProtocol.enqueue(200, fixture: "history")
        let page = try await client("https://host.example/servarr/", token: "abc").history(page: 2, perPage: 25,
                                                                                         status: "error", query: "Dune")
        XCTAssertEqual(page.items.count, 4)
        let req = StubProtocol.requests[0]
        XCTAssertEqual(req.value(forHTTPHeaderField: "Authorization"), "Bearer abc")
        XCTAssertEqual(req.url?.absoluteString, "https://host.example/servarr/api/v1/history?page=2&per_page=25&status=error&q=Dune")
    }

    func testTheServersErrorMessageIsShown() async {
        StubProtocol.enqueue(401, fixture: "login_bad")
        do {
            _ = try await client().login(username: "admin", password: "nope", deviceName: "x")
            XCTFail("should throw")
        } catch let e as APIError {
            XCTAssertEqual(e.message, "Invalid username or password")
            XCTAssertEqual(e.code, 401)
        } catch { XCTFail("\(error)") }
    }

    func testA401ForASignedInDeviceSignsItOut() async {
        StubProtocol.enqueue(401, fixture: "unauthorized")
        let flag = Flag()
        do {
            _ = try await client(token: "revoked", onUnauthorized: { flag.set() }).sessions()
        } catch let e as APIError {
            XCTAssertTrue(e.signedOut)
        } catch { XCTFail("\(error)") }
        XCTAssertTrue(flag.value)
    }

    func testNoAnswerIsMarkedAsSuch() async {
        StubProtocol.enqueueFailure()
        do {
            _ = try await client().info()
        } catch let e as APIError {
            XCTAssertTrue(e.noResponse)
            XCTAssertTrue(e.message.hasPrefix("Can't reach the server"))
        } catch { XCTFail("\(error)") }
    }

    func testAReplyThatIsntJSONIsExplained() async {
        StubProtocol.enqueue(200, "<html>proxy login</html>")
        do {
            _ = try await client(token: "t").serverStats()
            XCTFail("should throw")
        } catch let e as APIError {
            XCTAssertFalse(e.noResponse)
            XCTAssertTrue(e.message.contains("doesn't understand"))
        } catch { XCTFail("\(error)") }
    }

    func testInfoRefusesSomethingElse() async {
        StubProtocol.enqueue(200, #"{"app": "nginx"}"#)
        do {
            _ = try await client().info()
            XCTFail("should throw")
        } catch let e as APIError {
            XCTAssertEqual(e.message, "That address isn't a Media Servarr Sync server.")
        } catch { XCTFail("\(error)") }
    }

    func testPlexPollIsNilUntilThePinIsClaimed() async throws {
        let pin = PlexStart(id: 7, authURL: "https://app.plex.tv/auth", pollSecret: "sec")
        StubProtocol.enqueue(200, #"{"authenticated": false}"#)
        StubProtocol.enqueue(200, #"{"authenticated": true, "token": "dev-token", "device_id": 3}"#)
        let c = client()
        let first = try await c.plexPoll(pin, deviceName: "iPhone")
        let second = try await c.plexPoll(pin, deviceName: "iPhone")
        XCTAssertNil(first)
        XCTAssertEqual(second, "dev-token")
        let body = try JSONSerialization.jsonObject(with: StubProtocol.bodies[0]) as? [String: Any]
        XCTAssertEqual((body?["id"] as? NSNumber)?.intValue, 7)
        XCTAssertEqual(body?["poll_secret"] as? String, "sec")
        XCTAssertEqual(body?["device_name"] as? String, "iPhone")
    }

    func testInviteCallsUseTheirRoutes() async throws {
        StubProtocol.enqueue(201, fixture: "invite_created")
        StubProtocol.enqueue(200, #"{"status": "ok"}"#)
        StubProtocol.enqueue(200, fixture: "grant_revoked_warning")
        let c = client(token: "t")
        let made = try await c.createInvite(InviteDraft().request()!)
        _ = try await c.revokeInvite(token: made.token)
        let r = try await c.revokeGrant(id: 12)
        XCTAssertEqual(made.label, "Alex")
        XCTAssertTrue(r.warning?.hasPrefix("Marked as revoked") ?? false)
        XCTAssertEqual(StubProtocol.requests.map { $0.url?.path ?? "" },
                       ["/api/v1/invites", "/api/v1/invites/\(made.token)/revoke", "/api/v1/invites/grants/12/revoke"])
    }

    func testPushRegistration() async throws {
        StubProtocol.enqueue(200, #"{"status": "ok", "push": true}"#)
        StubProtocol.enqueue(200, #"{"status": "ok", "message": "Test notification sent"}"#)
        let c = client(token: "t")
        try await c.registerPush(token: "abcd", environment: "production")
        let test = try await c.testPush()
        XCTAssertEqual(test.message, "Test notification sent")
        let body = try JSONSerialization.jsonObject(with: StubProtocol.bodies[0]) as? [String: String]
        XCTAssertEqual(body, ["token": "abcd", "environment": "production"])
        XCTAssertEqual(StubProtocol.requests[1].url?.path, "/api/v1/push/test")
    }

    func testThumbnailRequestsCarryTheToken() {
        let r = client("https://host.example/servarr/", token: "abc").thumbRequest(key: "/library/metadata/5/thumb/1", width: 160, height: 240)
        XCTAssertEqual(r?.url?.absoluteString,
                       "https://host.example/servarr/api/v1/thumb?key=/library/metadata/5/thumb/1&w=160&h=240")
        XCTAssertEqual(r?.value(forHTTPHeaderField: "Authorization"), "Bearer abc")
    }
}

final class ServerURLTests: XCTestCase {
    func testNormalizesAddresses() {
        XCTAssertEqual(ServerURLs.normalize("192.168.1.10:5000")?.absoluteString, "http://192.168.1.10:5000/")
        XCTAssertEqual(ServerURLs.normalize("  https://sync.example.com/servarr  ")?.absoluteString, "https://sync.example.com/servarr/")
        XCTAssertEqual(ServerURLs.normalize("HTTPS://sync.example.com/?x=1#f")?.absoluteString, "https://sync.example.com/")
        XCTAssertNil(ServerURLs.normalize(""))
        XCTAssertNil(ServerURLs.normalize("ftp://host"))
    }

    func testPrivateHosts() {
        for h in ["192.168.1.10", "10.0.0.5", "172.20.1.1", "100.101.102.103", "nas.local", "localhost", "fd00::1"] {
            XCTAssertTrue(ServerURLs.isPrivateHost(h), h)
        }
        for h in ["sync.example.com", "8.8.8.8", "172.32.0.1", "100.128.0.1"] {
            XCTAssertFalse(ServerURLs.isPrivateHost(h), h)
        }
    }
}

final class FormatTests: XCTestCase {
    let utc = TimeZone(identifier: "UTC")!
    let en = Locale(identifier: "en_US_POSIX")

    func testRelativeTimes() {
        let now = Format.parse("2026-12-02T12:00:00+00:00")!
        XCTAssertEqual(Format.relative("2026-12-02T11:59:40.5+00:00", now: now), "just now")
        XCTAssertEqual(Format.relative("2026-12-02T11:48:00+00:00", now: now), "12 min ago")
        XCTAssertEqual(Format.relative("2026-12-02T09:00:00+00:00", now: now), "3 h ago")
        XCTAssertEqual(Format.relative("2026-11-29T08:05:00+00:00", now: now, timeZone: utc, locale: en), "Nov 29, 08:05")
        XCTAssertEqual(Format.relative("not a time", now: now), "not a time")
    }

    func testDaysClocksAndSizes() {
        let now = Format.parse("2026-12-02T12:00:00+00:00")!
        XCTAssertEqual(Format.day("2026-12-09T21:31:10+00:00", now: now, timeZone: utc, locale: en), "Dec 9")
        XCTAssertEqual(Format.day("2027-01-09T21:31:10+00:00", now: now, timeZone: utc, locale: en), "Jan 9, 2027")
        XCTAssertEqual(Format.clock("2026-12-13T20:36:54.123456+00:00", timeZone: utc), "20:36")
        XCTAssertEqual(Format.bytesPerSecond(512), "512 B/s")
        XCTAssertEqual(Format.bytesPerSecond(105_000_000), "100.1 MB/s")
        XCTAssertEqual(Format.duration(ms: 5_025_000), "1:23:45")
        XCTAssertEqual(Format.duration(ms: 245_000), "4:05")
        XCTAssertEqual(Format.seconds(4.25), "4.2s")
        XCTAssertEqual(Format.seconds(42.9), "42s")
    }
}

final class Flag: @unchecked Sendable {
    private let lock = NSLock()
    private var v = false
    func set() { lock.lock(); v = true; lock.unlock() }
    var value: Bool { lock.lock(); defer { lock.unlock() }; return v }
}
