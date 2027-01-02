import { useEffect, useMemo, useState } from "react"
import { HugeiconsIcon } from "@hugeicons/react"
import { ComputerIcon, SmartPhone01Icon } from "@hugeicons/core-free-icons"
import { connectRequest } from "../lib/connect-request"
import type { ReportResult, Source } from "../../../connect/web/data.js"
import { bytes, duration } from "../../../connect/web/report.js"

type Device = "Desktop" | "Phone"
type Entry = { device: Device; name: string; ms: number; rx: number; tx: number }
type Props = { page: string; report: ReportResult; id: string; online: boolean; at: number }
const clock = new Intl.DateTimeFormat(undefined, {hour:"2-digit",minute:"2-digit"})
const date = new Intl.DateTimeFormat(undefined, {weekday:"short",month:"short",day:"numeric"})
const title = (source: Source, id: string) => {
  if (id === "#other") return "Other apps"
  const label = source.labels.get(id) || id
  return label === "com.t3tools.T3Code" ? "T3 Code" : label
}

function collect(source: Source, device: Device) {
  const apps = new Map<string, Entry>()
  function entry(id: string) {
    const row = apps.get(id) ?? {device, name:title(source,id), ms:0, rx:0, tx:0}
    apps.set(id, row)
    return row
  }
  let rx = 0, tx = 0, readings = 0
  for (const day of source.days) {
    if (day.available) for (const [id, ms] of Object.entries(day.apps || {})) {
      if (Number.isSafeInteger(ms) && ms > 0 && ms <= day.ms) entry(id).ms += ms
    }
    if (!day.network) continue
    rx += day.rx
    tx += day.tx
    readings++
    for (const [id, [down, up]] of Object.entries(day.traffic || {})) {
      if (![down,up].every(n => Number.isSafeInteger(n) && n >= 0) || down > day.rx || up > day.tx) continue
      entry(id).rx += down
      entry(id).tx += up
    }
  }
  return {device, apps: Array.from(apps.values()), rx, tx, readings, source}
}

function DeviceLabel({device}: {device:Device}) {
  return <span className={"source-label " + device.toLowerCase()}>
    <HugeiconsIcon icon={device === "Phone" ? SmartPhone01Icon : ComputerIcon} size={16} aria-hidden />{device}
  </span>
}

type Session = { start: number; end: number; name: string; device: Device }
type Timeline = { v:number; detail:boolean; more:boolean; next:number; labels?:Record<string,string>
  intervals: [number,number,string][] }

async function sessions(id: string, device: Device, day: string, signal: AbortSignal) {
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone
  const start = new Date(day + "T00:00:00")
  const end = new Date(start)
  end.setDate(end.getDate()+1)
  const rows: Session[] = []
  for (let n = 0; n < 100; n++) {
    const request = JSON.stringify({v:1, kind:"timeline", zone, from:day, through:day, cursor:rows.length})
    const result = await connectRequest<Timeline>("connect_read",
      {op:device === "Phone" ? "query" : "localReport", id, request}, signal)
    if (!result.detail) return null
    const part = result.intervals
    if (result.v !== 1 || !Array.isArray(part) || part.length > 1024 ||
        result.next !== rows.length + part.length || (result.more && !part.length)) throw Error()
    for (const [a,b,app] of part) {
      if (!Number.isSafeInteger(a) || !Number.isSafeInteger(b) || a < +start || b > +end || a >= b ||
          typeof app !== "string") throw Error()
      const label = result.labels?.[app]
      rows.push({start:a, end:b, device, name:typeof label === "string" ? label : app})
    }
    if (!result.more) return rows
  }
  throw Error()
}

// A page change keeps the latest timeline in memory only. Dropping its
// parent report also releases these session rows.
type TimelineView = {day:string; rows:Session[]; missing:Device[]; at:number}
const timelines = new WeakMap<ReportResult, TimelineView>()

function Activity({id, report, at, online}: Props) {
  const days = report.phone.days
  const [day,setDay] = useState(days[days.length-1].date)
  const [limit,setLimit] = useState(50)
  const [result,setResult] = useState(() => timelines.get(report))
  const [failed,setFailed] = useState(false)
  const both = !!report.desktop
  useEffect(() => {
    const saved = timelines.get(report)
    if (saved?.day === day && saved.at === at) { setResult(saved); return }
    if (!online) return
    const abort = new AbortController()
    const devices: Device[] = both ? ["Phone","Desktop"] : ["Phone"]
    setFailed(false)
    Promise.all(devices.map(d => sessions(id,d,day,abort.signal))).then(parts => {
      if (abort.signal.aborted) return
      const next = {day, at, missing:devices.filter((_,i) => !parts[i]),
        rows:parts.flatMap(p => p ?? []).sort((a,b) => b.start-a.start)}
      if (!next.missing.length) timelines.set(report, next)
      setResult(next)
    }).catch(() => { if (!abort.signal.aborted) setFailed(true) })
    return () => abort.abort()
  }, [id,both,online,day,at,report])
  const current = result?.day === day ? result : undefined
  return <div className="shared-card">
    <div className="shared-bar"><h3>Sessions</h3>
      <select aria-label="Session date" value={day} onChange={e => {setDay(e.target.value); setLimit(50)}}>
        {days.slice().reverse().map(d => <option value={d.date} key={d.date}>{date.format(new Date(d.date+"T12:00:00"))}</option>)}
      </select>
    </div>
    {failed && <p>Couldn’t refresh sessions. Try Refresh.</p>}
    {!current && !failed && <p>{online ? "Reading sessions…" : "Reconnect to load sessions for this day."}</p>}
    {current && <>
      {current.at !== at && <p>Sessions as of {clock.format(current.at)}</p>}
      {current.missing.map(d => <p key={d}>{d} session details unavailable.</p>)}
      {!current.rows.length && !current.missing.length && <p>No sessions recorded.</p>}
      {current.rows.slice(0,limit).map((r,i) => <div className="shared-item session-row" key={i}>
        <span>{clock.format(r.start)} – {clock.format(r.end)}</span>
        <bdi>{r.name}</bdi><DeviceLabel device={r.device}/><strong>{duration(r.end-r.start)}</strong>
      </div>)}
      {current.rows.length > limit && <button className="button secondary" onClick={() => setLimit(n => n+50)}>More sessions</button>}
    </>}
  </div>
}

