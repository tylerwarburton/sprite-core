import AVFoundation
import OpenComsKit
import SwiftUI

/// The first screen: join the computer.
struct ConnectView: View {
    let companion: Companion
    @State private var scanning = false
    @State private var busy = false
    @State private var problem: String?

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
                            Task { @MainActor in pair(texts.first ?? "") }
                        }
                        .buttonBorderShape(.capsule)
                        Text("or paste the link below the code").font(.footnote).foregroundStyle(Color.muted)
                    }
                }
                if busy { ProgressView("Connecting…").frame(maxWidth: .infinity) }
                if let problem { Text(problem).foregroundStyle(Color.bad) }
                Text("What you write goes to your computer, and from there to the AI you picked.").font(.footnote).foregroundStyle(Color.muted)
            }
            .padding(24)
            .frame(maxWidth: 520)
            .frame(maxWidth: .infinity)
        }
        .disabled(busy)
        .foregroundStyle(Color.ink)
        .background(Color.bg)
        .sheet(isPresented: $scanning) {
            NavigationStack {
                ScannerView { text in
                    scanning = false
                    pair(text)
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

    private func pair(_ text: String) {
        guard !busy else { return }
        busy = true
        problem = nil
        Task {
            do throws(Trouble) { try await companion.pair(companion.check(text)) } catch { problem = error.text }
            busy = false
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
