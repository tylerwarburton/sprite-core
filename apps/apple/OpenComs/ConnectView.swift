import AVFoundation
import OpenComsKit
import SwiftUI

/// The first screen: join the computer.
struct ConnectView: View {
    let companion: Companion
    /// opens the app with made-up agents
    let lookAround: () -> Void
    @State private var scanning = false
    @State private var busy = false
    @State private var problem: String?
    /// a good code, until the person agrees to where their words go
    @State private var found: PairingLink?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("OpenComs").font(.largeTitle.bold())
                    Text("Talk to the AIs on your computer.").foregroundStyle(Color.muted)
                }
                Step(number: 1, title: "On your computer, run") {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("npx opencoms").font(.title3.monospaced()).textSelection(.enabled)
                        Text("On Windows: npx.cmd opencoms").font(.footnote).foregroundStyle(Color.muted)
                    }
                }
                Step(number: 2, title: "Scan the code it shows") {
                    VStack(spacing: 12) {
                        if ScannerView.works {
                            Button("Scan code", systemImage: "qrcode.viewfinder", action: scan).buttonStyle(BigButton())
                        } else {
                            Text("Open the Camera app and point it at the code.").foregroundStyle(Color.muted)
                                .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        // Apple's own button may read the clipboard without a question each time.
                        PasteButton(payloadType: String.self) { texts in
                            Task { @MainActor in check(texts.first ?? "") }
                        }
                        .buttonBorderShape(.capsule)
                        Text("or paste the link below the code").font(.footnote).foregroundStyle(Color.muted)
                    }
                }
                if busy { ProgressView("Connecting…").frame(maxWidth: .infinity) }
                if let problem { Text(problem).foregroundStyle(Color.bad) }
                VStack(alignment: .leading, spacing: 0) {
                    Button("No computer here? Look around", action: lookAround).fontWeight(.semibold).frame(minHeight: 44)
                    Link("Privacy policy", destination: privacyPolicy).frame(minHeight: 44)
                }
                .font(.subheadline)
                .foregroundStyle(Color.brand)
            }
            .padding(24)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .disabled(busy)
        .foregroundStyle(Color.ink)
        .background(Color.bg)
        .connects($found, pair)
        .sheet(isPresented: $scanning) {
            NavigationStack {
                ScannerView { text in
                    scanning = false
                    check(text)
                }
                .ignoresSafeArea()
                .toolbar { Button("Cancel") { scanning = false } }
            }
        }
    }

    private func scan() {
        Task {
            scanning = await AVCaptureDevice.requestAccess(for: .video)
            problem = scanning ? nil : "Allow the camera in Settings > Apps > OpenComs, or paste the link."
        }
    }

    private func check(_ text: String) {
        problem = nil
        do throws(Trouble) { found = try companion.check(text) } catch { problem = error.text }
    }

    private func pair(_ link: PairingLink) {
        guard !busy else { return }
        busy = true
        problem = nil
        Task {
            do throws(Trouble) { try await companion.pair(link) } catch { problem = error.text }
            busy = false
        }
    }
}

let privacyPolicy = URL(string: "https://opencoms.app/privacy/")!

extension View {
    /// Nothing is connected, and nothing sent to an AI company, before the person says yes to this.
    func connects(_ link: Binding<PairingLink?>, _ connect: @escaping (PairingLink) -> Void) -> some View {
        alert("Connect to this computer?", isPresented: Binding(get: { link.wrappedValue != nil }, set: { if !$0 { link.wrappedValue = nil } }), presenting: link.wrappedValue) { new in
            Button("Agree and connect") { connect(new) }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("What you write and say goes to your computer. From there it goes to the company of the AI you pick, such as Anthropic, OpenAI, Google or xAI.\n\nOnly connect with a code you just made on your own computer. It takes the place of a computer you connected before.")
        }
    }
}

private struct Step<Content: View>: View {
    let number: Int
    let title: String
    @ViewBuilder let content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text("\(number). \(title)").font(.headline)
            content
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.card, in: .rect(cornerRadius: 20))
    }
}
