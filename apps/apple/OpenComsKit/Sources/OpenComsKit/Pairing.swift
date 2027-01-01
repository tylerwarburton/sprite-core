import Foundation
#if canImport(Security)
import Security
#endif

/// The computer this phone is paired with. It holds keys: keep it in the Keychain and out of every log.
public struct Pairing: Codable, Equatable, Sendable {
    public var relayUrl: String
    public var pair: String
    public var token: String
    public var priv: String
    public var bridgePub: String
    /// the computer has proved a header (X1.lacksProof)
    public var proven = false
}

/// A pairing this phone left. Its relay still knows the phone until it hears so.
struct Farewell: Codable, Equatable, Sendable {
    var relayUrl: String
    var pair: String
    var token: String
}

/// One place to keep one thing. nil: nothing is there.
public protocol Vault: Sendable {
    func read() -> Data?
    func write(_ data: Data?)
}

/// A file only this app can read, locked until the phone was unlocked once after starting. It stays out of backups.
public struct FileVault: Vault {
    let url: URL

    private static var folder: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("OpenComs", isDirectory: true)
    }

    public init(_ name: String) { self.init(url: Self.folder.appendingPathComponent(name)) }

    /// True once after an install. iOS deletes the app's files with the app, but not what it has in the Keychain.
    public static func isNewInstall() -> Bool { isNew(folder) }

    static func isNew(_ folder: URL) -> Bool {
        if FileManager.default.fileExists(atPath: folder.path) { return false }
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return true
    }

    init(url: URL) { self.url = url }

    public func read() -> Data? { try? Data(contentsOf: url) }

    public func write(_ data: Data?) {
        guard let data else {
            try? FileManager.default.removeItem(at: url)
            return
        }
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        #if os(iOS) || os(watchOS)
        try? data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try? data.write(to: url, options: .atomic)
        #endif
        #if canImport(Darwin)
        // Each time: writing makes a new file, and the mark doesn't move along.
        var (file, mark) = (url, URLResourceValues())
        mark.isExcludedFromBackup = true
        try? file.setResourceValues(mark)
        #endif
    }
}

#if canImport(Security)
/// The Keychain of this device. What is in it never goes into a backup for another one.
public struct KeychainVault: Vault {
    private let name: String

    public init(_ name: String) { self.name = name }

    private var item: [CFString: Any] {
        [kSecClass: kSecClassGenericPassword, kSecAttrService: "OpenComs", kSecAttrAccount: name]
    }

    public func read() -> Data? {
        var found: CFTypeRef?
        let query = item.merging([kSecReturnData: true, kSecMatchLimit: kSecMatchLimitOne]) { $1 }
        return SecItemCopyMatching(query as CFDictionary, &found) == errSecSuccess ? found as? Data : nil
    }

    public func write(_ data: Data?) {
        guard let data else {
            SecItemDelete(item as CFDictionary)
            return
        }
        let value: [CFString: Any] = [
            kSecValueData: data, kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        if SecItemUpdate(item as CFDictionary, value as CFDictionary) == errSecItemNotFound {
            SecItemAdd(item.merging(value) { $1 } as CFDictionary, nil)
        }
    }
}
#endif
