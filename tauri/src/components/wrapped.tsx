import { useEffect, useRef, useState, useMemo } from "react"
import { invoke } from "@tauri-apps/api/core"
import { formatBytes } from "../lib/network"
import { wrappedLive, yearStats, type YearData } from "../lib/wrapped"
import "./wrapped.css"

const number = (n: number) => Math.round(n).toLocaleString("en-US")
const duration = (s: number) => {
  const minutes = Math.round(s / 60)
  return Math.floor(minutes / 60) + "h " + minutes % 60 + "m"
}
const dayLabel = (day: string) => new Date(day).toLocaleDateString("en-GB", {day:"numeric",month:"short",timeZone:"UTC"})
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
    <button className="wrap-launch" title="HyprTrack Wrapped" aria-label="HyprTrack Wrapped" onClick={() => setOpen(true)}>✳ <span>HyprTrack Wrapped</span></button>
    {open && <WrappedDialog close={() => setOpen(false)}/>}
  </>
}

function WrappedDialog({ close }: {close: () => void}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [data,setData] = useState<YearData>()
  const [failed,setFailed] = useState(false)
  useEffect(() => {
    const node = ref.current!
    node.showModal()
    let active = true
    invoke<YearData>("get_wrapped").then(report => { if (active) setData(report) })
      .catch(() => { if (active) setFailed(true) })
    return () => { active = false; node.close() }
  },[])
  return <dialog className="wrap-dialog" ref={ref} aria-label="HyprTrack Wrapped" onCancel={close} onKeyDown={e => e.stopPropagation()}>
    {data && Object.keys(data.days).length ? <Story data={data} close={close}/> :
      <div className="wrap-wait"><p>{failed ? "Couldn’t load your history. Close and try again." : data ? "No screen time recorded this year." : "Adding up your year…"}</p><button onClick={close}>Close</button></div>}
  </dialog>
}

