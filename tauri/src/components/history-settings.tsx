import { invoke } from "@tauri-apps/api/core"
import { useEffect, useState } from "react"

const policies = [
  ["summarize", "Smart storage", "Keep three calendar months of screen time and 30 days of network detail. Keep daily totals and network coverage forever."],
  ["forever", "Keep everything", "Keep every available session, title and network sample. Storage grows as you record more activity."],
  ["delete", "Privacy mode", "Delete activity and network history older than three calendar months, including daily summaries. This shortens your Wrapped history."],
] as const
type Policy = typeof policies[number][0]

export function HistorySettings() {
  const [saved, setSaved] = useState<Policy>()
  const [choice, setChoice] = useState<Policy>()
  const [status, setStatus] = useState("")
  const [busy, setBusy] = useState(false)
  const [attempt, retry] = useState(0)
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
    <p>Choose how long to keep records on this device. Older summaries cannot be turned back into sessions.</p>
    {saved ? <>
      <fieldset className="policy-list" disabled={busy} aria-label="History storage">
        {policies.map(([mode, title, detail]) => (
          <label key={mode} className={choice === mode ? "chosen" : ""}>
            <input type="radio" name="history" checked={choice === mode}
              onChange={() => {setChoice(mode); setStatus("")}} />
            <span><strong>{title}</strong>{mode === saved && <small>Current</small>}
              <span>{detail}</span>
            </span>
          </label>
        ))}
      </fieldset>
      {deleting && <p className="storage-warning" role="alert">This permanently deletes older history at cleanup. You cannot undo it.</p>}
      {saved !== choice && <div className="storage-actions">
        <button type="button" className="button secondary" disabled={busy}
          onClick={() => {setChoice(saved); setStatus("")}}>Cancel</button>
        <button type="button" className={deleting ? "button confirm-delete" : "button primary"}
          disabled={busy} onClick={save}>{busy ? "Saving…" : deleting ? "Confirm permanent deletion" : "Save changes"}</button>
      </div>}
      <p>Cleanup follows India time. After upgrading, restart the collector or sign out and back in once.</p>
    </> : status ? <button className="button secondary" onClick={() => retry(attempt+1)}>Retry</button> : <p>Loading history settings…</p>}
    <p role="status">{status}</p>
  </section>
}
