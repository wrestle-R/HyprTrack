import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react"
import { invoke } from "@tauri-apps/api/core"
import { fetchReport, today, type Pages, type ReportPayload } from "../../../connect/web/data.js"
import { renderCombined } from "../../../connect/web/combined.js"
import { loadingReport, renderPhone } from "../../../connect/web/report.js"
import type { RangeKey } from "../lib/types"
import "../../../connect/web/combined.css"
import "./combined-overview.css"

type Phone = { id: string; name: string; online: boolean; paused: boolean; lastConnected: number }
type Status = { mode: string; revision: number; devices: Phone[] }
type Payload = ReportPayload | { op: "status"; revision: number }
type Scope = { id: string; both: boolean }

async function read<T>(payload: Payload, signal: AbortSignal) {
  signal.throwIfAborted()
  const requestId = crypto.randomUUID()
  const cancel = () => { void invoke("connect_cancel", { requestId }).catch(() => {}) }
  signal.addEventListener("abort", cancel, { once: true })
  try {
    const response = await invoke<T>("connect_read", { payload, requestId })
    signal.throwIfAborted()
    return response
  } finally {
    signal.removeEventListener("abort", cancel)
  }
}

// A long-lived status read wakes on a pairing change. An unconfigured or
// disabled connection is quiet until a refresh or focus change.
function useOnlinePhones(refresh: number) {
  const [devices, setDevices] = useState<Phone[]>()
  const watch = useRef<AbortController | null>(null)
  const stop = useCallback(() => {
    watch.current?.abort()
    watch.current = null
  }, [])
  const check = useCallback(() => {
    if (document.hidden || watch.current) return
    const session = new AbortController()
    watch.current = session
    async function listen() {
      let revision = 0
      try {
        while (!session.signal.aborted && !document.hidden) {
          const next = await read<Status>({ op: "status", revision }, session.signal)
          if (session.signal.aborted || document.hidden) return
          if (!["local", "tailscale", "direct"].includes(next.mode) || !next.revision) {
            setDevices([])
            return
          }
          if (revision !== next.revision) {
            const online = next.devices.filter(device => device.online && !device.paused && device.lastConnected > 0)
            // The service returns a stable ID order. Names are display
            // labels only, and two phones can have the same factory name.
            const ambiguous = online.some((p, i) => p.name === "This desktop" || p.name === "Combined"
              || online.findIndex(other => other.name === p.name) !== i)
            setDevices(ambiguous ? online.map((device, i) => ({
              ...device, name: `${i + 1} · ${device.name}`,
            })) : online)
          }
          revision = next.revision
        }
      } catch {
        if (!session.signal.aborted) setDevices([])
      } finally {
        if (watch.current === session) watch.current = null
      }
    }
    void listen()
  }, [])
  useEffect(() => {
    function hide() {
      stop()
      setDevices([])
    }
    function resume() { if (document.hidden) hide(); else check() }
    document.addEventListener("visibilitychange", resume)
    window.addEventListener("focus", check)
    window.addEventListener("pageshow", check)
    window.addEventListener("pagehide", hide)
    return () => {
      stop()
      window.removeEventListener("pagehide", hide)
      window.removeEventListener("pageshow", check)
      window.removeEventListener("focus", check)
      document.removeEventListener("visibilitychange", resume)
    }
  }, [check, stop])
  useEffect(() => { check() }, [refresh, check])
  return devices
}

type LiveProps = { id: string; range: RangeKey; through: string; refresh: number; both: boolean }

