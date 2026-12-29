import Foundation
import XCTest
@testable import ServarrKit

/// Waits up to `seconds` for `condition`, letting other main-actor work run.
@MainActor
func eventually(_ seconds: Double = 2, _ condition: () -> Bool) async -> Bool {
    let end = Date().addingTimeInterval(seconds)
    while Date() < end {
        if condition() { return true }
        try? await Task.sleep(nanoseconds: 2_000_000)
    }
    return condition()
}

@MainActor
final class LoginModelTests: XCTestCase {
    private var signedIn: [(URL, String)] = []
    private let instant: Sleeper = { _ in await Task.yield() }
    private let forever: Sleeper = { _ in try await Task.sleep(nanoseconds: 3_600_000_000_000) }

    private func model(_ api: FakeAPI, sleep: Sleeper? = nil) -> LoginModel {
        LoginModel(initialServer: "192.168.1.10:5000", deviceName: "iPhone 16", anonymousAPI: { _ in api },
                   signedIn: { [weak self] url, token in self?.signedIn.append((url, token)) },
                   pollInterval: 2, sleep: sleep ?? instant)
    }

    private func connected(_ api: FakeAPI, sleep: Sleeper? = nil) async -> LoginModel {
        let m = model(api, sleep: sleep)
        await m.connect()
        XCTAssertEqual(m.connectedTo?.absoluteString, "http://192.168.1.10:5000/")
        return m
    }

    func testConnectNormalizesTheAddressAndReadsPlexSupport() async {
        let m = await connected(FakeAPI())
        XCTAssertEqual(m.serverURL, "http://192.168.1.10:5000/")
        XCTAssertTrue(m.plexAvailable)
        XCTAssertFalse(m.insecure, "a LAN address over http is fine")
    }

    func testABadAddressSaysWhatToEnter() async {
        let m = model(FakeAPI())
        m.serverURL = "   "
        await m.connect()
        XCTAssertEqual(m.error, "Enter the server's address, like http://192.168.1.10:5000")
    }

    func testPlainHttpToAPublicHostIsFlagged() async {
        let api = FakeAPI()
        let m = LoginModel(initialServer: "http://sync.example.com", deviceName: "x", anonymousAPI: { _ in api }, signedIn: { _, _ in })
        await m.connect()
        XCTAssertTrue(m.insecure)
    }

    func testPasswordSignIn() async {
        let api = FakeAPI()
        let m = await connected(api)
        await m.signIn()
        XCTAssertEqual(m.error, "Enter your username and password")
        m.username = " admin "; m.password = "pw"
        await m.signIn()
        XCTAssertEqual(signedIn.map(\.1), ["token-1"])
        XCTAssertEqual(m.password, "", "the password isn't kept")
    }

    func testPlexOpensThePageAndSignsInOnceThePinIsClaimed() async {
        let api = FakeAPI()
        var polls = 0
        var pageWhilePolling: String?
        weak var model: LoginModel?
        api.plexPoll = {
            polls += 1
            if polls == 1 { pageWhilePolling = model?.plexPage?.absoluteString }
            return polls < 3 ? nil : "plex-token"
        }
        let m = await connected(api)
        model = m
        m.signInWithPlex()
        await m.waitForPlex()
        XCTAssertEqual(pageWhilePolling, "https://app.plex.tv/auth#?code=abc", "Plex's page is open while waiting")
        XCTAssertEqual(signedIn.map(\.1), ["plex-token"])
        XCTAssertNil(m.plexPage, "the page closes once signed in")
        XCTAssertFalse(m.waitingForPlex)
        XCTAssertEqual(polls, 3)
    }

    func testNoAnswerWhileSuspendedKeepsWaiting() async {
        let api = FakeAPI()
        var polls = 0
        api.plexPoll = { polls += 1; if polls <= 3 { throw noAnswer }; return "plex-token" }
        let m = await connected(api)
        m.signInWithPlex()
        await m.waitForPlex()
        XCTAssertNil(m.error)
        XCTAssertEqual(signedIn.map(\.1), ["plex-token"])
    }

    func testComingBackToTheAppChecksStraightAway() async {
        let api = FakeAPI()
        api.plexPoll = { "plex-token" }
        let m = await connected(api, sleep: forever)
        m.signInWithPlex()
        let waited2 = await eventually { m.waitingForPlex }; XCTAssertTrue(waited2)
        XCTAssertEqual(api.calls.filter { $0 == "plexPoll" }.count, 0, "no poll before the interval")
        m.onResume()
        let waited3 = await eventually { !self.signedIn.isEmpty }; XCTAssertTrue(waited3)
        XCTAssertEqual(api.calls.filter { $0 == "plexPoll" }.count, 1)
    }

