import { useEffect, useState } from "react"
import { invoke } from "@tauri-apps/api/core"

export const isMac = /^Mac/.test(navigator.platform)

export const isWindows = /^Win/.test(navigator.platform)
export const hasLoginControl = isMac || isWindows

type Status = "enabled" | "disabled" | "repair"

export function LoginRecording({ windows = isWindows }: { windows?: boolean }) {
  const command = windows ? "windows_login" : "mac_login"
  const [status, setStatus] = useState<Status>()
  const [error, setError] = useState("")
  const [busy, setBusy] = useState(false)
  useEffect(() => {
    let live = true
    invoke<Status>(command, { action: "status" })
      .then(value => { if (live) setStatus(value) })
      .catch(error => { if (live) setError(String(error)) })
    return () => { live = false }
  }, [command])
  async function change(action: "enable" | "disable" | "status") {
    setBusy(true)
    setError("")
    try { setStatus(await invoke<Status>(command, { action })) }
    catch (e) { setError(String(e)) }
    finally { setBusy(false) }
  }
  return <section className="settings-section" aria-busy={busy}>
    <h2>Record at login</h2>
    {windows ? <p>Record foreground apps, window titles and network adapter totals on this PC. Recording starts now and at sign-in, even with the dashboard closed.</p> :
    <p>Record app time and process traffic in the background, even with the dashboard closed. Window titles are optional and need Accessibility access for the recorder.</p>}
    <p role="status">{busy ? "Saving…" : status === "enabled" ? (windows ? "Enabled for this Windows user." : "Enabled for this Mac user.") : status === "repair" ? "The login item needs attention." : status === "disabled" ? (windows ? "Off. Your history stays on this PC." : "Off. Your history stays on this Mac.") : error ? "" : "Checking login items…"}</p>
    <div className="app-update-actions">
      {status !== "enabled" && <button className="button primary" disabled={busy || (!status && !error)}
        onClick={() => void change(status ? "enable" : "status")}>{status === "repair" ? "Repair login item" : !status && error ? "Retry" : "Start recording at login"}</button>}
      {(status === "enabled" || status === "repair") && <button className="button secondary" disabled={busy}
        onClick={() => void change("disable")}>Stop recording and remove login item</button>}
    </div>
    {error && <p role="alert">{error}</p>}
  </section>
}
