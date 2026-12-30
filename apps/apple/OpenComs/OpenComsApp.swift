import Network
@_spi(Tests) import OpenComsKit
import SwiftUI
import WidgetKit

@main
struct OpenComsApp: App {
    @State private var companion = Companion(secrets: KeychainVault("computer"), chats: FileVault("chats.json"))
    /// A code that arrived from outside: the Camera app, or a link. The person has to say yes to it.
    @State private var offered: PairingLink?
    @State private var refused: String?
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            Group {
                #if DEBUG && targetEnvironment(simulator)
                if ProcessInfo.processInfo.environment["OPENCOMS_WIDGETS"] != nil {
                    WidgetSamples()
                } else if let list = ProcessInfo.processInfo.environment["OPENCOMS_AGENTS"] {
                    NavigationStack { AgentOrderView(companion: companion) }.task {
                        if let e = try? JSONDecoder().decode(Envelope.self, from: Data(list.utf8)) { companion.receive(e) }
                    }
                } else {
                    start
                }
                #else
                start
                #endif
            }
            .tint(.brand)
            .preferredColorScheme(.dark)
            .environment(\.openURL, OpenURLAction { RichBlock.opens($0) ? .systemAction : .discarded })
            .onOpenURL { url in
                if companion.open(url) { return }
                do throws(Trouble) { offered = try companion.check(url.absoluteString) } catch { refused = error.text }
            }
            .alert("Connect to this computer?", isPresented: Binding(get: { offered != nil }, set: { if !$0 { offered = nil } }), presenting: offered) { link in
                Button("Connect") { pair(link) }
                Button("Cancel", role: .cancel) {}
            } message: { _ in
                Text("Only if you just made this code on your own computer. It takes the place of a computer you connected before.")
            }
            .alert("Not connected", isPresented: Binding(get: { refused != nil }, set: { if !$0 { refused = nil } }), presenting: refused) { _ in
                Button("OK") {}
            } message: { why in
                Text(why)
            }
            .task { await watchNetwork() }
            .onChange(of: companion.glance, initial: true) { _, glance in
                guard let shared = Glance.shared else { return }
                glance.keep(in: shared)
                WidgetCenter.shared.reloadAllTimelines()
            }
            #if DEBUG && targetEnvironment(simulator)
            .task { await followScript() }
            #endif
        }
        .onChange(of: phase, initial: true) {
            switch phase {
            case .active: companion.activate()
            case .background: companion.deactivate()
            default: break
            }
        }
    }

    @ViewBuilder private var start: some View {
        if companion.link == .unpaired { ConnectView(companion: companion) } else { HomeView(companion: companion) }
    }

    private func pair(_ link: PairingLink) {
        Task {
            do throws(Trouble) { try await companion.pair(link, deviceName: UIDevice.current.model) } catch { refused = error.text }
        }
    }

    /// Back in reach: connect now instead of at the next try.
    private func watchNetwork() async {
        for await path in NWPathMonitor() where path.status == .satisfied && phase == .active { companion.activate() }
    }

    #if DEBUG && targetEnvironment(simulator)
    /// For ci/apple.sh, which can't tap: pair with the computer program on the same Mac, and say something.
    private func followScript() async {
        guard let text = ProcessInfo.processInfo.environment["OPENCOMS_LINK"] else { return }
        companion.allowsPlainHttp = true
        companion.showsTestAgent = true
        do throws(Trouble) { try await companion.pair(companion.check(text), deviceName: "Simulator") } catch { refused = error.text }
        guard let said = ProcessInfo.processInfo.environment["OPENCOMS_SAY"] else { return }
        while !companion.contacts.contains(where: { $0.id == "echo" }) { try? await Task.sleep(for: .milliseconds(200)) }
        companion.showing = "echo"
        companion.send(said, to: "echo")
        // A request for a picture of it: the echo agent never asks for anything.
        guard let request = ProcessInfo.processInfo.environment["OPENCOMS_REQUEST"] else { return }
        while companion.items.last?.mine != false { try? await Task.sleep(for: .milliseconds(200)) }
        if let e = try? JSONDecoder().decode(Envelope.self, from: Data(request.utf8)) { companion.receive(e) }
    }
    #endif
}
