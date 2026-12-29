import ServarrKit
import SwiftUI
import UIKit

/// The web dashboard's colours.
enum Palette {
    static let bg = Color(hex: 0x0D0D0F)
    static let surface = Color(hex: 0x161618)
    static let surfaceHigh = Color(hex: 0x1E1E21)
    static let border = Color(hex: 0x2A2A2E)
    static let accent = Color(hex: 0xE5A00D)
    static let text = Color(hex: 0xE8E8E8)
    static let muted = Color(hex: 0x8A8A8F)
    static let success = Color(hex: 0x4ADE80)
    static let warn = Color(hex: 0xFB923C)
    static let error = Color(hex: 0xF87171)
    static let info = Color(hex: 0x60A5FA)
    static let profile = Color(hex: 0x34D399)
    static let format = Color(hex: 0xA78BFA)
}

extension Color {
    init(hex: UInt32) {
        self.init(red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }
}

struct Tag: View {
    let text: String
    let color: Color

    init(_ text: String, _ color: Color) { self.text = text; self.color = color }

    var body: some View {
        Text(text)
            .font(.caption2.weight(.medium))
            .foregroundStyle(color)
            .lineLimit(1)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(color.opacity(0.14), in: RoundedRectangle(cornerRadius: 4))
    }
}

struct StatusDot: View {
    let item: HistoryItem

    var body: some View {
        Group {
            if !item.failed {
                Circle().fill(Palette.success)
            } else if item.fixedByRetry {
                Circle().strokeBorder(Palette.success, lineWidth: 1.75)
            } else {
                Circle().fill(Palette.error)
            }
        }
        .frame(width: 10, height: 10)
        .accessibilityLabel(!item.failed ? "Synced" : item.fixedByRetry ? "Failed, fixed by retry" : "Failed")
    }
}

/// Lays children out in rows, wrapping like text.
struct FlowLayout: Layout {
    var spacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, row: CGFloat = 0, width: CGFloat = 0
        for v in subviews {
            let s = v.sizeThatFits(ProposedViewSize(width: maxWidth, height: nil))
            if x > 0, x + s.width > maxWidth { x = 0; y += row + spacing; row = 0 }
            x += s.width + spacing
            row = max(row, s.height)
            width = max(width, x - spacing)
        }
        return CGSize(width: min(width, maxWidth), height: y + row)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, row: CGFloat = 0
        for v in subviews {
            let s = v.sizeThatFits(ProposedViewSize(width: bounds.width, height: nil))
            if x > bounds.minX, x + s.width > bounds.maxX { x = bounds.minX; y += row + spacing; row = 0 }
            v.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(width: min(s.width, bounds.width), height: s.height))
            x += s.width + spacing
            row = max(row, s.height)
        }
    }
}

/// A short message at the bottom of the screen that clears itself.
struct ToastModifier: ViewModifier {
    @Binding var message: String?

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottom) {
                if let message {
                    Text(message)
                        .font(.subheadline)
                        .foregroundStyle(Palette.text)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .background(Palette.surfaceHigh, in: Capsule())
                        .overlay(Capsule().stroke(Palette.border))
                        .padding(.horizontal, 24)
                        .padding(.bottom, 12)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                        .onTapGesture { self.message = nil }
                        .task(id: message) {
                            try? await Task.sleep(nanoseconds: 3_500_000_000)
                            if !Task.isCancelled { self.message = nil }
                        }
                        .accessibilityAddTraits(.isStaticText)
                }
            }
            .animation(.easeInOut(duration: 0.2), value: message)
    }
}

/// Runs an action now and then every few seconds while the view is on screen
/// and the app is in front.
struct Polling: ViewModifier {
    let seconds: Double
    let action: @MainActor () async -> Void
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        content.task(id: phase) {
            guard phase == .active else { return }
            while !Task.isCancelled {
                await action()
                try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            }
        }
    }
}

extension View {
    func toast(_ message: Binding<String?>) -> some View { modifier(ToastModifier(message: message)) }

    func polling(every seconds: Double, _ action: @escaping @MainActor () async -> Void) -> some View {
        modifier(Polling(seconds: seconds, action: action))
    }
}

/// Plex artwork through the server's /api/v1/thumb, which needs the device token.
@MainActor
final class ThumbLoader {
    private let client: APIClient
    private let cache = NSCache<NSString, UIImage>()

    init(client: APIClient) { self.client = client }

    func image(_ key: String, width: Int, height: Int) async -> UIImage? {
        let cacheKey = "\(key)@\(width)x\(height)" as NSString
        if let hit = cache.object(forKey: cacheKey) { return hit }
        guard let request = client.thumbRequest(key: key, width: width, height: height),
              let reply = try? await URLSession.shared.data(for: request),
              (reply.1 as? HTTPURLResponse)?.statusCode == 200,
              let img = UIImage(data: reply.0) else { return nil }
        cache.setObject(img, forKey: cacheKey)
        return img
    }
}

struct Thumb: View {
    let key: String?
    let loader: ThumbLoader
    var width: CGFloat = 46
    var height: CGFloat = 69
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 4).fill(Palette.surfaceHigh)
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                Image(systemName: "film").foregroundStyle(Palette.muted)
            }
        }
        .frame(width: width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: 4))
        .task(id: key) {
            guard let key else { image = nil; return }
            image = await loader.image(key, width: Int(width * 3), height: Int(height * 3))
        }
        .accessibilityHidden(true)
    }
}

/// A labelled number on the Server tab.
struct StatTile: View {
    let label: String
    let value: String
    var color: Color = Palette.text

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value).font(.title3.weight(.semibold).monospacedDigit()).foregroundStyle(color)
            Text(label).font(.caption).foregroundStyle(Palette.muted)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}
