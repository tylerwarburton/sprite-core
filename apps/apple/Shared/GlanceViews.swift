import OpenComsKit
import SwiftUI
import WidgetKit

extension Glance {
    /// The folder both the app and its widgets can read.
    static let shared = vault(group: Bundle.main.object(forInfoDictionaryKey: "OpenComsGroup") as? String)
}

/// The colours to draw in. A widget that lost its background (StandBy) or takes the person's own tint can't use a light card's.
struct Look {
    var ink: Color
    var muted: Color
    var accent: Color
    var onAccent: Color

    init(_ brand: Brand, whole: Bool) {
        ink = whole ? Color(hex: brand.ink) : .primary
        muted = whole ? Color(hex: brand.muted) : .secondary
        accent = whole ? Color(hex: brand.accent) : .primary
        onAccent = whole ? Color(hex: brand.card) : .black
    }
}

/// An AI's letters in its own colour.
struct Letters: View {
    let agent: Glance.Agent
    var size: CGFloat
    @Environment(\.widgetRenderingMode) private var mode

    var body: some View {
        let color = Color(hex: agent.brand.color)
        Text(agent.brand.letters)
            .font(.system(size: size * (agent.brand.letters.count > 2 ? 0.3 : 0.4), weight: .semibold))
            .foregroundStyle(mode == .fullColor ? Color(hex: Brand.onColor) : .primary)
            .frame(width: size, height: size)
            // With a tint, every colour turns into one: the circle has to be faint for the letters to show.
            .background(mode == .fullColor ? color : color.opacity(0.25), in: .circle)
            .opacity(agent.online ? 1 : 0.45)
            .overlay(alignment: .topTrailing) {
                if agent.isNew {
                    Circle().fill(Color.brand).stroke(Color.bg, lineWidth: 2)
                        .frame(width: size * 0.28, height: size * 0.28)
                        .widgetAccentable()
                }
            }
    }
}

/// The last thing an AI said, or what needs the person's OK.
struct LatestView: View {
    /// nil: the app hasn't written anything the widget can read
    let glance: Glance?
    let now: Date
    var small = false
    @Environment(\.widgetRenderingMode) private var mode
    @Environment(\.showsWidgetContainerBackground) private var hasCard

    static func agent(_ glance: Glance?) -> Glance.Agent? {
        guard let glance else { return nil }
        return glance.requests.first.map { r in glance.agent(r.agent) ?? .init(id: "", name: r.name, kind: r.agent, online: true, isNew: false) } ?? glance.main
    }

    static func link(_ glance: Glance?) -> URL? {
        agent(glance).flatMap { $0.id.isEmpty ? nil : Glance.link(to: $0.id, writing: glance?.requests.isEmpty == true && glance?.latest == nil) }
    }

    var body: some View {
        if let glance, let agent = Self.agent(glance) {
            let look = Look(agent.brand, whole: mode == .fullColor && hasCard)
            let request = glance.requests.first
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 10) {
                    Letters(agent: agent, size: small ? 28 : 32)
                    Text(agent.name).font(.headline).foregroundStyle(look.ink).lineLimit(1)
                    if !small, request == nil, let at = glance.latest?.at {
                        Text(time(at)).font(.subheadline).foregroundStyle(look.muted).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    if !small, request == nil, !agent.id.isEmpty {
                        Link(destination: Glance.link(to: agent.id, writing: true)) {
                            Image(systemName: "square.and.pencil").font(.headline).foregroundStyle(look.onAccent)
                                .frame(width: 40, height: 40).background(look.accent, in: .circle)
                        }
                        .accessibilityLabel("Write to \(agent.name)")
                    }
                }
                if let request {
                    Text("Needs your OK").font(.subheadline.weight(.semibold)).foregroundStyle(look.accent).widgetAccentable()
                    Text(request.title).font(.body).foregroundStyle(look.ink).lineLimit(small ? 3 : 2).privacySensitive()
                } else if let latest = glance.latest {
                    Text(latest.text).font(small ? .subheadline : .body).foregroundStyle(look.ink).privacySensitive()
                } else {
                    Text("Say hello").font(.body).foregroundStyle(look.muted)
                }
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        } else {
            OpenApp()
        }
    }

    private func time(_ at: Int64) -> String {
        let date = Date(timeIntervalSince1970: Double(at) / 1000)
        let today = Calendar.current.isDate(date, inSameDayAs: now)
        return today ? date.formatted(date: .omitted, time: .shortened) : date.formatted(.dateTime.month(.abbreviated).day())
    }
}

/// Everyone, one tap away.
struct AgentsView: View {
    let glance: Glance?

    var body: some View {
        if let glance, !glance.agents.isEmpty {
            let shown = Array(glance.agents.prefix(10))
            // One row with names, or two without.
            let named = shown.count <= 5
            let columns = Array(repeating: GridItem(.flexible(), spacing: 4), count: named ? shown.count : (shown.count + 1) / 2)
            LazyVGrid(columns: columns, spacing: 14) {
                ForEach(shown) { agent in
                    Link(destination: Glance.link(to: agent.id, writing: !agent.isNew)) {
                        VStack(spacing: 8) {
                            Letters(agent: agent, size: 50)
                            if named { Text(agent.name).font(.caption).foregroundStyle(Color.ink).lineLimit(1).minimumScaleFactor(0.8) }
                        }
                    }
                    .accessibilityLabel(agent.isNew ? "\(agent.name), new message" : agent.name)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            OpenApp()
        }
    }
}

/// One AI, chosen by the person.
struct OneView: View {
    let agent: Glance.Agent?
    @Environment(\.widgetRenderingMode) private var mode
    @Environment(\.showsWidgetContainerBackground) private var hasCard

    var body: some View {
        if let agent {
            let look = Look(agent.brand, whole: mode == .fullColor && hasCard)
            VStack(alignment: .leading) {
                Letters(agent: agent, size: 54)
                Spacer(minLength: 0)
                HStack {
                    Text(agent.name).font(.headline).foregroundStyle(look.ink).lineLimit(2).minimumScaleFactor(0.8)
                    Spacer(minLength: 4)
                    Image(systemName: "square.and.pencil").font(.headline).foregroundStyle(look.accent).widgetAccentable()
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        } else {
            OpenApp()
        }
    }
}

/// Nothing to show yet, or the app was built without the shared folder: a tap still opens it.
struct OpenApp: View {
    var body: some View {
        VStack(spacing: 8) {
            Image(systemName: "waveform.circle.fill").font(.system(size: 38)).foregroundStyle(Color.brand).widgetAccentable()
            Text("Open OpenComs").font(.subheadline.weight(.semibold)).foregroundStyle(Color.ink)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
