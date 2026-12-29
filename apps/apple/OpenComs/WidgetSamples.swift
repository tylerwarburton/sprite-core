#if DEBUG && targetEnvironment(simulator)
import OpenComsKit
import SwiftUI

/// Every home screen widget at its size on an iPhone, for a picture in CI, which can't put one on the home screen.
struct WidgetSamples: View {
    private let glance = Glance.sample
    private var asking: Glance {
        Glance(agents: glance.agents, latest: glance.latest, requests: [.init(agent: "grok", name: "Grok", title: "Send an email to Sam", expiresAt: .max)])
    }
    private var many: Glance {
        let more = ["openclaw", "copilot", "hermes"].map { Glance.Agent(id: $0, name: $0.capitalized, kind: $0, online: $0 != "copilot", isNew: false) }
        return Glance(agents: glance.agents + more)
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                card(LatestView(glance: glance, now: .now), LatestView.agent(glance))
                card(LatestView(glance: asking, now: .now), LatestView.agent(asking))
                card(AgentsView(glance: glance), nil)
                card(AgentsView(glance: many), nil)
                HStack(spacing: 12) {
                    card(OneView(agent: glance.agents[0]), glance.agents[0], width: 158)
                    card(OneView(agent: glance.agents[1]), glance.agents[1], width: 158)
                }
                HStack(spacing: 12) {
                    card(LatestView(glance: glance, now: .now, small: true), LatestView.agent(glance), width: 158)
                    card(OneView(agent: nil), nil, width: 158)
                }
            }
            .padding(.vertical, 12)
            .frame(maxWidth: .infinity)
        }
        .scaleEffect(0.8, anchor: .top)
        .background(Color(hex: 0x3A2C66).ignoresSafeArea())
    }

    private func card(_ view: some View, _ agent: Glance.Agent?, width: CGFloat = 338) -> some View {
        view.padding(16).frame(width: width, height: 158)
            .background(agent.map { Color(hex: $0.brand.card) } ?? .bg, in: .rect(cornerRadius: 24))
    }
}
#endif
