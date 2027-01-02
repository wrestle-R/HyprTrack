import { invoke } from "@tauri-apps/api/core"
import { isMac, isWindows } from "./login-recording"
import { memo, useDeferredValue, useEffect, useId, useMemo, useState } from "react"
import { HugeiconsIcon } from "@hugeicons/react"
import { ArrowDown01Icon, ArrowUp01Icon, InternetIcon } from "@hugeicons/core-free-icons"
import { Area, AreaChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis, type DotItemDotProps } from "recharts"
import { useDesktopQuery } from "../hooks/use-desktop-query"
import { getNetwork } from "../lib/desktop-api"
import { formatTimestamp } from "../lib/format"
import { applicationSearchText, filterApplications, formatBytes, sortApplications, type NetworkApplication, type NetworkData, type NetworkPoint } from "../lib/network"
import type { RangeKey } from "../lib/types"
import { DataPageSkeleton, RefreshStatus } from "./data-loading"
import "./dataflow.css"

const STATUS_LABELS: Record<string, string> = {
  recording: "Recording", setup_required: "Setup needed", offline: "Offline",
  starting: "Connecting", stopped: "Collector stopped", stale: "Collector unavailable",
  error: "Needs attention", not_running: "Waiting for collector",
}

function TransferTooltip({ active, payload, series }: {
  active?: boolean
  payload?: Array<{ payload?: NetworkPoint }>
  series: Series
}) {
  const point = payload?.[0]?.payload
  if (!active || !point) return null
  return <div className="chart-tooltip dataflow-tooltip">
    <span>{point.label} · IST</span>
    {series !== "upload" && <div><i className="dataflow-dot download" />Downloaded<strong>{point.rxBytes === null ? "No samples" : formatBytes(point.rxBytes)}</strong></div>}
    {series !== "download" && <div><i className="dataflow-dot upload" />Uploaded<strong>{point.txBytes === null ? "No samples" : formatBytes(point.txBytes)}</strong></div>}
  </div>
}

type Series = "both" | "download" | "upload"
const rangeLabels = { today: "Today", "7d": "7 days", "30d": "30 days" }

type Health = NetworkData["health"]
type Scope = "all" | NetworkApplication["scope"]
type Sort = "total" | "download" | "upload"

function recordingStatus({ state, detail }: Health) {
  if (state !== "recording") return STATUS_LABELS[state] ?? "Unavailable"
  if (isMac) return "Recording by process"
  if (!isWindows) return "Recording"
  if (detail === "windows:apps") return "Recording by app"
  if (detail === "windows:partial") return "Recording by app · Partial"
  if (detail.startsWith("windows:adapters:") || !detail) return "Recording by adapter"
  return "Recording"
}

function useTrafficApproval() {
  const [step, setStep] = useState<"idle" | "requesting" | "waiting" | "checked">("idle")
  const [error, setError] = useState("")
  const [sampleCheck, setSampleCheck] = useState(0)
  useEffect(() => {
    if (step !== "waiting") return
    // The recorder samples every five seconds, independently of dashboard refresh.
    const timer = window.setTimeout(() => {
      setSampleCheck(value => value + 1)
      setStep("checked")
    }, 9000)
    return () => window.clearTimeout(timer)
  }, [step])

  async function enable() {
    setError("")
    setStep("requesting")
    try {
      await invoke("windows_login", { action: "traffic" })
      setStep("waiting")
    } catch (reason) {
      const message = reason instanceof Error ? reason.message : String(reason)
      setError(/cancel|declin|denied|did not approve/i.test(message)
        ? "Windows approval was cancelled or denied. Adapter recording continues."
        : `Could not start per-app recording. ${message}`)
      setStep("idle")
    }
  }
  return { step, error, sampleCheck, enable }
}

