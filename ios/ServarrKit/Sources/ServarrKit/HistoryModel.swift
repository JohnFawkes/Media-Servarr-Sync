import Foundation
import Observation

public enum StatusFilter: String, CaseIterable, Sendable, Identifiable {
    case all, ok, failed
    public var id: String { rawValue }
    public var api: String? {
        switch self {
        case .all: return nil
        case .ok: return "ok"
        case .failed: return "error"
        }
    }
    public var label: String {
        switch self {
        case .all: return "All"
        case .ok: return "OK"
        case .failed: return "Failed"
        }
    }
}

/// The History tab: every sync, newest first, with search, a status filter,
/// paging and Retry. Same rules as the Android app's HistoryViewModel.
@MainActor @Observable
public final class HistoryModel {
    public private(set) var items: [HistoryItem] = []
    public private(set) var filter: StatusFilter
    public private(set) var query = ""
    public private(set) var page = 0
    public private(set) var totalPages = 0
    public private(set) var total = 0
    public private(set) var retentionDays = 7
    public private(set) var loading = true
    public private(set) var refreshing = false
    public private(set) var loadingMore = false
    public private(set) var error: String?
    /// Retries this screen asked for and hasn't yet seen land.
    public private(set) var retryRequested: Set<Int> = []
    /// A short message to show once, e.g. "Retry queued".
    public var message: String?

    @ObservationIgnored private let api: ServarrAPI
    @ObservationIgnored private let perPage: Int
    /// Bumped by every reload, so a slow older response can't overwrite a newer one.
    @ObservationIgnored private var generation = 0

    public init(api: ServarrAPI, filter: StatusFilter = .all, perPage: Int = 25) {
        self.api = api
        self.filter = filter
        self.perPage = perPage
    }

    public var canLoadMore: Bool { page >= 1 && page < totalPages }

    public func setFilter(_ f: StatusFilter) async {
        guard f != filter else { return }
        filter = f
        await reload()
    }

    /// The view debounces typing and calls this with the settled text.
    public func search(_ q: String) async {
        let trimmed = q.trimmingCharacters(in: .whitespaces)
        guard trimmed != query else { return }
        query = trimmed
        await reload()
    }

    public func load() async { await reload() }

    /// Pull to refresh.
    public func refresh() async { await reload(pull: true) }

    /// First page again, replacing everything (filter or search change, pull to refresh).
    private func reload(pull: Bool = false) async {
        generation += 1
        let mine = generation
        loading = !pull && items.isEmpty
        refreshing = pull
        error = nil
        do {
            let p = try await api.history(page: 1, perPage: perPage, status: filter.api, query: query, afterID: nil)
            guard mine == generation else { return }
            apply(p, replace: true)
        } catch let e as APIError {
            guard mine == generation else { return }
            loading = false; refreshing = false; error = e.message
        } catch {
            guard mine == generation else { return }
            loading = false; refreshing = false
        }
    }

    /// Called every few seconds while the screen is visible: refreshes the
    /// first page in place without disturbing anything already scrolled to.
    public func silentRefresh() async {
        guard !loading, !loadingMore, !refreshing else { return }
        let (f, q, mine) = (filter, query, generation)
        guard let p = try? await api.history(page: 1, perPage: perPage, status: f.api, query: q, afterID: nil),
              filter == f, query == q, mine == generation else { return }
        apply(p, replace: false)
    }

    public func loadMore() async {
        guard canLoadMore, !loadingMore, !loading else { return }
        loadingMore = true
        let mine = generation
        do {
            let p = try await api.history(page: page + 1, perPage: perPage, status: filter.api, query: query, afterID: nil)
            guard mine == generation else { loadingMore = false; return }
            let known = Set(items.map(\.id))
            items += p.items.filter { !known.contains($0.id) }
            page = p.page; totalPages = p.totalPages; total = p.total
        } catch let e as APIError {
            message = e.message
        } catch {}
        loadingMore = false
    }

    public func retry(_ item: HistoryItem) async {
        guard item.canRetry, !retryRequested.contains(item.id) else { return }
        retryRequested.insert(item.id)
        do {
            let r = try await api.retry(id: item.id)
            message = r.message ?? "Retry queued"
            items = items.map { var i = $0; if i.id == item.id { i.retrying = true }; return i }
        } catch let e as APIError {
            retryRequested.remove(item.id)
            message = e.message
        } catch {
            retryRequested.remove(item.id)
        }
    }

    private func apply(_ p: HistoryPage, replace: Bool) {
        let fresh = p.items
        if replace || items.isEmpty {
            items = fresh
            page = p.page
        } else {
            // Keep rows already loaded beyond the first page; replace the rest.
            let freshIDs = Set(fresh.map(\.id))
            let oldest = fresh.map(\.id).min() ?? Int.max
            items = fresh + items.filter { !freshIDs.contains($0.id) && $0.id < oldest }
            page = max(page, 1)
        }
        // A requested retry has landed once the row shows a retry result.
        let landed = Set(items.filter { $0.retryStatus != nil }.map(\.id))
        retryRequested.subtract(landed)
        totalPages = p.totalPages; total = p.total; retentionDays = p.retentionDays
        loading = false; refreshing = false; error = nil
    }
}
