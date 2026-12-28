import { useEffect, useRef, useState, type CSSProperties } from "react"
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
const colors = ["#d6ff51","#b8a6ff","#ffa295","#74f8dc","#ff9bd4","#d6ff51","#9ccaff","#ff987e"]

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
    <button className="wrap-launch" onClick={() => setOpen(true)}>✳ HyprTrack Wrapped</button>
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

function Orbit({ scene }: {scene:number}) {
  return <svg className="wrap-orbit" viewBox="-200 -200 400 400" aria-hidden="true">
    {Array.from({length:32},(_,i) => <ellipse key={i} cx={scene%2 ? i*1.9 : 0} cy={i*1.25} rx={168-i*1.8} ry={scene%3===1 ? 150-i*3.5 : 66+scene%4*11}
      transform={`rotate(${i*(scene%3===2 ? 12 : 5+scene%3)} 0 0)`} fill="none" stroke={i%8===0 ? "#fff" : i%8<4 ? "currentColor" : colors[(scene+3)%colors.length]} strokeWidth={i%8===0 ? 2 : 3.6}/>)}
  </svg>
}

export function Story({data,close}:{data:YearData;close:()=>void}) {
  const {days,apps,total,bestHour,longest,typical} = yearStats(data)
  const [index,setIndex] = useState(0)
  const [paused,setPaused] = useState(() => window.matchMedia("(prefers-reduced-motion: reduce)").matches)
  const [top,seconds] = apps[0]
  const span = dayLabel(days[0][0]) + " – " + dayLabel(days[days.length-1][0])
  const hour = (h:number) => (h%12 || 12) + (h%24 < 12 ? " am" : " pm")
  const slides = [
    {tag:span, big:"Wrapped", detail:"Your desktop in " + data.year + ".", intro:true},
    {tag:"Active screen time",big:number(total/60),detail:`minutes across ${days.length} recorded days. That’s ${(total/86400).toFixed(1)} full days.`},
    {tag:"Your most used app",big:top,detail:`${duration(seconds)} in the foreground. ${Math.round(seconds/total*100)}% of all your tracked time.`},
    {tag:apps.length===5 ? "Your top five" : "Your top apps",big:"",detail:"By foreground time",list:true},
    {tag:"Your longest streak",big:longest + (longest===1 ? " day" : " days"),detail:"of consecutive activity. Your median recorded day was " + duration(typical) + "."},
    ...(data.detailDays ? [{tag:"Your busiest hour",big:hour(bestHour),detail:`${duration(data.hours[bestHour])} between ${hour(bestHour)} and ${hour(bestHour+1)} IST across ${data.detailDays} days with detailed records.`,chart:true}] : []),
    ...(data.rx+data.tx ? [{tag:"Internet traffic",big:formatBytes(data.rx+data.tx),detail:`${formatBytes(data.rx)} down. ${formatBytes(data.tx)} up. Includes background services while network tracking was on.`}] : []),
    {tag:"Your year in numbers",big:duration(total),detail:span,summary:true},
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
  return <div className={`wrap-stage ${paused ? "is-paused" : ""}`} ref={stage} tabIndex={-1}
    style={{"--ink":colors[index]} as CSSProperties}
    onKeyDown={e => {
      if (e.key==="ArrowRight") next()
      if (e.key==="ArrowLeft") setIndex(Math.max(0,index-1))
      if (e.key===" " && e.target===stage.current) {e.preventDefault();setPaused(!paused)}
    }}>
    <header><b>✳ HyprTrack</b><span>{data.year} &nbsp; / &nbsp; {index+1} of {slides.length}</span><button aria-label="Close Wrapped" onClick={close}>×</button></header>
    <div className={`wrap-scene ${"intro" in slide ? "is-intro" : ""}`} key={index} aria-live="polite">
      <Orbit scene={index}/>
      <div className="wrap-text">
        <div className="wrap-tag">{slide.tag}</div>
        {slide.big && <div className="wrap-big" style={{fontSize:`min(${Math.min(23,134/slide.big.length)}cqw, 14cqh)`}}>{slide.big}</div>}
        {"list" in slide && <ol>{apps.map(([app,t],i)=><li key={app} style={{animationDelay:i*130+"ms"}}><span>0{i+1}</span><b>{app}</b><small>{duration(t)}</small></li>)}</ol>}
        {"chart" in slide && <div className="wrap-clock" aria-hidden="true">{data.hours.map((n,i)=><i key={i} style={{height:Math.max(2,n/data.hours[bestHour]*100)+"%",opacity:i===bestHour?1:.48,animationDelay:i*32+"ms"}}/>)}</div>}
        {"summary" in slide && <ol>{[["Top app",top],["Active days",days.length],["Median day",duration(typical)],["Longest streak",longest+"d"]].map(([k,v])=><li key={k}><small>{k}</small><b>{v}</b></li>)}</ol>}
        <p>{slide.detail}</p>
      </div>
    </div>
    <footer><button disabled={!index} onClick={()=>setIndex(index-1)} aria-label="Previous story">←</button>
      <button onClick={()=>setPaused(!paused)} disabled={last}>{last ? "End" : paused ? "Play" : "Pause"}</button>
      <button onClick={next}>{last ? "Replay" : "Next →"}</button>
    </footer>
    <div className="wrap-progress">{slides.map((s,i)=><i key={s.tag} className={i<=index?"seen":""}/>)}</div>
  </div>
}
