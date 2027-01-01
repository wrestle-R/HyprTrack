package app.hyprtrack

import kotlinx.coroutines.flow.StateFlow

// Only the debug launcher test can hold a reading while the phone refreshes.
// The host and the editor see the same flow, including later changes to it.
@Volatile private var widgetTestState: StateFlow<State>? = null

internal val Tracker.widgetState: StateFlow<State>
    get() = widgetTestState ?: state

internal fun withWidgetTestState(source: StateFlow<State>, test: () -> Unit) {
    check(BuildConfig.DEBUG && widgetTestState == null)
    widgetTestState = source
    try {
        test()
    } finally {
        widgetTestState = null
    }
}

// Both fixtures use synthetic days with system usage access intentionally denied.
internal fun Tracker.widgetUsageAllowed(): Boolean =
    widgetTestState != null || packageName == "app.hyprtrack.walkthrough" || hasUsageAccess()
