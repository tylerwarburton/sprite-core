import Foundation

public enum PairingLinkError: Error, Equatable {
    case notAPairingLink
    case missing(String)
}

/// The QR's `opencoms://pair?r=&p=&c=&k=&e=&s=` (SPEC.md §6). `secret` is for the computer only: never send it.
public struct PairingLink: Equatable, Sendable {
    public let relayUrl: String
    public let pair: String
    public let code: String
    public let bridgePub: String?
    public let secure: Bool
    public let secret: String?

    public init(_ text: String) throws {
        guard let u = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines)),
            u.scheme?.lowercased() == "opencoms", u.host == "pair"
        else { throw PairingLinkError.notAPairingLink }
        func value(_ name: String) -> String? { u.queryItems?.first { $0.name == name }?.value }
        func need(_ name: String) throws -> String {
            guard let v = value(name), !v.isEmpty else { throw PairingLinkError.missing(name) }
            return v
        }
        var url = try need("r")
        while url.hasSuffix("/") { url.removeLast() }
        relayUrl = url
        pair = try need("p")
        code = try need("c")
        bridgePub = value("k")
        secure = value("e") != "0"
        secret = value("s")
    }

    /// Everything is encrypted on its way, and the computer can tell this phone from anyone else's. The Apple
    /// apps take no other pairing: no older bridge ever worked with them, so there is nothing to stay open for.
    public var isEncrypted: Bool {
        secure && relayUrl.lowercased().hasPrefix("https://") && bridgePub?.isEmpty == false && secret?.isEmpty == false
    }
}