    func testARefusalFromTheServerStopsWaiting() async {
        let api = FakeAPI()
        api.plexPoll = { throw APIError("This Plex account doesn't match the server owner", code: 403) }
        let m = await connected(api)
        m.signInWithPlex()
        await m.waitForPlex()
        XCTAssertEqual(m.error, "This Plex account doesn't match the server owner")
        XCTAssertFalse(m.waitingForPlex)
        XCTAssertNil(m.plexPage)
        XCTAssertEqual(api.calls.filter { $0 == "plexPoll" }.count, 1)
    }

    func testGivesUpAfterTheLastPoll() async {
        let api = FakeAPI()
        api.plexPoll = { nil }
        let m = await connected(api)
        m.signInWithPlex()
        await m.waitForPlex()
        XCTAssertEqual(api.calls.filter { $0 == "plexPoll" }.count, LoginModel.plexPolls)
        XCTAssertEqual(m.error, "Plex sign-in timed out. Try again.")
    }

    func testThePlexPageCanBeReopenedAndCancelled() async {
        let m = await connected(FakeAPI(), sleep: forever)
        m.signInWithPlex()
        let waited4 = await eventually { m.plexPage != nil }; XCTAssertTrue(waited4)
        m.plexPage = nil                       // the user closed the browser sheet
        m.reopenPlex()
        XCTAssertNotNil(m.plexPage)
        m.cancelPlex()
        XCTAssertFalse(m.waitingForPlex)
        XCTAssertNil(m.plexPage)
        m.reopenPlex()
        XCTAssertNil(m.plexPage, "nothing to reopen after cancelling")
    }
}

@MainActor
final class HistoryModelTests: XCTestCase {
    private func page(_ ids: [Int], page: Int = 1, totalPages: Int = 1, status: String = "error") -> HistoryPage {
        HistoryPage(items: ids.map { HistoryItem(id: $0, status: status) }, page: page, total: ids.count, totalPages: totalPages)
    }

    func testLoadsTheRealFirstPage() async throws {
        let api = FakeAPI()
        let fixture = try Fixtures.decode(HistoryPage.self, "history")
        api.history = { _, _, _ in fixture }
        let m = HistoryModel(api: api)
        await m.load()
        XCTAssertEqual(m.items.map(\.id), [4, 3, 2, 1])
        XCTAssertFalse(m.loading)
        XCTAssertFalse(m.canLoadMore)
    }

    func testFilterAndSearchReloadFromTheFirstPage() async {
        let api = FakeAPI()
        let m = HistoryModel(api: api)
        await m.load()
        await m.setFilter(.failed)
        await m.search(" Dune ")
        await m.search("Dune")                 // unchanged: no reload
        XCTAssertEqual(api.calls, ["history:1:-:", "history:1:error:", "history:1:error:Dune"])
    }

    func testLoadMoreAppendsWithoutDuplicates() async {
        let api = FakeAPI()
        api.history = { p, _, _ in p == 1 ? self.page([10, 9, 8], totalPages: 2) : self.page([8, 7, 6], page: 2, totalPages: 2) }
        let m = HistoryModel(api: api)
        await m.load()
        XCTAssertTrue(m.canLoadMore)
        await m.loadMore()
        XCTAssertEqual(m.items.map(\.id), [10, 9, 8, 7, 6])
        XCTAssertFalse(m.canLoadMore)
    }

    func testSilentRefreshKeepsRowsBeyondThePage() async {
        let api = FakeAPI()
        var first = [10, 9, 8]
        api.history = { p, _, _ in p == 1 ? self.page(first, totalPages: 2) : self.page([7, 6], page: 2, totalPages: 2) }
        let m = HistoryModel(api: api)
        await m.load()
        await m.loadMore()
        first = [11, 10, 9]
        await m.silentRefresh()
        XCTAssertEqual(m.items.map(\.id), [11, 10, 9, 8, 7, 6])
    }

    func testRetryMarksTheRowAndSaysSo() async {
        let api = FakeAPI()
        api.history = { _, _, _ in self.page([4]) }
        let m = HistoryModel(api: api)
        await m.load()
        await m.retry(m.items[0])
        XCTAssertEqual(m.message, "Retry queued")
        XCTAssertTrue(m.items[0].retrying)
        XCTAssertTrue(m.retryRequested.contains(4))
        await m.retry(m.items[0])              // already retrying
        XCTAssertEqual(api.calls.filter { $0.hasPrefix("retry") }, ["retry:4"])
    }

    func testAFailedRetryCanBeTriedAgain() async {
        let api = FakeAPI()
        api.history = { _, _, _ in self.page([4]) }
        api.retry = { _ in throw APIError("This folder is already queued", code: 409) }
        let m = HistoryModel(api: api)
        await m.load()
        await m.retry(m.items[0])
        XCTAssertEqual(m.message, "This folder is already queued")
        XCTAssertFalse(m.retryRequested.contains(4))
    }

