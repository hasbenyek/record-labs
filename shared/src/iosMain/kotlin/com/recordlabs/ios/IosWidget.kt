@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.recordlabs.ios

import com.recordlabs.desktop.NowPlayingFeed
import com.recordlabs.desktop.NowPlayingInfo
import com.recordlabs.desktop.data.Track
import com.recordlabs.desktop.data.iosMediaCommandHandler
import com.recordlabs.desktop.data.iosPlayerTrackId
import com.recordlabs.desktop.platform.File
import com.recordlabs.desktop.platform.atomicReplace
import com.recordlabs.desktop.platform.currentTimeMillis
import com.recordlabs.desktop.platform.toByteArray
import kotlinx.cinterop.useContents
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.dataWithContentsOfURL
import platform.UIKit.UIApplicationWillTerminateNotification
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue

/**
 * Reloads the Home screen widgets (WidgetCenter is Swift only, so the app gives this
 * from Swift: iosApp/RecordLabsApp.swift).
 */
interface WidgetReloader {
    fun reloadWidgets()
}

/**
 * The iPhone's Home screen widget (iosApp/RecordLabsWidget), like Android's: the song
 * playing (or the last one played), its artwork, up to three lyric lines (the one being
 * sung first) and previous / play-pause / next.
 *
 * The app writes what the widget shows to the App Group's folder (nowplaying.json and
 * artwork.jpg, shared with the widget extension) and asks WidgetKit to draw it again.
 * The widget's buttons (iOS 17) run [command] in the app; with the app closed (or before
 * iOS 17) they open the app, which plays once its last song is back (as Android).
 *
 * Without the App Group (a signing that leaves it out) nothing is written: the widget
 * then only opens the app.
 */
object IosWidgetBridge {
    const val APP_GROUP = "group.com.recordlabs.ios"
    private const val ARTWORK_SIDE = 300.0

    private var reloader: WidgetReloader? = null
    private var installed = false
    /** At least one widget is on the Home screen (lyrics are looked up only then). */
    private var widgetOnScreen = false

    private var last: NowPlayingInfo? = null
    private var appOpen = false
    private var lastWritten: String? = null
    private var artworkFor: String? = null
    private var artworkLoading: String? = null

    /** The App Group's folder (null when the app was signed without the App Group). */
    private val folder: File? by lazy {
        NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(APP_GROUP)?.path?.let { File(it) }
    }

