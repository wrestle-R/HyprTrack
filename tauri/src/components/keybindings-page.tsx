import * as React from "react"
import { Cancel01Icon, RestoreBinIcon } from "@hugeicons/core-free-icons"
import { HugeiconsIcon } from "@hugeicons/react"

import {
  cloneDefaultKeybindings,
  shortcutFromKeyboardEvent,
  validateKeybindings,
  type Keybinding,
  type ShortcutActionId,
  type ShortcutGroup,
} from "../lib/keybindings"
import "./editor-pages.css"

type KeybindingsPageProps = {
  bindings: Keybinding[]
  onSave: (bindings: Keybinding[]) => void
}

const GROUPS: ShortcutGroup[] = ["Navigation", "Dashboard", "Display"]

export function KeybindingsPage({ bindings, onSave }: KeybindingsPageProps) {
  const [draftBindings, setDraftBindings] = React.useState(bindings)
  const [capturing, setCapturing] = React.useState<ShortcutActionId | null>(null)
  const [captureError, setCaptureError] = React.useState("")
  const [saved, setSaved] = React.useState(false)
  const hasErrors = Object.keys(validateKeybindings(draftBindings)).length > 0

  React.useEffect(() => {
    setDraftBindings(bindings)
  }, [bindings])

  function stopCapture() {
    setCapturing(null)
    setCaptureError("")
  }

  function assign(action: ShortcutActionId, shortcut: string) {
    setDraftBindings((current) => current.map((binding) =>
      binding.action === action ? { ...binding, shortcut } : binding
    ))
    stopCapture()
    setSaved(false)
  }

  function capture(event: React.KeyboardEvent<HTMLButtonElement>) {
    if (!capturing || event.nativeEvent.isComposing) return
    const plain = !event.ctrlKey && !event.altKey && !event.metaKey
    // Let Tab and Shift+Tab move focus. Blur cancels recording.
    if (plain && event.key === "Tab") return
    event.preventDefault()
    event.stopPropagation()
    if (plain && event.key === "Escape") {
      stopCapture()
      return
    }
    if (["Control", "Alt", "Shift", "Meta"].includes(event.key)) return
    const shortcut = shortcutFromKeyboardEvent(event)
    if (!shortcut) {
      setCaptureError("Use Ctrl or Alt with a letter, number, arrow, Tab, Enter or Escape. Super isn’t supported.")
      return
    }
    assign(capturing, shortcut)
  }

  return (
    <div className="page-stack keybindings-page">
      <section className="panel editor-intro">
        <p>
          Shortcuts work only while HyprTrack is focused.
          Use Ctrl or Alt with a key. Super isn’t supported.
        </p>
        <button
          className="button secondary header-button"
          type="button"
          onClick={() => {
            setDraftBindings(cloneDefaultKeybindings())
            stopCapture()
            setSaved(false)
          }}
        >
          <HugeiconsIcon icon={RestoreBinIcon} strokeWidth={1.8} />
          Restore defaults
        </button>
      </section>

      {GROUPS.map((group) => (
        <section className="panel shortcut-group" key={group}>
          <div className="panel-header"><h2>{group}</h2></div>
          <div className="shortcut-list">
            {draftBindings
              .filter((binding) => binding.group === group)
              .map(({ action, label, shortcut }) => {
                const recording = capturing === action
                const chord = recording ? "Press shortcut…" : shortcut || "Unassigned"
                const conflict = hasErrors && shortcut && draftBindings.find((other) =>
                  other.action !== action && other.shortcut.toLocaleLowerCase() === shortcut.toLocaleLowerCase()
                )
                const error = recording ? captureError : conflict ? `Also assigned to ${conflict.label}.` : ""
                const message = error || (recording ? "Press Escape to cancel." : "")
                const descriptionId = `shortcut-${action}`
                return (
                  <div className="shortcut-row" key={action}>
                    <div className="shortcut-copy">
                      <strong>{label}</strong>
                      {action === "autoRefresh.toggle" && (
                        <span className="shortcut-demo-note">
                          The demo hides the auto-refresh switch and uses fixed sample data.
                        </span>
                      )}
                    </div>
                    <button
                      className={`shortcut-recorder${recording ? " recording" : ""}${error ? " invalid" : ""}`}
                      type="button"
                      data-shortcut-capture={recording}
                      aria-label={`${label}, ${chord}`}
                      aria-describedby={message ? descriptionId : undefined}
                      onClick={(event) => {
                        event.currentTarget.focus()
                        setCaptureError("")
                        setCapturing(action)
                      }}
                      onBlur={stopCapture}
                      onKeyDown={recording ? capture : undefined}
                    >
                      {chord}
                    </button>
                    <button
                      className="button icon-button"
                      type="button"
                      aria-label={`Clear ${label}`}
                      onClick={() => assign(action, "")}
                    >
                      <HugeiconsIcon icon={Cancel01Icon} strokeWidth={1.8} />
                    </button>
                    {message && (
                      <span
                        id={descriptionId}
                        className={error ? "field-error" : "capture-hint"}
                        role={error ? "alert" : "status"}
                      >
                        {message}
                      </span>
                    )}
                  </div>
                )
              })}
          </div>
        </section>
      ))}

      <div className="editor-footer panel">
        <p aria-live="polite">
          {hasErrors
            ? "Resolve duplicate shortcuts before saving."
            : saved
              ? "Keybindings saved."
              : "Select a shortcut, then press your new combination."}
        </p>
        <button
          className="button primary"
          type="button"
          disabled={hasErrors || capturing !== null}
          onClick={() => {
            onSave(draftBindings)
            setSaved(true)
          }}
        >
          Save keybindings
        </button>
      </div>
    </div>
  )
}
