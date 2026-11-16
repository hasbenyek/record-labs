import SwiftUI
import WidgetKit
import CoreImage

/// The Home screen widget, like Android's: the song playing (or the last one played),
/// its artwork, up to three lyric lines (the one being sung first) and previous /
/// play-pause / next. The app writes what it shows (IosWidget.kt) and reloads it.
@main
struct RecordLabsWidgets: WidgetBundle {
    var body: some Widget {
        NowPlayingWidget()
    }
}

struct NowPlayingWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "RecordLabsNowPlaying", provider: NowPlayingProvider()) { entry in
            NowPlayingWidgetView(entry: entry)
        }
        .configurationDisplayName("Now Playing")
        .description("The song playing in Record Labs, its lyrics and the playback buttons.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
        .contentMarginsDisabledIfAvailable()
    }
}

// MARK: - Data

/// nowplaying.json, written by the app.
struct NowPlayingState: Decodable {
    var trackId: String?
    var title: String?
    var artist: String?
    var playing: Bool?
    var lyrics: [String]?
    var firstActive: Bool?
    var artwork: String?
    var appOpen: Bool?
}

struct NowPlayingEntry: TimelineEntry {
    let date: Date
    let title: String?
    let artist: String
    let playing: Bool
    let lyrics: [String]
    let firstActive: Bool
    let artwork: UIImage?
    let color: Color
    /// The app is running with its player: the buttons work in place (iOS 17); else they open the app.
    let appOpen: Bool

    static let defaultColor = Color(red: 0x2A / 255.0, green: 0x2A / 255.0, blue: 0x2E / 255.0)

    static let preview = NowPlayingEntry(
        date: Date(), title: "Record Labs", artist: "Nothing played yet", playing: false,
        lyrics: [], firstActive: false, artwork: nil, color: defaultColor, appOpen: false
    )

    static func load() -> NowPlayingEntry {
        guard let file = WidgetShared.nowPlayingFile,
              let data = try? Data(contentsOf: file),
              let state = try? JSONDecoder().decode(NowPlayingState.self, from: data),
              let title = state.title else {
            return NowPlayingEntry(
                date: Date(), title: nil, artist: "Nothing played yet", playing: false,
                lyrics: [], firstActive: false, artwork: nil, color: defaultColor,
                appOpen: false
            )
        }
        var image: UIImage?
        if let name = state.artwork, let folder = WidgetShared.folder {
            image = UIImage(contentsOfFile: folder.appendingPathComponent(name).path)
        }
        let open = state.appOpen ?? false
        return NowPlayingEntry(
            date: Date(),
            title: title,
            artist: state.artist ?? "",
            playing: (state.playing ?? false) && open,
            lyrics: Array((state.lyrics ?? []).prefix(3)),
            firstActive: state.firstActive ?? false,
            artwork: image,
            color: image.map(cardColor) ?? defaultColor,
            appOpen: open
        )
    }

    /// The artwork's average colour, darkened so white text stays readable (as Android).
    private static func cardColor(_ image: UIImage) -> Color {
        guard let input = CIImage(image: image),
              let filter = CIFilter(name: "CIAreaAverage", parameters: [
                  kCIInputImageKey: input,
                  kCIInputExtentKey: CIVector(cgRect: input.extent),
              ]),
              let output = filter.outputImage else { return defaultColor }
        var pixel = [UInt8](repeating: 0, count: 4)
        CIContext(options: [.workingColorSpace: NSNull()]).render(
            output, toBitmap: &pixel, rowBytes: 4,
            bounds: CGRect(x: 0, y: 0, width: 1, height: 1),
            format: .RGBA8, colorSpace: nil
        )
        var hue: CGFloat = 0, saturation: CGFloat = 0, brightness: CGFloat = 0, alpha: CGFloat = 0
        UIColor(red: CGFloat(pixel[0]) / 255, green: CGFloat(pixel[1]) / 255, blue: CGFloat(pixel[2]) / 255, alpha: 1)
            .getHue(&hue, saturation: &saturation, brightness: &brightness, alpha: &alpha)
        let s = min(saturation * 0.85, 0.75)
        let b = min(max(brightness * 0.55, 0.14), 0.38)
        return Color(UIColor(hue: hue, saturation: s, brightness: b, alpha: 1))
    }
}

