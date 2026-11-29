package tokyo.isseikuzumaki.vibeterminal.service

import android.view.Display

/**
 * Extension function to determine if a Display is a valid secondary display for app UI.
 *
 * This filters out virtual displays created for screen recording (MediaProjection API)
 * or mirroring, which do not have FLAG_PRESENTATION set.
 *
 * @param hostDisplayId The display the Activity is currently shown on.
 *   In Android Desktop Mode / Samsung DeX the Activity itself lives on the external display,
 *   and a Presentation on the same display as the app's top task is disallowed.
 * @return true if the display is suitable for showing app UI as a secondary display
 */
fun Display.isValidSecondaryDisplay(hostDisplayId: Int = Display.DEFAULT_DISPLAY): Boolean {
    // 1. Exclude the default (built-in) display
    if (displayId == Display.DEFAULT_DISPLAY) return false

    // 2. Exclude the display hosting the Activity (Desktop Mode / Samsung DeX window)
    if (displayId == hostDisplayId) return false

    // 3. Check for presentation flag (core logic to exclude screen recording displays)
    // FLAG_PRESENTATION is set on displays intended for external output (HDMI, Miracast, etc.)
    // Virtual displays for screen recording typically have FLAG_PRIVATE instead
    val isPresentation = (flags and Display.FLAG_PRESENTATION) != 0

    return isPresentation
}