    func testAnErrorIsShownInPlaceOfTheList() async {
        let api = FakeAPI()
        api.history = { _, _, _ in throw noAnswer }
        let m = HistoryModel(api: api)
        await m.load()
        XCTAssertEqual(m.error, noAnswer.message)
        XCTAssertFalse(m.loading)
    }
}

@MainActor
final class OtherModelTests: XCTestCase {
    func testServerKeepsAShortCPUHistory() async {
        let api = FakeAPI()
        var cpu = 0.0
        api.serverStatsStub = { cpu += 1; return ServerStats(resources: Resources(hostCPU: cpu, plexCPU: cpu / 2, hostRAM: 60, plexRAM: 8)) }
        let m = ServerModel(api: api)
        for _ in 0..<35 { await m.refresh() }
        XCTAssertEqual(m.cpuHost.count, ServerModel.historyLength)
        XCTAssertEqual(m.cpuHost.last, 35)
        XCTAssertEqual(m.cpuPlex.last, 17.5)
        XCTAssertEqual(m.ramHost.count, ServerModel.historyLength)
        XCTAssertEqual(m.ramPlex.last, 8)
        XCTAssertNotNil(m.sync)
        XCTAssertFalse(m.loading)
    }

    func testServerErrorsAreShownAndClearedByTheNextGoodPoll() async {
        let api = FakeAPI()
        api.serverStatsStub = { throw APIError("Plex isn't reachable", code: 502) }
        let m = ServerModel(api: api)
        await m.refresh()
        XCTAssertEqual(m.error, "Plex isn't reachable")
        api.serverStatsStub = { ServerStats(resources: Resources(hostCPU: 3)) }
        await m.pullRefresh()
        XCTAssertNil(m.error)
        XCTAssertFalse(m.refreshing)
    }

    func testScanQueuesAPathAndClearsIt() async {
        let api = FakeAPI()
        let m = ScanModel(api: api)
        m.path = "  /data/tv/Show  "
        await m.queuePath()
        XCTAssertEqual(api.calls, ["scan:/data/tv/Show"])
        XCTAssertEqual(m.path, "")
        XCTAssertEqual(m.message, "Scan queued")
    }

    func testAScanTheServerRefusesKeepsThePath() async {
        let api = FakeAPI()
        api.scan = { _ in throw APIError("Can't scan: no section mapping", code: 422) }
        let m = ScanModel(api: api)
        m.path = "/elsewhere"
        await m.queuePath()
        XCTAssertEqual(m.path, "/elsewhere")
        XCTAssertEqual(m.message, "Can't scan: no section mapping")
    }

    func testFullLibraryScan() async {
        let api = FakeAPI()
        let m = ScanModel(api: api)
        await m.loadLibraries()
        await m.scan(m.libraries[0])
        XCTAssertEqual(m.message, "Full scan started: TV Shows")
        XCTAssertNil(m.scanningLibrary)
    }

    func testInviteDraftDefaultsAndValidation() {
        var d = InviteDraft()
        XCTAssertEqual(d.request(), CreateInviteRequest(label: "", sectionIDs: [], allowSync: false, allowChannels: true,
                                                        homeUser: false, durationDays: 0, maxUses: 1, linkExpiresDays: 7))
        d.sectionIDs = ["10", "2", "1"]
        d.maxUses = " 0 "
        XCTAssertEqual(d.request()?.sectionIDs, ["1", "2", "10"], "library ids sorted numerically")
        XCTAssertEqual(d.request()?.maxUses, 0)
        d.maxUses = "1001"
        XCTAssertNil(d.request(), "more than 1000 uses is refused before sending")
    }

    func testCreatingAnInviteShowsItFirst() async throws {
        let api = FakeAPI()
        let existing = try Fixtures.decode(InvitesResponse.self, "invites")
        api.invitesStub = { existing }
        api.createInviteStub = { req in Invite(id: 99, token: "new", url: "https://sync.example.com/invite/new", label: req.label) }
        let m = InvitesModel(api: api)
        await m.load()
        await m.newInvite()
        XCTAssertEqual(m.libraries.count, 1)
        m.draft?.label = " Alex "
        await m.create()
        XCTAssertNil(m.draft)
        XCTAssertEqual(m.created?.label, "Alex")
        XCTAssertEqual(m.invites.first?.id, 99)
        XCTAssertEqual(m.invites.count, existing.invites.count + 1)
    }