struct NowPlayingProvider: TimelineProvider {
    func placeholder(in context: Context) -> NowPlayingEntry { .preview }

    func getSnapshot(in context: Context, completion: @escaping (NowPlayingEntry) -> Void) {
        completion(context.isPreview ? .preview : .load())
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<NowPlayingEntry>) -> Void) {
        // The app asks for a new drawing whenever the song, its state or the lyric line changes.
        completion(Timeline(entries: [.load()], policy: .never))
    }
}

// MARK: - Views

struct NowPlayingWidgetView: View {
    let entry: NowPlayingEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        content
            .widgetURL(URL(string: "recordlabs://widget"))
            .widgetBackground(entry.color)
    }

    @ViewBuilder
    private var content: some View {
        switch family {
        case .systemSmall: small
        case .systemLarge: large
        default: medium
        }
    }

    // Artwork and play / pause on top, the song below.
    private var small: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .top) {
                ArtworkView(image: entry.artwork, size: 56)
                Spacer(minLength: 4)
                PlaybackButton(command: "play_pause", entry: entry, size: 40)
            }
            Spacer(minLength: 6)
            SongText(entry: entry, titleSize: 15, artistSize: 12)
        }
        .padding(14)
    }

    // The song and the buttons on top, three lyric lines below.
    private var medium: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                ArtworkView(image: entry.artwork, size: 50)
                SongText(entry: entry, titleSize: 15, artistSize: 12)
                Spacer(minLength: 2)
                HStack(spacing: 6) {
                    PlaybackButton(command: "previous", entry: entry, size: 32)
                    PlaybackButton(command: "play_pause", entry: entry, size: 38)
                    PlaybackButton(command: "next", entry: entry, size: 32)
                }
            }
            LyricsView(entry: entry, size: 13)
        }
        .padding(.horizontal, 15)
        .padding(.vertical, 13)
    }

    // As the Android widget: the song, the lyrics in the middle, the buttons below.
    private var large: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                ArtworkView(image: entry.artwork, size: 64)
                SongText(entry: entry, titleSize: 17, artistSize: 14)
                Spacer(minLength: 0)
            }
            LyricsView(entry: entry, size: 17)
                .frame(maxHeight: .infinity, alignment: .leading)
            HStack(spacing: 26) {
                Spacer()
                PlaybackButton(command: "previous", entry: entry, size: 44)
                PlaybackButton(command: "play_pause", entry: entry, size: 54)
                PlaybackButton(command: "next", entry: entry, size: 44)
                Spacer()
            }
        }
        .padding(16)
    }
}

struct ArtworkView: View {
    let image: UIImage?
    let size: CGFloat

    var body: some View {
        // Rounded corners like the app's artwork (12 on 56).
        let shape = RoundedRectangle(cornerRadius: size * 12 / 56, style: .continuous)
        Group {
            if let image {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                ZStack {
                    Color.white.opacity(0.12)
                    Image(systemName: "music.note")
                        .font(.system(size: size * 0.4, weight: .semibold))
                        .foregroundColor(.white.opacity(0.7))
                }
            }
        }
        .frame(width: size, height: size)
        .clipShape(shape)
    }
}

struct SongText: View {
    let entry: NowPlayingEntry
    let titleSize: CGFloat
    let artistSize: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(entry.title ?? "Record Labs")
                .font(.system(size: titleSize, weight: .bold))
                .foregroundColor(.white)
                .lineLimit(1)
            Text(entry.title == nil ? "Nothing played yet" : entry.artist)
                .font(.system(size: artistSize))
                .foregroundColor(.white.opacity(0.7))
                .lineLimit(1)
        }
    }
}

