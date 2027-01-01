import { useLayoutEffect, useMemo, useRef, useState } from "react"
import { invoke } from "@tauri-apps/api/core"
import { glints, grooves, smile, stamp, sunburst } from "../lib/wrapped-art"
import { formatBytes } from "../lib/network"
import { yearStats, type YearData } from "../lib/wrapped"
import { activityPrint, dayLabel, duration, screenTime, wrappedNumber } from "../lib/activity-print"

// Match the collector's microsecond precision without reading out rounding noise.
function intervalDuration(seconds: number) {
  const us = Math.round(seconds * 1_000_000)
  const hours = Math.floor(us / 3_600_000_000)
  const minutes = Math.floor(us / 60_000_000) % 60
  const rest = (us % 60_000_000) / 1_000_000
  return [hours && hours + "h", minutes && minutes + "m", rest && rest.toFixed(6).replace(/\.?0+$/, "") + "s"]
    .filter(Boolean).join(" ") || "No activity recorded"
}

function posterData(data: YearData) {
  const {days, apps, bestHour, total, longest, streak, typical} = yearStats(data)
  const {first, last, busiest, peak, months, intervals} = activityPrint(data)
  const [top, topSeconds] = apps[0]
  const {amount, unit} = screenTime(total)
  const span = first === last ? dayLabel(first) : dayLabel(first) + " – " + dayLabel(last)
  const active = days.length === 1 ? "active day" : "active days"
  const time = wrappedNumber(amount)
  const topTime = duration(topSeconds) + "  ·  " + Math.round(100 * topSeconds / total) + "% of screen time"
  const run = longest + (longest === 1 ? " day" : " days")
  const start = dayLabel(streak[0][0])
  const dates = longest === 1 ? start : start + " – " + dayLabel(streak[longest - 1][0])
  const hour = (bestHour % 12 || 12) + (bestHour >= 12 ? " PM" : " AM")
  const clock = data.detailDays
    ? ["Peak hour", hour, "IST  ·  " + data.detailDays + (data.detailDays === 1 ? " day" : " days") + " of detail"]
    : ["Busiest day", dayLabel(busiest), duration(peak) + " on screen"]
  const traffic = data.rx + data.tx
    ? ["Dataflow", formatBytes(data.rx + data.tx), "↓ " + formatBytes(data.rx) + "   ↑ " + formatBytes(data.tx)]
    : ["Median day", duration(typical), "of screen time"]
  const chart = first === last && apps.length > 1
    ? {title: "Top apps by screen time", bars: apps.map(([name, seconds]) => ({name, seconds}))}
    : months.length > 1
    ? {title: "Monthly screen time", bars: months}
    : {title: "Daily screen time · " + months[0].name, bars: intervals.map(({from, seconds}) =>
      ({name: String(new Date(from).getUTCDate()), seconds}))}
  const summary = [
    `HyprTrack Wrapped ${data.year}. ${time} ${unit} on screen. ${span}.`,
    `Most used app, ${top}, ${topTime}. ${days.length} ${active}. Longest streak, ${run}, ${dates}.`,
    clock.join(", ") + ".", traffic.join(", ") + ".", chart.title + ".",
    ...chart.bars.map(({name, seconds}) => name + " " + intervalDuration(seconds) + "."),
  ].join(" ")
  return {data, time, unit, span, top, topTime, active, run, dates, clock, traffic, chart,
    first, last, days, bestHour, peak, summary}
}

type Rect = [number, number, number, number]

