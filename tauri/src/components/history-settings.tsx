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
    <p>Cleanup runs on India time. Existing summaries cannot be expanded back into sessions.</p>
    <select className="select" aria-label="History storage" disabled={!mode || busy} value={pending} onChange={event => { setPending(event.target.value); setStatus("") }}>
      {!mode && <option value="">Loading…</option>}
      <option value="summarize">Smart storage (recommended)</option>
      <option value="forever">Keep everything</option>
      <option value="delete">Privacy mode</option>
    </select>
    {pending === "delete" && <strong role="alert">Permanently delete sessions, network samples and daily summaries older than three calendar months, including existing archives. Wrapped will lose those days.</strong>}
    {pending === "summarize" && <p>Keep screen-time detail for three calendar months and network detail for 30 days. Daily app totals and network coverage stay forever for trends and Wrapped.</p>}
    {pending === "forever" && <p>Keep all available and future details and summaries indefinitely. Your database will keep growing.</p>}
    <p>After upgrading, restart your collector or sign out and back in to load the new policy.</p>
    <div><button className="button primary" disabled={!mode || mode === pending || busy} onClick={save}>{pending === "delete" ? "Confirm permanent deletion" : "Save history setting"}</button></div>
    {status && <p role="status">{status}</p>}
  </section>
}
