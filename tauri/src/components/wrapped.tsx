import { HyprTrackMark } from "./hyprtrack-mark"
import { activityPrint, contours, dayLabel, duration, screenTime } from "../lib/activity-print"
import { WrappedSnapshot } from "./wrapped-snapshot"
import { useEffect, useRef, useState, useMemo } from "react"
import { invoke } from "@tauri-apps/api/core"
import { formatBytes } from "../lib/network"
import { wrappedLive, yearStats, type YearData } from "../lib/wrapped"
import "./wrapped.css"

const number = (n: number) => Math.round(n).toLocaleString("en-US")

export function WrappedEntry() {
  const [live,setLive] = useState(() => wrappedLive(new Date()))
  const [open,setOpen] = useState(false)
  useEffect(() => {
    const check = () => {
      const available = wrappedLive(new Date())
      setLive(available)
      if (!available) setOpen(false)
    }
    // Recheck at the next IST midnight, even if the window stays open.
    let timer: number
    const schedule = () => {
      check()
      const msToday = (Date.now() + 330 * 60_000) % 86400000
      timer = window.setTimeout(schedule, 86400000 - msToday)
    }
    schedule()
    window.addEventListener("focus",check)
    return () => { clearTimeout(timer); window.removeEventListener("focus",check) }
  },[])
  if (!live) return null
  return <>
    <button className="wrap-launch" title="HyprTrack Wrapped" aria-label="HyprTrack Wrapped" onClick={() => setOpen(true)}><HyprTrackMark/><span>HyprTrack Wrapped</span></button>
    {open && <WrappedDialog close={() => setOpen(false)}/>}
  </>
}

function WrappedDialog({ close }: {close: () => void}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [attempt, retry] = useState(0)
  const [data, setData] = useState<YearData>()
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    const node = ref.current!
    node.showModal()
    return () => node.close()
  }, [])
  useEffect(() => {
    let active = true
    invoke<YearData>("get_wrapped").then(report => { if (active) setData(report) })
      .catch(() => { if (active) setFailed(true) })
    return () => { active = false }
  }, [attempt])
  return <dialog className="wrap-dialog" ref={ref} aria-label="HyprTrack Wrapped" onCancel={close} onKeyDown={e => e.stopPropagation()}>
    <Story data={data} failed={failed} close={close} retry={() => {
      setFailed(false)
      retry(n => n + 1)
    }}/>
  </dialog>
}

// The same surface stays mounted from the first frame. The pulse gives way
// to the measured profile when the report arrives, without a loading delay.
const pulse = contours([.16,.2,.17,.29,.23,.24,.52,.18,.3,1,.19,.61,.33,.32,.26,.39,.2,.24,.16])
function Cover({year, status, data}: {
  year: number
  status?: string
  data?: YearData
}) {
  const trace = useMemo(() => {
    if (!data) return null
    const {profile, busiest} = activityPrint(data)
    return {...contours(profile), date: dayLabel(busiest)}
  }, [data])
  return <>
    <div className="wp-trace" aria-hidden="true">
      <svg viewBox="0 0 1200 300" preserveAspectRatio="none" fill="none">
        {[pulse, trace].map((plot, set) => plot && (
          <g key={set} className={set ? "wp-profile" : "wp-pulse"}>
            {plot.paths.map((d,i) => <path d={d} key={i}
              stroke={i ? "#58e3cd" : "#ff8958"}
              opacity={i ? .14 + .83 * (1 - i / plot.paths.length) : 1}
              strokeWidth={i ? 1.65 : 4}/>)}
          </g>
        ))}
      </svg>
      {trace && <i style={{left: trace.peakX / 12 + "%"}}/>}
    </div>
    <div className="wp-copy">
      <strong>Wrapped <span className="wp-year">’{String(year).slice(-2)}</span></strong>
      <p role="status" key={trace?.date ?? status ?? "pending"}>
        {trace ? `Your busiest day was ${trace.date}.` : status ?? "Adding up your year…"}
      </p>
    </div>
  </>
}

// A fixed-width reel keeps the final value in the accessibility tree and
// lets CSS drive the roll, pause and reduced-motion version without timers.
function Reel({value}: {value: number}) {
  return <strong className="wp-reel" aria-label={number(value)}>
    <span aria-hidden="true">
      {Array.from({length: 15}, (_,i) => <span key={i}>{number(value * (1 - (1-i/14)**2))}</span>)}
    </span>
  </strong>
}