function LiveReport({ id, range, through, refresh, both }: LiveProps) {
  const target = useRef<HTMLDivElement>(null)
  const pages = useRef<Pages>(new Map())
  const [state, setState] = useState<"loading" | "ready" | "failed">("loading")
  const [retry, setRetry] = useState(0)
  // Reserve the same grid as the companion before painting a new scope.
  // A refresh of the same scope leaves its unchanged content in place.
  useLayoutEffect(() => {
    if (state === "loading") target.current!.replaceChildren(loadingReport(both))
  }, [state, both])
  // This subtree has a fresh key for each peer, connection, range and mode.
  useLayoutEffect(() => {
    const root = target.current!
    return () => {
      pages.current.clear()
      root.replaceChildren()
    }
  }, [])
  useEffect(() => {
    const abort = new AbortController()
    const count = range === "today" ? 1 : range === "7d" ? 7 : 30
    const root = target.current!
    async function load() {
      try {
        const result = await fetchReport(read, id, count, through, abort.signal, pages.current, both)
        if (abort.signal.aborted || document.hidden) return
        if (result.changed || !root.hasChildNodes() || root.querySelector(".placeholder")) {
          const previous = root.querySelector<HTMLButtonElement>('.bucket[aria-pressed="true"]')
          const focused = previous && previous === document.activeElement
          const expanded = root.querySelector("details[open]") !== null
          root.replaceChildren(both ? renderCombined(result, previous?.dataset.start)
            : renderPhone(result.phone.days, result.phone.labels, previous?.dataset.start))
          const details = root.querySelector("details")
          if (details && expanded) details.open = true
          if (focused) root.querySelector<HTMLButtonElement>('.bucket[aria-pressed="true"]')?.focus({ preventScroll: true })
        }
        pages.current = result.next
        setState("ready")
      } catch {
        if (abort.signal.aborted) return
        abort.abort()
        pages.current.clear()
        root.replaceChildren()
        setState("failed")
      }
    }
    void load()
    return () => abort.abort()
  }, [id, range, through, both, refresh, retry])
  return <section className="live-overview" aria-label={both ? "Combined report" : "Phone report"}>
    {state === "loading" && <p role="status">Reading {both ? "both devices" : "your phone"}…</p>}
    {state === "failed" && <div className="live-notice" role="status">
      Couldn’t read this period. Check the connection and the time on both devices.
      <button className="button secondary" onClick={() => { setState("loading"); setRetry(n => n + 1) }}>Try again</button>
    </div>}
    <div className="ht-pair" aria-busy={state === "loading"} ref={target} />
  </section>
}

type OverviewProps = { children: ReactNode; range: RangeKey; refreshVersion: number; initialPhone?: string }

export function CombinedOverview({ enabled = true, ...props }: OverviewProps & { enabled?: boolean }) {
  return enabled ? <NativeOverview {...props} /> : props.children
}

function NativeOverview({ children, range, refreshVersion, initialPhone }: OverviewProps) {
  const online = useOnlinePhones(refreshVersion)
  const [scope, setScope] = useState<Scope | undefined>(() =>
    initialPhone ? { id: initialPhone, both: false } : undefined)
  if (scope && !online) return <div className="live-notice" role="status">Checking phone connection…</div>
  const phones = online ?? []
  const phone = phones.find(p => p.id === scope?.id)
  const through = today()
  const active = phone && scope
  return <>
    {phones.length > 0 && <div className="live-devices">
      <div className="segmented-control" role="group" aria-label="Report devices">
        <button type="button" aria-pressed={!active} className={!active ? "active" : ""}
          onClick={() => setScope(undefined)}>This desktop</button>
        {phones.map(p => <button type="button" key={p.id} title={p.name} aria-pressed={phone === p && !scope?.both}
          className={phone === p && !scope?.both ? "active" : ""}
          onClick={() => setScope({ id: p.id, both: false })}>{p.name}</button>)}
        {(phones.length === 1 || phone) && <button type="button" aria-pressed={!!active?.both}
          className={active?.both ? "active" : ""}
          onClick={() => setScope({ id: (phone ?? phones[0]).id, both: true })}>
          {phones.length === 1 ? "Combined" : "Desktop + " + phone?.name}
        </button>}
      </div>
      {active && <span>Live from {phone.name}</span>}
    </div>}
    {scope && !phone && <div className="live-notice" role="status">
      Phone unavailable. Showing this desktop.
      <button type="button" className="button secondary" onClick={() => setScope(undefined)}>Dismiss</button>
    </div>}
    {phone && scope ? <LiveReport key={[phone.id, phone.lastConnected, scope.both, range, through].join("/")}
      id={phone.id} both={scope.both} refresh={refreshVersion} range={range} through={through} /> : children}
  </>
}
