@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.recordlabs.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.recordlabs.desktop.platform.toByteArray
import kotlinx.cinterop.get
import kotlinx.cinterop.useContents
import platform.AVFAudio.AVAudioEngine
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionAllowBluetoothA2DP
import platform.AVFAudio.AVAudioSessionCategoryOptionDefaultToSpeaker
import platform.AVFAudio.AVAudioSessionCategoryOptionMixWithOthers
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionRecordPermissionDenied
import platform.AVFAudio.AVAudioSessionRecordPermissionGranted
import platform.AVFAudio.setActive
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.PhotosUI.PHPickerConfiguration
import platform.PhotosUI.PHPickerFilter
import platform.PhotosUI.PHPickerResult
import platform.PhotosUI.PHPickerViewController
import platform.PhotosUI.PHPickerViewControllerDelegateProtocol
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIImageJPEGRepresentation
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/*
 * iPhone parts of features that came with Record Labs 2.0.5 for Android:
 * Recognize song (the microphone), a playlist's own cover (the photo picker) and a
 * playlist exported as a song list / CSV (handed to the share sheet: Save to Files, AirDrop…).
 */

/** The view controller on top, to show a system sheet over the app. */
internal fun topViewController(): UIViewController? {
    var top = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return null
    while (true) top = top.presentedViewController ?: break
    return top
}

private fun onMain(work: () -> Unit) = dispatch_async(dispatch_get_main_queue()) { work() }

// ---- Microphone (Recognize song) ----

private class IosMicrophone(private val engine: AVAudioEngine, private val collector: PcmCollector) : MicrophoneCapture {
    override fun samples(): ShortArray = collector.samples()
    override val level: Float get() = collector.level

    override fun close() {
        runCatching { engine.inputNode.removeTapOnBus(0u) }
        runCatching { engine.stop() }
        // Back to music playback only (the microphone was open alongside it).
        runCatching { AVAudioSession.sharedInstance().setCategory(AVAudioSessionCategoryPlayback, null) }
    }
}

/**
 * The iPhone's microphone while Recognize song listens. Music keeps playing (the audio
 * session records and plays together, through the speaker or headphones as before).
 */
actual fun openMicrophone(): MicrophoneCapture? = runCatching {
    val session = AVAudioSession.sharedInstance()
    session.setCategory(
        AVAudioSessionCategoryPlayAndRecord,
        withOptions = AVAudioSessionCategoryOptionDefaultToSpeaker or
            AVAudioSessionCategoryOptionMixWithOthers or
            AVAudioSessionCategoryOptionAllowBluetoothA2DP,
        error = null,
    )
    session.setActive(true, null)
    val engine = AVAudioEngine()
    val input = engine.inputNode
    val format = input.outputFormatForBus(0u)
    val rate = format.sampleRate.toInt()
    if (rate <= 0) return@runCatching null
    val collector = PcmCollector(rate)
    input.installTapOnBus(0u, 4096u, format) { buffer, _ ->
        val pcm = buffer ?: return@installTapOnBus
        val frames = pcm.frameLength.toInt()
        val channel = pcm.floatChannelData?.get(0) ?: return@installTapOnBus
        if (frames > 0) collector.add(FloatArray(frames) { channel[it] }, frames)
    }
    engine.prepare()
    if (!engine.startAndReturnError(null)) {
        input.removeTapOnBus(0u)
        session.setCategory(AVAudioSessionCategoryPlayback, null)
        return@runCatching null
    }
    IosMicrophone(engine, collector)
}.getOrNull()

/** Asks for the microphone once (iOS shows NSMicrophoneUsageDescription); later at once. */
@Composable
actual fun rememberMicrophonePermission(onResult: (Boolean) -> Unit): () -> Unit {
    val latest = rememberUpdatedState(onResult)
    return remember {
        {
            val session = AVAudioSession.sharedInstance()
            when (session.recordPermission) {
                AVAudioSessionRecordPermissionGranted -> latest.value(true)
                AVAudioSessionRecordPermissionDenied -> latest.value(false)
                else -> session.requestRecordPermission { granted -> onMain { latest.value(granted) } }
            }
        }
    }
}

// ---- Photo picker (a playlist's cover) ----

/** Kept while the picker is open (it holds its delegate weakly). */
private var openPickerDelegate: ImagePickerDelegate? = null

