import SwiftUI

/// The same colours as the Android app (Design.kt).
extension Color {
    static let bg = Color(hex: 0x0E1116)
    static let card = Color(hex: 0x181D25)
    static let hairline = Color(hex: 0x262D38)
    static let ink = Color(hex: 0xF3F5F8)
    static let muted = Color(hex: 0x9DA7B6)
    static let good = Color(hex: 0x68D391)
    static let warn = Color(hex: 0xF6AD55)
    static let bad = Color(hex: 0xFC8181)
    static let brand = Color(hex: 0x7DD3FC)

    init(hex: UInt32) {
        self.init(
            red: Double(hex >> 16 & 0xFF) / 255, green: Double(hex >> 8 & 0xFF) / 255, blue: Double(hex & 0xFF) / 255)
    }
}
