const BUS_NAME = 'org.hyprtrack.Collector'
const OBJECT_PATH = '/org/hyprtrack/Collector'
const INTERFACE_NAME = 'org.hyprtrack.Collector'
const HEARTBEAT_MS = 2000
const PENDING_TIMEOUT_MS = 1500
const LOCK_WINDOWS = {
    kscreenlocker: true,
    kscreenlocker_greet: true,
    'org.kde.kscreenlocker': true,
    'org.kde.kscreenlocker_greet': true,
    'org.kde.screensaver': true,
}

let requestId = 0
let pending = false
let pendingAt = 0

function normalizeName(value) {
    return String(value || '').trim().toLowerCase().replace(/\.desktop$/, '')
}

function isLockWindow(w) {
    if (!w) return false
    if (w.lockScreen || w.lockScreenOverlay) return true
    const names = [w.resourceClass, w.desktopFileName, w.resourceName]
    for (let i = 0; i < names.length; i += 1) {
        if (LOCK_WINDOWS[normalizeName(names[i])]) return true
    }
    return false
}

function publishEmpty() {
    callDBus(BUS_NAME, OBJECT_PATH, INTERFACE_NAME, 'Focus', '', '', '')
}

function publishWindow(w) {
    if (!w || w.specialWindow || isLockWindow(w)) {
        publishEmpty()
        return
    }
    const app = String(w.resourceClass || w.desktopFileName || '').trim()
    if (!app) {
        publishEmpty()
        return
    }
    callDBus(BUS_NAME, OBJECT_PATH, INTERFACE_NAME, 'Focus',
        String(w.internalId), app, String(w.caption || ''))
}

function publishFocus() {
    const seq = ++requestId
    const w = workspace.activeWindow
    if (!w || w.specialWindow || isLockWindow(w)) {
        pending = false
        publishEmpty()
        return
    }
    pending = true
    pendingAt = Date.now()
    callDBus(
        'org.freedesktop.ScreenSaver',
        '/ScreenSaver',
        'org.freedesktop.ScreenSaver',
        'GetActive',
        function(active) {
            if (seq !== requestId) return
            pending = false
            if (active !== false) {
                publishEmpty()
                return
            }
            publishWindow(workspace.activeWindow)
        }
    )
}

function onHeartbeat() {
    if (pending && Date.now() - pendingAt >= PENDING_TIMEOUT_MS) {
        publishEmpty()
    }
    publishFocus()
}

workspace.windowActivated.connect(publishFocus)
const heartbeat = new QTimer()
heartbeat.interval = HEARTBEAT_MS
heartbeat.timeout.connect(onHeartbeat)
heartbeat.start()
publishFocus()
