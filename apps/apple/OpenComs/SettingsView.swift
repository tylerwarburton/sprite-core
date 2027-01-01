import OpenComsKit
import SwiftUI

struct SettingsView: View {
    let companion: Companion
    let leave: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var unlinking = false
    @State private var deleting = false

    var body: some View {
        NavigationStack {
            List {
                if companion.contacts.count > 1 {
                    NavigationLink("Agents") { AgentOrderView(companion: companion) }
                }
                if companion.isExample {
                    Button("Leave the examples") {
                        dismiss()
                        leave()
                    }
                } else {
                    computer
                }
                Section {
                    Link("Privacy policy", destination: privacyPolicy)
                    Button("Delete all chats", role: .destructive) { deleting = true }
                        .confirmationDialog("Delete all chats on this device?", isPresented: $deleting, titleVisibility: .visible) {
                            Button("Delete", role: .destructive) { companion.deleteChats() }
                        }
                } footer: {
                    Text("Version \(appVersion)")
                }
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
        .preferredColorScheme(.dark)
    }

    private var computer: some View {
        Section("Computer") {
            LabeledContent("Connection") { Text(state.0).foregroundStyle(state.1) }
            Button("Unlink computer", role: .destructive) { unlinking = true }
                .confirmationDialog("Unlink this computer?", isPresented: $unlinking, titleVisibility: .visible) {
                    Button("Unlink", role: .destructive) {
                        dismiss()
                        Task { await companion.unpair() }
                    }
                }
        }
    }

    private var state: (String, Color) {
        switch companion.link {
        case .online: ("Connected", .good)
        case .connecting: ("Connecting", .muted)
        case .offline, .unpaired: ("Not connected", .warn)
        }
    }

}

var appVersion: String {
    let info = Bundle.main.infoDictionary
    return "\(info?["CFBundleShortVersionString"] ?? "?") (\(info?["CFBundleVersion"] ?? "?"))"
}

/// The agents in the person's order. The home screen and the widgets follow it.
struct AgentOrderView: View {
    let companion: Companion

    var body: some View {
        List {
            Section {
                ForEach(companion.contacts) { contact in
                    HStack(spacing: 14) {
                        Badge(name: contact.name)
                        Text(contact.name).foregroundStyle(Color.ink)
                    }
                }
                .onMove { companion.move($0, to: $1) }
            } footer: {
                Text("Drag to change the order.")
            }
        }
        .environment(\.editMode, .constant(.active))
        .navigationTitle("Agents")
        .navigationBarTitleDisplayMode(.inline)
    }
}
