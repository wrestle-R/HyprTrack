import { useLayoutEffect, useMemo, useRef, useState } from "react"
import { invoke } from "@tauri-apps/api/core"
import { formatBytes } from "../lib/network"
import { yearStats, type YearData } from "../lib/wrapped"
import { activityPrint, axis, contours, dayLabel, duration, printColors, screenTime } from "../lib/activity-print"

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
  const {days, apps, bestHour, total, longest, streak} = yearStats(data)
  const {first, last, busiest, peak, months: totals, intervals, profile} = activityPrint(data)
  const [top, topSeconds] = apps[0]
  const {amount, unit} = screenTime(total)
  const active = days.length + (days.length === 1 ? " active day" : " active days")
  const span = first === last ? dayLabel(first) : dayLabel(first) + " – " + dayLabel(last)
  const months = totals.map(({name, seconds}) => ({
    name,
    value: !seconds ? "—" : totals.length > 6 && seconds >= 3600
      ? Math.round(seconds / 3600) + "h" : duration(seconds),
  }))
  const caption = months.length === 1 ? "Daily screen time · Monthly total below"
    : "Highest daily screen time per interval · Monthly totals below"
  const hour = (bestHour % 12 || 12) + (bestHour >= 12 ? " PM" : " AM")
  const streakStart = dayLabel(streak[0][0])
  const streakEnd = dayLabel(streak[streak.length - 1][0])
  const metrics = [
    ["Most used app", top, duration(topSeconds) + " · " + Math.round(topSeconds / total * 100) + "% of time"],
    ["Longest streak", longest + (longest === 1 ? " day" : " days"), longest === 1 ? streakStart : streakStart + " – " + streakEnd],
    ["Busiest day", dayLabel(busiest), duration(peak) + " on screen"],
    ["Peak hour · IST", data.detailDays ? hour : "—", data.detailDays
      ? "From " + data.detailDays + (data.detailDays === 1 ? " day" : " days") : "No hourly detail"],
    ["Dataflow", data.rx + data.tx ? formatBytes(data.rx + data.tx) : "—", data.rx + data.tx ? formatBytes(data.rx) + " down" : "No recorded traffic"],
  ]
  const summary = [
    `HyprTrack Wrapped ${data.year}. ${amount} ${unit} on screen. ${active}, ${span}.`,
    caption + ".",
    ...months.map(({name, value}) => name + " " + (value === "—" ? "no activity recorded" : value) + "."),
    ...metrics.map(([title, value, detail]) => [title, value, detail].filter(v => v !== "—").join(", ") + "."),
  ].join(" ")
  return {year: data.year, amount, unit, active, span, months, intervals, caption, metrics, summary, ...contours(profile)}
}