function Insights({report}: Props) {
  const comparison = report.comparison
  const days = report.phone.days
  const hourly = days.length === 1
  const values = comparison?.points.filter(p => p.start <= Date.now()).map(p => ({
    name:hourly ? clock.format(p.start) : date.format(p.start), ms:p.either, shared:p.shared, phone:p.phone-p.shared,
  })) ?? (report.desktop ? [] : hourly ? (days[0].hours ?? []).map((ms,h) => ({
    name:String(h).padStart(2,"0")+":00", ms, shared:0, phone:ms,
  })) : days.filter(d => d.available).map(d => ({name:date.format(new Date(d.date+"T12:00:00")),ms:d.ms,shared:0,phone:d.ms})))
  const ranked = values.filter(v => v.ms > 0).sort((a,b) => b.ms-a.ms)
  const peak = ranked[0]
  const together = comparison?.total.shared
  return <div className="shared-card">
    <h3>{hourly ? "Most active hours" : "Most active days"}</h3>
    {comparison && !hourly && values.length < days.length && <p>{values.length} of {days.length} days on both devices</p>}
    {!peak ? <p>{report.reason || "No activity recorded."}</p> : <>
      <div className="shared-summary">
        <div>Peak<strong>{peak.name}</strong>{duration(peak.ms)}</div>
        <div>Active {hourly ? "hours" : "days"}<strong>{ranked.length}</strong>of {values.length}</div>
        {together != null && <div>Time together<strong>{duration(together)}</strong>Counted once</div>}
      </div>
      {ranked.map((r,i) => <div key={i} className="shared-item">
        <bdi>{r.name}</bdi><Meter value={r.ms} max={peak.ms} shared={r.shared} phone={r.phone}/>
        <span>{r.shared > 0 && duration(r.shared)+" together"}</span><strong>{duration(r.ms)}</strong>
      </div>)}
    </>}
  </div>
}

function Meter({value,max,shared=0,phone=0}: {value:number; max:number; shared?:number; phone?:number}) {
  return <div className="shared-meter" aria-hidden><i style={{width:100*value/max+"%"}}>
    <i style={{width:100*phone/value+"%"}}/><i style={{width:100*shared/value+"%"}}/></i></div>
}

export function SharedPage(props: Props) {
  const {page, report} = props
  const [search,setSearch] = useState("")
  const [filter,setFilter] = useState("All")
  const sources = useMemo(() => [collect(report.phone,"Phone"), ...(report.desktop ? [collect(report.desktop,"Desktop")] : [])], [report])
  if (page === "activity") return <Activity {...props}/>
  if (page === "insights") return <Insights {...props}/>
  const flow = page === "dataflow"
  const value = (row:Entry) => flow ? row.rx+row.tx : row.ms
  const rows = sources.flatMap(s => s.apps).filter(r => value(r)>0 && (filter === "All" || r.device === filter) &&
    r.name.toLowerCase().includes(search.trim().toLowerCase())).sort((a,b) => value(b)-value(a))
  const total = sources.reduce((sum,s) => sum+s.rx+s.tx,0)
  const partial = sources.some(s => s.readings < s.source.days.length)
  return <div className="shared-card">
    {flow && <div className="shared-summary">
      <div>Data transferred<strong>{sources.some(s => s.readings) ? bytes(total) : "Unavailable"}</strong>
        {partial ? "Partial coverage" : "Received + sent"}</div>
      {sources.map(s => <div key={s.device}><DeviceLabel device={s.device}/>
        <strong>{s.readings ? bytes(s.rx+s.tx) : "Unavailable"}</strong>
        {s.readings > 0 && "↓ "+bytes(s.rx)+"  ↑ "+bytes(s.tx)}
      </div>)}
    </div>}
    <div className="shared-bar"><h3>{flow ? "Traffic by app" : "Screen time by app"}</h3>
      <input type="search" aria-label="Search apps" placeholder="Search apps" value={search} onChange={e => setSearch(e.target.value)}/>
      {report.desktop && <select aria-label="Filter by device" value={filter} onChange={e => setFilter(e.target.value)}>
        <option value="All">Both devices</option><option>Phone</option><option>Desktop</option>
      </select>}
    </div>
    {rows.map((r,i) => <div className="shared-item" key={i}>
      <bdi>{r.name}</bdi>{flow ? <span>↓ {bytes(r.rx)}　↑ {bytes(r.tx)}</span> : <Meter value={value(r)} max={value(rows[0])} phone={r.device === "Phone" ? value(r) : 0}/>}
      <DeviceLabel device={r.device}/><strong>{flow ? bytes(value(r)) : duration(value(r))}</strong>
    </div>)}
    <p>{rows.length ? "Daily top apps by device. Remaining usage is grouped under Other apps." :
      search ? "No matching apps." : "No app breakdown for these dates."}</p>
  </div>
}