// Each format has its own composition. All coordinates are export pixels.
function drawSnapshot(
  canvas: HTMLCanvasElement,
  poster: ReturnType<typeof posterData>,
  portrait: boolean,
  light: boolean,
) {
  const {data, time, unit, span, top, topTime, active, run, dates, clock, traffic, chart,
    first, last, days, bestHour, peak} = poster
  const width = (canvas.width = portrait ? 1080 : 1920)
  const height = (canvas.height = portrait ? 1600 : 1080)
  const c = canvas.getContext("2d")!
  const ink = "#14121b", white = "#fff9ea", mango = "#ff784c", lemon = "#ffe363"
  const lilac = "#c1adff", mint = "#89e3bb", pink = "#ffa3c8"
  const paper = light ? "#fff9ea" : "#101017"
  const text = light ? ink : white
  const panel = light ? "#ede8df" : "#24222e"
  const accent = light ? "#6040c6" : lilac
  c.lineJoin = c.lineCap = "round"

  function write(value: string, x: number, y: number, size: number, max: number, color = ink, bold = false, center = false) {
    c.fillStyle = color
    c.textAlign = center ? "center" : "left"
    c.textBaseline = "middle"
    const font = (n: number) => bold ? '700 ' + n + 'px "Bricolage Grotesque",sans-serif' : '500 ' + n + 'px Outfit,sans-serif'
    c.font = font(size)
    const actual = c.measureText(value).width
    if (actual > max) c.font = font(Math.max(size * .48, size * (max - 2) / actual))
    let shown = value
    if (c.measureText(shown).width > max * 1.15) {
      const letters = Array.from(value).slice(0, 80)
      while (letters.length && c.measureText(letters.join("") + "…").width > max) letters.pop()
      shown = letters.join("") + "…"
    }
    c.fillText(shown, x, y, max)
  }
  function box(x: number, y: number, w: number, h: number, r: number, color: string) {
    c.fillStyle = color
    c.beginPath()
    c.roundRect(x, y, w, h, r)
    c.fill()
  }
  function tile([x, y, w, h]: Rect, color: string, draw: (w: number, h: number) => void) {
    c.save()
    c.translate(x, y)
    box(0, 0, w, h, 36, color)
    c.clip()
    draw(w, h)
    c.restore()
  }
  function shape(path: string, color: string, stroke = 0) {
    if (stroke) {
      c.strokeStyle = color
      c.lineWidth = stroke
      c.stroke(new Path2D(path))
    } else {
      c.fillStyle = color
      c.fill(new Path2D(path))
    }
  }
  function disc(r: number, color: string, stroke = 0) {
    c.beginPath()
    c.arc(0, 0, r, 0, Math.PI * 2)
    if (stroke) {
      c.strokeStyle = color
      c.lineWidth = stroke
      c.stroke()
    } else {
      c.fillStyle = color
      c.fill()
    }
  }
  c.fillStyle = paper
  c.fillRect(0, 0, width, height)
  tile(portrait ? [24,24,1032,392] : [24,24,1150,426], mango, (w,h) => {
    const s = h / 426
    c.scale(s,s)
    const edge = w / s
    c.save()
    c.translate(36,33)
    shape("M14 8v48M50 8v48", ink, 6)
    shape("M7 34h17l6-14 8 27 6-13h13", ink, 5.5)
    c.restore()
    write("HyprTrack Wrapped " + data.year, 111, 65, 46, 556, ink, true)
    write(time, 31, 221, 212, edge - 480, ink, true)
    write(unit + " on screen", 44, 355, 47, 405, ink, true)
    write(span, 476, 357, 34, edge - 917)
    // A record label with a smiling sun, tilted into the grooves.
    c.translate(edge - 175, 221)
    c.rotate(-.24)
    disc(250, ink)
    for (const {r, color} of grooves) disc(r, color, 2)
    shape(sunburst, lemon)
    box(-45,-56,21,60,11,ink)
    box(22,-56,21,60,11,ink)
    shape(smile, ink, 10)
    glints.forEach(path => shape(path, white))
  })
  tile(portrait ? [24,434,1032,248] : [1192,24,704,426], lilac, (w,h) => {
    write("Most used app", 40, portrait ? 47 : 68, 42, w-220, ink, true)
    write(top, 35, portrait ? 126 : 222, portrait ? 94 : 127, w-(portrait ? 270 : 72), ink, true)
    write(topTime, 40, h-48, 38, w-(portrait ? 245 : 80))
    c.translate(w - (portrait ? 122 : 96), portrait ? 124 : 88)
    c.rotate(.18)
    shape(stamp(14, portrait ? 80 : 52, portrait ? 100 : 66), ink)
    write("#1",0,0,portrait ? 71 : 51,115,lemon,true,true)
  })
  tile(portrait ? [24,700,534,242] : [24,468,766,272], mint, (w,h) => {
    write(String(days.length), 31, portrait ? 68 : 110, portrait ? 106 : 124, 222, ink, true)
    write(active, portrait ? 259 : 36, portrait ? 74 : 203, 39, 240, ink, true)
    const shade = (seconds: number) => seconds ?
      ["#50bd91","#218464","#0c614e","#10372f"][Math.min(3, Math.floor(seconds/peak*4))] : "#76d3ac"
    const day = 86400000
    const monday = first - (new Date(first).getUTCDay()+6)%7 * day
    const cols = Math.floor((last-monday)/day/7)+1
    const area = portrait ? w-72 : w-313
    // A full-year calendar is compact. For a few weeks, use a larger
    // day-by-day strip so a single week isn't a thin vertical column.
    if (cols <= 7) {
      const count = (last-first)/day+1
      const rows = count > 24 ? 2 : 1
      const n = Math.ceil(count/rows)
      const step = Math.min(56, area/n)
      const x = w - 36 - (area+n*step)/2
      const y = (portrait ? 167 : h/2) - rows*step/2
      for (let i = 0; i < count; i++) {
        const seconds = data.days[new Date(first+i*day).toISOString().slice(0,10)]
        box(x+i%n*step, y+Math.floor(i/n)*step, step*.8, step*.8, step*.22, shade(seconds))
      }
      return
    }
    const step = Math.min((portrait ? 89 : 189) / 7, area / cols)
    const left = w - 36 - (area + cols * step) / 2
    const y = (portrait ? 167 : h/2) - 3.5 * step
    for (let d = monday; d <= last; d += day) {
      const n = (d-monday)/day
      const seconds = data.days[new Date(d).toISOString().slice(0,10)] || 0
      box(left + Math.floor(n/7)*step,y+n%7*step,step*.8,step*.8,step*.22,shade(seconds))
    }
  })
  tile(portrait ? [576,700,480,242] : [808,468,466,272], lemon, (w,h) => {
    write("Longest streak",34,49,37,w-114,ink,true)
    write(run,29,h*.52,96,w-60,ink,true)
    write(dates,35,h-43,33,w-66)
    c.translate(w-92,20)
    shape("M38 0Q3 32 18 35L33 34L16 69L63 25L42 25L60 0Z",ink)
  })
  tile(portrait ? [24,960,534,246] : [1292,468,604,272], pink, (w,h) => {
    write(clock[0],34,50,37,w-70,ink,true)
    write(clock[1],30,h*.52,101,w-(data.detailDays ? 247 : 74),ink,true)
    write(clock[2],35,h-43,31,w-76)
    if (data.detailDays) {
      const step = (w * .37) / 24
      const high = Math.max(...data.hours) || 1
      data.hours.forEach((v,i) => {
        const bh = Math.max(4, (h-117)*v/high)
        box(w-31-(24-i)*step,h-83-bh,step*.7,bh,4,i===bestHour?"#9d1351":ink)
      })
    }
  })
  tile(portrait ? [576,960,480,246] : [1310,758,586,298], light ? "#9ccaff" : "#3675f6", (w,h) => {
    const fg = light ? ink : white
    write(traffic[0],34,52,38,w-115,fg,true)
    write(traffic[1],29,h*.52,111,w-61,fg,true)
    write(traffic[2],34,h-46,33,w-68,fg)
    c.translate(w-96,27)
    shape(data.rx + data.tx ? "M13 3v43M0 33l13 13 13-13M50 46V3M37 16L50 3l13 13" :
      "M2 28h13l8-23 15 44 10-21h15", fg, 6)
  })
  tile(portrait ? [24,1224,1032,352] : [24,758,1268,298], panel, (w,h) => {
    write(chart.title,34,48,37,w-74,text,true)
    const bars = chart.bars
    const step = Math.min((w-60)/bars.length, 153)
    const high = Math.max(...bars.map(b => b.seconds))
    const left = (w-step*bars.length)/2
    bars.forEach(({name,seconds},i) => {
      const x = left + step*(i+.5)
      const bh = Math.max(4,(h-163)*seconds/high)
      const bar = Math.min(85,step*.78)
      const y = h-52-bh
      box(x-bar/2,y,bar,bh,12,!seconds ? (light ? "#ccc7bf" : "#514d60") : seconds===high ? mango : accent)
      write(name,x,h-26,28,step-5,text,false,true)
      if (seconds && step >= 68) {
        const amount = seconds >= 3600 ? Math.round(seconds/3600)+"h" : duration(seconds)
        write(amount,x,y-21,27,step-5,text,true,true)
      }
    })
  })
}