    /** Called once by the app (Swift) when it starts. */
    fun install(reloader: WidgetReloader) {
        this.reloader = reloader
        if (installed) return
        installed = true
        NowPlayingFeed.lyricsWanted = { widgetOnScreen }
        NowPlayingFeed.sink = { info -> onMain { fromWindow(info) } }
        // Swiped away: the widget shows the song as paused, and its buttons open the app.
        NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationWillTerminateNotification, null, NSOperationQueue.mainQueue,
        ) { _ -> markClosed() }
    }

    /** The app (Swift) found whether a widget is on the Home screen. */
    fun setWidgetOnScreen(onScreen: Boolean) {
        val added = onScreen && !widgetOnScreen
        widgetOnScreen = onScreen
        // A widget was just added: the app sends the lyrics too now.
        if (added) onMain { NowPlayingFeed.requestRefresh() }
    }

    /**
     * A widget button ("play_pause", "next", "previous"). True when the app's player took
     * it; false when the app's window is not running (opened in the background just for
     * this): the widget's buttons then open the app.
     */
    fun command(name: String): Boolean {
        val handler = iosMediaCommandHandler()
        if (handler == null) {
            markClosed()
            return false
        }
        handler(name)
        return true
    }

    /** A widget button opened the app (Link, recordlabs://widget/<command>): runs once the song is back. */
    fun openedWith(url: String) {
        val command = url.substringAfter("recordlabs://widget", "").trim('/').ifBlank { return }
        if (command !in setOf("play", "pause", "play_pause", "next", "previous")) return
        val handler = iosMediaCommandHandler()
        // The app was already running with a song: at once; otherwise after its last song is back.
        if (handler != null && last != null) handler(command) else NowPlayingFeed.pendingCommand = command
    }

    /** The app's player is gone: the song shows as paused, and the buttons open the app. */
    private fun markClosed() {
        appOpen = false
        val current = last
        if (current != null) {
            last = current.copy(isPlaying = false)
            write(force = true)
            return
        }
        // Started in the background just for a widget button: the song written before stays.
        val root = folder ?: return
        runCatching {
            val file = File(root, "nowplaying.json")
            if (!file.isFile) return
            val text = file.readText()
            val closed = text.replace("\"appOpen\":true", "\"appOpen\":false").replace("\"playing\":true", "\"playing\":false")
            if (closed != text) {
                val temporary = File(root, "nowplaying.json.tmp")
                temporary.writeText(closed)
                atomicReplace(temporary, file)
                reloader?.reloadWidgets()
            }
        }
    }

    /** The app's window: the song, playing or not, and its lyric lines. */
    private fun fromWindow(info: NowPlayingInfo) {
        // A late report of the song before (the player has already moved on).
        val playing = iosPlayerTrackId()
        if (playing != null && playing != info.trackId) return
        appOpen = true
        if (info == last) return
        last = info
        write(force = false)
    }

    /**
     * The player itself (it also runs while the app's window is paused in the background):
     * a song that changed there shows at once, its lyrics come with the window's next report.
     */
    internal fun fromPlayer(track: Track?, isPlaying: Boolean) {
        if (!installed || track == null || track.id.startsWith("pending:")) return
        val current = last
        val info = if (current != null && current.trackId == track.id) {
            if (current.isPlaying == isPlaying) return
            current.copy(isPlaying = isPlaying)
        } else {
            NowPlayingInfo(track.id, track.title, track.artist, track.artworkUrl, isPlaying, emptyList(), false)
        }
        appOpen = true
        last = info
        write(force = false)
    }

    private fun write(force: Boolean) {
        val root = folder ?: return
        val info = last
        val artworkUrl = info?.artworkUrl
        val artworkName = artworkUrl?.takeIf { it == artworkFor }?.let { "artwork-${artworkKey(it)}.jpg" }
        val json = buildJsonObject {
            if (info != null) {
                put("trackId", info.trackId)
                put("title", info.title)
                put("artist", info.artist)
                put("playing", info.isPlaying && appOpen)
                put("lyrics", JsonArray(info.lyrics.map(::JsonPrimitive)))
                put("firstActive", info.firstLineActive)
                put("artwork", artworkName)
            }
            put("appOpen", appOpen)
        }.toString()
        if (!force && json == lastWritten) return
        val stamped = json.dropLast(1) + ",\"updated\":${currentTimeMillis()}}"
        // Written beside it and moved in place, so the widget never reads half a file.
        val written = runCatching {
            val temporary = File(root, "nowplaying.json.tmp")
            temporary.writeText(stamped)
            atomicReplace(temporary, File(root, "nowplaying.json"))
        }.isSuccess
        if (!written) return
        lastWritten = json
        reloader?.reloadWidgets()
        if (artworkUrl != null && artworkName == null) loadArtwork(root, artworkUrl)
    }

    private fun artworkKey(url: String): String = url.hashCode().toUInt().toString(16)

    /** The artwork, square and at most 300 px (widgets have a small memory limit). */
    private fun loadArtwork(root: File, url: String) {
        if (artworkLoading == url) return
        artworkLoading = url
        dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0u)) {
            val bytes = runCatching { artworkJpeg(url) }.getOrNull()
            val name = "artwork-${artworkKey(url)}.jpg"
            val saved = bytes != null && runCatching {
                // Only the last song's picture is kept.
                root.listFiles()?.forEach { other ->
                    if (other.name.startsWith("artwork-") && other.name != name) other.delete()
                }
                val temporary = File(root, "$name.tmp")
                temporary.writeBytes(bytes)
                atomicReplace(temporary, File(root, name))
                true
            }.getOrDefault(false)
            dispatch_async(dispatch_get_main_queue()) {
                if (artworkLoading == url) artworkLoading = null
                if (saved) {
                    artworkFor = url
                    if (last?.artworkUrl == url) write(force = false)
                }
            }
        }
    }

    private fun artworkJpeg(url: String): ByteArray? {
        val data: NSData = when {
            url.startsWith("http", ignoreCase = true) -> NSURL.URLWithString(url)?.let { NSData.dataWithContentsOfURL(it) }
            url.startsWith("file:") -> NSURL.URLWithString(url)?.let { NSData.dataWithContentsOfURL(it) }
            else -> NSData.dataWithContentsOfFile(url)
        } ?: return null
        val image = UIImage.imageWithData(data) ?: return null
        val (width, height) = image.size.useContents { width to height }
        if (width <= 0.0 || height <= 0.0) return null
        // Square, centred (as the app shows it).
        val side = minOf(width, height)
        val out = minOf(side, ARTWORK_SIDE)
        val scale = out / side
        UIGraphicsBeginImageContextWithOptions(CGSizeMake(out, out), true, 1.0)
        image.drawInRect(CGRectMake(-(width - side) / 2 * scale, -(height - side) / 2 * scale, width * scale, height * scale))
        val square = UIGraphicsGetImageFromCurrentImageContext()
        UIGraphicsEndImageContext()
        return UIImageJPEGRepresentation(square ?: return null, 0.85)?.toByteArray()
    }

    private fun onMain(work: () -> Unit) = dispatch_async(dispatch_get_main_queue()) { work() }
}
