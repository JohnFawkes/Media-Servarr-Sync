import Foundation
import Observation

/// The sign-in screen: find the server, then sign in with the admin password
/// or with Plex. Same rules as the Android app's LoginViewModel.
@MainActor @Observable
public final class LoginModel {
    /// About five minutes of polling while the app is in front.
    public nonisolated static let plexPolls = 150

    public var serverURL: String
    public var username = ""
    public var password = ""
    /// Set once the address answered as a Media Servarr Sync server.
    public private(set) var connectedTo: URL?
    public private(set) var plexAvailable = false
    public private(set) var busy = false
    public private(set) var waitingForPlex = false
    public private(set) var error: String?
    /// The Plex page to show in an in-app browser; nil hides it.
    public var plexPage: URL?

    @ObservationIgnored private let anonymousAPI: (URL) -> ServarrAPI
    @ObservationIgnored private let signedIn: (URL, String) -> Void
    @ObservationIgnored private let deviceName: String
    @ObservationIgnored private let pollInterval: Double
    @ObservationIgnored private let sleep: Sleeper
    @ObservationIgnored private var plexTask: Task<Void, Never>?
    @ObservationIgnored private var napTask: Task<Void, Never>?
    @ObservationIgnored private var plexAuthURL: URL?

    public init(initialServer: String = "", deviceName: String, anonymousAPI: @escaping (URL) -> ServarrAPI,
                signedIn: @escaping (URL, String) -> Void, pollInterval: Double = 2, sleep: @escaping Sleeper = realSleep) {
        self.serverURL = initialServer
        self.deviceName = deviceName
        self.anonymousAPI = anonymousAPI
        self.signedIn = signedIn
        self.pollInterval = pollInterval
        self.sleep = sleep
    }

    /// http:// to anything but a LAN address would send the password in the clear.
    public var insecure: Bool {
        guard let c = connectedTo, c.scheme == "http", let host = c.host else { return false }
        return !ServerURLs.isPrivateHost(host)
    }

    public func connect() async {
        guard let base = ServerURLs.normalize(serverURL) else {
            error = "Enter the server's address, like http://192.168.1.10:5000"
            return
        }
        busy = true
        error = nil
        do {
            let info = try await anonymousAPI(base).info()
            connectedTo = base
            serverURL = base.absoluteString
            plexAvailable = info.plexSignIn
        } catch let e as APIError {
            error = e.message
        } catch {}
        busy = false
    }

    public func changeServer() {
        cancelPlex()
        connectedTo = nil
        error = nil
    }

    public func signIn() async {
        guard let base = connectedTo else { return }
        guard !username.trimmingCharacters(in: .whitespaces).isEmpty, !password.isEmpty else {
            error = "Enter your username and password"
            return
        }
        busy = true
        error = nil
        do {
            let token = try await anonymousAPI(base).login(username: username.trimmingCharacters(in: .whitespaces),
                                                           password: password, deviceName: deviceName)
            password = ""
            signedIn(base, token)
        } catch let e as APIError {
            error = e.message
        } catch {}
        busy = false
    }

    /// Opens Plex's page in the app and polls the server until the PIN is
    /// claimed. A poll that gets no answer isn't the end: if the user switches
    /// apps, iOS suspends this one and its requests fail, so keep waiting and
    /// poll at once on return ([onResume]). Only an answer from the server
    /// (a refusal, an expired request) or running out of polls stops the wait.
    public func signInWithPlex() {
        guard let base = connectedTo else { return }
        plexTask?.cancel()
        busy = true
        error = nil
        plexTask = Task { [weak self] in await self?.runPlex(base) }
    }

    /// For tests: wait for the Plex sign-in to finish.
    public func waitForPlex() async { await plexTask?.value }

    private func runPlex(_ base: URL) async {
        let api = anonymousAPI(base)
        let pin: PlexStart
        do {
            pin = try await api.plexStart()
        } catch let e as APIError {
            busy = false; error = e.message
            return
        } catch {
            busy = false
            return
        }
        guard let page = URL(string: pin.authURL) else {
            busy = false; error = "The server sent a Plex address this app can't open."
            return
        }
        plexAuthURL = page
        busy = false
        waitingForPlex = true
        plexPage = page
        for _ in 0..<Self.plexPolls {
            await nap()
            if Task.isCancelled { return }
            do {
                if let token = try await api.plexPoll(pin, deviceName: deviceName) {
                    finishPlex()
                    signedIn(base, token)
                    return
                }
            } catch let e as APIError where e.noResponse {
                continue        // no answer at all: expected while suspended
            } catch let e as APIError {
                finishPlex(); error = e.message
                return
            } catch {
                if Task.isCancelled { return }
            }
        }
        finishPlex()
        error = "Plex sign-in timed out. Try again."
    }

    /// Waits one poll interval, or less if [onResume] wakes it.
    private func nap() async {
        let interval = pollInterval
        let sleep = self.sleep
        let t = Task { _ = try? await sleep(interval) }
        napTask = t
        await t.value
        napTask = nil
    }

    private func finishPlex() {
        waitingForPlex = false
        plexPage = nil
        plexAuthURL = nil
    }

    /// The app is in front again: check straight away.
    public func onResume() {
        if waitingForPlex { napTask?.cancel() }
    }

    /// Shows the Plex page again, e.g. after it was closed before signing in.
    public func reopenPlex() {
        if waitingForPlex, let url = plexAuthURL { plexPage = url }
    }

    public func cancelPlex() {
        plexTask?.cancel()
        plexTask = nil
        napTask?.cancel()       // a separate task, so cancelling plexTask doesn't stop it
        finishPlex()
        busy = false
    }
}
