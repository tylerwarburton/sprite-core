import OpenComsKit
import SwiftUI

struct ChatView: View {
    let companion: Companion
    let contact: String
    @State private var draft = ""
    @State private var voice = Voice()
    /// what was typed before the microphone opened
    @State private var typed = ""
    /// The message was spoken, so its answer is read aloud.
    @State private var spoke = false
    @Environment(\.scenePhase) private var phase
    @FocusState private var typing: Bool

    private var question: ChatItem? {
        companion.items.last { $0.agent == contact && !$0.mine }.flatMap { $0.isOpenQuestion() ? $0 : nil }
    }

    var body: some View {
        ScrollView {
            LazyVStack(spacing: 14) {
                ForEach(companion.chat(with: contact)) { ItemView(item: $0, companion: companion, voice: voice) }
                if let words = companion.writing[contact] {
                    Bubble(mine: false) { Text(words).foregroundStyle(Color.muted) }
                }
                if let doing = companion.doing[contact] {
                    HStack(spacing: 8) {
                        ProgressView().controlSize(.small)
                        Text(doing).font(.subheadline).foregroundStyle(Color.muted)
                        Spacer()
                    }
                }
                ForEach(companion.requests.filter { $0.agent == contact }) { RequestCard(request: $0, companion: companion) }
            }
            .padding(16)
            .frame(maxWidth: 760)
            .frame(maxWidth: .infinity)
        }
        .defaultScrollAnchor(.bottom)
        .scrollDismissesKeyboard(.interactively)
        .background(Color.bg)
        .safeAreaInset(edge: .top) {
            VStack(spacing: 0) {
                TroubleLine(companion: companion)
                RequestBanner(requests: companion.requests.filter { $0.agent != contact }, companion: companion)
            }
        }
        .safeAreaInset(edge: .bottom) { bar }
        .navigationTitle(companion.name(of: contact))
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: voice.words) { if voice.listening { draft = Heard.join(typed, voice.words) } }
        .onChange(of: companion.chat(with: contact).last?.id) {
            guard spoke, let last = companion.chat(with: contact).last, !last.mine else { return }
            spoke = false
            if !voice.listening { voice.read(last) }
        }
        .onChange(of: phase) { if phase == .background { quiet() } }
        .onDisappear(perform: quiet)
        .onChange(of: companion.writeTo, initial: true) {
            guard companion.writeTo == contact else { return }
            typing = true
            companion.writeTo = nil
        }
    }

    private var bar: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let problem = voice.problem { Text(problem).font(.footnote).foregroundStyle(Color.warn) }
            row
        }
        .padding(.horizontal, 16).padding(.vertical, 8)
        .frame(maxWidth: 760)
        .frame(maxWidth: .infinity)
        .background(Color.bg)
    }

    private var row: some View {
        HStack(alignment: .bottom, spacing: 10) {
            TextField(voice.listening ? "Listening…" : question == nil ? "Message" : "Your answer", text: $draft, axis: .vertical)
                .lineLimit(1...6)
                .disabled(voice.listening)
                .focused($typing)
                .padding(.horizontal, 16).padding(.vertical, 11)
                .background(Color.card, in: .rect(cornerRadius: 22))
            Button(voice.listening ? "Stop" : "Talk", systemImage: voice.listening ? "stop.fill" : "mic.fill", action: talk)
                .labelStyle(.iconOnly)
                .font(.headline)
                .foregroundStyle(voice.listening ? Color.bg : Color.ink)
                .frame(width: 44, height: 44)
                .background(voice.listening ? Color.bad : Color.card, in: .circle)
            Button("Send", systemImage: "arrow.up", action: send)
                .labelStyle(.iconOnly)
                .font(.headline)
                .foregroundStyle(Color.bg)
                .frame(width: 44, height: 44)
                .background(Color.brand, in: .circle)
                .opacity(empty ? 0.4 : 1)
                .disabled(empty)
                .keyboardShortcut(.return, modifiers: .command)
        }
        .foregroundStyle(Color.ink)
    }

    /// Stopping leaves the words in the field, where they can still be changed.
    private func talk() {
        if voice.listening {
            Task {
                await voice.finish()
                draft = Heard.join(typed, voice.words)
            }
            return
        }
        typing = false
        typed = draft
        spoke = true
        Task { await voice.listen() }
    }

    private func quiet() {
        voice.stop()
        voice.stopReading()
    }

    private var empty: Bool { draft.allSatisfy(\.isWhitespace) }

    private func send() {
        guard voice.listening else {
            companion.send(draft, to: contact)
            draft = ""
            return
        }
        Task {
            await voice.finish()
            companion.send(Heard.join(typed, voice.words), to: contact)
            draft = ""
        }
    }
}

private struct Bubble<Content: View>: View {
    let mine: Bool
    @ViewBuilder let content: Content

    var body: some View {
        HStack {
            if mine { Spacer(minLength: 48) }
            content
                .foregroundStyle(Color.ink)
                .padding(.horizontal, mine ? 16 : 0).padding(.vertical, mine ? 10 : 0)
                .background(mine ? Color.hairline : .clear, in: .rect(cornerRadius: 20))
            if !mine { Spacer(minLength: 0) }
        }
    }
}

private struct ItemView: View {
    let item: ChatItem
    let companion: Companion
    let voice: Voice
    @State private var reporting = false

    var body: some View {
        VStack(alignment: item.mine ? .trailing : .leading, spacing: 8) {
            Bubble(mine: item.mine) {
                if item.mine { Text(item.text).textSelection(.enabled) } else { RichTextView(text: item.text) }
            }
            ForEach(item.files ?? [], id: \.self) { name in
                Label("\(name) (this app can't open files yet)", systemImage: "paperclip").font(.footnote).foregroundStyle(Color.muted)
            }
            if !item.mine && !item.text.isEmpty {
                let reading = voice.reading == item.id
                HStack(spacing: 0) {
                    Button(reading ? "Stop reading" : "Read aloud", systemImage: reading ? "stop.fill" : "speaker.wave.2") {
                        if reading { voice.stopReading() } else { voice.read(item) }
                    }
                    .frame(minWidth: 44, minHeight: 44, alignment: .leading)
                    .contentShape(.rect)
                    Button("Report", systemImage: "flag") { reporting = true }
                        .frame(minWidth: 44, minHeight: 44, alignment: .leading)
                        .contentShape(.rect)
                }
                .labelStyle(.iconOnly)
                .font(.subheadline)
                .foregroundStyle(Color.muted)
                .sheet(isPresented: $reporting) { ReportView(item: item, isExample: companion.isExample) }
            }
            if item.unsent == true {
                Button("Not sent. Try again") { companion.resend(item) }.font(.footnote).foregroundStyle(Color.bad)
            }
            if item.ask != nil { question }
        }
        .frame(maxWidth: .infinity, alignment: item.mine ? .trailing : .leading)
    }

    @ViewBuilder private var question: some View {
        if let answer = item.answer {
            Text("You said: \(answer)").font(.subheadline).foregroundStyle(Color.muted)
        } else if item.isOpenQuestion() {
            ForEach(item.ask?.options ?? [], id: \.self) { option in
                Button(option) { companion.answer(item, option) }.buttonStyle(BigButton(fill: .hairline, words: .ink))
            }
        } else {
            Text("No longer waiting for an answer").font(.subheadline).foregroundStyle(Color.muted)
        }
    }
}
