import Foundation
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum LinkState: Equatable, Sendable { case unpaired, connecting, online, offline }

/// Why nothing works right now, in words for the person.
public enum Trouble: Error, Equatable, Sendable {
    case noInternet
    /// everyone shares one relay, and it has a limit; `until` in ms, when known
    case relayFull(until: Int64?)
    case relayDown
    /// the relay doesn't know this phone any more
    case forgotten
    /// it went back to a version that can't prove who a message is from (X1.lacksProof)
    case computerOld
    case notACode
    case notEncrypted
    case codeUsed
    case pairingFailed

    public var text: String {
        switch self {
        case .noInternet: "Can't connect. Check your internet."
        case .relayFull(let until?):
            "OpenComs has reached its limit for today. It works again at "
                + Date(timeIntervalSince1970: Double(until) / 1000).formatted(date: .omitted, time: .shortened) + "."
        case .relayFull(nil): "OpenComs is full right now. Try again later."
        case .relayDown: "OpenComs isn't working right now. Try again in a few minutes."
        case .forgotten: "This device isn't paired any more. Unlink the computer, then scan a new code."
        case .computerOld: "Your computer needs an update. Run npx opencoms@latest there."
        case .notACode: "That isn't an OpenComs code."
        case .notEncrypted: "This app needs an encrypted connection. Run npx opencoms without --local or --no-e2e, then scan the new code."
        case .codeUsed: "This code was already used or ran out. Type qr on the computer and scan the new one."
        case .pairingFailed: "Pairing didn't work. Type qr on the computer and scan the new code."
        }
    }

    /// Nil when the answer isn't the relay's own failure.
    static func of(status: Int, body: Data, now: Int64 = .nowMs) -> Trouble? {
        struct Said: Decodable {
            var reason: String?
            var until: Int64?
        }
        let said = try? JSONDecoder().decode(Said.self, from: body)
        if said?.reason == "full" { return .relayFull(until: said?.until.flatMap { $0 > now ? $0 : nil }) }
        // Cloudflare's own page, before the relay is even asked: the day's requests are used up. They count from midnight UTC.
        if status == 429, String(decoding: body, as: UTF8.self).contains("1027") {
            let day: Int64 = 24 * 60 * 60_000
            return .relayFull(until: (now / day + 1) * day)
        }
        return status >= 500 ? .relayDown : nil
    }
}

enum Relay {
    static let address = "https://relay.opencoms.app"
    /// What the same relay was called before. Phones paired there move by themselves.
    static let former = "https://opencoms-relay.tylerw9954.workers.dev"
}

/// The relay's few calls (packages/relay/README.md, "Wire contract").
struct RelayCalls: Sendable {
    struct Answer: Sendable {
        let status: Int
        let body: Data
        var ok: Bool { 200..<300 ~= status }
    }

    let session: URLSession

    static let standard: RelayCalls = {
        let c = URLSessionConfiguration.ephemeral
        // Longer than the quiet between two pings, or it would end a WebSocket on which nobody speaks.
        c.timeoutIntervalForRequest = 120
        return RelayCalls(session: URLSession(configuration: c))
    }()

