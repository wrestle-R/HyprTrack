import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react"
import { keepPaired, readSnapshots, saveSnapshots, type Cache } from "../lib/report-snapshots"
import { SharedPage } from "./shared-page"
import { connectRequest } from "../lib/connect-request"
import { fetchReport, today, type Pages, type ReportPayload } from "../../../connect/web/data.js"
import { renderCombined } from "../../../connect/web/combined.js"
import { loadingReport, renderPhone } from "../../../connect/web/report.js"
import type { RangeKey } from "../lib/types"
import "../../../connect/web/combined.css"
import "./combined-overview.css"

type Phone = { sample?: boolean; id: string; name: string; online: boolean; paused: boolean; lastConnected: number }
type Status = { mode: string; revision: number; devices: Phone[] }
type Payload = ReportPayload | { op: "status"; revision: number }
type Scope = { id: string; both: boolean }

function read<T>(payload: Payload, signal: AbortSignal) {
  return connectRequest<T>("connect_read", payload, signal)
}

// A long-lived status read wakes on a pairing change. An unconfigured or
// disabled connection is quiet until a refresh or focus change.
function usePhones(refresh: number, cache: Cache, visible: boolean) {
  const [devices, setDevices] = useState<Phone[]>()
  const restored = useRef(false)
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
            cache.clear()
            saveSnapshots(cache)
            setDevices([])
            return
          }
          if (revision !== next.revision) {
            const paired = next.devices.filter(device => !device.paused && device.lastConnected > 0)
            const first = !restored.current
            if (first) {
              const history = await readSnapshots()
              if (session.signal.aborted || document.hidden) return
              for (const [key, value] of history) cache.set(key, value)
              restored.current = true
            }
            const size = cache.size
            keepPaired(cache, new Set(paired.map(p => p.id)), Date.now())
            if (first || size !== cache.size) saveSnapshots(cache)
            const online = paired.filter(p => p.online || Array.from(cache.values()).some(entry => entry.id === p.id))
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
        if (!session.signal.aborted) setDevices(old => old?.map(p => ({...p, online:false})) ?? [])
      } finally {
        if (watch.current === session) watch.current = null
      }
    }
    void listen()
  }, [cache])
  useEffect(() => {
    function hide() {
      stop()
      setDevices(undefined)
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
  useEffect(() => { check() }, [refresh, check, visible])
  return devices
}

type LiveProps = { phone: Phone; range: RangeKey; through: string; refresh: number; both: boolean
  page: string; cache: Cache; cacheKey: string }

function LiveReport({ phone, range, through, refresh, both, page, cache, cacheKey }: LiveProps) {
  const { id, online, lastConnected } = phone
  const target = useRef<HTMLDivElement>(null)
  const pages = useRef<Pages>(new Map())
  const [saved, setSaved] = useState(() => cache.get(cacheKey))
  const [failed, setFailed] = useState(false)
  const [confirmed, setConfirmed] = useState(false)
  const [retry, setRetry] = useState(0)
  const data = saved?.data
  const live = online && confirmed && !failed && saved?.connection === lastConnected
  useLayoutEffect(() => {
    const root = target.current
    if (!root) return
    if (!data) {
      if (!failed && online) root.replaceChildren(loadingReport(both))
      else root.replaceChildren()
      return
    }
    const previous = root.querySelector<HTMLButtonElement>('.bucket[aria-pressed="true"]')
    const focused = previous && previous === document.activeElement
    const expanded = root.querySelector("details[open]") !== null
    root.replaceChildren(both ? renderCombined(data, previous?.dataset.start, true)
      : renderPhone(data.phone.days, data.phone.labels, previous?.dataset.start))
    const details = root.querySelector("details")
    if (details && expanded) details.open = true
    if (focused) root.querySelector<HTMLButtonElement>('.bucket[aria-pressed="true"]')?.focus({ preventScroll: true })
  }, [data, both, page, failed, online])

  useEffect(() => {
    if (!online) { setConfirmed(false); pages.current.clear(); return }
    const abort = new AbortController()
    const count = range === "today" ? 1 : range === "7d" ? 7 : 30
    async function load() {
      try {
        const result = await fetchReport(read, id, count, through, abort.signal, pages.current, both)
        if (abort.signal.aborted || document.hidden) return
        pages.current = result.next
        // Never keep raw interval pages with an offline report. Commit both
        // totals together, scoped to a single pairing, zone and date range.
        const previous = cache.get(cacheKey)
        const data = !result.changed && previous ? previous.data : { ...result, next: new Map() }
        const current = { id, data, at: Date.now(), connection: lastConnected }
        cache.delete(cacheKey)
        cache.set(cacheKey, current)
        if (cache.size > 6) cache.delete(Array.from(cache.keys())[0])
        saveSnapshots(cache)
        setSaved(current)
        setConfirmed(true)
        setFailed(false)
      } catch {
        if (abort.signal.aborted) return
        abort.abort()
        pages.current.clear()
        setConfirmed(false)
        setFailed(true)
      }
    }
    void load()
    return () => abort.abort()
  }, [id, range, through, both, refresh, retry, online, lastConnected, cacheKey, cache])
  const pending = !data && !failed && online
  return <section className="live-overview" aria-label={both ? "Combined report" : "Phone report"}>
    {saved && !phone.sample && <div className={"sync-state" + (live ? " fresh" : "")} role="status">
      <span>{live ? "Live from " + phone.name : online && !failed ? "Syncing…" : "Offline"}</span> · <time dateTime={new Date(saved.at).toISOString()}>
        {new Date(saved.at).toLocaleString([], { month:"short", day:"numeric", hour:"numeric", minute:"2-digit" })}
      </time>
    </div>}
    {pending && <p role="status">Reading {both ? "both devices" : "your phone"}…</p>}
    {!online && !saved && <p role="status">Offline · No saved report for these dates.</p>}
    {failed && online && <div className="live-notice" role="status">
      {saved ? "Refresh failed." : "Couldn’t read this period. Check the connection and the time on both devices."}
      <button className="button secondary" onClick={() => { setFailed(false); setRetry(n => n + 1) }}>Try again</button>
    </div>}
    {page === "overview" || !data ? <div className="ht-pair" aria-busy={pending} ref={target} />
      : <SharedPage key={page} page={page} report={data} id={id} online={!!live} at={saved.at} />}
  </section>
}

type OverviewProps = { children: ReactNode; range: RangeKey; refreshVersion: number; initialPhone?: string; page?: string; active?: boolean }

export function CombinedOverview({ enabled = true, ...props }: OverviewProps & { enabled?: boolean }) {
  return enabled ? <NativeOverview {...props} /> : props.children
}

function NativeOverview({ children, range, refreshVersion, initialPhone, page = "overview", active: visible = true }: OverviewProps) {
  const [cache] = useState<Cache>(() => new Map())
  const online = usePhones(refreshVersion, cache, visible)
  const [scope, setScope] = useState<Scope | undefined>(() =>
    initialPhone ? { id: initialPhone, both: false } : undefined)
  useEffect(() => {
    if (initialPhone) setScope({ id: initialPhone, both: false })
  }, [initialPhone])
  if (!visible) return null
  if (scope && !online) return <div className="live-notice" role="status">Checking phone connection…</div>
  const phones = online ?? []
  const phone = phones.find(p => p.id === scope?.id)
  const through = today()
  const active = phone && scope
  const cacheKey = JSON.stringify([phone?.id, scope?.both, range, through, Intl.DateTimeFormat().resolvedOptions().timeZone])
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
    </div>}
    {scope && !phone && <div className="live-notice" role="status">
      Phone unavailable. Showing this desktop.
      <button type="button" className="button secondary" onClick={() => setScope(undefined)}>Dismiss</button>
    </div>}
    {phone && scope ? <LiveReport key={cacheKey} cacheKey={cacheKey} cache={cache} page={page}
      phone={phone} both={scope.both} refresh={refreshVersion} range={range} through={through} /> : children}
  </>
}