// Draw in output pixels so a small preview never limits the exported image.
function drawSnapshot(
  canvas: HTMLCanvasElement,
  poster: ReturnType<typeof posterData>,
  portrait: boolean,
  light: boolean,
) {
  const {year, amount, unit, active, span, months, caption, paths, peakX, metrics} = poster
  const width = (canvas.width = portrait ? 1080 : 1920)
  const height = (canvas.height = portrait ? 1600 : 1080)
  const c = canvas.getContext("2d")!
  const {paper, ink, quiet, rule, crest, contour, marker} = light ? printColors.light : printColors.dark
  const edge = portrait ? 64 : 86
  const right = width - edge
  const inner = right - edge

  function write(
    value: string, x: number, y: number, size: number, color: string, max: number,
    bold = false, align: CanvasTextAlign = "left",
  ) {
    c.fillStyle = color
    c.textAlign = align
    c.textBaseline = "middle"
    const font = (n: number) =>
      bold ? '700 ' + n + 'px "Bricolage Grotesque",sans-serif' : '500 ' + n + 'px Outfit,sans-serif'
    c.font = font(size)
    const actual = c.measureText(value).width
    if (actual > max) c.font = font(Math.max(size * .64, size * max / actual))
    let shown = value
    if (c.measureText(shown).width > max) {
      const letters = Array.from(value).slice(0, 80)
      while (letters.length && c.measureText(letters.join("") + "…").width > max) letters.pop()
      shown = letters.join("") + "…"
    }
    c.fillText(shown, x, y)
  }
  function line(d: string, color: string, weight: number) {
    c.strokeStyle = color
    c.lineWidth = weight
    c.stroke(new Path2D(d))
  }
  function dot(x: number, y: number, radius: number, color: string) {
    c.fillStyle = color
    c.beginPath()
    c.arc(x, y, radius, 0, 2 * Math.PI)
    c.fill()
  }
  c.fillStyle = paper
  c.fillRect(0, 0, width, height)
  c.lineCap = "round"
  c.lineJoin = "round"

  // Print the HyprTrack pulse in the masthead, outside the app chrome.
  c.save()
  c.translate(edge - 5, 45)
  line("M14 8v48M50 8v48", ink, 6)
  line("M7 34h17l6-14 8 27 6-13h13", crest, 5.5)
  c.restore()
  write("HyprTrack Wrapped", edge + 74, 78, 49, ink, 550, true)
  write(String(year), right, 78, 65, crest, 220, true, "right")
  line(`M${edge} 142H${right}`, rule, 2)

  write(amount.toLocaleString("en-US"), edge - 7, portrait ? 286 : 275, portrait ? 208 : 210, ink, portrait ? inner : 940, true)
  write(unit + " on screen", edge, portrait ? 420 : 407, portrait ? 48 : 44, quiet, 575)
  if (portrait) {
    write(active, edge, 516, 44, contour, 505, true)
    write(span, right, 516, 40, quiet, 425, false, "right")
  } else {
    write(active, right, 269, 84, contour, 720, true, "right")
    write(span, right, 367, 42, quiet, 650, false, "right")
  }

  const y = portrait ? 563 : 448
  const h = portrait ? 361 : 220
  // The graph extends off the paper, but its data bins must line up with the month columns.
  const scaleX = inner / axis.width
  const origin = edge - axis.start * scaleX
  c.save()
  c.translate(origin, y)
  c.scale(scaleX, h / 300)
  for (let i = paths.length - 1; i >= 0; i--) {
    c.globalAlpha = i === 0 ? 1 : .14 + .83 * (1 - i / paths.length)
    line(paths[i], i === 0 ? crest : contour, i === 0 ? 4 : 1.65)
  }
  c.restore()
  const summit = origin + peakX * scaleX
  const markerY = y + h * 24 / 300
  dot(summit, markerY, 19, paper)
  dot(summit, markerY, 12, marker)

  const monthY = portrait ? 1009 : 746
  write(caption, width / 2, monthY - 49, 28, quiet, inner, false, "center")
  const column = inner / months.length
  for (const [i, month] of months.entries()) {
    const x = edge + column * (i + .5)
    write(month.name, x, monthY, 28, quiet, column - 7, false, "center")
    write(month.value, x, monthY + 39, 32, ink, column - 6, true, "center")
  }

  const divider = portrait ? 1102 : 840
  line(`M${edge} ${divider}H${right}`, rule, 2)
  // The longer application name gets more space in both formats.
  const starts = portrait ? [0, .64, 0, .34, .69] : [0, .295, .49, .665, .845]
  metrics.forEach(([title, value, detail], i) => {
    const x = edge + starts[i] * inner
    const top = divider + (portrait && i >= 2 ? 286 : 60)
    const end = portrait && i === 1 ? 1 : starts[i + 1] ?? 1
    const limit = (end - starts[i]) * inner - (end === 1 ? 0 : 26)
    write(title, x, top, portrait ? 35 : 34, quiet, limit)
    write(value, x, top + 71, portrait ? 63 : 62, i === 2 ? marker : ink, limit, true)
    write(detail, x, top + 135, 29, quiet, limit)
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
    <div className="wp-share-panel">
      <nav className="wp-share-nav" aria-label="Wrapped navigation">
        <button onClick={back}>← Back</button>
        <button onClick={replay}>Replay ↻</button>
        <button onClick={close} aria-label="Close Wrapped">×</button>
      </nav>
      <div className="wp-preview">
        <canvas
          ref={ref}
          role="img"
          aria-label={poster.summary}
          aria-details="wrapped-intervals"
        />
        <div className="sr-only">
          <table id="wrapped-intervals">
            <caption>Screen time by interval</caption>
            <thead><tr><th>Dates</th><th>Highest daily screen time</th></tr></thead>
            <tbody>
              {poster.intervals.map(({from, to, seconds}) => <tr key={from}>
                <th scope="row">{from === to ? dayLabel(from) : dayLabel(from) + " – " + dayLabel(to)}</th>
                <td>{intervalDuration(seconds)}</td>
              </tr>)}
            </tbody>
          </table>
        </div>
      </div>
      <section className="wp-controls" aria-label="Snapshot settings">
        <h2>Save your<br/> Wrapped</h2>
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
        <span role="status">{status}</span>
      </section>
    </div>
  )
}
