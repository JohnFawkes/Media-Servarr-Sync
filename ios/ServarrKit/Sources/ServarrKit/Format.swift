import Foundation

/// Text for times, sizes and durations, matching the Android app and the web UI.
public enum Format {
    /// The server's timestamps are ISO 8601 with an offset, often with
    /// microseconds ("2026-12-02T10:18:42.097645+00:00").
    public static func parse(_ ts: String) -> Date? {
        let trimmed = ts.replacingOccurrences(of: #"(\.\d{3})\d+"#, with: "$1", options: .regularExpression)
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let d = f.date(from: trimmed) { return d }
        f.formatOptions = [.withInternetDateTime]
        return f.date(from: trimmed)
    }

    /// "just now", "12 min ago", "3 h ago", else a date and time.
    public static func relative(_ ts: String, now: Date = Date(), timeZone: TimeZone = .current,
                                locale: Locale = .current) -> String {
        guard let t = parse(ts) else { return ts }
        let mins = Int(now.timeIntervalSince(t) / 60)
        if mins < 1 { return "just now" }
        if mins < 60 { return "\(mins) min ago" }
        if mins < 24 * 60 { return "\(mins / 60) h ago" }
        return formatted(t, "MMM d, HH:mm", timeZone: timeZone, locale: locale)
    }

    /// "Dec 9", or "Dec 9, 2027" outside the current year.
    public static func day(_ ts: String, now: Date = Date(), timeZone: TimeZone = .current,
                           locale: Locale = .current) -> String {
        guard let t = parse(ts) else { return ts }
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        let sameYear = cal.component(.year, from: t) == cal.component(.year, from: now)
        return formatted(t, sameYear ? "MMM d" : "MMM d, yyyy", timeZone: timeZone, locale: locale)
    }

    /// "14:05"
    public static func clock(_ ts: String, timeZone: TimeZone = .current) -> String {
        guard let t = parse(ts) else { return "" }
        return formatted(t, "HH:mm", timeZone: timeZone, locale: Locale(identifier: "en_US_POSIX"))
    }

    private static func formatted(_ date: Date, _ pattern: String, timeZone: TimeZone, locale: Locale) -> String {
        let f = DateFormatter()
        f.locale = locale
        f.timeZone = timeZone
        f.dateFormat = pattern
        return f.string(from: date)
    }

    /// Same as the web UI's fmtBytes: the server reports bandwidth as bytes per second.
    public static func bytesPerSecond(_ b: Int) -> String {
        switch b {
        case ..<1024: return "\(b) B/s"
        case ..<1_048_576: return String(format: "%.1f KB/s", Double(b) / 1024)
        case ..<1_073_741_824: return String(format: "%.1f MB/s", Double(b) / 1_048_576)
        default: return String(format: "%.2f GB/s", Double(b) / 1_073_741_824)
        }
    }

    /// "1:23:45" or "4:05"
    public static func duration(ms: Int) -> String {
        let s = ms / 1000
        let h = s / 3600, m = (s % 3600) / 60, sec = s % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, sec) : String(format: "%d:%02d", m, sec)
    }

    /// "4.2s" under ten seconds, else "42s".
    public static func seconds(_ s: Double) -> String {
        s < 10 ? String(format: "%.1fs", s) : "\(Int(s))s"
    }
}