function RecorderNotice({ health, approval, refreshing }: {
  health: Health
  approval: ReturnType<typeof useTrafficApproval>
  refreshing: boolean
}) {
  const { state, detail } = health
  if (state !== "recording") {
    if (!isMac && !isWindows) return <details className="panel dataflow-setup" open={state === "setup_required"}>
      <summary>Get Dataflow recording</summary>
      <p>{detail}</p>
      <p>Open the updated HyprTrack app once to export the collector files. Install NetHogs with TCP and UDP support, ACL tools and setcap from your distribution. The setup script grants a private NetHogs copy capture permissions for your user.</p>
      <pre><code>{'sudo bash ~/.local/bin/hyprtrack/collector/setup-network.sh "$(id -un)"'}</code></pre>
      <p>Restart your existing HyprTrack collector to record both screen time and internet usage. The dashboard runs as your ordinary user.</p>
    </details>
    return <div className="panel dataflow-setup">
      {state === "starting" ? "Waiting for the recorder’s first sample." : <>
        {state === "error" && detail && <p>{detail}</p>}
        <p>Check Record at login in Settings → General. {isMac
          ? "Allow HyprTrack in System Settings → General → Login Items & Extensions."
          : "Check that HyprTrack Recorder is enabled in Windows Settings → Apps → Startup."}</p>
      </>}
    </div>
  }
  if (!isWindows) return null
  if (detail === "windows:partial") return <div className="panel dataflow-setup" role="status">
    Windows dropped some network events. Per-app totals for this session may be low.
  </div>
  if (!detail) return <div className="panel dataflow-setup">
    An older recorder is reporting adapter totals. Restart the updated recorder to use per-app tracking.
  </div>
  if (detail !== "windows:adapters:access" && detail !== "windows:adapters:unavailable") return null

  const { step, error, enable } = approval
  const waiting = step === "waiting" || (step === "checked" && refreshing)
  return <div className="panel dataflow-setup dataflow-approval">
    <div>
      <strong>{detail === "windows:adapters:access" ? "Per-app usage needs Windows permission." : "Per-app recording is unavailable. The helper may be missing."}</strong>
      <p>Approve only the network helper in Windows. Access ends at sign-out or recorder restart. Login settings stay the same.</p>
      {waiting && <p role="status">Waiting for the first per-app sample…</p>}
      {step === "checked" && !refreshing && <p role="status">No per-app sample yet. Refresh to check again or retry.</p>}
      {error && <p role="alert">{error}</p>}
    </div>
    <button type="button" className="button secondary" onClick={enable} disabled={step === "requesting" || waiting}>
      {step === "requesting" ? "Waiting for Windows…" : error || step === "checked" && !waiting ? "Retry per-app usage" : "Enable per-app usage"}
    </button>
  </div>
}

export const DataflowPage = memo(function DataflowPage({ range, refreshVersion }: { range: RangeKey; refreshVersion: number }) {
  const [allHistory, setAllHistory] = useState(false)
  const [series, setSeries] = useState<Series>("both")
  const approval = useTrafficApproval()
  useEffect(() => setAllHistory(false), [range])
  const effectiveRange = allHistory ? "all" : range
  const query = useDesktopQuery(() => getNetwork(effectiveRange), [effectiveRange, refreshVersion, approval.sampleCheck], `network:${effectiveRange}`)
  if (query.loading || !query.data) {
    if (query.error) return <div className="error-state" role="alert"><strong>Could not load Dataflow</strong><p>{query.error}</p></div>
    return <DataPageSkeleton variant="overview" />
  }
  const data = query.data
  const total = data.rxBytes + data.txBytes
  const measured = data.observedSeconds > 0 || total > 0 || data.applications.length > 0
  return <div className="page-stack dataflow-page" aria-busy={query.refreshing}>
    <RefreshStatus refreshing={query.refreshing} error={query.error} />
    <header className="dataflow-intro">
      <h2>Internet usage{allHistory && <span> · {data.rangeLabel}</span>}</h2>
      <span className={`dataflow-status ${data.health.state}`} role="status"><i />{recordingStatus(data.health)}</span>
      {data.health.updatedAt && <span>Last report {formatTimestamp(data.health.updatedAt, true)}</span>}
      <button type="button" className="button secondary" aria-pressed={allHistory} onClick={() => setAllHistory(value => !value)}>
        {allHistory ? `Back to ${rangeLabels[range]}` : "All history"}
      </button>
    </header>
    <section className="dataflow-stats" aria-label="Internet usage totals">
      <div><span>Total transferred</span><strong>{measured ? formatBytes(total) : "—"}</strong></div>
      <div><span><HugeiconsIcon icon={ArrowDown01Icon} size={16} />Downloaded</span><strong>{measured ? formatBytes(data.rxBytes) : "—"}</strong></div>
      <div><span><HugeiconsIcon icon={ArrowUp01Icon} size={16} />Uploaded</span><strong>{measured ? formatBytes(data.txBytes) : "—"}</strong></div>
      <div><span>Time recorded</span><strong>{measured ? `${data.coveragePercent}%` : "—"}</strong></div>
    </section>
    <RecorderNotice health={data.health} approval={approval} refreshing={query.refreshing} />
    <TransferChart data={data} series={series} setSeries={setSeries} measured={measured} />
    <TrafficBreakdown data={data} total={total} measured={measured} />
    <footer className="dataflow-retention">
      <span>Manage history storage in Settings → History.</span>
      <span>Archived · {data.archivedDays} internet days · {data.archivedActivityDays} screen-time days</span>
    </footer>
  </div>
})

