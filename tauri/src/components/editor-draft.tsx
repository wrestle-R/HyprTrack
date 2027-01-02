import * as React from "react"
import { HugeiconsIcon } from "@hugeicons/react"
import { CheckmarkSquare02Icon } from "@hugeicons/core-free-icons"

export type EditorDraft = {
  dirty: boolean
  save: () => boolean
}

// Both the editor button and the leave dialog must validate and persist the
// same draft. Preferences are written synchronously to local storage.
export function useEditorDraft<T>(
  original: T,
  onSave: (value: T) => void,
  ref: React.Ref<EditorDraft> | undefined,
  validate: () => boolean
) {
  const [changes, setChanges] = React.useState<T | null>(null)
  const [status, setStatus] = React.useState<"ready" | "saved" | "failed">("ready")
  const feedback = React.useRef<HTMLParagraphElement>(null)
  const draft = changes ?? original
  const dirty = changes !== null && JSON.stringify(draft) !== JSON.stringify(original)

  function edit(next: T) {
    setChanges(next)
    setStatus("ready")
  }

  function save() {
    if (!validate()) return false
    try {
      onSave(draft)
    } catch {
      setStatus("failed")
      feedback.current?.focus()
      return false
    }
    setChanges(null)
    setStatus("saved")
    return true
  }

  React.useImperativeHandle(ref, () => ({ dirty, save }))
  const message = status === "failed"
    ? "Couldn’t save to local storage. Your changes are still here. Check available space and try again."
    : dirty ? "Unsaved changes" : null
  return { draft, edit, save, message, feedback, saved: status === "saved" }
}

export function LeaveEditorDialog({ title, onKeep, onDiscard, onSave }: {
  title: string
  onKeep: () => void
  onDiscard: () => void
  onSave: () => void
}) {
  const dialog = React.useRef<HTMLDialogElement>(null)
  const keep = React.useRef<HTMLButtonElement>(null)
  React.useLayoutEffect(() => {
    const node = dialog.current!
    node.showModal()
    keep.current?.focus()
    return () => node.close()
  }, [])

  function finish(action: () => void) {
    // Release modal focus before returning it to an editor field.
    dialog.current?.close()
    action()
  }

  return (
    <dialog ref={dialog} className="leave-editor" aria-labelledby="leave-title" aria-describedby="leave-description"
      onCancel={event => { event.preventDefault(); finish(onKeep) }}>
      <h2 id="leave-title">
        <HugeiconsIcon icon={CheckmarkSquare02Icon} aria-hidden="true" strokeWidth={1.8} />
        Save changes to {title}?
      </h2>
      <p id="leave-description">Your changes haven’t been saved. Discarding them will restore the last saved values.</p>
      <div className="editor-actions">
        <button ref={keep} type="button" className="button secondary" onClick={() => finish(onKeep)}>Keep editing</button>
        <button type="button" className="button secondary" onClick={() => finish(onDiscard)}>Discard</button>
        <button type="button" className="button primary" onClick={() => finish(onSave)}>Save and leave</button>
      </div>
    </dialog>
  )
}
