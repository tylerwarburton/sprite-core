import OpenComsKit
import SwiftUI
import UserNotifications

/// Apple's pushes, which wake the device while the app is closed. Only a build with Apple's permission for them has this
/// (`OPENCOMS_PUSH` in Config.xcconfig): a free Apple account doesn't get it, and everything else works without.
@MainActor
final class Notifications: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    static let canWake = Bundle.main.object(forInfoDictionaryKey: "OpenComsPush") as? String == "YES"

    /// Where Apple reaches this device.
    var onAddress: (String) -> Void = { _ in } { didSet { if let address { onAddress(address) } } }
    /// The person tapped a notification: whose chat to open.
    var onTap: (String) -> Void = { _ in } { didSet { if let tapped { onTap(tapped) } } }
    private var address: String?
    private var tapped: String?

    func application(_ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    /// Asks the person the first time. Apple's address can change, so it is asked for each time the app opens.
    func turnOn() async {
        guard Self.canWake, (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])) == true else { return }
        UIApplication.shared.registerForRemoteNotifications()
    }

    /// What they said is on the screen now.
    func clear() { UNUserNotificationCenter.current().removeAllDeliveredNotifications() }

    func application(_ application: UIApplication, didRegisterForRemoteNotificationsWithDeviceToken token: Data) {
        let new = "apns:" + token.map { String(format: "%02x", $0) }.joined()
        address = new
        onAddress(new)
    }

    /// The app is open and shows the message itself.
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions { [] }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        guard let agent = response.notification.request.content.userInfo["agent"] as? String else { return }
        await open(agent)
    }

    private func open(_ agent: String) {
        tapped = agent
        onTap(agent)
    }
}
