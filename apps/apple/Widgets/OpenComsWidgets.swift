import AppIntents
import OpenComsKit
import SwiftUI
import WidgetKit

@main
struct OpenComsWidgets: WidgetBundle {
    var body: some Widget {
        LatestWidget()
        AgentsWidget()
        OneWidget()
    }
}

struct Moment: TimelineEntry {
    var date: Date
    var glance: Glance?
    /// only the widget for one AI has it
    var agent: Glance.Agent?

    /// Now, when a request runs out, and at midnight, when a time turns into a date. The app asks for everything else.
    static func timeline(_ glance: Glance?, agent: Glance.Agent? = nil, now: Date = .now) -> Timeline<Moment> {
        let midnight = Calendar.current.startOfDay(for: now.addingTimeInterval(86_400))
        let ends = (glance?.requests ?? []).map { Date(timeIntervalSince1970: Double($0.expiresAt) / 1000) }.filter { $0 > now }
        let moments = ([now, midnight] + ends).sorted().map { date in
            Moment(date: date, glance: glance?.at(Int64(date.timeIntervalSince1970 * 1000)), agent: agent)
        }
        return Timeline(entries: moments, policy: .never)
    }
}

struct Watcher: TimelineProvider {
    func placeholder(in context: Context) -> Moment { Moment(date: .now, glance: .sample) }

    func getSnapshot(in context: Context, completion: @escaping (Moment) -> Void) {
        let glance = Glance.read(from: Glance.shared)
        completion(Moment(date: .now, glance: context.isPreview && glance?.agents.isEmpty != false ? .sample : glance?.at(.nowMs)))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<Moment>) -> Void) {
        completion(Moment.timeline(Glance.read(from: Glance.shared)))
    }
}

struct LatestWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "latest", provider: Watcher()) { moment in
            LatestFace(moment: moment)
                .containerBackground(for: .widget) { LatestView.agent(moment.glance).map { Color(hex: $0.brand.card) } ?? .bg }
                .widgetURL(LatestView.link(moment.glance))
        }
        .configurationDisplayName("Latest")
        .description("The last message, or what needs your OK.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular, .accessoryCircular, .accessoryInline])
    }
}

private struct LatestFace: View {
    let moment: Moment
    @Environment(\.widgetFamily) private var family

    var body: some View {
        let glance = moment.glance
        switch family {
        case .accessoryCircular:
            let waiting = glance?.waiting ?? 0
            ZStack {
                AccessoryWidgetBackground()
                if waiting == 0 {
                    Image(systemName: "waveform").font(.title2)
                } else {
                    VStack(spacing: -2) {
                        Text("\(waiting)").font(.title2.weight(.semibold))
                        Text("new").font(.caption2)
                    }
                }
            }
            .accessibilityElement()
            .accessibilityLabel(waiting == 0 ? "OpenComs" : "\(waiting) new in OpenComs")
        case .accessoryInline:
            Text(line(glance))
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 0) {
                Text(LatestView.agent(glance)?.name ?? "OpenComs").font(.headline).widgetAccentable()
                if let request = glance?.requests.first {
                    Text("Needs your OK")
                    Text(request.title).foregroundStyle(.secondary).lineLimit(1).privacySensitive()
                } else {
                    Text(glance?.latest?.text ?? "Say hello").foregroundStyle(.secondary).lineLimit(2).privacySensitive()
                }
            }
            .font(.subheadline)
            .frame(maxWidth: .infinity, alignment: .leading)
        default:
            LatestView(glance: glance, now: moment.date, small: family == .systemSmall)
        }
    }

    private func line(_ glance: Glance?) -> String {
        guard let glance, glance.waiting > 0 else { return "OpenComs" }
        return glance.requests.first.map { "\($0.name) needs your OK" } ?? "\(glance.waiting) new"
    }
}

struct AgentsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "agents", provider: Watcher()) { moment in
            AgentsView(glance: moment.glance).containerBackground(Color.bg, for: .widget)
        }
        .configurationDisplayName("Your AIs")
        .description("Tap one to write to it.")
        .supportedFamilies([.systemMedium])
    }
}

// MARK: One AI

struct AgentChoice: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "AI"
    static let defaultQuery = AgentChoices()
    var id: String
    var name: String
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}

struct AgentChoices: EntityQuery {
    private var all: [AgentChoice] { (Glance.read(from: Glance.shared)?.agents ?? []).map { AgentChoice(id: $0.id, name: $0.name) } }

    func entities(for ids: [String]) async throws -> [AgentChoice] { all.filter { ids.contains($0.id) } }
    func suggestedEntities() async throws -> [AgentChoice] { all }
}

struct PickAgent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Pick an AI"
    @Parameter(title: "AI") var agent: AgentChoice?
}

struct OneProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> Moment { Moment(date: .now, glance: .sample, agent: Glance.sample.agents[0]) }

    func snapshot(for pick: PickAgent, in context: Context) async -> Moment {
        let glance = Glance.read(from: Glance.shared)
        return Moment(date: .now, glance: glance, agent: chosen(pick, glance) ?? (context.isPreview ? Glance.sample.agents[0] : nil))
    }

    func timeline(for pick: PickAgent, in context: Context) async -> Timeline<Moment> {
        let glance = Glance.read(from: Glance.shared)
        return Moment.timeline(glance, agent: chosen(pick, glance))
    }

    /// Nothing picked yet: the first one, so the widget works at once.
    private func chosen(_ pick: PickAgent, _ glance: Glance?) -> Glance.Agent? {
        guard let id = pick.agent?.id else { return glance?.agents.first }
        return glance?.agent(id)
    }
}

struct OneWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: "one", intent: PickAgent.self, provider: OneProvider()) { moment in
            OneFace(agent: moment.agent)
                .containerBackground(for: .widget) { moment.agent.map { Color(hex: $0.brand.card) } ?? .bg }
                .widgetURL(moment.agent.map { Glance.link(to: $0.id, writing: !$0.isNew) })
        }
        .configurationDisplayName("One AI")
        .description("One tap to your favorite.")
        .supportedFamilies([.systemSmall, .accessoryCircular])
    }
}

private struct OneFace: View {
    let agent: Glance.Agent?
    @Environment(\.widgetFamily) private var family

    var body: some View {
        if family == .accessoryCircular {
            ZStack {
                AccessoryWidgetBackground()
                if let agent { Text(agent.brand.letters).font(.headline).minimumScaleFactor(0.6).padding(6) } else { Image(systemName: "waveform").font(.title2) }
            }
            .accessibilityElement()
            .accessibilityLabel(agent.map { "Write to \($0.name)" } ?? "OpenComs")
        } else {
            OneView(agent: agent)
        }
    }
}
