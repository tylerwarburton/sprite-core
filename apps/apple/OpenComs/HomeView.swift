import OpenComsKit
import SwiftUI

/// Everyone to talk to. On an iPad the chat stands beside it.
struct HomeView: View {
    @Bindable var companion: Companion
    /// out of the made-up agents, back to the first screen
    var leave: () -> Void = {}
    @State private var settings = false

    var body: some View {
        NavigationSplitView {
            List(selection: $companion.showing) {
                ForEach(companion.contacts) { contact in
                    NavigationLink(value: contact.id) { Row(contact: contact, companion: companion) }
                        .listRowBackground(companion.showing == contact.id ? Color.hairline : Color.card)
                }
                .onMove { companion.move($0, to: $1) }
            }
            .scrollContentBackground(.hidden)
            .background(Color.bg)
            .overlay { if companion.contacts.isEmpty { Nobody(companion: companion) } }
            .safeAreaInset(edge: .top) {
                VStack(spacing: 0) {
                    TroubleLine(companion: companion)
                    if companion.isExample {
                        Button("These are examples. Connect your computer", action: leave)
                            .font(.subheadline.weight(.semibold)).foregroundStyle(Color.brand)
                            .frame(maxWidth: .infinity, minHeight: 44).background(Color.bg)
                    }
                    // Anyone in the list says so in their own row.
                    RequestBanner(requests: companion.requests.filter { r in !companion.contacts.contains { $0.id == r.agent } }, companion: companion)
                }
            }
            .refreshable { companion.refresh() }
            .navigationTitle("OpenComs")
            .toolbar {
                Button("Settings", systemImage: "gearshape") { settings = true }
            }
        } detail: {
            if let contact = companion.showing {
                ChatView(companion: companion, contact: contact).id(contact)
            } else {
                Text("Pick an AI").foregroundStyle(Color.muted).frame(maxWidth: .infinity, maxHeight: .infinity).background(Color.bg)
            }
        }
        .sheet(isPresented: $settings) { SettingsView(companion: companion, leave: leave) }
    }
}

extension Companion {
    func move(_ from: IndexSet, to: Int) {
        var ids = contacts.map(\.id)
        ids.move(fromOffsets: from, toOffset: to)
        arrange(ids)
    }
}

private struct Row: View {
    let contact: Contact
    let companion: Companion

    var body: some View {
        HStack(spacing: 14) {
            Badge(name: contact.name).opacity(contact.online ? 1 : 0.5)
            VStack(alignment: .leading, spacing: 3) {
                Text(contact.name).font(.headline).foregroundStyle(Color.ink)
                Text(line).font(.subheadline).foregroundStyle(asks ? Color.warn : Color.muted).lineLimit(1)
            }
            Spacer(minLength: 0)
            if companion.unread.contains(contact.id) {
                Circle().fill(Color.brand).frame(width: 10, height: 10).accessibilityLabel("New message")
            }
        }
        .padding(.vertical, 4)
    }

    private var asks: Bool { companion.requests.contains { $0.agent == contact.id } }

    private var line: String {
        if asks { return "Needs your OK" }
        if let doing = companion.doing[contact.id] { return doing }
        return companion.items.last { $0.agent == contact.id }?.text ?? (contact.online ? "Ready" : "Not running")
    }
}

private struct Nobody: View {
    let companion: Companion

    var body: some View {
        VStack(spacing: 10) {
            if companion.link == .online {
                Text("No AI found yet").font(.headline).foregroundStyle(Color.ink)
                Text("On your computer, stop OpenComs, run npx opencoms link claude, then start it again.")
            } else {
                ProgressView()
                Text("Connecting to your computer")
            }
        }
        .font(.subheadline)
        .foregroundStyle(Color.muted)
        .multilineTextAlignment(.center)
        .padding(32)
    }
}

/// One line while something is wrong, and nothing otherwise.
struct TroubleLine: View {
    let companion: Companion

    var body: some View {
        if let trouble = companion.trouble {
            Text(trouble.text).font(.footnote).foregroundStyle(Color.warn).multilineTextAlignment(.center)
                .frame(maxWidth: .infinity).padding(.horizontal, 20).padding(.vertical, 8).background(Color.bg)
        }
    }
}
