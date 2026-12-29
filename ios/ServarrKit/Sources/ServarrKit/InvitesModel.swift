import Foundation
import Observation

public struct InviteChoice: Identifiable, Hashable, Sendable {
    public let days: Int
    public let label: String
    public var id: Int { days }
    init(_ days: Int, _ label: String) { self.days = days; self.label = label }
}

public enum InviteChoices {
    public static let access = [
        InviteChoice(0, "Permanent"), InviteChoice(30, "30 days"), InviteChoice(60, "60 days"),
        InviteChoice(90, "90 days"), InviteChoice(180, "6 months"), InviteChoice(365, "1 year"),
    ]
    public static let linkExpiry = [InviteChoice(7, "7 days"), InviteChoice(14, "14 days"), InviteChoice(30, "30 days"), InviteChoice(0, "Never")]

    public static func accessLabel(_ days: Int) -> String {
        days == 0 ? "Permanent access" : "Access: \(access.first { $0.days == days }?.label ?? "\(days) days")"
    }
}

/// The new-invite form, with the web form's defaults.
public struct InviteDraft: Equatable, Sendable {
    public var label = ""
    public var sectionIDs: Set<String> = []
    public var allowSync = false
    public var allowChannels = true
    public var homeUser = false
    public var durationDays = 0
    public var linkExpiresDays = 7
    public var maxUses = "1"

    public init() {}

    /// 0 means unlimited; nil while the field isn't a number from 0 to 1000.
    public var maxUsesValue: Int? {
        guard let n = Int(maxUses.trimmingCharacters(in: .whitespaces)), (0...1000).contains(n) else { return nil }
        return n
    }

    public func request() -> CreateInviteRequest? {
        guard let uses = maxUsesValue else { return nil }
        return CreateInviteRequest(
            label: label.trimmingCharacters(in: .whitespaces),
            sectionIDs: sectionIDs.sorted { (Int($0) ?? .max, $0) < (Int($1) ?? .max, $1) },
            allowSync: allowSync, allowChannels: allowChannels, homeUser: homeUser,
            durationDays: durationDays, maxUses: uses, linkExpiresDays: linkExpiresDays)
    }
}

/// The Invites tab: list, create, share and revoke invite links.
@MainActor @Observable
public final class InvitesModel {
    public private(set) var loading = true
    public private(set) var refreshing = false
    public private(set) var invites: [Invite] = []
    public private(set) var publicURL: String?
    public private(set) var error: String?
    public private(set) var libraries: [Library] = []
    public private(set) var librariesError: String?
    /// Non-nil while the new-invite form is open.
    public var draft: InviteDraft?
    public private(set) var creating = false
    /// The invite just made, shown with Share and Copy until dismissed.
    public var created: Invite?
    /// Revokes in flight: "i:<token>" and "g:<grant id>".
    public private(set) var busy: Set<String> = []
    public var message: String?
    @ObservationIgnored private let api: ServarrAPI

    public init(api: ServarrAPI) { self.api = api }

    /// No public address is set and links point at a LAN or VPN address, so
    /// someone outside the network can't open them.
    public var linksArePrivate: Bool {
        guard publicURL?.isEmpty ?? true, let first = invites.first, let host = URL(string: first.url)?.host else {
            return false
        }
        return ServerURLs.isPrivateHost(host)
    }

    public func load() async {
        do {
            let r = try await api.invites()
            invites = r.invites; publicURL = r.publicURL; error = nil
        } catch let e as APIError {
            error = e.message
        } catch {}
        loading = false
    }

    public func refresh() async {
        guard !refreshing else { return }
        refreshing = true
        await load()
        refreshing = false
    }

    public func newInvite() async {
        draft = InviteDraft()
        guard libraries.isEmpty else { return }
        do {
            libraries = try await api.libraries(); librariesError = nil
        } catch let e as APIError {
            librariesError = e.message
        } catch {}
    }

    public func create() async {
        guard let request = draft?.request(), !creating else { return }   // the form already says what's wrong
        creating = true
        do {
            let made = try await api.createInvite(request)
            draft = nil
            created = made
            invites = [made] + invites.filter { $0.id != made.id }
        } catch let e as APIError {
            message = e.message
        } catch {}
        creating = false
    }

    public func revokeInvite(_ invite: Invite) async {
        await act("i:\(invite.token)", done: "Invite link revoked") { [api] in try await api.revokeInvite(token: invite.token) }
    }

    public func revokeGrant(_ grant: InviteGrant) async {
        await act("g:\(grant.id)", done: "Removed \(grant.plexUsername)") { [api] in try await api.revokeGrant(id: grant.id) }
    }

    private func act(_ key: String, done: String, _ call: () async throws -> RevokeResponse) async {
        guard !busy.contains(key) else { return }
        busy.insert(key)
        do {
            let r = try await call()
            await load()
            message = r.warning ?? done
        } catch let e as APIError {
            message = e.message
        } catch {}
        busy.remove(key)
    }
}

/// Failed-sync alerts as push notifications. The app supplies what only iOS
/// can do (asking permission, registering with APNs); this keeps the rules.
@MainActor @Observable
public final class AlertsModel {
    /// Whether the server has an APNs key; nil until asked.
    public private(set) var serverSupportsPush: Bool?
    public private(set) var enabled: Bool
    public private(set) var working = false
    public var message: String?

    @ObservationIgnored private let api: ServarrAPI
    @ObservationIgnored private let environment: String
    @ObservationIgnored private let saveEnabled: (Bool) -> Void

    /// environment: "sandbox" for Xcode builds, "production" for TestFlight and the App Store.
    public init(api: ServarrAPI, environment: String, enabled: Bool, saveEnabled: @escaping (Bool) -> Void) {
        self.api = api
        self.environment = environment
        self.enabled = enabled
        self.saveEnabled = saveEnabled
    }

    public func loadServerInfo() async {
        if let info = try? await api.info() { serverSupportsPush = info.push }
    }

    /// Turning alerts on asks iOS for permission, then for an APNs token,
    /// which arrives later in [didRegister]. Turning them off tells the server.
    public func setEnabled(_ on: Bool, requestPermission: () async -> Bool, registerWithAPNs: () -> Void) async {
        if on {
            guard await requestPermission() else {
                message = "Notifications are turned off for Servarr Sync. Allow them in the iPhone's Settings app."
                return
            }
            enabled = true
            saveEnabled(true)
            registerWithAPNs()
        } else {
            enabled = false
            saveEnabled(false)
            working = true
            do { try await api.unregisterPush() } catch {}
            working = false
        }
    }

    /// APNs gave this phone a token: hand it to the server. Called on every
    /// launch while alerts are on, since the token can change.
    public func didRegister(deviceToken: Data) async {
        guard enabled else { return }
        let hex = deviceToken.map { String(format: "%02x", $0) }.joined()
        do {
            try await api.registerPush(token: hex, environment: environment)
        } catch let e as APIError {
            message = e.message
        } catch {}
    }

    public func didFailToRegister(_ reason: String) {
        message = "This iPhone couldn't register for notifications: \(reason)"
    }

    public func sendTest() async {
        guard !working else { return }
        working = true
        do {
            message = try await api.testPush().message ?? "Test notification sent"
        } catch let e as APIError {
            message = e.message
        } catch {}
        working = false
    }
}