    func testRevokingShowsTheServersWarning() async throws {
        let api = FakeAPI()
        let existing = try Fixtures.decode(InvitesResponse.self, "invites")
        api.invitesStub = { existing }
        api.revokeGrant = { _ in try Fixtures.decode(RevokeResponse.self, "grant_revoked_warning") }
        let m = InvitesModel(api: api)
        await m.load()
        let grant = m.invites[1].grants[0]
        await m.revokeGrant(grant)
        XCTAssertTrue(m.message?.hasPrefix("Marked as revoked") ?? false)
        XCTAssertTrue(m.busy.isEmpty)
        XCTAssertEqual(api.calls.filter { $0 == "invites" }.count, 2, "the list reloads after a revoke")
        await m.revokeInvite(m.invites[1])
        XCTAssertEqual(m.message, "Invite link revoked")
    }

    func testLinksOnALANAddressAreFlagged() async {
        let api = FakeAPI()
        api.invitesStub = { InvitesResponse(invites: [Invite(id: 1, token: "t", url: "http://192.168.1.10:5000/invite/t")]) }
        let m = InvitesModel(api: api)
        await m.load()
        XCTAssertTrue(m.linksArePrivate)
        api.invitesStub = { InvitesResponse(invites: [Invite(id: 1, token: "t", url: "https://sync.example.com/invite/t")],
                                        publicURL: "https://sync.example.com") }
        await m.load()
        XCTAssertFalse(m.linksArePrivate)
    }

    func testAlertsAskPermissionThenRegisterTheToken() async {
        let api = FakeAPI()
        var saved: [Bool] = []
        var registered = 0
        let m = AlertsModel(api: api, environment: "production", enabled: false, saveEnabled: { saved.append($0) })
        await m.setEnabled(true, requestPermission: { false }, registerWithAPNs: { registered += 1 })
        XCTAssertFalse(m.enabled)
        XCTAssertTrue(m.message?.contains("Allow them in the iPhone's Settings app") ?? false)
        await m.setEnabled(true, requestPermission: { true }, registerWithAPNs: { registered += 1 })
        XCTAssertTrue(m.enabled)
        XCTAssertEqual(registered, 1)
        await m.didRegister(deviceToken: Data([0xAB, 0x01, 0xFF]))
        XCTAssertEqual(api.calls.last, "registerPush:ab01ff:production")
        await m.setEnabled(false, requestPermission: { true }, registerWithAPNs: {})
        XCTAssertEqual(api.calls.last, "unregisterPush")
        XCTAssertEqual(saved, [true, false])
    }

    func testATokenArrivingWhileAlertsAreOffIsIgnored() async {
        let api = FakeAPI()
        let m = AlertsModel(api: api, environment: "sandbox", enabled: false, saveEnabled: { _ in })
        await m.didRegister(deviceToken: Data([1, 2]))
        XCTAssertTrue(api.calls.isEmpty)
    }

    func testTestPushAndServerSupport() async {
        let api = FakeAPI()
        api.infoStub = { ServerInfo(push: true) }
        let m = AlertsModel(api: api, environment: "production", enabled: true, saveEnabled: { _ in })
        await m.loadServerInfo()
        XCTAssertEqual(m.serverSupportsPush, true)
        await m.sendTest()
        XCTAssertEqual(m.message, "Test notification sent")
        api.testPushStub = { throw APIError("Push isn't set up on this server yet.", code: 409) }
        await m.sendTest()
        XCTAssertEqual(m.message, "Push isn't set up on this server yet.")
    }
}

@MainActor
final class AppStateTests: XCTestCase {
    func testSignInIsStoredAndA401SignsOut() async {
        let store = InMemorySessionStore()
        var unauthorized: (@Sendable () -> Void)?
        let api = FakeAPI()
        let state = AppState(store: store) { _, _, on in unauthorized = on; return api }
        XCTAssertNil(state.session)
        state.signIn(serverURL: URL(string: "http://192.168.1.10:5000/")!, token: "t")
        XCTAssertNotNil(state.api)
        XCTAssertEqual(store.load()?.token, "t")
        XCTAssertEqual(state.lastServerURL, "http://192.168.1.10:5000/")
        unauthorized?()
        let waited5 = await eventually { state.session == nil }; XCTAssertTrue(waited5)
        XCTAssertNil(store.load())
        XCTAssertEqual(state.lastServerURL, "http://192.168.1.10:5000/", "the address is kept for signing back in")
    }

    func testSigningOutRevokesTheTokenOnTheServer() async {
        let api = FakeAPI()
        let state = AppState(store: InMemorySessionStore(session: Session(serverURL: URL(string: "http://h/")!, token: "t"))) { _, _, _ in api }
        await state.signOutEverywhere()
        XCTAssertEqual(api.calls, ["logout"])
        XCTAssertNil(state.session)
    }
}
