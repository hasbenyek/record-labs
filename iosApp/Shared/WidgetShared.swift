import Foundation
import AppIntents

/// What the app and its Home screen widget share (this file is in both targets).
enum WidgetShared {
    /// The App Group whose folder holds nowplaying.json and the artwork (see IosWidget.kt).
    static let appGroup = "group.com.recordlabs.ios"
    /// Posted by the widget when one of its buttons was pressed (Darwin notification).
    static let commandNotification = "com.recordlabs.ios.widget-command"

    static var folder: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup)
    }

    static var nowPlayingFile: URL? { folder?.appendingPathComponent("nowplaying.json") }
    static var commandFile: URL? { folder?.appendingPathComponent("command.json") }
}

/// A widget button: previous, play / pause or next. Runs in the app (an audio playback
/// intent), so the song changes without opening the app.
@available(iOS 17.0, *)
struct WidgetPlaybackIntent: AudioPlaybackIntent {
    static var title: LocalizedStringResource = "Record Labs playback"
    static var isDiscoverable: Bool = false

    @Parameter(title: "Command")
    var command: String

    init() {
        command = "play_pause"
    }

    init(command: String) {
        self.command = command
    }

    func perform() async throws -> some IntentResult {
        await WidgetCommandRunner.run(command)
        return .result()
    }
}
