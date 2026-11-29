# Vibe Terminal — Stage 1: Desktop Mode / DeX layout fix

Nov 29, 2026 · @Issei Kuzumaki

## Summary

Stage 1 makes Vibe Terminal show the full terminal UI in a single window when it runs as a Desktop Mode / Samsung DeX window, by excluding the display that hosts the Activity from secondary-display detection. The change touches 2 production files plus 1 test file (about 70 lines including tests and comments), adds no dependencies, and leaves the mirroring path unchanged.

- Target repo: `isseikz/Puzzroom`, module `:mobile-vibe-terminal`
- Reference patch: `stage1-host-display.patch` (based on `main` as of March 2026; rebase if the local branch has moved)
- Not built or tested on a device yet

## Background and root cause

In Desktop Mode / DeX, the Activity's own display is classified as the secondary display, so the main window drops the terminal and the Presentation that should carry it is refused.

Current pipeline (unchanged by this stage):

1. `MainActivity.updateConnectionState()` runs on `DisplayListener` events and in `onResume()`. It calls `TerminalDisplayManager.setDisplayConnected(displays.any { it.isValidSecondaryDisplay() })`.
2. `TerminalDisplayManager.terminalDisplayTarget` becomes `SECONDARY` when a display is connected and `useExternalDisplay` is true, otherwise `MAIN`.
3. `TerminalScreen` renders the terminal on the main window for `MAIN`, and only `MacroInputPanel` (IME input + macros) for `SECONDARY`.
4. `MainActivity` collects the target: `SECONDARY` calls `updatePresentation()`, which shows a `TerminalPresentation` on the first valid secondary display; `MAIN` calls `dismissPresentation()`.

`Display.isValidSecondaryDisplay()` accepts any display that is not `DEFAULT_DISPLAY` and has `FLAG_PRESENTATION`. In Desktop Mode / DeX the Activity is a freeform window on the external display, and that display passes the check. The result:

- Target becomes `SECONDARY`, so the window shows only IME input and macros.
- `updatePresentation()` picks the same display. Android disallows a Presentation on the display of the app's top visible task, so `show()` throws `WindowManager.InvalidDisplayException`.
- The exception is caught and logged only, so no terminal appears anywhere.

Mirroring works because the Activity stays on `DEFAULT_DISPLAY` and the external display is a separate presentation target.

## Scope

Stage 1 changes only how the secondary display is chosen; the layout switch itself is reused as is.

In scope:

- Exclude the display hosting the Activity in `isValidSecondaryDisplay()`.
- Pass the host display ID from both call sites in `MainActivity`.
- Re-evaluate the connection state when the Activity moves between displays (`onConfigurationChanged`).
- Unit tests for the new rule.

Out of scope (do not change in this stage):

- Stage 2: falling back to `MAIN` when a Presentation is refused or closed by the system.
- Stage 3: policy for an Activity on the built-in screen while the external display runs a desktop session.
- Stage 4: a settings toggle for the existing `useExternalDisplay` flag.
- `commonMain` code (`TerminalDisplayManager`, `TerminalScreen`, `TerminalScreenModel`), `TerminalPresentation`, `AndroidManifest.xml` and Gradle files.

## Design

A display counts as secondary only if it is neither `DEFAULT_DISPLAY` nor the display the Activity is on, and it has `FLAG_PRESENTATION`.

| Activity is on | External display | Target before | Target after |
| --- | --- | --- | --- |
| Built-in screen | None | `MAIN` | `MAIN` (unchanged) |
| Built-in screen | Mirroring (presentation only) | `SECONDARY` | `SECONDARY` (unchanged) |
| Built-in screen | Desktop session | `SECONDARY` | `SECONDARY` (unchanged, Stage 3) |
| External display (Desktop Mode / DeX window) | The same display | `SECONDARY`, broken | `MAIN`, terminal + input + macros in one window |

Invariant: the result changes only when the Activity is not on `DEFAULT_DISPLAY`. Every configuration that works today keeps the same target.

Host display detection:

- API 30+: `Activity.getDisplay()`.
- API 24 to 29 (minSdk is 24): `windowManager.defaultDisplay`, which returns the Activity's own display on an Activity context.
- Fallback when null: `Display.DEFAULT_DISPLAY`, which reproduces today's behaviour.
- Read it fresh on every evaluation, never cache it, because the window can move.

Re-evaluation triggers:

- Existing: `DisplayListener` (added, removed, changed) and `onResume()`.
- New: `onConfigurationChanged()`. The manifest already declares `configChanges` for screen size, density, layout and orientation, so a move between displays is delivered here instead of recreating the Activity.
- Guard with `isResumed`. `onPause()` deliberately sets the display as disconnected, and that must not be undone while paused.

No new transition logic is needed. When the target flips to `MAIN`, the existing collector dismisses the Presentation, and `TerminalScreen` resizes the PTY to the main window's size through its existing `LaunchedEffect`.

## Implementation instructions

Apply the changes below in order, keep every other line as it is, and commit them as one change. Paths are relative to `mobile-vibe-terminal/src/`.

### 1. `androidMain/kotlin/tokyo/isseikuzumaki/vibeterminal/service/DisplayUtils.kt`

