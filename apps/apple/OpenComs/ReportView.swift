import OpenComsKit
import SwiftUI

/// Tells the project about a bad answer.
struct ReportView: View {
    let item: ChatItem
    /// A made-up answer: there is nothing to look into, so nothing is sent.
    let isExample: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var reason: Report.Reason?
    @State private var note = ""
    @State private var busy = false
    @State private var sent = false
    @State private var problem: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Reason", selection: $reason) {
                        ForEach(Report.Reason.allCases) { Text($0.label).tag(Optional($0)) }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }
                Section {
                    TextField("Anything to add?", text: $note, axis: .vertical).lineLimit(2...6)
                } footer: {
                    Text(problem ?? "We get this answer, your reason and your note. Not who you are.").foregroundStyle(problem == nil ? Color.muted : Color.bad)
                }
            }
            .disabled(busy)
            .navigationTitle("What's wrong with it?")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Send", action: send).disabled(reason == nil || busy) }
            }
            .alert(isExample ? "This is an example, so nothing was sent" : "Thanks, we got it", isPresented: $sent) { Button("Done") { dismiss() } }
        }
        .preferredColorScheme(.dark)
    }

    private func send() {
        guard let reason else { return }
        if isExample {
            sent = true
            return
        }
        busy = true
        Task {
            problem = await Report(item, reason: reason, note: note, app: "iOS \(appVersion)").send()
            (busy, sent) = (false, problem == nil)
        }
    }
}
