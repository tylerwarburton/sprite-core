// swift-tools-version: 6.0
import PackageDescription

// Apple's own CryptoKit does the encryption on iPhone and Apple Watch, so the apps need no outside code.
// Linux has no CryptoKit: there, for tests without a Mac, Apple's swift-crypto offers the same functions.
#if os(Linux)
let packages: [Package.Dependency] = [.package(url: "https://github.com/apple/swift-crypto.git", from: "3.0.0")]
let crypto: [Target.Dependency] = [.product(name: "Crypto", package: "swift-crypto")]
#else
let packages: [Package.Dependency] = []
let crypto: [Target.Dependency] = []
#endif

let package = Package(
    name: "OpenComsKit",
    platforms: [.iOS(.v17), .watchOS(.v10), .macOS(.v14)],
    products: [.library(name: "OpenComsKit", targets: ["OpenComsKit"])],
    dependencies: packages,
    targets: [
        .target(name: "OpenComsKit", dependencies: crypto),
        .testTarget(name: "OpenComsKitTests", dependencies: ["OpenComsKit"]),
    ]
)
