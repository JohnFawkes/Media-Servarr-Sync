import ServarrKit
import SwiftUI

struct NowPlayingView: View {
    let model: NowPlayingModel
    let thumbs: ThumbLoader

    var body: some View {
        List {
            if !model.sessions.isEmpty {
                Section {
                    ForEach(model.sessions) { SessionRow(s: $0, thumbs: thumbs) }
                } header: {
                    Text("\(model.sessions.count) \(model.sessions.count == 1 ? "stream" : "streams")")
                }
            }
        }
        .listStyle(.plain)
        .overlay {
            if model.sessions.isEmpty {
                if model.loading {
                    ProgressView()
                } else if let error = model.error {
                    ContentUnavailableView("Couldn't reach Plex", systemImage: "exclamationmark.triangle", description: Text(error))
                } else {
                    ContentUnavailableView("Nothing playing", systemImage: "tv", description: Text("Active Plex streams show up here."))
                }
            }
        }
        .refreshable { await model.refresh() }
        .polling(every: 5) { await model.refresh() }
        .navigationTitle("Now Playing")
    }
}

private struct SessionRow: View {
    let s: PlaySession
    let thumbs: ThumbLoader

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Thumb(key: s.thumbKey, loader: thumbs, width: 56, height: 84)
            VStack(alignment: .leading, spacing: 5) {
                Text(s.user.isEmpty ? "Unknown user" : s.user).font(.caption.weight(.semibold)).foregroundStyle(Palette.accent)
                Text(headline).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.text).lineLimit(2)
                if !subline.isEmpty {
                    Text(subline).font(.caption).foregroundStyle(Palette.muted).lineLimit(1)
                }
                FlowLayout {
                    Tag(s.streamType.isEmpty ? "Direct Play" : s.streamType, s.streamType.contains("Transcode") ? Palette.warn : Palette.success)
                    if let res = resolution { Tag(res, Palette.info) }
                    if let kbps = s.bitrateKbps { Tag(String(format: "%.1f Mbps", Double(kbps) / 1000), Palette.format) }
                }
                HStack(spacing: 6) {
                    Image(systemName: s.state == "paused" ? "pause.fill" : "play.fill")
                        .font(.caption2).foregroundStyle(Palette.accent)
                        .accessibilityLabel(s.state)
                    ProgressView(value: min(max(s.progressPct / 100, 0), 1)).tint(Palette.accent)
                }
                if s.durationMs > 0 {
                    Text("\(Format.duration(ms: s.viewOffsetMs)) / \(Format.duration(ms: s.durationMs))")
                        .font(.caption2.monospacedDigit()).foregroundStyle(Palette.muted)
                }
                if !player.isEmpty {
                    Text(player).font(.caption).foregroundStyle(Palette.muted)
                }
            }
        }
        .padding(.vertical, 4)
    }

    private var headline: String { s.type == "episode" ? (s.showTitle ?? s.title) : s.title }

    private var subline: String {
        if s.type == "episode" { return [s.seasonEpisode, s.title].compactMap { $0 }.joined(separator: " · ") }
        return s.year.map(String.init) ?? ""
    }

    private var resolution: String? {
        guard let r = s.videoResolution?.uppercased(), !r.isEmpty else { return nil }
        return r.allSatisfy(\.isNumber) ? "\(r)p" : r
    }

    private var player: String {
        var seen: [String] = []
        for p in [s.playerDevice, s.playerProduct] where !p.isEmpty && !seen.contains(p) { seen.append(p) }
        return seen.joined(separator: " · ")
    }
}