function rowLabel(scope: NetworkApplication["scope"]) {
  if (scope === "unknown") return "Unattributed"
  if (isMac) return "Process"
  if (scope === "system") return isWindows ? "Network adapter" : "System service"
  return "Application"
}

function unattributedSource(app: NetworkApplication) {
  if (app.scope !== "unknown") return null
  const id = app.appId.toLocaleLowerCase()
  const name = id === "unattributed:tcp" ? "TCP traffic"
    : id === "unattributed:udp" ? "UDP traffic"
      : "Unattributed traffic"
  return { name, detail: "Process not identified" }
}

const PAGE_SIZE = 50

const TrafficBreakdown = memo(function TrafficBreakdown({ data, total, measured }: {
  data: NetworkData
  total: number
  measured: boolean
}) {
  const { applications, health } = data
  const [search, setSearch] = useState("")
  const deferredSearch = useDeferredValue(search)
  const [scope, setScope] = useState<Scope>("all")
  const [sort, setSort] = useState<Sort>("total")
  const [limit, setLimit] = useState(PAGE_SIZE)
  const ranked = useMemo(() => sortApplications(applications, sort), [applications, sort])
  const searching = Boolean(deferredSearch.trim())
  const labels = useMemo(() => searching ? ranked.map(applicationSearchText) : null, [ranked, searching])
  const apps = useMemo(() => filterApplications(ranked, deferredSearch, scope, labels), [ranked, deferredSearch, scope, labels])
  const unknown = useMemo(() => applications.reduce(
    (sum, app) => app.scope === "unknown" ? sum + app.rxBytes + app.txBytes : sum, 0
  ), [applications])
  const adapters = useMemo(() => isWindows && applications.some(app => app.scope === "system"), [applications])
  const byApp = useMemo(() => isWindows && applications.some(app => app.scope !== "system"), [applications])
  const liveAdapters = health.state === "recording" && (!health.detail || health.detail.startsWith("windows:adapters:"))
  const title = isMac ? "Processes" : isWindows ? "Apps & adapters" : "Applications & services"
  function filter(value: string, kind: Scope) {
    setSearch(value)
    setScope(kind)
    setLimit(PAGE_SIZE)
  }
  return <section className="panel dataflow-apps">
    <div className="panel-header">
      <h2>{title}</h2>
      <span>{apps.length === applications.length ? `${applications.length} recorded` : `${apps.length} of ${applications.length}`}</span>
    </div>
    {applications.length > 0 && <div className="dataflow-filters">
      <input className="input" type="search" placeholder={isWindows ? "Search apps and adapters" : isMac ? "Search processes" : "Search apps and services"}
        aria-label={`Search ${title.toLowerCase()}`} data-page-search value={search} onChange={event => filter(event.target.value, scope)} />
      {!isMac && <select className="select" aria-label="Filter by type" value={scope} onChange={event => filter(search, event.target.value as Scope)}>
        <option value="all">All activity</option><option value="app">{isWindows ? "Apps" : "User apps"}</option>
        <option value="system">{isWindows ? "Adapters" : "System services"}</option><option value="unknown">Unattributed</option>
      </select>}
      <select className="select" aria-label="Sort by usage" value={sort} onChange={event => { setSort(event.target.value as Sort); setLimit(PAGE_SIZE) }}>
        <option value="total">Most data</option><option value="download">Most downloaded</option><option value="upload">Most uploaded</option>
      </select>
    </div>}
    {isWindows && adapters && <p className="dataflow-accounting">
      {byApp ? "This range includes both per-app and adapter totals." : "This range has only adapter totals."} Adapter traffic cannot be assigned to apps.
    </p>}
    {apps.length ? <>
      <ApplicationTable apps={apps} limit={limit} rangeLabel={data.rangeLabel} total={total} />
      {limit < apps.length && <button type="button" className="button secondary dataflow-more" onClick={() => setLimit(limit + PAGE_SIZE)}>
        Show {Math.min(PAGE_SIZE, apps.length - limit)} more
      </button>}
    </> : <div className="dataflow-table-empty">
      {applications.length ? <>
        No matches for these filters.
        <button type="button" className="button secondary" onClick={() => filter("", "all")}>Clear filters</button>
      </> : !measured ? "No usage recorded for this period." : total === 0 ? "No transfers recorded for this period." : "No breakdown available for this period."}
    </div>}
    {unknown > 0 && <p className="dataflow-footnote">{formatBytes(unknown)} could not be linked to a process. The total includes this unattributed traffic.</p>}
    <div className="dataflow-accounting">
      {isWindows ? <>
        {(byApp || !liveAdapters) && <p>Per-app estimates group TCP and UDP traffic by executable name. They exclude loopback traffic. HyprTrack stores no network addresses.</p>}
        {(adapters || liveAdapters) && <p>Adapter totals include LAN traffic. A VPN or virtual adapter can count a transfer twice.</p>}
      </> : isMac ? <p>macOS nettop tracks usage by process. Short transfers can be missed and totals can include local traffic.</p>
        : <p>Browser tabs stay together. Physical interfaces include LAN transfers. Loopback and virtual interfaces are excluded. Totals can differ from your provider’s meter.</p>}
    </div>
  </section>
})

