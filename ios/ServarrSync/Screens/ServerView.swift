import Charts
import ServarrKit
import SwiftUI

struct ServerView: View {
    let model: ServerModel

    var body: some View {
        List {
            if let error = model.error {
                Section {
                    Label(error, systemImage: "exclamationmark.triangle").font(.footnote).foregroundStyle(Palette.error)
                }
            }
            Section("Plex server") {
                let r = model.stats?.resources
                Meter(label: "CPU", host: r?.hostCPU, plex: r?.plexCPU, hostHistory: model.cpuHost, plexHistory: model.cpuPlex)
                Meter(label: "RAM", host: r?.hostRAM, plex: r?.plexRAM, hostHistory: model.ramHost, plexHistory: model.ramPlex)
                let b = model.stats?.bandwidth
                VStack(alignment: .leading, spacing: 6) {
                    Text("BANDWIDTH").font(.caption2).foregroundStyle(Palette.muted)
                    HStack {
                        StatTile(label: "LAN", value: b.map { Format.bytesPerSecond($0.lanBytes) } ?? "–", color: Palette.success)
                        StatTile(label: "WAN", value: b.map { Format.bytesPerSecond($0.wanBytes) } ?? "–", color: Palette.format)
                    }
                }
            }
            let sync = model.sync
            Section("Syncs, last \(sync?.retentionDays ?? 7) days") {
                HStack {
                    StatTile(label: "Total", value: number(sync?.syncs.total))
                    StatTile(label: "OK", value: number(sync?.syncs.ok), color: Palette.success)
                    StatTile(label: "Failed", value: number(sync?.syncs.failed), color: Palette.error)
                }
                HStack {
                    StatTile(label: "Sonarr", value: number(sync?.syncs.sonarr), color: Palette.info)
                    StatTile(label: "Radarr", value: number(sync?.syncs.radarr), color: Palette.warn)
                    StatTile(label: "Manual", value: number(sync?.syncs.manual), color: Palette.muted)
                }
                Text("Average sync: \(sync.map { Format.seconds($0.syncs.avgDurationS) } ?? "–")")
                    .font(.footnote).foregroundStyle(Palette.muted)
            }
            Section {
                HStack {
                    StatTile(label: "Queued", value: number(sync?.queue.depth), color: Palette.accent)
                    StatTile(label: "In flight", value: number(sync?.queue.inFlight))
                    StatTile(label: "Deferred", value: number(sync?.queue.deferred), color: Palette.muted)
                }
            } header: {
                Text("Queue")
            } footer: {
                if sync?.workerAlive == false {
                    Text("The sync worker isn't running, so nothing in the queue will be scanned. Check the server log.")
                        .foregroundStyle(Palette.error)
                }
            }
        }
        .overlay { if model.loading && model.stats == nil && model.error == nil { ProgressView() } }
        .refreshable { await model.pullRefresh() }
        .polling(every: 5) { await model.refresh() }
        .navigationTitle("Server")
    }

    private func number(_ n: Int?) -> String { n.map(String.init) ?? "–" }
}

/// Current system and Plex use with a short history, newest on the right.
private struct Meter: View {
    let label: String
    let host: Double?
    let plex: Double?
    let hostHistory: [Double]
    let plexHistory: [Double]

    private struct Point: Identifiable {
        let series: String
        let x: Int
        let y: Double
        var id: String { "\(series)-\(x)" }
    }

    private var points: [Point] {
        func series(_ name: String, _ values: [Double]) -> [Point] {
            let start = ServerModel.historyLength - values.count
            return values.enumerated().map { Point(series: name, x: start + $0.offset, y: min(max($0.element, 0), 100)) }
        }
        return series("System", hostHistory) + series("Plex", plexHistory)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline, spacing: 16) {
                Text(label).font(.caption2).foregroundStyle(Palette.muted).frame(width: 34, alignment: .leading)
                Text("System \(pct(host))").foregroundStyle(Palette.info)
                Text("Plex \(pct(plex))").foregroundStyle(Palette.accent)
            }
            .font(.subheadline.monospacedDigit())
            .accessibilityElement(children: .combine)
            Chart(points) { p in
                LineMark(x: .value("Sample", p.x), y: .value("Percent", p.y), series: .value("Series", p.series))
                    .foregroundStyle(by: .value("Series", p.series))
                    .interpolationMethod(.monotone)
            }
            .chartForegroundStyleScale(["System": Palette.info, "Plex": Palette.accent])
            .chartXScale(domain: 0...(ServerModel.historyLength - 1))
            .chartYScale(domain: 0...100)
            .chartXAxis(.hidden)
            .chartYAxis(.hidden)
            .chartLegend(.hidden)
            .frame(height: 48)
            .accessibilityHidden(true)
        }
        .padding(.vertical, 2)
    }

    private func pct(_ v: Double?) -> String { v.map { String(format: "%.0f%%", $0) } ?? "–" }
}