    func call(_ method: String, _ url: String, token: String? = nil, body: Data? = nil, timeout: TimeInterval = 20) async throws -> Answer {
        guard let u = URL(string: url) else { throw Trouble.notACode }
        var r = URLRequest(url: u, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        r.httpMethod = method
        r.httpBody = body
        if body != nil { r.setValue("application/json", forHTTPHeaderField: "Content-Type") }
        if let token { r.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        let (data, response) = try await session.data(for: r)
        return Answer(status: (response as? HTTPURLResponse)?.statusCode ?? 0, body: data)
    }

    /// The relay forgets this phone. False when it has to be asked again later.
    func leave(_ old: Farewell) async -> Bool {
        let url = "\(old.relayUrl)/v0/pairs/\(old.pair)/leave"
        guard let answer = try? await call("POST", url, token: old.token, body: try OpenComsProtocol.encode(["pushToken": old.push]), timeout: 10) else { return false }
        return Self.hasForgotten(answer)
    }

    /// An older relay doesn't know "leave" yet, which isn't the same as not knowing the pairing.
    static func hasForgotten(_ a: Answer) -> Bool {
        a.ok || a.status == 401 || (a.status == 404 && String(decoding: a.body, as: UTF8.self).contains("unknown pairing"))
    }

    /// Joins the pairing in `link` and shows the computer that this phone read its code.
    func claim(_ link: PairingLink) async throws -> Pairing {
        struct Claimed: Decodable { var deviceToken: String }
        guard let bridgePub = link.bridgePub, let secret = link.secret, let pair = link.pair.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed)
        else { throw Trouble.notEncrypted }
        let keys = X1.generateKeyPair()
        // Before the code is used up: a broken key in it fails here.
        let proof: String
        do { proof = try X1.pairProof(secret: secret, pair: link.pair, bridgePub: bridgePub, devicePub: keys.pub) } catch { throw Trouble.notACode }
        let base = "\(link.relayUrl)/v0/pairs/\(pair)"
        let claim = try OpenComsProtocol.encode(["code": link.code, "devicePub": keys.pub])
        let answer: Answer
        do { answer = try await call("POST", "\(base)/claim", body: claim) } catch is URLError { throw Trouble.noInternet }
        guard answer.ok, let claimed = try? JSONDecoder().decode(Claimed.self, from: answer.body) else {
            if [403, 404].contains(answer.status) { throw Trouble.codeUsed }
            throw Trouble.of(status: answer.status, body: answer.body) ?? .pairingFailed
        }
        let accept = try Envelope(
            MessageType.pairAccept, PairAcceptBody(devicePub: keys.pub, proof: proof), from: Sender.phone, pair: link.pair)
        guard try await post(accept.encode(), to: base, token: claimed.deviceToken) == nil else { throw Trouble.pairingFailed }
        return Pairing(relayUrl: link.relayUrl, pair: link.pair, token: claimed.deviceToken, priv: keys.priv, bridgePub: bridgePub)
    }

    /// The relay's own address, for a pairing that still uses the former one. It is the same relay, so nobody pairs again.
    /// nil: nothing to move, or the relay can't be heard there yet to say that it knows this pairing.
    func newAddress(for p: Pairing) async -> String? {
        await Self.newAddress(for: p) { url, token in try await call("GET", url, token: token, timeout: 6) }
    }

    /// `ask` gets the address and the token. Tests answer for the relay there: watchOS has no URLProtocol for that.
    static func newAddress(for p: Pairing, ask: (String, String) async throws -> Answer) async -> String? {
        struct Known: Decodable { var pair: String }
        guard p.relayUrl == Relay.former,
            let answer = try? await ask("\(Relay.address)/v0/pairs/\(p.pair)", p.token), answer.ok,
            (try? JSONDecoder().decode(Known.self, from: answer.body))?.pair == p.pair
        else { return nil }
        return Relay.address
    }

    /// Up to three times: the computer drops an id it already had. Nil when the relay has it.
    func post(_ envelope: Data, to base: String, token: String) async throws -> Trouble? {
        var trouble = Trouble.noInternet
        for attempt in 1...3 {
            if attempt > 1 { try await Task.sleep(for: .milliseconds(500 * attempt)) }
            guard let answer = try? await call("POST", "\(base)/envelopes", token: token, body: envelope) else { continue }
            if answer.ok { return nil }
            if [401, 403, 404].contains(answer.status) { return .forgotten }
            trouble = Trouble.of(status: answer.status, body: answer.body) ?? .relayDown
            if case .relayFull = trouble { return trouble }
        }
        return trouble
    }
}

/// The phone's side of the relay while the app is open: hears through a WebSocket, or by asking again and again
/// where a WebSocket can't be opened, and sends with ordinary requests.
actor RelayLink {
    enum Event: Sendable {
        case state(LinkState, Trouble?)
        case message(Envelope)
        /// to be kept: from now on the computer has to prove its headers
        case proven
        /// to be kept: the relay's own address
        case moved(String)
    }

    private enum End { case neverOpened, dropped, forgotten }

    private var pairing: Pairing
    private let key: Result<SymmetricKey, any Error>
    private let calls: RelayCalls
    /// Returns once the message is saved: only then the relay may forget it.
    private let on: @Sendable (Event) async -> Void
    private var proven: Bool
    private var state = LinkState.connecting
    private var trouble: Trouble?
    private var loop: Task<Void, Never>?
    private var pausing: Task<Void, Never>?
    private var socket: URLSessionWebSocketTask?
    private var heard = 0
    private var socketFails = 0

    init(_ pairing: Pairing, calls: RelayCalls = .standard, on: @escaping @Sendable (Event) async -> Void) {
        self.pairing = pairing
        self.calls = calls
        self.on = on
        proven = pairing.proven
        key = Result { try X1.deriveKey(myPriv: pairing.priv, peerPub: pairing.bridgePub, pair: pairing.pair) }
    }

    private var base: String { "\(pairing.relayUrl)/v0/pairs/\(pairing.pair)" }

    func start() {
        guard loop == nil else { return }
        loop = Task { await run() }
    }

    /// For good when the app leaves this pairing, or for as long as it's in the background: iOS stops it there anyway.
    func stop() {
        loop?.cancel()
        loop = nil
        pausing?.cancel()
        socket?.cancel(with: .goingAway, reason: nil)
        socket = nil
        state = .connecting
    }

    /// Nil when the relay has it.
    func send(_ e: Envelope) async -> Trouble? {
        do {
            // A connector agent picks its messages up at the relay, which has to read them for that (packages/relay/README.md).
            let wire = Agents.isConnector(e.agent) ? e : try X1.seal(e, key: key.get())
            return try await calls.post(wire.encode(), to: base, token: pairing.token)
        } catch {
            return .relayDown
        }
    }

    /// Where the relay can wake this device. False when it has to be told again later.
    func register(push: String) async -> Bool {
        (try? await calls.call("POST", "\(base)/push-token", token: pairing.token, body: OpenComsProtocol.encode(["token": push])))?.ok == true
    }

    // MARK: Hearing

    private func run() async {
        var wait = 1.0
        var polls = 0
        while !Task.isCancelled {
            if let to = await calls.newAddress(for: pairing) {
                pairing.relayUrl = to
                await on(.moved(to))
            }
            if socketFails < 2 {
                switch await runSocket() {
                case .dropped:
                    socketFails = 0
                    wait = 1
                    await say(.offline, trouble)
                    await pause(0.3)
                case .neverOpened:
                    socketFails += 1
                case .forgotten:
                    await say(.offline, .forgotten)
                    await pause(15)
                }
                continue
            }
            polls += 1
            if polls % 20 == 0 { socketFails = 0 }
            do {
                // The first answer says we're connected, so don't let the relay hold it back for new mail.
                let seconds = state == .online ? 25 : 0
                let answer = try await calls.call("GET", "\(base)/envelopes?wait=\(seconds)", token: pairing.token, timeout: 40)
                if Task.isCancelled { return }
                if [401, 403, 404].contains(answer.status) {
                    await say(.offline, .forgotten)
                    await pause(15)
                    continue
                }
                guard answer.ok else {
                    let t = Trouble.of(status: answer.status, body: answer.body) ?? .relayDown
                    await say(.offline, t)
                    // Everyone's phone asking again and again would keep it full.
                    if case .relayFull = t { await pause(300 * .random(in: 0.75...1.25)) } else { await pause(wait) }
                    wait = min(wait * 2, 30)
                    continue
                }
                await say(.online, trouble == .computerOld ? trouble : nil)
                wait = 1
                struct Mail: Decodable { var envelopes: [JSONValue] }
                var done: [String] = []
                for raw in try JSONDecoder().decode(Mail.self, from: answer.body).envelopes {
                    if let id = await receive(try OpenComsProtocol.encode(raw)) { done.append(id) }
                }
                if !done.isEmpty { _ = try await calls.call("POST", "\(base)/ack", token: pairing.token, body: OpenComsProtocol.encode(["ids": done])) }
            } catch {
                if Task.isCancelled { return }
                await say(.offline, .noInternet)
                await pause(wait)
                wait = min(wait * 2, 30)
            }
        }
    }

    private func runSocket() async -> End {
        guard let url = URL(string: pairing.relayUrl.replacing(#/^http/#, with: "ws") + "/v0/ws") else { return .neverOpened }
        var request = URLRequest(url: url)
        request.setValue("Bearer \(pairing.token)", forHTTPHeaderField: "Authorization")
        let task = calls.session.webSocketTask(with: request)
        task.maximumMessageSize = 1024 * 1024
        socket = task
        task.resume()
        var opened = false
        // Its answer is the first sign that the connection stands, and the way to notice later that it died in silence.
        let pinging = Task {
            while !Task.isCancelled {
                let before = heard
                try? await task.send(.string(#"{"ctl":"ping"}"#))
                try await Task.sleep(for: .seconds(10))
                if heard == before { task.cancel(with: .goingAway, reason: nil) }
                try await Task.sleep(for: .seconds(35))
            }
        }
        defer {
            pinging.cancel()
            task.cancel(with: .goingAway, reason: nil)
            if socket === task { socket = nil }
        }
        while !Task.isCancelled {
            let frame: Data
            do {
                switch try await task.receive() {
                case .string(let s): frame = Data(s.utf8)
                case .data(let d): frame = d
                @unknown default: continue
                }
            } catch {
                let status = (task.response as? HTTPURLResponse)?.statusCode
                if [4001, 4401].contains(task.closeCode.rawValue) || status == 401 || status == 403 { return .forgotten }
                return opened ? .dropped : .neverOpened
            }
            heard += 1
            if !opened {
                opened = true
                await say(.online, trouble == .computerOld ? trouble : nil)
            }
            if (try? JSONDecoder().decode([String: JSONValue].self, from: frame))?["ctl"] != nil { continue }
            if let id = await receive(frame) { try? await task.send(.string(#"{"ctl":"ack","ids":["\#(id)"]}"#)) }
        }
        return .dropped
    }

    /// Returns the id to acknowledge, or nil when it can't be read at all.
    private func receive(_ data: Data) async -> String? {
        // The id goes back into JSON by hand, so it has to be one of ours.
        guard let raw = try? Envelope.decode(data), raw.id.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || "_-.:".contains($0)) }) else { return nil }
        guard X1.accepts(raw), let key = try? key.get(), let e = try? X1.open(raw, key: key, myPriv: pairing.priv) else { return raw.id }
        if X1.proves(raw) {
            if !proven {
                proven = true
                await on(.proven)
            }
            if trouble == .computerOld { await say(state, nil) }
        } else if X1.lacksProof(raw, proven: proven) {
            await say(state, .computerOld)
            return raw.id
        }
        await on(.message(e))
        return raw.id
    }

    private func say(_ s: LinkState, _ t: Trouble?) async {
        if Task.isCancelled || (s == state && t == trouble) { return }
        state = s
        trouble = t
        await on(.state(s, t))
    }

    private func pause(_ seconds: Double) async {
        let t = Task<Void, Never> { try? await Task.sleep(for: .seconds(seconds)) }
        pausing = t
        await t.value
        pausing = nil
    }

    /// The app came to the front or the network is back: don't sit out a pause.
    func nudge() {
        socketFails = 0
        pausing?.cancel()
        start()
    }
}
