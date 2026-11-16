import SwiftUI
import WidgetKit
import RecordLabsShared

/// The iPhone app: the shared Record Labs app (Compose, from Kotlin) full screen.
@main
struct RecordLabsApp: App {
    @Environment(\.scenePhase) private var scenePhase

    init() {
        // The Home screen widget (IosWidget.kt): what it shows, and its buttons.
        IosWidgetBridge.shared.install(reloader: WidgetReloadBridge())
        WidgetCommandRunner.listen()
        WidgetReloadBridge.checkWidgets()
    }

    var body: some Scene {
        WindowGroup {
            SharedAppView()
                .ignoresSafeArea()
                .preferredColorScheme(.dark)
                // A widget button that opened the app (recordlabs://widget/<command>).
                .onOpenURL { url in
                    IosWidgetBridge.shared.openedWith(url: url.absoluteString)
                }
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active { WidgetReloadBridge.checkWidgets() }
        }
    }
}

struct SharedAppView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

/// WidgetCenter for the Kotlin side (it is a Swift-only API).
final class WidgetReloadBridge: NSObject, WidgetReloader {
    func reloadWidgets() {
        WidgetCenter.shared.reloadAllTimelines()
    }

    /// Whether a widget is on the Home screen (lyrics are looked up for it only then).
    static func checkWidgets() {
        WidgetCenter.shared.getCurrentConfigurations { result in
            let onScreen = ((try? result.get()) ?? []).contains { $0.kind == "RecordLabsNowPlaying" }
            DispatchQueue.main.async {
                IosWidgetBridge.shared.setWidgetOnScreen(onScreen: onScreen)
            }
        }
    }
}

/// The widget's buttons, in the app.
enum WidgetCommandRunner {
    /// A button's intent, run by iOS in the app's process.
    static func run(_ command: String) async {
        await MainActor.run {
            _ = IosWidgetBridge.shared.command(name: command)
        }
    }

    /// A button pressed while iOS ran its intent in the widget instead: the widget leaves
    /// the command in the App Group's folder and calls (Darwin notification).
    static func listen() {
        CFNotificationCenterAddObserver(
            CFNotificationCenterGetDarwinNotifyCenter(),
            nil,
            { _, _, _, _, _ in
                DispatchQueue.main.async { WidgetCommandRunner.takeCommand() }
            },
            WidgetShared.commandNotification as CFString,
            nil,
            .deliverImmediately
        )
    }

    static func takeCommand() {
        guard let file = WidgetShared.commandFile,
              let data = try? Data(contentsOf: file),
              let message = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let command = message["command"] as? String else { return }
        try? FileManager.default.removeItem(at: file)
        let time = message["time"] as? Double ?? 0
        // Only a fresh press (not one left from before the app was opened).
        guard Date().timeIntervalSince1970 - time < 10 else { return }
        _ = IosWidgetBridge.shared.command(name: command)
    }
}
