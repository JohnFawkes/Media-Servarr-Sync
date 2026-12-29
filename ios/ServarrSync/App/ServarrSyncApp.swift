import ServarrKit
import SwiftUI
import UIKit
import UserNotifications

@main
struct ServarrSyncApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    var body: some Scene {
        WindowGroup {
            RootView(app: delegate.app)
                .preferredColorScheme(.dark)
                .tint(Palette.accent)
        }
    }
}

/// Owns the app's state so push callbacks, which arrive here, can reach it.
@MainActor
final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    private(set) lazy var app = AppModel()

    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        // Matches the "category" the server puts in a failed-sync push.
        let retry = UNNotificationAction(identifier: PushIDs.retryAction, title: "Retry", options: [])
        center.setNotificationCategories([
            UNNotificationCategory(identifier: PushIDs.failedCategory, actions: [retry], intentIdentifiers: [], options: []),
        ])
        // The APNs token can change, so hand it to the server on every launch.
        if app.signedIn != nil, AlertPrefs.enabled { application.registerForRemoteNotifications() }
        return true
    }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
        guard let alerts = app.signedIn?.alerts else { return }
        Task { await alerts.didRegister(deviceToken: deviceToken) }
    }

    func application(_ application: UIApplication, didFailToRegisterForRemoteNotificationsWithError error: Error) {
        app.signedIn?.alerts.didFailToRegister(error.localizedDescription)
    }

    /// Show the banner even while the app is open.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                            withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .list, .sound])
    }

    /// Retry from the notification runs in the background; tapping it opens the failures.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                            withCompletionHandler completionHandler: @escaping () -> Void) {
        let info = response.notification.request.content.userInfo
        let historyID = (info["history_id"] as? NSNumber)?.intValue ?? (info["history_id"] as? Int)
        let action = response.actionIdentifier
        let requestID = response.notification.request.identifier
        Task { @MainActor in
            if action == PushIDs.retryAction, let historyID {
                await self.retryFromNotification(historyID, replacing: requestID)
            } else if action == UNNotificationDefaultActionIdentifier {
                self.app.openFailures()
            }
            completionHandler()
        }
    }

    private func retryFromNotification(_ id: Int, replacing requestID: String) async {
        guard let api = app.state.api else { return }
        let content = UNMutableNotificationContent()
        do {
            let r = try await api.retry(id: id)
            content.title = r.message ?? "Retry queued"
            content.body = "The server will scan the folder again."
        } catch let e as APIError {
            content.title = "Couldn't retry"
            content.body = e.message
        } catch {
            return
        }
        content.threadIdentifier = "sync-failures"
        // Same identifier: the result replaces the failure in Notification Center.
        try? await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: requestID, content: content, trigger: nil))
    }
}

enum PushIDs {
    static let failedCategory = "SYNC_FAILED"
    static let retryAction = "RETRY"
}

enum AlertPrefs {
    private static let key = "failureAlerts"
    static var enabled: Bool {
        get { UserDefaults.standard.bool(forKey: key) }
        set { UserDefaults.standard.set(newValue, forKey: key) }
    }

    /// Xcode builds get sandbox tokens; TestFlight and App Store builds get production ones.
    static var environment: String {
        #if DEBUG
        return "sandbox"
        #else
        return "production"
        #endif
    }
}

enum AppTab: Hashable { case history, playing, server, scan, invites }

/// Everything the signed-in app needs, rebuilt when the session changes.
@MainActor
final class SignedIn {
    let session: Session
    let api: ServarrAPI
    let history: HistoryModel
    let nowPlaying: NowPlayingModel
    let server: ServerModel
    let scan: ScanModel
    let invites: InvitesModel
    let alerts: AlertsModel
    let thumbs: ThumbLoader

    init(session: Session, api: ServarrAPI) {
        self.session = session
        self.api = api
        history = HistoryModel(api: api)
        nowPlaying = NowPlayingModel(api: api)
        server = ServerModel(api: api)
        scan = ScanModel(api: api)
        invites = InvitesModel(api: api)
        alerts = AlertsModel(api: api, environment: AlertPrefs.environment, enabled: AlertPrefs.enabled,
                             saveEnabled: { AlertPrefs.enabled = $0 })
        thumbs = ThumbLoader(client: APIClient(baseURL: session.serverURL, token: session.token))
    }
}

@MainActor @Observable
final class AppModel {
    let state = AppState(store: KeychainSessionStore())
    private(set) var signedIn: SignedIn?
    private(set) var login: LoginModel?
    var tab: AppTab = .history
    /// Set by tapping a failure notification: History switches to Failed.
    var openFailed = false

    init() { rebuild() }

    /// Matches the screens to the session: after sign-in, sign-out, or a 401.
    func rebuild() {
        if let session = state.session, let api = state.api {
            if signedIn?.session != session {
                signedIn = SignedIn(session: session, api: api)
                login = nil
                if AlertPrefs.enabled { UIApplication.shared.registerForRemoteNotifications() }
            }
        } else if login == nil || signedIn != nil {
            signedIn = nil
            tab = .history
            login = LoginModel(
                initialServer: state.lastServerURL,
                deviceName: UIDevice.current.name,
                anonymousAPI: { [state] url in state.api(for: url) },
                signedIn: { [weak self] url, token in
                    self?.state.signIn(serverURL: url, token: token)
                    self?.rebuild()
                })
        }
    }

    func signOut() async {
        await state.signOutEverywhere()
        rebuild()
    }

    func openFailures() {
        guard signedIn != nil else { return }
        tab = .history
        openFailed = true
    }
}

struct RootView: View {
    let app: AppModel

    var body: some View {
        Group {
            if let signedIn = app.signedIn {
                MainView(app: app, s: signedIn)
            } else if let login = app.login {
                LoginView(model: login)
            }
        }
        .onChange(of: app.state.session) { app.rebuild() }
    }
}

struct MainView: View {
    @Bindable var app: AppModel
    let s: SignedIn
    @State private var showSettings = false

    var body: some View {
        TabView(selection: $app.tab) {
            NavigationStack { HistoryView(model: s.history, openFailed: $app.openFailed).settingsButton($showSettings) }
                .tabItem { Label("History", systemImage: "clock.arrow.circlepath") }
                .tag(AppTab.history)
            NavigationStack { NowPlayingView(model: s.nowPlaying, thumbs: s.thumbs).settingsButton($showSettings) }
                .tabItem { Label("Playing", systemImage: "play.circle") }
                .tag(AppTab.playing)
            NavigationStack { ServerView(model: s.server).settingsButton($showSettings) }
                .tabItem { Label("Server", systemImage: "server.rack") }
                .tag(AppTab.server)
            NavigationStack { ScanView(model: s.scan).settingsButton($showSettings) }
                .tabItem { Label("Scan", systemImage: "folder") }
                .tag(AppTab.scan)
            NavigationStack { InvitesView(model: s.invites).settingsButton($showSettings) }
                .tabItem { Label("Invites", systemImage: "person.badge.plus") }
                .tag(AppTab.invites)
        }
        .sheet(isPresented: $showSettings) {
            SettingsView(app: app, s: s, alerts: s.alerts)
        }
    }
}

extension View {
    func settingsButton(_ show: Binding<Bool>) -> some View {
        toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { show.wrappedValue = true } label: { Image(systemName: "gearshape") }
                    .accessibilityLabel("Settings")
            }
        }
    }
}