const paper: Record<string,string> = {
  cover:"#071b22", time:"#a1efda", star:"#291745", ranks:"#ff6948",
  run:"#103029", clock:"#ffa6a4", traffic:"#071f34", ticket:"#135d57", share:"#101920",
}

function storySlides(data: YearData) {
  const {days,apps,total,bestHour,longest,typical,streak} = yearStats(data)
  const [top,seconds] = apps[0]
  const span = (entries: typeof days) => entries.length === 1 ? dayLabel(entries[0][0])
    : dayLabel(entries[0][0]) + " – " + dayLabel(entries[entries.length-1][0])
  const {amount, unit} = screenTime(total)
  const hour = (h:number) => (h%12 || 12) + (h%24 < 12 ? " am" : " pm")
  return [
    {id:"cover", body:<Cover year={data.year} data={data}/>},
    {id:"time",body:<>
      <svg viewBox="-200 -200 400 400" className="wp-dial" aria-hidden="true">
        {Array.from({length:60},(_,i)=><path key={i} transform={`rotate(${i*6})`} d={i%5?"M0 -164V-187":"M0 -130V-190"} stroke="currentColor" strokeWidth={i%5?3:9}/>)}
        <path className="wp-hand" d="M-80 -80L0 0 65 -130" fill="none" stroke="#f9441c" strokeWidth="18" strokeLinecap="round"/>
        <circle r="17"/>
      </svg>
      <div className="wp-copy"><em>Screen time</em><Reel value={amount}/><b>{unit}</b>
        <p>{days.length === 1 ? `Screen time recorded on ${span(days)}.` :
          `You used your desktop on ${days.length} days. Your median day was ${duration(typical)}.`}</p></div>
    </>},
    {id:"star",body:<>
      <div className="wp-award" aria-hidden="true"><span>★</span><b>01</b><span>★</span></div>
      <div className="wp-copy"><em>Your most used app</em><strong title={top}>{top}</strong><p>{duration(seconds)} in the foreground. That’s {Math.round(seconds/total*100)}% of your screen time.</p></div>
    </>},
    {id:"ranks",body:<>
      <div className="wp-copy"><em>By foreground time</em><strong>Your <br/>top {apps.length===5?"five":"apps"}</strong></div>
      <ol>{apps.map(([name,t],i)=><li key={name} style={{animationDelay:350+i*260+"ms"}}>
        <i style={{width:t/seconds*100+"%"}}/><span>0{i+1}</span><b title={name}>{name}</b><small>{duration(t)}</small>
      </li>)}</ol>
    </>},
    {id:"run",body:<>
      <div className="wp-copy"><em>Longest streak</em><Reel value={longest}/><b>{longest===1?"day":"days"} in a row</b><p>{span(streak)}</p></div>
      <div className="wp-grid" style={{gridTemplateColumns:`repeat(${Math.ceil(Math.sqrt(longest))},1fr)`}} aria-hidden="true">
        {streak.map(([date,t],i)=><i key={date} style={{opacity:Math.min(1,.28+t/48000),animationDelay:.18+i*2.1/longest+"s"}}/>)}
      </div>
    </>},
    ...(data.detailDays ? [{id:"clock",body:<>
      <div className="wp-copy"><em>Peak hour · IST</em><strong>{hour(bestHour)}</strong><p>{duration(data.hours[bestHour])} between {hour(bestHour)} and {hour(bestHour+1)}, across {data.detailDays} {data.detailDays === 1 ? "day" : "days"} with hourly detail.</p></div>
      <div className="wp-chart"><div>{data.hours.map((t,i)=><i key={i} className={i===bestHour?"peak":""} style={{height:Math.max(1,t/data.hours[bestHour]*100)+"%",animationDelay:220+i*53+"ms"}}/>)}</div>
      <small><span>Midnight</span><span>Noon</span><span>11 pm</span></small></div>
    </>}] : []),
    ...(data.rx+data.tx ? [{id:"traffic",body:<>
      <svg className="wp-waves" viewBox="0 0 800 400" preserveAspectRatio="none" aria-hidden="true">
        {Array.from({length:25},(_,i)=><path key={i} d={`M-40 ${60+i*9} C240 ${-100+i*22} 440 ${570-i*20} 860 ${130+i*10}`} stroke={i%5?"#45ffe2":"#d4ff5a"} pathLength="1" style={{animationDelay:i*42+"ms"}} strokeWidth="3" fill="none"/>)}
      </svg>
      <div className="wp-copy"><em>Internet traffic</em><strong>{formatBytes(data.rx+data.tx)}</strong></div>
      <div className="wp-transfer"><b>↓ {formatBytes(data.rx)}</b><b>↑ {formatBytes(data.tx)}</b><p>Downloads and uploads include background services while tracking was on.</p></div>
    </>}] : []),
    {id:"ticket",body:<>
      <div className="wp-stub"><div><em>{data.year} · HyprTrack</em><strong>{duration(total)}</strong><p>{span(days)}</p></div>
      <dl>{[["Top app",top],["Active days",days.length],["Median day",duration(typical)],["Longest streak",longest+"d"]].map(([k,v])=><div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}
      <div className="wp-bars" aria-hidden="true"/></dl></div>
    </>},
    {id:"share",body:null},
  ]
}

export function Story({data, close, failed, retry}: {
  data?: YearData
  close: () => void
  failed?: boolean
  retry?: () => void
}) {
  const [index, setIndex] = useState(0)
  const [paused, setPaused] = useState(() => window.matchMedia("(prefers-reduced-motion: reduce)").matches)
  const slides = useMemo(() => data && Object.keys(data.days).length && Object.keys(data.apps).length
    ? storySlides(data) : null, [data])
  const year = data?.year ?? new Date(Date.now() + 330 * 60_000).getUTCFullYear()
  const status = failed ? "Couldn’t load your history." : data ? "No screen time recorded this year." : undefined
  const slide = slides?.[index] ?? {id:"cover", body:<Cover year={year} status={status}/>}
  const last = slides && index === slides.length - 1
  const [still, setStill] = useState(false)
  function go(position: number) {
    if (!slides || position === index) return
    setStill(paused)
    setIndex(position)
  }
  const next = () => go(last ? 0 : index+1)
  const toggle = () => {
    if (last || !slides) return
    if (paused) setStill(false)
    setPaused(!paused)
  }
  const stage = useRef<HTMLDivElement>(null)
  useEffect(() => { stage.current?.focus() },[index])
  return <div className={`wrap-stage wp-${slide.id} ${slides ? "" : status ? "wp-opening wp-idle" : "wp-opening"} ${still?"is-still":""} ${paused ? "is-paused" : ""}`} ref={stage} tabIndex={-1}
    onKeyDown={e => {
      if (e.key==="ArrowRight") next()
      if (e.key==="ArrowLeft") go(Math.max(0,index-1))
      if (e.key===" " && e.target===stage.current) {e.preventDefault();toggle()}
    }}>
    {last && data ? <WrappedSnapshot data={data} back={()=>go(index-1)} replay={next} close={close}/> : <>
    <header><b><HyprTrackMark/>HyprTrack</b><span>{year}{slides && <> &nbsp; / &nbsp; {index+1} of {slides.length}</>}</span><button aria-label="Close Wrapped" onClick={close}>×</button></header>
    <div className="wrap-scene" key={slide.id} aria-live="polite">{slide.body}</div>
    {slides ? <>
    <div key={"wipe"+index} aria-hidden="true" className="wp-wipe" style={{background:paper[slides[index+1].id]}}/>
    <footer><button disabled={!index} onClick={()=>go(index-1)} aria-label="Previous story">←</button>
      <button onClick={toggle}>{paused ? "Play" : "Pause"}</button>
      <button onClick={next}>{index===slides.length-2 ? "Snapshot →" : "Next →"}</button>
    </footer>
    <div className="wrap-progress" key={"progress"+index} aria-hidden="true">
      {slides.map((s,i)=><i key={s.id} className={i<index ? "seen":""}>
        {i===index && <span onAnimationEnd={next}/>}
      </i>)}
    </div>
    </> : status && <footer>
      <button onClick={failed ? () => {
        stage.current?.focus()
        retry?.()
      } : close}>{failed ? "Try again" : "Close"}</button>
    </footer>}
    </>}
  </div>
}
