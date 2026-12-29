import ServarrKit
import SwiftUI

struct ScanView: View {
    @Bindable var model: ScanModel
    @State private var confirm: Library?

    var body: some View {
        Form {
            Section {
                TextField("/mnt/media/tv/Show Name", text: $model.path)
                    .fontDesign(.monospaced)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.go)
                    .onSubmit { Task { await model.queuePath() } }
                Button { Task { await model.queuePath() } } label: {
                    HStack {
                        Text("Queue scan")
                        Spacer()
                        if model.scanningPath { ProgressView() }
                    }
                }
                .disabled(model.path.trimmingCharacters(in: .whitespaces).isEmpty || model.scanningPath)
            } header: {
                Text("Scan a folder")
            } footer: {
                Text("Use the path as Sonarr or Radarr sees it; the server applies your path mappings.")
            }
            Section {
                if let error = model.librariesError {
                    Text(error).font(.footnote).foregroundStyle(Palette.error)
                }
                ForEach(model.libraries) { lib in
                    HStack {
                        Image(systemName: icon(lib.type)).foregroundStyle(Palette.muted).frame(width: 24)
                        Text(lib.title)
                        Spacer()
                        if model.scanningLibrary == lib.id {
                            ProgressView()
                        } else {
                            Button("Scan") { confirm = lib }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                                .disabled(model.scanningLibrary != nil)
                        }
                    }
                }
            } header: {
                Text("Full library scan")
            } footer: {
                Text("Has Plex scan the whole library, which can take a while on a big one.")
            }
        }
        .refreshable { await model.loadLibraries() }
        .task { if model.libraries.isEmpty { await model.loadLibraries() } }
        .confirmationDialog("Scan the whole library?", isPresented: confirmShown, titleVisibility: .visible, presenting: confirm) { lib in
            Button("Scan \(lib.title)") { Task { await model.scan(lib) } }
        } message: { lib in
            Text("Plex will scan every folder in \(lib.title).")
        }
        .navigationTitle("Scan")
        .toast($model.message)
    }

    private var confirmShown: Binding<Bool> {
        Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } })
    }

    private func icon(_ type: String) -> String {
        switch type {
        case "show": return "tv"
        case "movie": return "film"
        case "artist": return "music.note"
        case "photo": return "photo"
        default: return "folder"
        }
    }
}
