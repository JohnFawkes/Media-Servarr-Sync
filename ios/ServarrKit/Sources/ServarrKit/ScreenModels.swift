import Foundation
import Observation

/// The Now Playing tab: active Plex streams.
@MainActor @Observable
public final class NowPlayingModel {
    public private(set) var sessions: [PlaySession] = []
    public private(set) var loading = true
    public private(set) var error: String?
    @ObservationIgnored private let api: ServarrAPI

    public init(api: ServarrAPI) { self.api = api }

    public func refresh() async {
        do {
            sessions = try await api.sessions()
            error = nil
        } catch let e as APIError {
            error = e.message
        } catch {}
        loading = false
    }
}

/// The Server tab: Plex CPU, RAM and bandwidth, plus sync totals and the queue.
@MainActor @Observable
public final class ServerModel {
    /// Points kept for the CPU and RAM charts: 30 polls, two and a half minutes.
    public nonisolated static let historyLength = 30

    public private(set) var stats: ServerStats?
    public private(set) var sync: SyncStats?
    public private(set) var cpuHost: [Double] = []
    public private(set) var cpuPlex: [Double] = []
    public private(set) var ramHost: [Double] = []
    public private(set) var ramPlex: [Double] = []
    public private(set) var loading = true
    public private(set) var refreshing = false
    public private(set) var error: String?
    @ObservationIgnored private let api: ServarrAPI
    @ObservationIgnored private var fetching = false

    public init(api: ServarrAPI) { self.api = api }

    /// Polls and pull-to-refresh share this; a second call while one runs does nothing.
    public func refresh() async {
        guard !fetching else { return }
        fetching = true
        defer { fetching = false }
        async let statsCall = api.serverStats()
        async let syncCall = api.syncStats()
        do {
            let s = try await statsCall
            stats = s
            if let r = s.resources {
                cpuHost = Array((cpuHost + [r.hostCPU]).suffix(Self.historyLength))
                cpuPlex = Array((cpuPlex + [r.plexCPU]).suffix(Self.historyLength))
                ramHost = Array((ramHost + [r.hostRAM]).suffix(Self.historyLength))
                ramPlex = Array((ramPlex + [r.plexRAM]).suffix(Self.historyLength))
            }
            error = nil
        } catch let e as APIError {
            error = e.message
        } catch {}
        if let y = try? await syncCall { sync = y }
        loading = false
    }

    /// Pull to refresh: shows the indicator until fresh numbers arrive.
    public func pullRefresh() async {
        guard !refreshing else { return }
        refreshing = true
        await refresh()
        refreshing = false
    }
}

/// The Scan tab: queue one folder, or a full scan of a library.
@MainActor @Observable
public final class ScanModel {
    public var path = ""
    public private(set) var libraries: [Library] = []
    public private(set) var librariesError: String?
    public private(set) var scanningPath = false
    /// The library whose full scan is being started.
    public private(set) var scanningLibrary: String?
    public var message: String?
    @ObservationIgnored private let api: ServarrAPI

    public init(api: ServarrAPI) { self.api = api }

    public func loadLibraries() async {
        do {
            libraries = try await api.libraries()
            librariesError = nil
        } catch let e as APIError {
            librariesError = e.message
        } catch {}
    }

    public func queuePath() async {
        let p = path.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !p.isEmpty, !scanningPath else { return }
        scanningPath = true
        do {
            let r = try await api.scan(path: p)
            path = ""
            message = r.message ?? "Scan queued"
        } catch let e as APIError {
            message = e.message
        } catch {}
        scanningPath = false
    }

    public func scan(_ library: Library) async {
        guard scanningLibrary == nil else { return }
        scanningLibrary = library.id
        do {
            let r = try await api.scanLibrary(id: library.id)
            message = "Full scan started: \(r.library ?? library.title)"
        } catch let e as APIError {
            message = e.message
        } catch {}
        scanningLibrary = nil
    }
}
