import Gio from 'gi://Gio'
import GLib from 'gi://GLib'
import Shell from 'gi://Shell'
import { Extension } from 'resource:///org/gnome/shell/extensions/extension.js'
import * as Main from 'resource:///org/gnome/shell/ui/main.js'

const BUS_NAME = 'org.hyprtrack.Collector'
const OBJECT_PATH = '/org/hyprtrack/Collector'
const INTERFACE_NAME = 'org.hyprtrack.Collector'
const METHOD_NAME = 'Focus'
const EMPTY_FOCUS = ['', '', '']
const HEARTBEAT_SECONDS = 4

export default class HyprTrack extends Extension {
    _isLocked() {
        return Boolean(Main.sessionMode?.isLocked || Main.screenShield?.locked)
    }

    _send(fields) {
        const bus = Gio.DBus.session
        if (!bus || bus.is_closed())
            return
        try {
            bus.call(
                BUS_NAME,
                OBJECT_PATH,
                INTERFACE_NAME,
                METHOD_NAME,
                new GLib.Variant('(sss)', fields),
                null,
                Gio.DBusCallFlags.NO_AUTO_START,
                1000,
                null,
                (connection, result) => {
                    try {
                        connection?.call_finish(result)
                    } catch {
                        // Collector may not be running or may be shutting down.
                    }
                }
            )
        } catch {
            // Ignore synchronous D-Bus errors during session teardown.
        }
    }

    _publish() {
        if (!this._enabled || this._isLocked()) {
            this._send(EMPTY_FOCUS)
            return
        }
        const win = this._display?.focus_window ?? null
        if (!win) {
            this._disconnectWindow()
            this._send(EMPTY_FOCUS)
            return
        }
        const wmClass = win.get_wm_class()
        const rawApp = typeof wmClass === 'string' && wmClass.trim()
            ? wmClass
            : Shell.WindowTracker.get_default().get_window_app(win)?.get_id()
        const app = typeof rawApp === 'string' && rawApp.trim() ? rawApp : ''
        if (!app) {
            this._send(EMPTY_FOCUS)
            return
        }
        this._send([String(win.get_id()), app, win.get_title() || ''])
    }

    _disconnectWindow() {
        const win = this._window
        const titleId = this._titleId
        const wmClassId = this._wmClassId
        const unmanagedId = this._unmanagedId
        this._window = null
        this._titleId = 0
        this._wmClassId = 0
        this._unmanagedId = 0
        if (!win)
            return
        if (titleId)
            win.disconnect(titleId)
        if (wmClassId)
            win.disconnect(wmClassId)
        if (unmanagedId)
            win.disconnect(unmanagedId)
    }

    _connectWindow(win) {
        this._disconnectWindow()
        if (!win)
            return
        this._window = win
        this._titleId = win.connect('notify::title', () => this._publish())
        this._wmClassId = win.connect('notify::wm-class', () => this._publish())
        this._unmanagedId = win.connect('unmanaged', () => {
            if (this._window !== win)
                return
            this._disconnectWindow()
            const next = this._display?.focus_window ?? null
            if (this._enabled && !this._isLocked() && next && next !== win)
                this._bind()
            else
                this._send(EMPTY_FOCUS)
        })
    }

    _bind() {
        this._disconnectWindow()
        if (!this._enabled || this._isLocked()) {
            this._send(EMPTY_FOCUS)
            return
        }
        const win = this._display?.focus_window ?? null
        if (win)
            this._connectWindow(win)
        this._publish()
    }

    _onLockedChanged() {
        if (!this._enabled)
            return
        if (this._isLocked()) {
            this._disconnectWindow()
            this._send(EMPTY_FOCUS)
        } else {
            this._bind()
        }
    }

    _teardown() {
        this._enabled = false
        const timer = this._timer
        const display = this._display
        const focusId = this._focusId
        const screenShield = this._screenShield
        const lockedId = this._lockedId
        this._timer = 0
        this._display = null
        this._focusId = 0
        this._screenShield = null
        this._lockedId = 0
        if (timer)
            GLib.Source.remove(timer)
        if (display && focusId)
            display.disconnect(focusId)
        if (screenShield && lockedId)
            screenShield.disconnect(lockedId)
        this._disconnectWindow()
    }

    enable() {
        this._teardown()
        this._enabled = true
        this._display = global.display
        this._focusId = this._display.connect('notify::focus-window', () => this._bind())
        this._screenShield = Main.screenShield ?? null
        this._lockedId = this._screenShield
            ? this._screenShield.connect('locked-changed', () => this._onLockedChanged())
            : 0
        this._bind()
        this._timer = GLib.timeout_add_seconds(GLib.PRIORITY_DEFAULT, HEARTBEAT_SECONDS, () => {
            if (!this._enabled) {
                this._timer = 0
                return GLib.SOURCE_REMOVE
            }
            this._publish()
            return GLib.SOURCE_CONTINUE
        })
    }

    disable() {
        this._teardown()
        this._send(EMPTY_FOCUS)
    }
}
