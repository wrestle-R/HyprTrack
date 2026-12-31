import { useState } from "react"
import { invoke } from "@tauri-apps/api/core"

export function ConnectSettings() {
  const [opening, setOpening] = useState(false)
  const [error, setError] = useState("")

  async function openConnect() {
    setError("")
    setOpening(true)
    try {
      await invoke("open_connect")
    } catch (reason) {
      setError(typeof reason === "string" ? reason : "Could not open HyprTrack Connect. Try again.")
    } finally {
      setOpening(false)
    }
  }

  return <section className="settings-section" aria-busy={opening}>
    <h2>HyprTrack Connect</h2>
    <p>Pair your phone and manage devices in your browser. When enabled, Connect keeps running after you close HyprTrack.</p>
    <button type="button" className="button secondary" disabled={opening} onClick={openConnect}>
      {opening ? "Opening…" : "Open Connect"}
    </button>
    {error && <p role="alert">{error}</p>}
  </section>
}
