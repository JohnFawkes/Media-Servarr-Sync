import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import Observation

/// A signed-in server.
public struct Session: Equatable, Sendable {
    public let serverURL: URL
    public let token: String
    public init(serverURL: URL, token: String) { self.serverURL = serverURL; self.token = token }
}

/// Where the session is kept: the Keychain in the app, memory in tests.
public protocol SessionStore: AnyObject {
    func load() -> Session?
    func save(_ session: Session)
    func clear()
    /// The last server signed in to, to prefill the sign-in screen.
    var lastServerURL: String { get }
}

public final class InMemorySessionStore: SessionStore {
    private var session: Session?
    public private(set) var lastServerURL: String
    public init(session: Session? = nil, lastServerURL: String = "") {
        self.session = session; self.lastServerURL = lastServerURL
    }
    public func load() -> Session? { session }
    public func save(_ session: Session) { self.session = session; lastServerURL = session.serverURL.absoluteString }
    public func clear() { session = nil }
}

/// Builds the API for a server, signed in (with a token) or not.
public typealias APIFactory = @Sendable (_ baseURL: URL, _ token: String?, _ onUnauthorized: (@Sendable () -> Void)?) -> ServarrAPI

/// Whether the app is signed in, and the API for the signed-in server.
@MainActor @Observable
public final class AppState {
    public private(set) var session: Session?
    @ObservationIgnored private let store: SessionStore
    @ObservationIgnored private let makeAPI: APIFactory
    @ObservationIgnored private var cachedAPI: (Session, ServarrAPI)?

    public init(store: SessionStore, makeAPI: @escaping APIFactory = { base, token, onUnauthorized in
        APIClient(baseURL: base, token: token, onUnauthorized: onUnauthorized)
    }) {
        self.store = store
        self.makeAPI = makeAPI
        self.session = store.load()
    }

    public var lastServerURL: String { store.lastServerURL }

    /// The API for the signed-in server. A 401 from it signs this device out.
    public var api: ServarrAPI? {
        guard let session else { return nil }
        if let cached = cachedAPI, cached.0 == session { return cached.1 }
        let api = makeAPI(session.serverURL, session.token) { [weak self] in
            Task { @MainActor in self?.signOut() }
        }
        cachedAPI = (session, api)
        return api
    }

    /// The API for a server before signing in.
    public func api(for baseURL: URL) -> ServarrAPI { makeAPI(baseURL, nil, nil) }

    public func signIn(serverURL: URL, token: String) {
        let s = Session(serverURL: serverURL, token: token)
        store.save(s)
        session = s
    }

    public func signOut() {
        store.clear()
        session = nil
        cachedAPI = nil
    }

    /// Revokes this device's token on the server (best effort), then forgets it.
    public func signOutEverywhere() async {
        if let api { try? await api.logout() }
        signOut()
    }
}

/// How long to wait between polls. Injected so tests don't wait in real time.
public typealias Sleeper = @Sendable (_ seconds: Double) async throws -> Void

public let realSleep: Sleeper = { seconds in
    try await Task.sleep(nanoseconds: UInt64(max(0, seconds) * 1_000_000_000))
}
