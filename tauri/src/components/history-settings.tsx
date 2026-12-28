import { invoke } from "@tauri-apps/api/core"
import { useEffect, useState } from "react"

export function HistorySettings() {
  const [mode, setMode] = useState("")
  const [pending, setPending] = useState("")
  const [status, setStatus] = useState("")
  const [busy, setBusy] = useState(false)
  useEffect(() => {
    let active = true
    invoke<string>("history_policy").then(value => {
      if (active) { setMode(value); setPending(value) }
    }).catch(() => { if (active) setStatus("Could not read the history setting. Reopen Settings to retry.") })
    return () => { active = false }
  }, [])
  async function save() {
    setBusy(true)
    try {
      const value = await invoke<string>("history_policy", { mode: pending })
      setMode(value)
      setStatus("Saved. The collector applies this at its next cleanup.")
    } catch {
      setStatus("Could not save. Try again.")
    } finally { setBusy(false) }
  }
  return <section className="panel page-stack">
    <h2>History storage</h2>
    <p>Applies to screen time and internet usage. The cutoff is midnight in India three calendar months ago. Existing summaries cannot be expanded back into sessions.</p>
    <select className="select" aria-label="History storage" disabled={!mode || busy} value={pending} onChange={event => { setPending(event.target.value); setStatus("") }}>
      {!mode && <option value="">Loading…</option>}
      <option value="summarize">Keep three months of detail, then daily app totals</option>
      <option value="forever">Keep all future detail forever</option>
      <option value="delete">Delete history older than three months</option>
    </select>
    {pending === "delete" && <strong role="alert">This permanently removes older sessions, network samples and daily summaries, including existing archives. Wrapped will lose those days.</strong>}
    {pending === "summarize" && <p>Older days keep app time, interval counts and network totals. Window titles and exact times expire.</p>}
    {pending === "forever" && <p>Existing detail stays too. Your database will keep growing.</p>}
    <p>After upgrading, restart your collector or sign out and back in to load the new policy.</p>
    <div><button className="button primary" disabled={!mode || mode === pending || busy} onClick={save}>{pending === "delete" ? "Confirm permanent deletion" : "Save history setting"}</button></div>
    {status && <p role="status">{status}</p>}
  </section>
}
