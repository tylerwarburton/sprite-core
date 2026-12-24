import Foundation
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif

public enum X1Error: Error, Equatable {
    case badBase64
    case missing(String)
    case noKey
    case unknownEncryption
}

/// End-to-end body encryption, suite "x1" (packages/relay/src/crypto.ts):
///   key  = HKDF-SHA256(X25519(myPriv, peerPub), salt = pairId, info = "opencoms/x1"), 32 bytes
///   body = {"$enc":"x1","n":nonce24,"c":XChaCha20-Poly1305(key, nonce, JSON(body), aad = "v|id|pair|from|type")}
/// Sealed "x1s": ephemeral sender key in "e". Binary values are base64url without padding.
public enum X1 {
    public struct KeyPair: Equatable, Sendable {
        public let priv: String
        public let pub: String
    }

    public static func generateKeyPair() -> KeyPair {
        let k = Curve25519.KeyAgreement.PrivateKey()
        return KeyPair(priv: b64(k.rawRepresentation), pub: b64(k.publicKey.rawRepresentation))
    }

    public static func publicKey(_ priv: String) throws -> String {
        b64(try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: unb64(priv)).publicKey.rawRepresentation)
    }

    public static func deriveKey(myPriv: String, peerPub: String, pair: String) throws -> SymmetricKey {
        let mine = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: unb64(myPriv))
        let theirs = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: unb64(peerPub))
        return try mine.sharedSecretFromKeyAgreement(with: theirs).hkdfDerivedSymmetricKey(
            using: SHA256.self, salt: Data(pair.utf8), sharedInfo: Data("opencoms/x1".utf8), outputByteCount: 32)
    }

    /// Proves to the bridge that the owner of `devicePub` read the QR (SPEC.md §6). `secret` is the QR's `s`,
    /// which the relay never sees, so the relay can't pair a key of its own.
    public static func pairProof(secret: String, pair: String, bridgePub: String, devicePub: String) throws -> String {
        let text = "opencoms/pair1|\(pair)|\(bridgePub)|\(devicePub)"
        let mac = HMAC<SHA256>.authenticationCode(for: Data(text.utf8), using: SymmetricKey(data: try unb64(secret)))
        return b64(Data(mac))
    }

    /// What the relay's MCP endpoint sends. It never speaks for the computer.
    private static let mcpTypes: Set<String> = [MessageType.msgAgent, MessageType.ask, MessageType.mood]

    /// May the phone act on this envelope of an encrypted pairing? Only the computer can make an x1 body. The
    /// relay can make sealed and plain ones, so those count only for what it's meant to send.
    public static func accepts(_ raw: Envelope) -> Bool {
        switch raw.body["$enc"]?.string {
        case "x1": raw.from == Sender.bridge
        case "x1s": raw.from == Sender.mcp && mcpTypes.contains(raw.type)
        default: raw.type.hasPrefix("pair.")
        }
    }

    /// The envelope with its body encrypted.
    public static func seal(_ e: Envelope, key: SymmetricKey) throws -> Envelope {
        var rnd = SystemRandomNumberGenerator()
        let nonce = Data((0..<24).map { _ in UInt8.random(in: .min ... .max, using: &rnd) })
        let c = try encrypt(try OpenComsProtocol.encode(e.body), key: key, nonce: nonce, aad: aad(e))
        var out = e
        out.body = ["$enc": .string("x1"), "n": .string(b64(nonce)), "c": .string(b64(c))]
        return out
    }

    /// The envelope with its x1 (shared key) or x1s (sealed to `myPriv`) body opened. A plain one comes back as
    /// it is: check `accepts` first. Throws when anything was changed on the way.
    public static func open(_ e: Envelope, key: SymmetricKey?, myPriv: String?) throws -> Envelope {
        guard let suite = e.body["$enc"] else { return e }
        func field(_ name: String) throws -> String {
            guard let s = e.body[name]?.string else { throw X1Error.missing(name) }
            return s
        }
        let k: SymmetricKey
        switch suite.string {
        case "x1":
            guard let key else { throw X1Error.noKey }
            k = key
        case "x1s":
            guard let myPriv else { throw X1Error.noKey }
            k = try deriveKey(myPriv: myPriv, peerPub: field("e"), pair: e.pair)
        default:
            throw X1Error.unknownEncryption
        }
        let plain = try decrypt(unb64(field("c")), key: k, nonce: unb64(field("n")), aad: aad(e))
        var out = e
        out.body = try OpenComsProtocol.decode([String: JSONValue].self, from: plain)
        return out
    }

    static func aad(_ e: Envelope) -> Data { Data("\(e.v)|\(e.id)|\(e.pair)|\(e.from)|\(e.type)".utf8) }

    // MARK: XChaCha20-Poly1305. CryptoKit has it only with 12-byte nonces, so HChaCha20 turns the first 16 of
    // our 24 bytes into a key of their own (draft-irtf-cfrg-xchacha), and the other 8 are the nonce.

    static func encrypt(_ plain: Data, key: SymmetricKey, nonce: Data, aad: Data) throws -> Data {
        let (sub, n12) = try split(key, nonce)
        let box = try ChaChaPoly.seal(plain, using: sub, nonce: n12, authenticating: aad)
        return box.ciphertext + box.tag
    }

    static func decrypt(_ sealed: Data, key: SymmetricKey, nonce: Data, aad: Data) throws -> Data {
        let (sub, n12) = try split(key, nonce)
        let box = try ChaChaPoly.SealedBox(combined: Data(n12) + sealed)
        return try ChaChaPoly.open(box, using: sub, authenticating: aad)
    }

    private static func split(_ key: SymmetricKey, _ nonce: Data) throws -> (SymmetricKey, ChaChaPoly.Nonce) {
        guard nonce.count == 24 else { throw X1Error.missing("n") }
        let sub = hchacha20(key: key.withUnsafeBytes { Array($0) }, nonce: Array(nonce.prefix(16)))
        return (SymmetricKey(data: sub), try ChaChaPoly.Nonce(data: Data(count: 4) + nonce.suffix(8)))
    }

    static func hchacha20(key: [UInt8], nonce: [UInt8]) -> [UInt8] {
        precondition(key.count == 32 && nonce.count == 16)
        func words(_ b: [UInt8]) -> [UInt32] {
            stride(from: 0, to: b.count, by: 4).map { i in
                b[i..<i + 4].reversed().reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
            }
        }
        var x: [UInt32] = [0x6170_7865, 0x3320_646e, 0x7962_2d32, 0x6b20_6574] + words(key) + words(nonce)
        func mix(_ a: Int, _ b: Int, _ d: Int, _ by: UInt32) {
            x[a] &+= x[b]
            let v = x[d] ^ x[a]
            x[d] = v << by | v >> (32 - by)
        }
        func quarter(_ a: Int, _ b: Int, _ c: Int, _ d: Int) {
            mix(a, b, d, 16)
            mix(c, d, b, 12)
            mix(a, b, d, 8)
            mix(c, d, b, 7)
        }
        for _ in 0..<10 {
            quarter(0, 4, 8, 12); quarter(1, 5, 9, 13); quarter(2, 6, 10, 14); quarter(3, 7, 11, 15)
            quarter(0, 5, 10, 15); quarter(1, 6, 11, 12); quarter(2, 7, 8, 13); quarter(3, 4, 9, 14)
        }
        return (x[0..<4] + x[12..<16]).flatMap { w in (0..<4).map { UInt8(truncatingIfNeeded: w >> (8 * $0)) } }
    }

    // MARK: base64url without padding

    public static func b64(_ d: Data) -> String {
        d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    public static func unb64(_ s: String) throws -> Data {
        let std = s.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        guard let d = Data(base64Encoded: std + String(repeating: "=", count: (4 - std.count % 4) % 4))
        else { throw X1Error.badBase64 }
        return d
    }
}