/// The line being sung in white, the next ones dimmed.
struct LyricsView: View {
    let entry: NowPlayingEntry
    let size: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            ForEach(Array(entry.lyrics.enumerated()), id: \.offset) { index, line in
                Text(line)
                    .font(.system(size: size, weight: index == 0 && entry.firstActive ? .semibold : .regular))
                    .foregroundColor(index == 0 && entry.firstActive ? .white : .white.opacity(0.59))
                    .lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct PlaybackButton: View {
    let command: String
    let entry: NowPlayingEntry
    let size: CGFloat

    private var symbol: String {
        switch command {
        case "previous": return "backward.fill"
        case "next": return "forward.fill"
        default: return entry.playing ? "pause.fill" : "play.fill"
        }
    }

    private var isPlay: Bool { command == "play_pause" }

    private var face: some View {
        ZStack {
            Circle().fill(isPlay ? Color.white : Color.white.opacity(0.14))
            Image(systemName: symbol)
                .font(.system(size: size * (isPlay ? 0.4 : 0.38), weight: .bold))
                .foregroundColor(isPlay ? .black : .white)
                // The play triangle looks centred a little to the right.
                .offset(x: isPlay && !entry.playing ? size * 0.03 : 0)
        }
        .frame(width: size, height: size)
    }

    var body: some View {
        if #available(iOS 17.0, *) {
            if entry.appOpen {
                Button(intent: WidgetPlaybackIntent(command: command)) { face }
                    .buttonStyle(.plain)
            } else {
                opensApp
            }
        } else {
            opensApp
        }
    }

    /// The app is closed (or iOS 16 and older): the button opens it, and it plays once
    /// its last song is back.
    private var opensApp: some View {
        Link(destination: URL(string: "recordlabs://widget/\(isPlay ? (entry.playing ? "pause" : "play") : command)")!) { face }
    }
}

// MARK: - iOS 17 / older

extension View {
    @ViewBuilder
    func widgetBackground(_ color: Color) -> some View {
        let background = ZStack {
            color
            // The scrim of the Android widget: a little darker towards the bottom.
            LinearGradient(colors: [.clear, .black.opacity(0.25)], startPoint: .top, endPoint: .bottom)
        }
        if #available(iOS 17.0, *) {
            containerBackground(for: .widget) { background }
        } else {
            self.background(background)
        }
    }
}

extension WidgetConfiguration {
    func contentMarginsDisabledIfAvailable() -> some WidgetConfiguration {
        if #available(iOSApplicationExtension 17.0, *) {
            return self.contentMarginsDisabled()
        } else {
            return self
        }
    }
}

// MARK: - Buttons pressed in the widget

/// When iOS runs a button's intent here (in the widget) instead of in the app: the
/// command is left in the App Group's folder for the app, which is called. If the app
/// does not take it (it is not running), the buttons open the app from now on.
enum WidgetCommandRunner {
    static func run(_ command: String) async {
        guard let file = WidgetShared.commandFile else { return }
        let message: [String: Any] = ["command": command, "time": Date().timeIntervalSince1970]
        guard let data = try? JSONSerialization.data(withJSONObject: message),
              (try? data.write(to: file, options: .atomic)) != nil else { return }
        CFNotificationCenterPostNotification(
            CFNotificationCenterGetDarwinNotifyCenter(),
            CFNotificationName(WidgetShared.commandNotification as CFString),
            nil, nil, true
        )
        try? await Task.sleep(nanoseconds: 1_200_000_000)
        guard FileManager.default.fileExists(atPath: file.path) else { return }
        // Not taken: the app is closed.
        try? FileManager.default.removeItem(at: file)
        markAppClosed()
    }

    private static func markAppClosed() {
        guard let file = WidgetShared.nowPlayingFile,
              let data = try? Data(contentsOf: file),
              var state = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
        state["appOpen"] = false
        state["playing"] = false
        if let updated = try? JSONSerialization.data(withJSONObject: state) {
            try? updated.write(to: file, options: .atomic)
        }
    }
}
