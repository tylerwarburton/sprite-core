import OpenComsKit
import UserNotifications

/// Apple shows the push only after this had a look: who wrote, and what. If it finds nothing or takes too long,
/// the push stays "You have a new message."
final class NotifyService: UNNotificationServiceExtension {
    private var work: Task<Void, Never>?
    private var show: (() -> Void)?
    private let lock = NSLock()

    override func didReceive(_ request: UNNotificationRequest, withContentHandler handler: @escaping (UNNotificationContent) -> Void) {
        let group = Bundle.main.object(forInfoDictionaryKey: "OpenComsGroup") as? String
        guard let content = request.content.mutableCopy() as? UNMutableNotificationContent else { return handler(request.content) }
        show = { handler(content) }
        work = Task { @MainActor in
            let notice = await Notice.look(
                computer: KeychainVault("computer", group: group), glance: Glance.vault(group: group), shown: Glance.vault(group: group, "notices.json"))
            guard !Task.isCancelled else { return }
            if let notice {
                (content.title, content.body) = (notice.title, notice.text)
                if let agent = notice.agent {
                    content.threadIdentifier = agent
                    content.userInfo["agent"] = agent
                }
            }
            finish()
        }
    }

    override func serviceExtensionTimeWillExpire() {
        work?.cancel()
        finish()
    }

    /// Apple takes one answer.
    private func finish() {
        let show = lock.withLock {
            defer { self.show = nil }
            return self.show
        }
        show?()
    }
}
