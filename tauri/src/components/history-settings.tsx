import { invoke } from "@tauri-apps/api/core"
import { useEffect, useId, useLayoutEffect, useRef, useState } from "react"

const policies = [
  ["summarize", "Smart storage", "Keep three calendar months of screen time and 30 days of network detail. At the next cleanup, HyprTrack permanently removes older details. Daily totals and network coverage stay."],
  ["forever", "Keep everything", "Keep all available sessions, titles and network samples. This uses more space and cannot restore deleted details."],
  ["delete", "Privacy mode", "Delete activity and network history older than three calendar months, including daily summaries. Wrapped can only use the remaining history."],
] as const
type Policy = typeof policies[number][0]

export function HistorySettings() {
  const [saved, setSaved] = useState<Policy>()
  const [choice, setChoice] = useState<Policy>()
  const [status, setStatus] = useState("")
  const [busy, setBusy] = useState(false)
  const [attempt, retry] = useState(0)
  const current = useRef<HTMLInputElement>(null)
  const feedback = useRef<HTMLDivElement>(null)
  const warningId = useId()
  useLayoutEffect(() => {
    if (saved !== choice || status) feedback.current?.scrollIntoView?.({ block: "nearest" })
  }, [saved, choice, status])

  useEffect(() => {
    let active = true
    setStatus("")
    invoke<Policy>("history_policy").then(value => {
      if (!policies.some(([mode]) => mode === value)) throw Error()
      if (active) { setSaved(value); setChoice(value) }
    }).catch(() => { if (active) setStatus("Could not read your storage setting.") })
    return () => { active = false }
  }, [attempt])

  async function save() {
    setStatus("")
    setBusy(true)
    try {
      const mode = await invoke<Policy>("history_policy", { mode: choice })
      setSaved(mode)
      setChoice(mode)
      setStatus("Saved. The new policy applies at the next cleanup.")
    } catch {
      setStatus("Could not save. Try again.")
    } finally { setBusy(false) }
  }
  const deleting = choice === "delete" && saved !== choice
  return <section className="settings-section">
    <h2>History storage</h2>
    <p>Choose how long to keep records on this device. Cleanup follows India time.</p>
    {saved ? <>
      <fieldset className="policy-list" disabled={busy} aria-label="History storage">
        {policies.map(([mode, title, detail]) => (
          <div key={mode}>
            <label className={choice === mode ? "chosen" : ""}>
              <input type="radio" name="history" checked={choice === mode} ref={mode === saved ? current : null}
                onChange={() => {setChoice(mode); setStatus("")}} />
              <span><strong>{title}</strong>{mode === saved && <small>Current</small>}
                <span>{detail}</span>
              </span>
            </label>
            {choice === mode && <div ref={feedback} className="storage-feedback">
              {deleting && <p className="storage-warning" role="alert" id={warningId}>
                The next cleanup permanently deletes older history. You cannot undo it.
              </p>}
              {saved !== choice && <div className="storage-actions">
                <button type="button" className="button secondary"
                  onClick={() => {setChoice(saved); setStatus(""); current.current?.focus()}}>Cancel</button>
                <button type="button" className={deleting ? "button confirm-delete" : "button primary"}
                  aria-describedby={deleting ? warningId : undefined} onClick={save}>
                  {busy ? "Saving…" : deleting ? "Confirm permanent deletion" : "Save changes"}
                </button>
              </div>}
              <p role="status">{status}</p>
            </div>}
          </div>
        ))}
      </fieldset>
      <p>After upgrading, restart the collector or sign out and back in once.</p>
    </> : status ? <>
      <p role="status">{status}</p>
      <button className="button secondary" onClick={() => retry(attempt+1)}>Retry</button>
    </> : <p>Loading history settings…</p>}
  </section>
}