private class ImagePickerDelegate(val onPicked: (ByteArray?) -> Unit) : NSObject(), PHPickerViewControllerDelegateProtocol {
    override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
        picker.dismissViewControllerAnimated(true, null)
        val result = didFinishPicking.firstOrNull() as? PHPickerResult
        if (result == null) {
            openPickerDelegate = null
            onPicked(null)
            return
        }
        result.itemProvider.loadDataRepresentationForTypeIdentifier("public.image") { data, _ ->
            val bytes = data?.let(::coverJpeg)
            onMain {
                openPickerDelegate = null
                onPicked(bytes)
            }
        }
    }
}

/** A photo as JPEG, at most 1600 pixels on its longer side (as Android). */
private fun coverJpeg(data: NSData): ByteArray? {
    val image = UIImage.imageWithData(data) ?: return null
    val (width, height) = image.size.useContents { width to height }
    if (width <= 0.0 || height <= 0.0) return null
    val scale = minOf(1.0, 1600.0 / maxOf(width, height))
    val target = if (scale < 1.0) {
        UIGraphicsBeginImageContextWithOptions(CGSizeMake(width * scale, height * scale), false, 1.0)
        image.drawInRect(CGRectMake(0.0, 0.0, width * scale, height * scale))
        val smaller = UIGraphicsGetImageFromCurrentImageContext()
        UIGraphicsEndImageContext()
        smaller ?: image
    } else {
        image
    }
    return UIImageJPEGRepresentation(target, 0.85)?.toByteArray()
}

@Composable
actual fun rememberImagePicker(onPicked: (ByteArray?) -> Unit): () -> Unit {
    val latest = rememberUpdatedState(onPicked)
    return remember {
        {
            val configuration = PHPickerConfiguration()
            configuration.filter = PHPickerFilter.imagesFilter
            configuration.selectionLimit = 1
            val picker = PHPickerViewController(configuration = configuration)
            val delegate = ImagePickerDelegate { latest.value(it) }
            openPickerDelegate = delegate
            picker.delegate = delegate
            val top = topViewController()
            if (top == null) {
                openPickerDelegate = null
                latest.value(null)
            } else {
                top.presentViewController(picker, animated = true, completion = null)
            }
        }
    }
}

// ---- Exported files (a playlist as a song list / CSV) ----

/**
 * The file goes to the share sheet, where it is saved (Save to Files) or sent (AirDrop,
 * another app). It is written in the app's temporary folder first: the app's own data
 * folder is not shown in the Files app. [onDone] gets where it went, or null when the
 * sheet was closed without saving or sending it.
 */
actual fun saveExportFile(defaultName: String, mimeType: String, bytes: ByteArray, onDone: (String?) -> Unit) {
    val folder = com.recordlabs.desktop.platform.File(NSTemporaryDirectory(), "exports")
    runCatching {
        // Only this export is kept there.
        folder.listFiles()?.forEach { it.delete() }
        folder.mkdirs()
    }
    val name = defaultName.ifBlank { "Record Labs" }.replace('/', '-')
    val file = com.recordlabs.desktop.platform.File(folder.absolutePath, name)
    val written = runCatching { file.writeBytes(bytes); true }.getOrDefault(false)
    if (!written) {
        onDone(null)
        return
    }
    onMain {
        val top = topViewController()
        if (top == null) {
            onDone(null)
            return@onMain
        }
        val sheet = UIActivityViewController(
            activityItems = listOf(NSURL.fileURLWithPath(file.absolutePath)),
            applicationActivities = null,
        )
        sheet.completionWithItemsHandler = { activity, completed, _, _ ->
            val where = when {
                !completed -> null
                activity.orEmpty().contains("SaveToFiles", ignoreCase = true) -> "Files"
                activity.orEmpty().contains("AirDrop", ignoreCase = true) -> "AirDrop"
                else -> "the app you chose"
            }
            onDone(where)
        }
        // iPad: the sheet is a popover and needs a place to point at.
        sheet.popoverPresentationController?.let { popover ->
            popover.sourceView = top.view
            top.view.bounds.useContents {
                popover.sourceRect = CGRectMake(size.width / 2, size.height / 2, 1.0, 1.0)
            }
        }
        top.presentViewController(sheet, animated = true, completion = null)
    }
}