Add a `hostDisplayId` parameter with a default of `Display.DEFAULT_DISPLAY`. The default keeps existing callers and tests compiling with today's behaviour. Insert the host check right after the default-display check, and renumber the following comment.

```kotlin
/**
 * ...existing KDoc...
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

    // 3. Check for presentation flag
    ...existing code unchanged...
}
```

### 2. `androidMain/kotlin/tokyo/isseikuzumaki/vibeterminal/MainActivity.kt`

(a) Add `import android.os.Build`.

(b) Add a private helper next to `updateConnectionState()`:

```kotlin
/**
 * The display this Activity is currently shown on.
 * In Desktop Mode / Samsung DeX this is the external display, not DEFAULT_DISPLAY.
 */
private fun hostDisplayId(): Int {
    val hostDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        display
    } else {
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay
    }
    return hostDisplay?.displayId ?: Display.DEFAULT_DISPLAY
}
```

(c) In `updateConnectionState()`, pass the host ID and log it:

```kotlin
val hostId = hostDisplayId()
val hasValidSecondary = displayManager.displays.any { it.isValidSecondaryDisplay(hostId) }
Logger.d("updateConnectionState: hostDisplayId=$hostId, hasValidSecondary=$hasValidSecondary")
```

(d) In `updatePresentation()`, use the same rule so both call sites always agree:

```kotlin
val hostId = hostDisplayId()
val secondaryDisplay = displays.firstOrNull { it.isValidSecondaryDisplay(hostId) }
```

(e) At the end of `onConfigurationChanged()`, after `updateHardwareKeyboardState(newConfig)`:

```kotlin
// Moving the window between displays (Desktop Mode / DeX) arrives here as a
// configuration change because configChanges is declared in the manifest.
if (isResumed) {
    updateConnectionState()
}
```

### 3. `androidUnitTest/kotlin/tokyo/isseikuzumaki/vibeterminal/service/DisplayValidationTest.kt`

Add two tests in the existing MockK style:

- `isValidSecondaryDisplay_hostDisplayInDesktopMode_returnsFalse`: display ID 2 with `FLAG_PRESENTATION` and `hostDisplayId = 2` returns `false`.
- `isValidSecondaryDisplay_hostOnBuiltInDisplay_externalStillValid`: display ID 2 with `FLAG_PRESENTATION` and `hostDisplayId = DEFAULT_DISPLAY` returns `true`.

Keep all existing tests unchanged; they must pass through the default parameter.

Constraints:

- No new dependencies, no manifest or Gradle changes.
- No changes to `commonMain`, `TerminalPresentation` or the `catch` blocks in `showPresentation()` (that is Stage 2).
- Keep the existing `Logger` style and log wording.

## Acceptance criteria and verification

Stage 1 is done when the unit tests pass, the mirroring regression check is unchanged, and a Desktop Mode / DeX window shows the terminal with input and macros.

- [ ] Build and unit tests pass: `./gradlew :mobile-vibe-terminal:testDebugUnitTest` (use the module's Android unit test task if the variant differs).
- [ ] Regression, mirroring path: run `adb shell settings put global overlay_display_devices 1920x1080/320`. The terminal shows on the overlay display and the phone shows IME input + macros, as before.
- [ ] New behaviour without hardware: find the overlay display ID with `adb shell dumpsys display | grep mDisplayId`, then run `adb shell am start --display <id> -n tokyo.isseikuzumaki.vibeterminal/.MainActivity`. The window on that display shows terminal, input and macros together. Use an Android 15 or older emulator; on Android 16+ an overlay display may refuse to host Activities.
- [ ] Real device: on a Pixel with Desktop Mode or a Galaxy with One UI 8 DeX, launch the app on the monitor. One window shows terminal, input and macros, and resizing the window resizes the PTY.
- [ ] Logs: `adb logcat | grep updateConnectionState` shows `hostDisplayId=<external id>, hasValidSecondary=false` in Desktop Mode, and `hostDisplayId=0, hasValidSecondary=true` when mirroring.
- [ ] No `InvalidDisplayException` in the log during the Desktop Mode test.
- [ ] Clean up afterwards: `adb shell settings delete global overlay_display_devices`.

## Risks and notes

The main residual risk is a display move that fires no configuration change; everything else is deferred to later stages on purpose.

- If the source and destination displays have identical configurations, `onConfigurationChanged()` may not fire. `DisplayListener` and `onResume()` still re-evaluate in most cases. Confirm on a device by dragging the window between displays.
- Any other Presentation refusal still leaves no terminal, as today. Stage 2 adds the fallback to `MAIN`.
- Activity on the built-in screen with the external display in a desktop session keeps today's behaviour. On displays that can host tasks, Android only lets the globally focused task add a Presentation ([AOSP change](https://android.googlesource.com/platform/frameworks/base/+/ca5297bdc95722cd294a1b0fc656dc5475fdf388)), so this case is decided in Stage 3 after observing it on a device.
- With two external displays in a desktop session, the terminal may still go to the other external display. Rare, and out of scope.
- From Android 16 a built-in display can carry `FLAG_PRESENTATION`. The existing `DEFAULT_DISPLAY` check already excludes it.

Sources: [Presentation API reference](https://developer.android.com/reference/android/app/Presentation) (same-display restriction, `InvalidDisplayException`, internal-display rules).
