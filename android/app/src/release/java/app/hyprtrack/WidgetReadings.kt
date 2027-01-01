package app.hyprtrack

import kotlinx.coroutines.flow.StateFlow

internal val Tracker.widgetState: StateFlow<State>
    get() = state

internal fun Tracker.widgetUsageAllowed(): Boolean = hasUsageAccess()