export function WrappedSnapshot({
  data,
  back,
  replay,
  close,
}: {
  data: YearData
  back: () => void
  replay: () => void
  close: () => void
}) {
  const ref = useRef<HTMLCanvasElement>(null)
  const poster = useMemo(() => posterData(data), [data])
  const [portrait, setPortrait] = useState(() => window.innerHeight > window.innerWidth)
  const [enlarged, setEnlarged] = useState(false)
  const zoom = useRef<HTMLButtonElement>(null)
  const preview = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    if (enlarged) preview.current?.focus()
    else if (document.activeElement === preview.current) zoom.current?.focus()
  }, [enlarged])
  const [light, setLight] = useState(false)
  const [status, setStatus] = useState("")
  const [busy, setBusy] = useState(false)
  useLayoutEffect(() => {
    let active = true
    function draw() {
      if (active && ref.current) drawSnapshot(ref.current, poster, portrait, light)
    }
    setStatus("")
    draw()
    if (document.fonts.status !== "loaded") void document.fonts.ready.then(draw)
    return () => {
      active = false
    }
  }, [poster, portrait, light])
  async function exportImage(save: boolean) {
    setBusy(true)
    try {
      await document.fonts.ready
      const payload = ref.current!.toDataURL("image/png").split(",")[1]
      if (save) {
        const location = await invoke<string>("save_snapshot", { payload })
        setStatus("Saved to " + location)
      } else {
        await invoke("copy_snapshot", { payload })
        setStatus("Image copied")
      }
    } catch {
      setStatus(
        save ? "Could not save the PNG. Check your Downloads folder." : "Could not copy. Try Save PNG.",
      )
    } finally {
      setBusy(false)
    }
  }
  return (
    <div className={enlarged ? "wp-share-panel is-enlarged" : "wp-share-panel"}
      onKeyDown={event => {
        if (!enlarged) return
        event.stopPropagation()
        if (event.key === "Escape") {
          event.preventDefault()
          setEnlarged(false)
        }
      }}>
      <nav className="wp-share-nav" aria-label="Wrapped navigation">
        <button onClick={back}>← Back</button>
        <button onClick={replay}>Replay ↻</button>
        <button ref={zoom} aria-controls="wrapped-preview" aria-expanded={enlarged}
          onClick={() => setEnlarged(!enlarged)}>
          {enlarged ? "Fit preview" : "Enlarge preview"}
        </button>
        <button onClick={close} aria-label="Close Wrapped">×</button>
      </nav>
      <div className="wp-preview" id="wrapped-preview" ref={preview} tabIndex={enlarged ? 0 : -1}
        role="region" aria-label={enlarged ? "Enlarged snapshot" : "Snapshot preview"}>
        <canvas
          ref={ref}
          role="img"
          aria-label={poster.summary}
          aria-details={data.detailDays ? "wrapped-days wrapped-hours" : "wrapped-days"}
        />
        <div className="sr-only">
          <table id="wrapped-days">
            <caption>Daily screen time</caption>
            <thead><tr><th>Date</th><th>Screen time</th></tr></thead>
            <tbody>
              {poster.days.map(([day, seconds]) => <tr key={day}>
                <th scope="row">{dayLabel(day)}</th><td>{intervalDuration(seconds)}</td>
              </tr>)}
            </tbody>
          </table>
          {data.detailDays > 0 && <table id="wrapped-hours">
            <caption>Screen time by hour, IST</caption>
            <thead><tr><th>Hour</th><th>Screen time</th></tr></thead>
            <tbody>
              {data.hours.map((seconds, hour) => <tr key={hour}>
                <th scope="row">{hour}:00</th><td>{intervalDuration(seconds)}</td>
              </tr>)}
            </tbody>
          </table>}
        </div>
      </div>
      <section className="wp-controls" hidden={enlarged} aria-label="Snapshot settings">
        <div className="wp-choices" role="group" aria-label="Image orientation">
          <button disabled={busy} aria-pressed={!portrait} onClick={() => setPortrait(false)}>
            <span className="wp-horizontal" aria-hidden="true"/>Landscape
          </button>
          <button disabled={busy} aria-pressed={portrait} onClick={() => setPortrait(true)}>
            <span className="wp-vertical" aria-hidden="true"/>Portrait
          </button>
        </div>
        <div className="wp-choices" role="group" aria-label="Image theme">
          <button disabled={busy} aria-pressed={!light} onClick={() => setLight(false)}>
            <span className="wp-dark-swatch" aria-hidden="true"/>Dark
          </button>
          <button disabled={busy} aria-pressed={light} onClick={() => setLight(true)}>
            <span className="wp-light-swatch" aria-hidden="true"/>Light
          </button>
        </div>
        <div className="wp-actions">
          <button disabled={busy} onClick={() => exportImage(true)}>
            <svg aria-hidden="true" viewBox="0 0 24 24"><path d="M12 3v12m-5-5 5 5 5-5M4 16v4h16v-4"/></svg>
            Save PNG
          </button>
          <button disabled={busy} onClick={() => exportImage(false)}>
            <svg aria-hidden="true" viewBox="0 0 24 24"><rect x="8" y="8" width="13" height="13" rx="2"/><path d="M4 16H3V3h13v1"/></svg>
            Copy image
          </button>
        </div>
      </section>
      <span role="status" tabIndex={status ? 0 : undefined}>{status}</span>
    </div>
  )
}
