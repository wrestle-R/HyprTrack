import { useLayoutEffect, useRef, useState } from "react"
import { invoke } from "@tauri-apps/api/core"
import { formatBytes } from "../lib/network"
import { yearStats, type YearData } from "../lib/wrapped"

const day = 86400000
const label = (stamp: number) =>
  new Date(stamp).toLocaleDateString("en-GB", { day: "numeric", month: "short", timeZone: "UTC" })
const hours = (seconds: number) =>
  seconds < 3600
    ? Math.max(1, Math.round(seconds / 60)) + "m"
    : Math.round(seconds / 3600).toLocaleString("en-US") + "h"

// Draw the export itself at a fixed resolution. The surrounding controls and
// the window's pixel density never affect the saved image.
export function drawSnapshot(
  canvas: HTMLCanvasElement,
  data: YearData,
  portrait: boolean,
  light: boolean,
) {
  const { days, apps, bestHour, total, longest } = yearStats(data)
  const [top, topSeconds] = apps[0]
  const width = (canvas.width = portrait ? 1080 : 1920)
  const height = (canvas.height = portrait ? 1600 : 1080)
  const c = canvas.getContext("2d")!
  const paper = light ? "#fffaf0" : "#090a0e"
  const text = light ? "#171523" : "#fff8eb"
  const faded = light ? "#534e65" : "#c2bdc9"
  function box(x: number, y: number, w: number, h: number, color: string, r = 24) {
    c.fillStyle = color
    c.beginPath()
    c.roundRect(x, y, w, h, r)
    c.fill()
  }
  function write(
    value: string,
    x: number,
    y: number,
    size: number,
    color: string,
    max: number,
    bold = false,
    right = false,
  ) {
    c.fillStyle = color
    c.textAlign = right ? "right" : "left"
    c.textBaseline = "middle"
    const font = (n: number) =>
      bold ? "700 " + n + 'px "Bricolage Grotesque",sans-serif' : "500 " + n + "px Outfit,sans-serif"
    c.font = font(size)
    const actual = c.measureText(value).width
    if (actual > max) c.font = font(Math.max(size * 0.54, (size * max) / actual))
    let shown = value
    if (c.measureText(shown).width > max) {
      const letters = Array.from(value).slice(0, 80)
      while (letters.length && c.measureText(letters.join("") + "…").width > max) letters.pop()
      shown = letters.join("") + "…"
    }
    c.fillText(shown, x, y)
  }
  const first = Date.parse(days[0][0]),
    last = Date.parse(days[days.length - 1][0])
  box(0, 0, width, height, paper, 0)
  write("HyprTrack", 36, 59, 63, text, 450, true)
  write("Wrapped " + data.year, width - 36, 59, 46, faded, 470, true, true)
  const x = 22,
    y = 118,
    w = portrait ? 1036 : 926,
    h = portrait ? 670 : 940
  box(x, y, w, h, light ? "#eee8fd" : "#191923")
  write("My most used app", x + 42, y + 62, 40, faded, w - 84)
  write(top, x + 36, y + 174, 142, text, w - 80, true)
  write(
    hours(topSeconds) + "   /   " + Math.round((100 * topSeconds) / total) + "% of screen time",
    x + 42,
    y + 277,
    44,
    text,
    w - 84,
  )
  const high = Math.max(...days.map(([, v]) => v))
  // Each bar represents one calendar month. Empty months stay empty.
  const months = Array<number>(12).fill(0)
  for (const [date, seconds] of days) months[Number(date.slice(5, 7)) - 1] += seconds
  const start = new Date(first).getUTCMonth(),
    end = new Date(last).getUTCMonth()
  const bw = (w - 80) / (end - start + 1)
  const baseline = y + h - 78
  const colors = light ? ["#4226ad", "#c1441d"] : ["#c8b8ff", "#dcff4c"]
  write("Monthly screen time", x + 42, y + 357, 32, faded, w - 84)
  const peak = Math.max(...months)
  for (let m = start; m <= end; m++) {
    const left = x + 40 + (m - start) * bw
    const bh = (months[m] / peak) * (h - 510)
    if (bh > 0)
      box(left + 5, baseline - bh, bw - 10, bh, colors[Number(months[m] === peak)], Math.min(9, bh / 2))
    write(
      "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(" ")[m],
      left + 6,
      baseline + 36,
      29,
      faded,
      bw - 8,
    )
    if (bh) write(hours(months[m]), left + 6, baseline - bh - 26, 28, text, bw - 8, true)
  }
  const rx = portrait ? 22 : 966,
    ry = portrait ? 806 : 118
  const rw = width - rx - 22,
    rh = (height - ry - 22 - 3 * 16) / 4
  const split = (rw - 16) / 2
  function metric(row: number, bg: string, fg: string, value: string, name: string, side?: number) {
    const a = rx + (side === 1 ? split + 16 : 0),
      b = ry + row * (rh + 16),
      size = side === undefined ? rw : split
    box(a, b, size, rh, bg)
    const limit = side === undefined ? size * (row === 0 ? 0.52 : 0.39) : size - 66
    write(value, a + 32, b + rh * 0.39, rh * 0.57, fg, limit, true)
    write(name, a + 34, b + rh * 0.8, rh * 0.18, fg, limit)
  }
  metric(
    0,
    "#2044c8",
    "#fff",
    Math.max(1, Math.round(total / 60)).toLocaleString("en-US"),
    "minutes of screen time",
  )
  write(
    first === last ? label(first) : label(first) + " – " + label(last),
    rx + rw - 34,
    ry + rh * 0.35,
    38,
    "#a7efff",
    rw * 0.41,
    true,
    true,
  )
  const topHour = bestHour % 12 || 12
  metric(
    1,
    "#ddff47",
    "#1a210a",
    data.detailDays ? topHour + (bestHour >= 12 ? " PM" : " AM") : "—",
    data.detailDays
      ? "Peak hour IST · " + data.detailDays + (data.detailDays === 1 ? " day" : " days")
      : "No hourly detail",
  )
  const bar = (rw * 0.51) / 24
  const maxHour = Math.max(...data.hours, 1)
  if (data.detailDays)
    data.hours.forEach((v, i) => {
      const bh = Math.max(5, (rh * 0.72 * v) / maxHour)
      box(
        rx + rw * 0.45 + bar * i,
        ry + rh + 16 + rh * 0.86 - bh,
        bar * 0.72,
        bh,
        i === bestHour ? "#5821c9" : "#27300d",
        4,
      )
    })
  metric(2, "#bf2a13", "#fffbec", String(longest), "longest streak in days", 0)
  metric(
    2,
    "#baf6de",
    "#0c3023",
    data.rx + data.tx ? formatBytes(data.rx + data.tx) : "—",
    "network traffic",
    1,
  )
  metric(3, "#fff2dc", "#2c211b", String(days.length), days.length === 1 ? "active day" : "active days")
  const monday = first - ((new Date(first).getUTCDay() + 6) % 7) * day
  const cols = Math.floor((last - monday) / (day * 7)) + 1
  const cell = Math.min((rh * 0.8) / 7, (rw * 0.54) / cols)
  for (let d = monday; d <= last; d += day) {
    const n = (d - monday) / day
    const value = data.days[new Date(d).toISOString().slice(0, 10)] || 0
    const color = value
      ? ["#ffbb7e", "#f48232", "#db4b17", "#8f2609"][Math.min(3, Math.floor((4 * value) / high))]
      : "#e9dfce"
    box(
      rx + rw - 34 - (cols - Math.floor(n / 7)) * cell,
      ry + 3 * (rh + 16) + (rh - 7 * cell) / 2 + (n % 7) * cell,
      cell * 0.86,
      cell * 0.86,
      color,
      cell * 0.15,
    )
  }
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
  const { days, apps, total, longest } = yearStats(data)
  const [portrait, setPortrait] = useState(() => window.innerHeight > window.innerWidth)
  const [light, setLight] = useState(false)
  const [status, setStatus] = useState("")
  const [busy, setBusy] = useState(false)
  useLayoutEffect(() => {
    let active = true
    function draw() {
      if (active && ref.current) drawSnapshot(ref.current, data, portrait, light)
    }
    setStatus("")
    draw()
    void document.fonts.ready.then(draw)
    return () => {
      active = false
    }
  }, [data, portrait, light])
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
      <h2>See you next year.</h2>
      <div className="wp-preview">
        <canvas
          ref={ref}
          role="img"
          aria-label={`HyprTrack Wrapped ${data.year}. ${hours(total)} of screen time across ${days.length} days. Most used app, ${apps[0][0]}. Longest streak, ${longest} days.`}
        />
      </div>
      <div className="wp-controls">
        <button onClick={close}>Close</button>
        <div role="group" aria-label="Image theme">
          <button disabled={busy} aria-pressed={!light} onClick={() => setLight(false)}>
            Dark
          </button>
          <button disabled={busy} aria-pressed={light} onClick={() => setLight(true)}>
            Light
          </button>
        </div>
        <div role="group" aria-label="Image orientation">
          <button disabled={busy} aria-pressed={portrait} onClick={() => setPortrait(true)}>
            Portrait
          </button>
          <button disabled={busy} aria-pressed={!portrait} onClick={() => setPortrait(false)}>
            Landscape
          </button>
        </div>
        <div>
          <button onClick={back}>← Back</button>
          <button onClick={replay}>Replay ↻</button>
        </div>
        <div>
          <button disabled={busy} onClick={() => exportImage(false)}>
            Copy image
          </button>
          <button disabled={busy} onClick={() => exportImage(true)}>
            Save PNG
          </button>
        </div>
      </div>
      <span role="status">{status}</span>
    </div>
  )
}
