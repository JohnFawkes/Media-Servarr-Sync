import ServarrKit
import SwiftUI
import UIKit

struct InvitesView: View {
    @Bindable var model: InvitesModel
    @State private var revoking: Invite?
    @State private var removing: InviteGrant?

    var body: some View {
        List {
            if model.linksArePrivate {
                Section {
                    Label("These links use a local address, so people outside your network can't open them. Set a public address in the dashboard's Settings.",
                          systemImage: "exclamationmark.triangle")
                        .font(.footnote).foregroundStyle(Palette.warn)
                }
            }
            ForEach(model.invites) { invite in
                Section {
                    InviteRow(invite: invite, busy: model.busy.contains("i:\(invite.token)"))
                        .swipeActions(edge: .trailing) {
                            if invite.isActive {
                                Button("Revoke", systemImage: "xmark.circle") { revoking = invite }.tint(Palette.error)
                            }
                        }
                        .contextMenu {
                            if let url = URL(string: invite.url), invite.isActive {
                                ShareLink(item: url) { Label("Share link", systemImage: "square.and.arrow.up") }
                                Button("Copy link", systemImage: "doc.on.doc") { UIPasteboard.general.string = invite.url }
                                Button("Revoke", systemImage: "xmark.circle", role: .destructive) { revoking = invite }
                            }
                        }
                    ForEach(invite.grants) { grant in
                        GrantRow(grant: grant, busy: model.busy.contains("g:\(grant.id)"))
                            .swipeActions(edge: .trailing) {
                                if !grant.revoked {
                                    Button("Remove", systemImage: "person.badge.minus") { removing = grant }.tint(Palette.error)
                                }
                            }
                    }
                }
            }
        }
        .overlay { emptyState }
        .refreshable { await model.refresh() }
        .task { if model.loading { await model.load() } }
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button { Task { await model.newInvite() } } label: { Image(systemName: "plus") }
                    .accessibilityLabel("New invite")
            }
        }
        .sheet(isPresented: formShown) { InviteFormSheet(model: model) }
        .confirmationDialog("Revoke this invite link?", isPresented: revokeShown, titleVisibility: .visible, presenting: revoking) { invite in
            Button("Revoke link", role: .destructive) { Task { await model.revokeInvite(invite) } }
        } message: { _ in
            Text("Nobody else can join with it. People who already joined keep their access.")
        }
        .confirmationDialog("Remove this person?", isPresented: removeShown, titleVisibility: .visible, presenting: removing) { grant in
            Button("Remove \(grant.plexUsername)", role: .destructive) { Task { await model.revokeGrant(grant) } }
        } message: { grant in
            Text("\(grant.plexUsername) loses access to your Plex libraries.")
        }
        .navigationTitle("Invites")
        .toast($model.message)
    }

    private var formShown: Binding<Bool> {
        Binding(get: { model.draft != nil || model.created != nil },
                set: { if !$0 { model.draft = nil; model.created = nil } })
    }

    private var revokeShown: Binding<Bool> { Binding(get: { revoking != nil }, set: { if !$0 { revoking = nil } }) }
    private var removeShown: Binding<Bool> { Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }) }

    @ViewBuilder private var emptyState: some View {
        if model.invites.isEmpty {
            if model.loading {
                ProgressView()
            } else if let error = model.error {
                ContentUnavailableView {
                    Label("Couldn't load invites", systemImage: "exclamationmark.triangle")
                } description: {
                    Text(error)
                } actions: {
                    Button("Try again") { Task { await model.load() } }
                }
            } else {
                ContentUnavailableView {
                    Label("No invites yet", systemImage: "person.badge.plus")
                } description: {
                    Text("An invite link lets someone join your Plex server.")
                } actions: {
                    Button("New invite") { Task { await model.newInvite() } }.buttonStyle(.borderedProminent).foregroundStyle(.black)
                }
            }
        }
    }
}

private func stateColor(_ state: String) -> Color {
    switch state {
    case "active": return Palette.success
    case "revoked": return Palette.error
    case "full": return Palette.info
    default: return Palette.muted
    }
}

private struct InviteRow: View {
    let invite: Invite
    let busy: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(invite.label.isEmpty ? "Invite" : invite.label).font(.headline).foregroundStyle(Palette.text)
                Spacer()
                if busy { ProgressView() } else { Tag(invite.state.capitalized, stateColor(invite.state)) }
            }
            FlowLayout {
                if invite.sectionNames.isEmpty {
                    Tag("All libraries", Palette.muted)
                } else {
                    ForEach(invite.sectionNames, id: \.self) { Tag($0, Palette.info) }
                }
            }
            Text("\(invite.uses) of \(invite.maxUses == 0 ? "unlimited" : String(invite.maxUses)) used · \(InviteChoices.accessLabel(invite.durationDays))")
                .font(.caption).foregroundStyle(Palette.muted)
            Text(invite.linkExpiresAt.map { "Link expires \(Format.day($0))" } ?? "Link never expires")
                .font(.caption).foregroundStyle(Palette.muted)
            if invite.isActive {
                Text(invite.url)
                    .font(.caption.monospaced())
                    .foregroundStyle(Palette.accent)
                    .lineLimit(1)
                    .truncationMode(.middle)
                    .textSelection(.enabled)
            }
        }
        .padding(.vertical, 2)
    }
}

private struct GrantRow: View {
    let grant: InviteGrant
    let busy: Bool

