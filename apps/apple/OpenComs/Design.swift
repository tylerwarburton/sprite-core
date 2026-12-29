import SwiftUI

/// The one thing to do on a screen.
struct BigButton: ButtonStyle {
    var fill = Color.brand
    var words = Color.bg
    @Environment(\.isEnabled) private var enabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.headline)
            .frame(maxWidth: .infinity, minHeight: 50)
            .foregroundStyle(words)
            .background(fill, in: .rect(cornerRadius: 16))
            .opacity(!enabled ? 0.4 : configuration.isPressed ? 0.7 : 1)
    }
}

/// Initials, not a logo: most companies haven't said yes to theirs in an Apple app (characters/logos).
struct Badge: View {
    let name: String

    var body: some View {
        Text(name.split(separator: " ").prefix(2).map { String($0.prefix(1)) }.joined().uppercased())
            .font(.headline)
            .foregroundStyle(Color.ink)
            .frame(width: 42, height: 42)
            .background(Color.muted.opacity(0.25), in: .circle)
            .accessibilityHidden(true)
    }
}
