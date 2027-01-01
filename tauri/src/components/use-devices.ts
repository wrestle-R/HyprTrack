import { useCallback, useEffect, useRef, useState } from "react"
import { invoke } from "@tauri-apps/api/core"

export type Mode = "off" | "local" | "direct" | "tailscale"
type Peer = { id: string; name: string }
export type Phone = Peer & {
  online: boolean; paused: boolean; lastConnected: number; latency: number; route: Mode | ""
}
export type Invite = { image: string; expires: number }
type State = {
  mode: Mode; name: string; revision: number; devices: Phone[]; pending: Peer[]
  direct: boolean; mesh: boolean; needsSignIn: boolean; login: boolean; loginError: boolean
}
type Action = { op: "mode"; mode: Mode } | { op: "login"; enabled: boolean } |
  { op: "invite" | "cancelPair" | "signIn" } | { op: "rename"; id: string; name: string } |
  { op: "accept" | "reject" | "disconnect" | "reconnect" | "revoke"; id: string }

const message = (reason: unknown) => typeof reason === "string" && reason.length <= 200
  ? reason : "Can’t reach phone sharing. Check your connection and try again."

function request<T>(payload: Action | { op: "status"; revision: number }, signal?: AbortSignal) {
  const requestId = crypto.randomUUID()
  const cancel = () => { void invoke("connect_cancel", { requestId }).catch(() => {}) }
  signal?.addEventListener("abort", cancel, { once: true })
  return invoke<T>("connect_manage", { requestId, payload })
    .finally(() => signal?.removeEventListener("abort", cancel))
}

// A single status request sleeps in the desktop process until a change or
// timeout. Revision zero means no configured engine, so there's no watch.
export function useDevices() {
  const [state, setState] = useState<State>()
  const [invite, setInvite] = useState<Invite>()
  const [error, setError] = useState("")
  const [notice, setNotice] = useState("")
  const [busy, setBusy] = useState(false)
  const changing = useRef(false)
  const active = useRef(false)
  const watching = useRef<AbortController | null>(null)
  const issued = useRef(false)

  const discard = useCallback(() => {
    if (issued.current) {
      issued.current = false
      // The desktop also expires its one-time code independently of the view.
      void request({ op: "cancelPair" }).catch(() => {})
    }
    setInvite(undefined)
  }, [])

  const watch = useCallback(async () => {
    if (!active.current || changing.current) return
    watching.current?.abort()
    const controller = new AbortController()
    watching.current = controller
    let revision = 0
    try {
      for (;;) {
        const next = await request<State>({ op: "status", revision }, controller.signal)
        if (controller.signal.aborted || !active.current) return
        if (!next || !Array.isArray(next.devices) || !Array.isArray(next.pending)) throw new Error()
        if (revision === 0 || next.revision !== revision) {
          setState(next)
          if (next.pending.length || next.needsSignIn || next.mode === "off") {
            setInvite(undefined)
            issued.current = false
          }
        }
        revision = next.revision
        if (!revision) return
      }
    } catch (e) {
      if (!controller.signal.aborted && active.current) {
        discard()
        setState(undefined)
        setError(message(e))
      }
    }
  }, [discard])

  useEffect(() => {
    function hide() {
      active.current = false
      watching.current?.abort()
      discard()
      setState(undefined)
      setError("")
      setNotice("")
    }
    function resume() {
      if (document.hidden) hide()
      else if (!active.current) {
        active.current = true
        void watch()
      }
    }
    resume()
    document.addEventListener("visibilitychange", resume)
    window.addEventListener("pagehide", hide)
    window.addEventListener("pageshow", resume)
    return () => {
      hide()
      document.removeEventListener("visibilitychange", resume)
      window.removeEventListener("pagehide", hide)
      window.removeEventListener("pageshow", resume)
    }
  }, [discard, watch])

  const change = async (action: Action): Promise<boolean> => {
    if (changing.current || !active.current || !state) return false
    changing.current = true
    watching.current?.abort()
    setBusy(true)
    setError("")
    setNotice("")
    try {
      if (action.op === "invite") {
        if (state.mode === "off") {
          // Only the explicit first-use button can enable a route. Existing
          // pairings must never resume as a side effect of adding a new phone.
          if (state.devices.length) return false
          await request({ op: "mode", mode: "local" })
          if (!active.current) return false
        }
        issued.current = true
        const qr = await request<Invite>(action)
        if (active.current && issued.current) setInvite(qr)
      } else {
        await request(action)
        if (["mode", "cancelPair", "revoke", "disconnect"].includes(action.op)) {
          if (action.op === "mode" || action.op === "cancelPair" || ("id" in action && action.id === "*")) {
            issued.current = false
            setInvite(undefined)
          }
        }
        if (active.current) {
          if (action.op === "reject") setNotice("Pairing declined. This code can’t be used again.")
          if (action.op === "revoke") setNotice("Access revoked. A new code is required to pair again.")
          if (action.op === "cancelPair") setNotice("Pairing canceled. The old code no longer works.")
        }
      }
      return true
    } catch (e) {
      if (action.op === "invite") discard()
      if (active.current) setError(message(e))
      return false
    } finally {
      changing.current = false
      setBusy(false)
      void watch()
    }
  }
  const retry = () => {
    setError("")
    void watch()
  }
  const expired = useCallback(() => {
    issued.current = false
    setInvite(undefined)
    setNotice("The code expired. Choose Pair a phone for a new one.")
  }, [])
  return { state, busy, error, notice, change, invite, expired, retry }
}
