import SafariServices
import ServarrKit
import SwiftUI

struct LoginView: View {
    @Bindable var model: LoginModel
    @Environment(\.scenePhase) private var phase

    var body: some View {
        ScrollView {
            VStack(spacing: 20) {
                Image("Logo")
                    .resizable()
                    .frame(width: 72, height: 72)
                    .padding(.top, 40)
                    .accessibilityHidden(true)
                VStack(spacing: 4) {
                    Text("Servarr Sync").font(.title.bold()).foregroundStyle(Palette.text)
                    Text(subtitle).font(.subheadline).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                }
                if model.connectedTo == nil { serverStep } else { signInStep }
                if let error = model.error {
                    Text(error).font(.footnote).foregroundStyle(Palette.error).multilineTextAlignment(.center)
                }
            }
            .padding(24)
            .frame(maxWidth: 460)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(Palette.bg.ignoresSafeArea())
        .onChange(of: phase) { _, now in if now == .active { model.onResume() } }
        .sheet(isPresented: plexSheet) {
            if let url = model.plexPage {
                SafariView(url: url) { model.plexPage = nil }.ignoresSafeArea()
            }
        }
    }

    private var subtitle: String {
        guard let url = model.connectedTo else { return "Connect to your Media Servarr Sync server" }
        return "Sign in to \(url.host ?? url.absoluteString)"
    }

    private var plexSheet: Binding<Bool> {
        Binding(get: { model.plexPage != nil }, set: { if !$0 { model.plexPage = nil } })
    }

    private var serverStep: some View {
        VStack(spacing: 12) {
            TextField("http://192.168.1.10:5000", text: $model.serverURL)
                .textContentType(.URL)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.go)
                .onSubmit { Task { await model.connect() } }
                .inputField()
            Button { Task { await model.connect() } } label: { BusyLabel(title: "Connect", busy: model.busy) }
                .primaryButton()
                .disabled(model.busy || model.serverURL.trimmingCharacters(in: .whitespaces).isEmpty)
            Text("The address you open the dashboard at. At home that's usually the server's IP and port.")
                .font(.footnote).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
        }
    }

    @ViewBuilder private var signInStep: some View {
        VStack(spacing: 12) {
            if model.insecure {
                Label("This address uses plain http, so your password would cross the internet unencrypted. Use https if you can.",
                      systemImage: "exclamationmark.triangle")
                    .font(.footnote).foregroundStyle(Palette.warn)
            }
            if model.waitingForPlex {
                VStack(spacing: 12) {
                    ProgressView()
                    Text("Waiting for you to sign in with Plex…").foregroundStyle(Palette.text)
                    Button("Open Plex again") { model.reopenPlex() }.secondaryButton()
                    Button("Cancel", role: .cancel) { model.cancelPlex() }.font(.subheadline)
                }
                .padding(.vertical, 8)
            } else {
                TextField("Username", text: $model.username)
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.next)
                    .inputField()
                SecureField("Password", text: $model.password)
                    .textContentType(.password)
                    .submitLabel(.go)
                    .onSubmit { Task { await model.signIn() } }
                    .inputField()
                Button { Task { await model.signIn() } } label: { BusyLabel(title: "Sign in", busy: model.busy) }
                    .primaryButton()
                    .disabled(model.busy)
                if model.plexAvailable {
                    HStack {
                        Rectangle().fill(Palette.border).frame(height: 1)
                        Text("or").font(.footnote).foregroundStyle(Palette.muted)
                        Rectangle().fill(Palette.border).frame(height: 1)
                    }
                    Button { model.signInWithPlex() } label: { Text("Sign in with Plex").frame(maxWidth: .infinity) }
                        .secondaryButton()
                        .disabled(model.busy)
                    Text("Only the Plex account that owns this server can sign in.")
                        .font(.footnote).foregroundStyle(Palette.muted)
                }
            }
            Button("Use a different server") { model.changeServer() }
                .font(.footnote)
                .padding(.top, 4)
        }
    }
}

struct BusyLabel: View {
    let title: String
    let busy: Bool

    var body: some View {
        ZStack {
            Text(title).opacity(busy ? 0 : 1)
            if busy { ProgressView().tint(.black) }
        }
        .frame(maxWidth: .infinity)
    }
}

extension View {
    func inputField() -> some View {
        padding(.horizontal, 14)
            .frame(height: 48)
            .background(Palette.surface, in: RoundedRectangle(cornerRadius: 10))
            .overlay(RoundedRectangle(cornerRadius: 10).stroke(Palette.border))
            .foregroundStyle(Palette.text)
    }

    func primaryButton() -> some View {
        buttonStyle(.borderedProminent)
            .controlSize(.large)
            .foregroundStyle(.black)
            .font(.body.weight(.semibold))
    }

    func secondaryButton() -> some View {
        buttonStyle(.bordered).controlSize(.large)
    }
}

/// Plex's sign-in page inside the app, so the app keeps polling while it's open.
struct SafariView: UIViewControllerRepresentable {
    let url: URL
    let onDone: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onDone: onDone) }

    func makeUIViewController(context: Context) -> SFSafariViewController {
        let vc = SFSafariViewController(url: url)
        vc.preferredControlTintColor = UIColor(Palette.accent)
        vc.dismissButtonStyle = .cancel
        vc.delegate = context.coordinator
        return vc
    }

    func updateUIViewController(_ vc: SFSafariViewController, context: Context) {}

    final class Coordinator: NSObject, SFSafariViewControllerDelegate {
        let onDone: () -> Void
        init(onDone: @escaping () -> Void) { self.onDone = onDone }
        func safariViewControllerDidFinish(_ controller: SFSafariViewController) { onDone() }
    }
}