export function Story({data,close}:{data:YearData;close:()=>void}) {
  const {days,apps,total,bestHour,longest,typical,streak} = useMemo(() => yearStats(data), [data])
  const [index,setIndex] = useState(0)
  const [paused,setPaused] = useState(() => window.matchMedia("(prefers-reduced-motion: reduce)").matches)
  const [top,seconds] = apps[0]
  const span = dayLabel(days[0][0]) + " – " + dayLabel(days[days.length-1][0])
  const hour = (h:number) => (h%12 || 12) + (h%24 < 12 ? " am" : " pm")
  const slides = [
    {id:"cover",body:<>
      <div className="wp-vinyl" aria-hidden="true"><b>{String(data.year).slice(-2)}</b></div>
      <div className="wp-copy"><em>{span}</em><strong>HyprTrack<br/>Wrapped</strong><p>Your desktop in {data.year}.</p></div>
    </>},
    {id:"time",body:<>
      <svg viewBox="-200 -200 400 400" className="wp-dial" aria-hidden="true">
        {Array.from({length:60},(_,i)=><path key={i} transform={`rotate(${i*6})`} d={i%5?"M0 -164V-187":"M0 -130V-190"} stroke="currentColor" strokeWidth={i%5?3:9}/>)}
        <path d="M-80 -80L0 0 65 -130" fill="none" stroke="#f9441c" strokeWidth="18" strokeLinecap="round"/>
        <circle r="17"/>
      </svg>
      <div className="wp-copy"><em>Screen time</em><strong>{number(total/60)}</strong><b>minutes</b><p>Across {days.length} recorded days, you spent the equivalent of {(total/86400).toFixed(1)} days at your desktop.</p></div>
    </>},
    {id:"star",body:<>
      <div className="wp-award" aria-hidden="true"><span>★</span><b>01</b><span>★</span></div>
      <div className="wp-copy"><em>Your most used app</em><strong title={top}>{top}</strong><p>{duration(seconds)} in the foreground. That’s {Math.round(seconds/total*100)}% of your screen time.</p></div>
    </>},
    {id:"ranks",body:<>
      <div className="wp-copy"><em>By foreground time</em><strong>Your <br/>top {apps.length===5?"five":"apps"}</strong></div>
      <ol>{apps.map(([name,t],i)=><li key={name} style={{animationDelay:i*100+"ms"}}>
        <i style={{width:t/seconds*100+"%"}}/><span>0{i+1}</span><b title={name}>{name}</b><small>{duration(t)}</small>
      </li>)}</ol>
    </>},
    {id:"run",body:<>
      <div className="wp-copy"><em>Longest streak</em><strong>{longest}</strong><b>{longest===1?"day":"days"} in a row</b><p>{dayLabel(streak[0][0])} – {dayLabel(streak[streak.length-1][0])}</p></div>
      <div className="wp-grid" style={{gridTemplateColumns:`repeat(${Math.ceil(Math.sqrt(longest))},1fr)`}} aria-hidden="true">
        {streak.map(([date,t],i)=><i key={date} style={{opacity:Math.min(1,.28+t/48000),animationDelay:i*1.8/longest+"s"}}/>)}
      </div>
    </>},
    ...(data.detailDays ? [{id:"clock",body:<>
      <div className="wp-copy"><em>Peak hour · IST</em><strong>{hour(bestHour)}</strong><p>{duration(data.hours[bestHour])} between {hour(bestHour)} and {hour(bestHour+1)}, across {data.detailDays} days with hourly detail.</p></div>
      <div className="wp-chart"><div>{data.hours.map((t,i)=><i key={i} className={i===bestHour?"peak":""} style={{height:Math.max(1,t/data.hours[bestHour]*100)+"%",animationDelay:i*30+"ms"}}/>)}</div>
      <small><span>Midnight</span><span>Noon</span><span>11 pm</span></small></div>
    </>}] : []),
    ...(data.rx+data.tx ? [{id:"traffic",body:<>
      <svg className="wp-waves" viewBox="0 0 800 400" preserveAspectRatio="none" aria-hidden="true">
        {Array.from({length:25},(_,i)=><path key={i} d={`M-40 ${60+i*9} C240 ${-100+i*22} 440 ${570-i*20} 860 ${130+i*10}`} stroke={i%5?"#45ffe2":"#d4ff5a"} strokeWidth="3" fill="none"/>)}
      </svg>
      <div className="wp-copy"><em>Internet traffic</em><strong>{formatBytes(data.rx+data.tx)}</strong></div>
      <div className="wp-transfer"><b>↓ {formatBytes(data.rx)}</b><b>↑ {formatBytes(data.tx)}</b><p>Downloads and uploads include background services while tracking was on.</p></div>
    </>}] : []),
    {id:"ticket",body:<>
      <div className="wp-stub"><div><em>{data.year} · HyprTrack</em><strong>{duration(total)}</strong><p>{span}</p></div>
      <dl>{[["Top app",top],["Active days",days.length],["Median day",duration(typical)],["Longest streak",longest+"d"]].map(([k,v])=><div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}
      <div className="wp-bars" aria-hidden="true"/></dl></div>
    </>},
  ]
  const slide = slides[index]
  const last = index === slides.length - 1
  const next = () => setIndex(last ? 0 : index+1)
  useEffect(() => {
    if (paused || last) return
    const timer = window.setTimeout(() => setIndex(index+1), 6500)
    return () => clearTimeout(timer)
  },[index,paused,last])
  const stage = useRef<HTMLDivElement>(null)
  useEffect(() => { stage.current?.focus() },[])
  return <div className={`wrap-stage wp-${slide.id} ${paused ? "is-paused" : ""}`} ref={stage} tabIndex={-1}
    onKeyDown={e => {
      if (e.key==="ArrowRight") next()
      if (e.key==="ArrowLeft") setIndex(Math.max(0,index-1))
      if (e.key===" " && e.target===stage.current) {e.preventDefault();setPaused(!paused)}
    }}>
    <header><b>✳ HyprTrack</b><span>{data.year} &nbsp; / &nbsp; {index+1} of {slides.length}</span><button aria-label="Close Wrapped" onClick={close}>×</button></header>
    <div className="wrap-scene" key={slide.id} aria-live="polite">{slide.body}</div>
    <footer><button disabled={!index} onClick={()=>setIndex(index-1)} aria-label="Previous story">←</button>
      <button onClick={()=>setPaused(!paused)} disabled={last}>{last ? "End" : paused ? "Play" : "Pause"}</button>
      <button onClick={next}>{last ? "Replay" : "Next →"}</button>
    </footer>
    <div className="wrap-progress">{slides.map((s,i)=><i key={s.id} className={i<=index?"seen":""}/>)}</div>
  </div>
}
