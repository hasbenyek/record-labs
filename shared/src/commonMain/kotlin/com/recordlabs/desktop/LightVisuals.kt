package com.recordlabs.desktop

import com.recordlabs.desktop.data.AppSettings
import com.recordlabs.desktop.platform.AppPlatform

/**
 * iPhone: lighter visuals for older iPhones (Settings > Appearance > Lighter visuals).
 *
 * "auto" (the default) turns them on for an iPhone with 4 GB of memory or less (an
 * iPhone 8 to 13, the SE; set at launch by the iPhone app); the user can turn them on
 * or off. Then the background colours stay still, the other lyric lines have no soft
 * blur, the sung line moves 30 times a second instead of 60 and the glass follows the
 * page under it less often. The music, lyrics timing and everything else stay as they
 * are. Android and the desktop never use it.
 */
object LightVisuals {
    /** This iPhone counts as an older one (set at launch on iOS). */
    @kotlin.concurrent.Volatile
    var isOlderDevice: Boolean = false

    /** Read in composition: follows the setting. */
    val active: Boolean
        get() {
            if (!AppPlatform.isIos) return false
            return when (AppSettings.iosLighterVisuals.value) {
                "on" -> true
                "off" -> false
                else -> isOlderDevice
            }
        }
}