    var body: some View {
        HStack {
            Image(systemName: "person.fill").foregroundStyle(grant.revoked ? Palette.muted : Palette.accent)
            VStack(alignment: .leading, spacing: 2) {
                Text(grant.plexUsername).foregroundStyle(grant.revoked ? Palette.muted : Palette.text).strikethrough(grant.revoked)
                Text(details).font(.caption2).foregroundStyle(Palette.muted)
            }
            Spacer()
            if busy { ProgressView() } else if grant.revoked { Tag("Removed", Palette.error) }
        }
    }

    private var details: String {
        var bits: [String] = []
        if let at = grant.acceptedAt { bits.append("Joined \(Format.day(at))") }
        if let until = grant.accessExpiresAt { bits.append("access until \(Format.day(until))") }
        return bits.isEmpty ? "Joined" : bits.joined(separator: " · ")
    }
}

/// The new-invite form, then the link it made, in one sheet.
private struct InviteFormSheet: View {
    @Bindable var model: InvitesModel

    var body: some View {
        NavigationStack {
            if let created = model.created {
                CreatedInvite(invite: created) { model.created = nil }
            } else if model.draft != nil {
                InviteForm(model: model)
            }
        }
    }
}

private struct InviteForm: View {
    @Bindable var model: InvitesModel

    var body: some View {
        Form {
            Section {
                TextField("Who it's for (optional)", text: draft(\.label))
            }
            Section {
                if let error = model.librariesError {
                    Text(error).font(.footnote).foregroundStyle(Palette.error)
                } else if model.libraries.isEmpty {
                    ProgressView()
                }
                ForEach(model.libraries) { lib in
                    Toggle(lib.title, isOn: library(lib.id))
                }
            } header: {
                Text("Libraries")
            } footer: {
                Text("Pick none to share every library.")
            }
            Section("Access") {
                Picker("Access lasts", selection: draft(\.durationDays)) {
                    ForEach(InviteChoices.access) { Text($0.label).tag($0.days) }
                }
                Picker("Link expires", selection: draft(\.linkExpiresDays)) {
                    ForEach(InviteChoices.linkExpiry) { Text($0.label).tag($0.days) }
                }
                LabeledContent("Uses") {
                    TextField("1", text: draft(\.maxUses))
                        .keyboardType(.numberPad)
                        .multilineTextAlignment(.trailing)
                        .frame(maxWidth: 80)
                }
            }
            if model.draft?.maxUsesValue == nil {
                Text("Uses must be a number from 0 to 1000.").font(.footnote).foregroundStyle(Palette.error)
            }
            Section {
                Toggle("Allow Downloads (Sync)", isOn: draft(\.allowSync))
                Toggle("Live TV & Channels", isOn: draft(\.allowChannels))
                Toggle("Add to Plex Home", isOn: draft(\.homeUser))
            } header: {
                Text("Permissions")
            } footer: {
                Text("Uses: 0 means unlimited. Plex Home needs Plex Pass.")
            }
        }
        .navigationTitle("New invite")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { model.draft = nil }
            }
            ToolbarItem(placement: .confirmationAction) {
                if model.creating {
                    ProgressView()
                } else {
                    Button("Create") { Task { await model.create() } }
                        .disabled(model.draft?.request() == nil)
                }
            }
        }
        .toast($model.message)
    }

    private func draft<T>(_ path: WritableKeyPath<InviteDraft, T>) -> Binding<T> {
        Binding(get: { (model.draft ?? InviteDraft())[keyPath: path] },
                set: { model.draft?[keyPath: path] = $0 })
    }

    private func library(_ id: String) -> Binding<Bool> {
        Binding(get: { model.draft?.sectionIDs.contains(id) ?? false },
                set: { on in
                    if on { model.draft?.sectionIDs.insert(id) } else { model.draft?.sectionIDs.remove(id) }
                })
    }
}

private struct CreatedInvite: View {
    let invite: Invite
    let onDone: () -> Void
    @State private var copied = false

    var body: some View {
        VStack(spacing: 20) {
            Image(systemName: "checkmark.circle.fill").font(.system(size: 48)).foregroundStyle(Palette.success)
            Text("Invite ready").font(.title2.bold())
            Text("Send this link to \(invite.label.isEmpty ? "the person you're inviting" : invite.label). It works \(invite.maxUses == 1 ? "once" : invite.maxUses == 0 ? "any number of times" : "\(invite.maxUses) times").")
                .multilineTextAlignment(.center).foregroundStyle(Palette.muted)
            Text(invite.url)
                .font(.callout.monospaced())
                .foregroundStyle(Palette.accent)
                .textSelection(.enabled)
                .padding(12)
                .frame(maxWidth: .infinity)
                .background(Palette.surface, in: RoundedRectangle(cornerRadius: 10))
            if let url = URL(string: invite.url) {
                ShareLink(item: url) { Label("Share", systemImage: "square.and.arrow.up").frame(maxWidth: .infinity) }
                    .buttonStyle(.borderedProminent).controlSize(.large).foregroundStyle(.black)
            }
            Button {
                UIPasteboard.general.string = invite.url
                copied = true
            } label: {
                Label(copied ? "Copied" : "Copy link", systemImage: copied ? "checkmark" : "doc.on.doc").frame(maxWidth: .infinity)
            }
            .buttonStyle(.bordered).controlSize(.large)
            Spacer()
        }
        .padding(24)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) { Button("Done", action: onDone) }
        }
    }
}
