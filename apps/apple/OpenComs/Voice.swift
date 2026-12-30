import AVFoundation
import Observation
import OpenComsKit
import Speech

/// Talking instead of typing, and answers read aloud: with what comes with every iPhone and iPad, so it needs no account
/// and costs nothing.
@MainActor @Observable
final class Voice {
    /// what is being said, while the microphone is open
    private(set) var words = ""
    private(set) var listening = false
    /// the answer that is being read aloud
    private(set) var reading: String?
    private(set) var problem: String?

    @ObservationIgnored private var heard = Heard()
    @ObservationIgnored private var recognizer: SFSpeechRecognizer?
    @ObservationIgnored private var task: SFSpeechRecognitionTask?
    @ObservationIgnored private var engine: AVAudioEngine?
    @ObservationIgnored private let sink = Sink()
    /// Told apart from an earlier recognizer's, whose last words may still come.
    @ObservationIgnored private var turn = 0
    @ObservationIgnored private var failures = 0
    @ObservationIgnored private var finishing = false
    /// Speech stays on the device where Apple's model for the language is there.
    @ObservationIgnored private var onDevice = true
    @ObservationIgnored private lazy var reader = Reader { [weak self] in self?.finishedReading($0) }

    // MARK: Listening

    func listen() async {
        guard !listening else { return }
        stopReading()
        (problem, words, heard, failures) = (nil, "", Heard(), 0)
        guard await Self.mayRecognize(), await AVAudioApplication.requestRecordPermission() else {
            problem = "Allow the microphone and speech recognition for OpenComs in the Settings app."
            return
        }
        // A second tap while the question was open.
        guard !listening else { return }
        guard let recognizer = SFSpeechRecognizer() ?? SFSpeechRecognizer(locale: Locale(identifier: "en-US")), recognizer.isAvailable else {
            problem = "Speech recognition isn't available right now. Check your internet, then try again."
            return
        }
        self.recognizer = recognizer
        onDevice = recognizer.supportsOnDeviceRecognition
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.record, mode: .measurement, options: .duckOthers)
            try session.setActive(true, options: .notifyOthersOnDeactivation)
            let engine = AVAudioEngine()
            self.engine = engine
            guard Self.tap(engine, into: sink) else { throw CocoaError(.featureUnsupported) }
            recognize(with: recognizer)
            engine.prepare()
            try engine.start()
            listening = true
        } catch {
            end()
            problem = "The microphone is busy. Close other apps that use it."
        }
    }

    /// Closes the microphone and waits a moment for the last words.
    func finish() async {
        guard listening, !finishing else { return }
        finishing = true
        closeMicrophone()
        for _ in 0..<40 where finishing { try? await Task.sleep(for: .milliseconds(50)) }
        if listening { end() }
    }

    /// Closes the microphone at once. The words so far stay.
    func stop() {
        guard listening else { return }
        end()
    }

    private func closeMicrophone() {
        engine?.inputNode.removeTap(onBus: 0)
        engine?.stop()
        engine = nil
        sink.use(nil)
    }

    private func end() {
        turn += 1
        finishing = false
        closeMicrophone()
        task?.cancel()
        task = nil
        listening = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func recognize(with recognizer: SFSpeechRecognizer) {
        turn += 1
        let mine = turn
        let request = SFSpeechAudioBufferRecognitionRequest()
        request.shouldReportPartialResults = true
        request.addsPunctuation = true
        request.requiresOnDeviceRecognition = onDevice
        sink.use(request)
        task = Self.start(recognizer, request) { [weak self] news in
            Task { @MainActor in self?.hear(news, from: mine) }
        }
    }

    private func hear(_ news: News, from: Int) {
        guard from == turn else { return }
        if let text = news.text {
            failures = 0
            heard.add(text, pause: news.pause)
            words = heard.words
        }
        guard news.over, let recognizer else { return }
        if finishing { return end() }
        // It ends itself after about a minute, or when nobody spoke. The person decides when a message is over.
        heard.keep()
        if news.failed { failures += 1 }
        if failures < 3 {
            if news.failed { onDevice = false }
            recognize(with: recognizer)
        } else {
            end()
            if words.isEmpty { problem = "Your device couldn't write that down. Check its internet, then try again." }
        }
    }

    // What Apple calls on its own threads must not belong to the main one.

    private struct News: Sendable {
        var text: String?
        var pause = false
        var over = false
        var failed = false
    }

    private nonisolated static func start(
        _ recognizer: SFSpeechRecognizer, _ request: SFSpeechRecognitionRequest, _ tell: @escaping @Sendable (News) -> Void
    ) -> SFSpeechRecognitionTask {
        recognizer.recognitionTask(with: request) { result, error in
            tell(News(
                text: result?.bestTranscription.formattedString, pause: result?.speechRecognitionMetadata != nil,
                over: error != nil || result?.isFinal == true, failed: error != nil))
        }
    }

    private nonisolated static func tap(_ engine: AVAudioEngine, into sink: Sink) -> Bool {
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        guard format.sampleRate > 0, format.channelCount > 0 else { return false }
        input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in sink.add(buffer) }
        return true
    }

    private nonisolated static func mayRecognize() async -> Bool {
        await withCheckedContinuation { done in
            SFSpeechRecognizer.requestAuthorization { done.resume(returning: $0 == .authorized) }
        }
    }

    /// The sound goes to whichever recognizer listens now.
    private final class Sink: @unchecked Sendable {
        private let lock = NSLock()
        private var request: SFSpeechAudioBufferRecognitionRequest?

        func use(_ next: SFSpeechAudioBufferRecognitionRequest?) {
            lock.lock()
            defer { lock.unlock() }
            request?.endAudio()
            request = next
        }

        func add(_ buffer: AVAudioPCMBuffer) {
            lock.lock()
            defer { lock.unlock() }
            request?.append(buffer)
        }
    }

    // MARK: Reading aloud

    func read(_ item: ChatItem) {
        stop()
        stopReading()
        let text = Spoken.plain(item.text).replacing("• ", with: "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        // Not silenced by the mute switch: the person asked for it.
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio, options: .duckOthers)
        try? AVAudioSession.sharedInstance().setActive(true)
        reading = item.id
        reader.read(text)
    }

    func stopReading() {
        guard reading != nil else { return }
        reading = nil
        reader.stop()
        rest()
    }

    private func finishedReading(_ last: Bool) {
        guard last, reading != nil else { return }
        reading = nil
        rest()
    }

    private func rest() {
        if !listening { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
    }

    @MainActor
    private final class Reader: NSObject, AVSpeechSynthesizerDelegate {
        private let synthesizer = AVSpeechSynthesizer()
        private let onEnd: (Bool) -> Void
        private var now: ObjectIdentifier?

        init(onEnd: @escaping (Bool) -> Void) {
            self.onEnd = onEnd
            super.init()
            synthesizer.delegate = self
        }

        func read(_ text: String) {
            let utterance = AVSpeechUtterance(string: text)
            now = ObjectIdentifier(utterance)
            synthesizer.speak(utterance)
        }

        func stop() {
            now = nil
            synthesizer.stopSpeaking(at: .immediate)
        }

        nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
            let id = ObjectIdentifier(utterance)
            Task { @MainActor in self.onEnd(id == self.now) }
        }
    }
}