// Urgent search input updates can reuse the table until the deferred filter changes.
const ApplicationTable = memo(function ApplicationTable({ apps, limit, rangeLabel, total }: {
  apps: NetworkApplication[]
  limit: number
  rangeLabel: string
  total: number
}) {
  return <table className="data-table">
      <caption className="sr-only">Internet usage by {isWindows ? "app and adapter" : isMac ? "process" : "application"} for {rangeLabel}</caption>
      <thead><tr><th>{isWindows ? "Source" : isMac ? "Process" : "Application"}</th><th>Downloaded</th><th>Uploaded</th><th>Total data</th></tr></thead>
      <tbody>
        {apps.slice(0, limit).map((app, index) => {
          const bytes = app.rxBytes + app.txBytes
          const share = total ? bytes / total * 100 : 0
          const download = formatBytes(app.rxBytes)
          const upload = formatBytes(app.txBytes)
          const source = unattributedSource(app)
          return <tr key={index}>
            <td><div className="dataflow-app-identity">
              <span className="dataflow-rank">{index + 1}</span>
              {source && <span className="dataflow-unattributed-icon" aria-hidden="true"><HugeiconsIcon icon={InternetIcon} size={14} strokeWidth={1.5} /></span>}
              <div>
                <strong title={source?.name ?? app.appName}>{source?.name ?? app.appName}</strong>
                <small>{source?.detail ?? rowLabel(app.scope)}</small>
                <span className="dataflow-directions">
                  <span><span aria-hidden="true">↓ </span><span className="sr-only">Downloaded </span>{download}</span>
                  <span><span aria-hidden="true">↑ </span><span className="sr-only">Uploaded </span>{upload}</span>
                </span>
              </div>
            </div></td>
            <td>{download}</td>
            <td>{upload}</td>
            <td>
              <strong>{formatBytes(bytes)}</strong>
              <div className="dataflow-share" role="img" aria-label={`${Math.round(share)}% of all recorded data`}>
                <span style={{ width: `${bytes ? Math.max(1, share) : 0}%` }} />
              </div>
            </td>
          </tr>
        })}
      </tbody>
    </table>
})

