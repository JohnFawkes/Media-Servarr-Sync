import Foundation
import Security
import ServarrKit

/// The device token lives in the Keychain; the server address in UserDefaults.
final class KeychainSessionStore: SessionStore {
    private let service = "io.github.johnfawkes.mediaservarrsync"
    private let account = "device-token"
    private let defaults = UserDefaults.standard

    init() {
        // Keychain items outlive the app; UserDefaults don't. A token left
        // over from before a reinstall belongs to nothing, so drop it.
        if !defaults.bool(forKey: "installed") {
            deleteToken()
            defaults.set(true, forKey: "installed")
        }
    }

    var lastServerURL: String { defaults.string(forKey: "lastServerURL") ?? "" }

    func load() -> Session? {
        guard let raw = defaults.string(forKey: "serverURL"), let url = URL(string: raw), let token = readToken() else {
            return nil
        }
        return Session(serverURL: url, token: token)
    }

    func save(_ session: Session) {
        writeToken(session.token)
        defaults.set(session.serverURL.absoluteString, forKey: "serverURL")
        defaults.set(session.serverURL.absoluteString, forKey: "lastServerURL")
    }

    func clear() {
        deleteToken()
        defaults.removeObject(forKey: "serverURL")
    }

    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
    }

    private func readToken() -> String? {
        var q = query
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private func writeToken(_ token: String) {
        deleteToken()
        var q = query
        q[kSecValueData as String] = Data(token.utf8)
        // Readable while locked once unlocked after boot, so Retry works from
        // the lock screen; never synced or restored to another device.
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(q as CFDictionary, nil)
    }

    private func deleteToken() {
        SecItemDelete(query as CFDictionary)
    }
}
