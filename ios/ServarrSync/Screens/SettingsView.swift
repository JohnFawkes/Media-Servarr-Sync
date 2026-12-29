import ServarrKit
import SwiftUI
import UIKit
import UserNotifications

struct SettingsView: View {
    let app: AppModel
    let s: SignedIn
    @Bindable var alerts: AlertsModel
    @Environment(\.dismiss) private var dismiss
    @State private var confirmSignOut = false

    var body: some View {
        NavigationStack {
            Form {
                Section("Server") {
                    LabeledContent("Address") {
                        Text(s.session.serverURL.absoluteString).font(.footnote.monospaced()).textSelection(.enabled)
                    }
                    Link(destination: s.session.serverURL) {
                        Label("Open web dashboard", systemImage: "safari")
                    }
                }
                Section {
                    Toggle("Notify me when a sync fails", isOn: alertsOn)
                        .disabled(alerts.working)
                    if alerts.enabled {
                        Button {
                            Task { await alerts.sendTest() }
                        } label: {
                            HStack {
                                Text("Send test notification")
                                Spacer()
                                if alerts.working { ProgressView() }
                            }
                        }
                        .disabled(alerts.working)
                    }
                } header: {
                    Text("Failure alerts")
                } footer: {
                    Text(alertsFooter)
                }
                Section {
                    Button("Sign out", role: .destructive) { confirmSignOut = true }
                } footer: {
                    Text("Signing out removes this device's access. You can also sign devices out from the dashboard's Settings page, under Connected apps.")
                }
                Section {
                    LabeledContent("Version", value: Self.version)
                } footer: {
                    Text("Updates arrive through TestFlight.")
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .task { await alerts.loadServerInfo() }
            .confirmationDialog("Sign out?", isPresented: $confirmSignOut, titleVisibility: .visible) {
                Button("Sign out", role: .destructive) {
                    dismiss()
                    Task { await app.signOut() }
                }
            } message: {
                Text("This iPhone will stop getting alerts until you sign in again.")
            }
            .toast($alerts.message)
        }
    }

    private var alertsOn: Binding<Bool> {
        Binding(get: { alerts.enabled }, set: { on in
            Task { @MainActor in
                await alerts.setEnabled(on, requestPermission: {
                    (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
                }, registerWithAPNs: {
                    UIApplication.shared.registerForRemoteNotifications()
                })
            }
        })
    }

    private var alertsFooter: String {
        if alerts.serverSupportsPush == false {
            return "This server can't send iPhone notifications yet: add the APNs key under Settings → iPhone Push on the dashboard."
        }
        return "Sent by the server the moment a sync fails, with a Retry button on the notification."
    }

    static var version: String {
        let info = Bundle.main.infoDictionary
        let v = info?["CFBundleShortVersionString"] as? String ?? "?"
        let b = info?["CFBundleVersion"] as? String ?? "?"
        return "\(v) (\(b))"
    }
}