// A sample between two gaps has no line segment. Keep it visible, including at 0 B.
function isolatedSample({ cx, cy, stroke, index, points }: DotItemDotProps) {
  if (cy == null || points[index - 1]?.y != null || points[index + 1]?.y != null) return null
  return <circle cx={cx} cy={cy} r={3} fill={stroke} />
}

const TransferChart = memo(function TransferChart({
  data, series, setSeries, measured,
}: {
  data: NetworkData
  series: Series
  setSeries: (series: Series) => void
  measured: boolean
}) {
  const gradientId = useId().replace(/:/g, "")
  const totals = [
    series !== "upload" && `${formatBytes(data.rxBytes)} downloaded`,
    series !== "download" && `${formatBytes(data.txBytes)} uploaded`,
  ].filter(Boolean).join(" and ")
  return <section className="panel dataflow-chart-panel">
      <div className="panel-header">
        <div>
          <h2>Transfers over time</h2>
          <p>{data.rangeLabel} · IST{measured && ` · ${data.coveragePercent}% recorded. Gaps mean no samples.`}</p>
        </div>
        {measured && <div className="segmented-control" role="group" aria-label="Graph series">
          {(["both", "download", "upload"] as const).map(value => <button type="button" key={value} className={series === value ? "active" : ""} aria-pressed={series === value} onClick={() => setSeries(value)}>
            {value === series ? <span aria-hidden="true" className="dataflow-check">✓</span>
              : value !== "both" && <i className={`dataflow-dot ${value}`} />}
            {value === "both" ? "Both" : value === "download" ? "Download" : "Upload"}
          </button>)}
        </div>}
      </div>
      {measured ? <div className="dataflow-chart" role="img" aria-label={`Internet usage for ${data.rangeLabel}, ${totals}.`}>
          <ResponsiveContainer width="100%" height="100%" minWidth={0}>
            <AreaChart data={data.timeline} margin={{ top: 16, right: 12, bottom: 0, left: 0 }} accessibilityLayer>
              <defs><linearGradient id={`${gradientId}-rx`} x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stopColor="var(--primary)" stopOpacity={0.2} /><stop offset="100%" stopColor="var(--primary)" stopOpacity={0} /></linearGradient><linearGradient id={`${gradientId}-tx`} x1="0" y1="0" x2="0" y2="1"><stop offset="0%" stopColor="var(--signal)" stopOpacity={0.12} /><stop offset="100%" stopColor="var(--signal)" stopOpacity={0} /></linearGradient></defs>
              <CartesianGrid stroke="var(--border)" strokeDasharray="3 6" vertical={false} />
              <XAxis dataKey="label" tick={{ fill: "var(--muted-foreground)", fontSize: 11 }} tickLine={false} axisLine={false} minTickGap={32} tickMargin={12} />
              <YAxis tickFormatter={formatBytes} tick={{ fill: "var(--muted-foreground)", fontSize: 11 }} axisLine={false} tickLine={false} allowDecimals={false} width={65} />
              <Tooltip filterNull={false} content={<TransferTooltip series={series} />} cursor={{ stroke: "var(--muted-foreground)", strokeDasharray: "3 4" }} />
              {series !== "upload" ? <Area type="monotone" dataKey="rxBytes" name="Downloaded" stroke="var(--primary)" fill={`url(#${gradientId}-rx)`} strokeWidth={2.4} connectNulls={false} isAnimationActive={false} dot={isolatedSample} activeDot={{ r: 4, strokeWidth: 3, stroke: "var(--card)" }} /> : null}
              {series !== "download" ? <Area type="monotone" dataKey="txBytes" name="Uploaded" stroke="var(--signal)" fill={`url(#${gradientId}-tx)`} strokeWidth={2} strokeDasharray="5 4" connectNulls={false} isAnimationActive={false} dot={isolatedSample} activeDot={{ r: 4, strokeWidth: 3, stroke: "var(--card)" }} /> : null}
            </AreaChart>
          </ResponsiveContainer>
        </div>
        : <div className="dataflow-empty">
          <HugeiconsIcon icon={InternetIcon} size={30} strokeWidth={1.4} />
          <h3>No measurements for this period</h3>
          <p>{data.health.state === "recording" ? "Waiting for the first sample. Refresh in a few seconds." : "Check the recorder status above or try another date range."}</p>
        </div>}
    </section>
})
