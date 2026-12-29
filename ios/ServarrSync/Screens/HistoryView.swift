import ServarrKit
import SwiftUI

struct HistoryView: View {
    @Bindable var model: HistoryModel
    @Binding var openFailed: Bool
    @State private var search = ""

    var body: some View {
        List {
            Picker("Status", selection: filter) {
                ForEach(StatusFilter.allCases) { Text($0.label).tag($0) }
            }
            .pickerStyle(.segmented)
            .listRowSeparator(.hidden)
            Section {
                ForEach(model.items) { item in
                    HistoryRow(item: item, retryRequested: model.retryRequested.contains(item.id)) {
                        Task { await model.retry(item) }
                    }
                    .onAppear {
                        if item.id == model.items.last?.id { Task { await model.loadMore() } }
                    }
                }
                if model.loadingMore {
                    ProgressView().frame(maxWidth: .infinity).listRowSeparator(.hidden)
                }
            } header: {
                if model.total > 0 {
                    Text("\(model.total) \(model.total == 1 ? "sync" : "syncs") · kept \(model.retentionDays) days")
                }
            }
        }
        .listStyle(.plain)
        .overlay { emptyState }
        .searchable(text: $search, prompt: "Search folders and errors")
        .task(id: search) {
            guard search.trimmingCharacters(in: .whitespaces) != model.query else { return }
            try? await Task.sleep(nanoseconds: 400_000_000)
            if !Task.isCancelled { await model.search(search) }
        }
        .refreshable { await model.refresh() }
        .polling(every: 10) {
            if model.page == 0 {
                if model.error == nil { await model.load() }
            } else {
                await model.silentRefresh()
            }
        }
        .onChange(of: openFailed, initial: true) { _, open in
            guard open else { return }
            openFailed = false
            Task { await model.setFilter(.failed) }
        }
        .navigationTitle("History")
        .toast($model.message)
    }

    private var filter: Binding<StatusFilter> {
        Binding(get: { model.filter }, set: { f in Task { await model.setFilter(f) } })
    }

    @ViewBuilder private var emptyState: some View {
        if model.items.isEmpty {
            if model.loading {
                ProgressView()
            } else if let error = model.error {
                ContentUnavailableView {
                    Label("Couldn't load history", systemImage: "exclamationmark.triangle")
                } description: {
                    Text(error)
                } actions: {
                    Button("Try again") { Task { await model.load() } }
                }
            } else if !model.query.isEmpty {
                ContentUnavailableView.search(text: model.query)
            } else {
                ContentUnavailableView("No syncs yet", systemImage: "clock",
                                       description: Text(model.filter == .failed ? "Nothing has failed. Nice." : "Syncs from Sonarr, Radarr and manual scans show up here."))
            }
        }
    }
}

struct HistoryRow: View {
    let item: HistoryItem
    let retryRequested: Bool
    let onRetry: () -> Void
    @State private var expanded = false

    private var hasDetails: Bool { item.episodes.count > 1 || item.error.count > 80 }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            StatusDot(item: item).padding(.top, 5)
            VStack(alignment: .leading, spacing: 6) {
                Text(item.path)
                    .font(.footnote.monospaced())
                    .foregroundStyle(Palette.text)
                    .lineLimit(expanded ? nil : 2)
                if !item.episodeDisplay.isEmpty {
                    if item.episodes.count > 1 {
                        Tag(item.episodeDisplay, Palette.accent)
                    } else {
                        Text(item.episodeDisplay).font(.caption).foregroundStyle(Palette.muted).lineLimit(1)
                    }
                }
                if !item.qualityProfile.isEmpty || !item.quality.isEmpty || !item.customFormats.isEmpty {
                    FlowLayout {
                        if !item.qualityProfile.isEmpty { Tag(item.qualityProfile, Palette.profile) }
                        if !item.quality.isEmpty { Tag(item.quality, Palette.info) }
                        ForEach(item.customFormats, id: \.self) { Tag($0, Palette.format) }
                    }
                }
                Text(([item.label] + (item.isRetry ? ["retry"] : []) + [Format.seconds(item.durationS)]).joined(separator: "  ·  "))
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(Palette.accent)
                if !item.error.isEmpty {
                    Text(item.error).font(.caption).foregroundStyle(Palette.error).lineLimit(expanded ? nil : 2)
                }
                if expanded, item.episodes.count > 1 {
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(item.episodes, id: \.self) { ep in
                            VStack(alignment: .leading, spacing: 3) {
                                Text(ep.file).font(.caption.monospaced()).foregroundStyle(Palette.text)
                                if !ep.quality.isEmpty || !ep.formats.isEmpty {
                                    FlowLayout {
                                        if !ep.quality.isEmpty { Tag(ep.quality, Palette.info) }
                                        ForEach(ep.formats, id: \.self) { Tag($0, Palette.format) }
                                    }
                                }
                            }
                        }
                    }
                    .padding(.top, 2)
                }
            }
            Spacer(minLength: 0)
            VStack(alignment: .trailing, spacing: 8) {
                Text(Format.relative(item.ts)).font(.caption2).foregroundStyle(Palette.muted)
                if item.failed { retryState }
                if hasDetails {
                    Image(systemName: expanded ? "chevron.up" : "chevron.down")
                        .font(.caption).foregroundStyle(Palette.muted)
                        .accessibilityLabel(expanded ? "Less" : "More")
                }
            }
        }
        .padding(.vertical, 4)
        .contentShape(Rectangle())
        .onTapGesture { if hasDetails { withAnimation(.easeInOut(duration: 0.2)) { expanded.toggle() } } }
        .swipeActions(edge: .trailing) {
            if item.canRetry, !retryRequested {
                Button("Retry", systemImage: "arrow.clockwise", action: onRetry).tint(Palette.warn)
            }
        }
    }

    @ViewBuilder private var retryState: some View {
        if item.retrying || retryRequested {
            Text("↻ retrying…").font(.caption2).foregroundStyle(Palette.muted)
        } else if item.fixedByRetry {
            Text("✓ fixed by retry").font(.caption2).foregroundStyle(Palette.success)
        } else if item.retryStatus != nil {
            Text("✗ retry failed").font(.caption2).foregroundStyle(Palette.error)
        } else {
            Button(action: onRetry) {
                Label("Retry", systemImage: "arrow.clockwise").font(.caption.weight(.medium))
            }
            .buttonStyle(.bordered)
            .controlSize(.small)
            .tint(Palette.error)
            if let at = item.autoRetryAt {
                Text("auto at \(Format.clock(at))").font(.caption2).foregroundStyle(Palette.muted)
            }
        }
    }
}
