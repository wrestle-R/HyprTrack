import type { YearData } from "./wrapped"

export const dayLabel = (date: number | string) =>
  new Date(date).toLocaleDateString("en-GB", {day: "numeric", month: "short", timeZone: "UTC"})

export function duration(seconds: number) {
  if (seconds < 60) return "<1m"
  const minutes = Math.round(seconds / 60)
  const h = Math.floor(minutes / 60)
  return h ? h + "h" + (minutes % 60 ? " " + minutes % 60 + "m" : "") : minutes + "m"
}

export function screenTime(total: number) {
  const amount = total < 60 ? Math.max(1, Math.round(total)) : Math.round(total / 60)
  const unit = total < 60 ? "second" : "minute"
  return {amount, unit: amount === 1 ? unit : unit + "s"}
}

const dayMs = 86_400_000
const names = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(" ")

// Keep empty calendar days in place. A long year fits on a phone by taking
// the busiest day in each interval, never averaging away the highest point.
export function activityPrint(data: YearData) {
  const entries = Object.entries(data.days).sort(([a], [b]) => a.localeCompare(b))
  const first = Date.parse(entries[0][0])
  const last = Date.parse(entries[entries.length - 1][0])
  const span = (last - first) / dayMs + 1
  const start = new Date(first).getUTCMonth()
  const length = new Date(last).getUTCMonth() - start + 1
  const perMonth = length === 1 ? span : Math.floor(36 / length)
  const count = perMonth * length
  // Floor assigns each day to a bin. Ceiling reverses that mapping for
  // the date boundaries in the accessible version of the graph.
  const intervals = Array.from({length: count}, (_, index) => {
    if (length === 1) {
      const day = first + index * dayMs
      return {from: day, to: day, seconds: 0}
    }
    const month = start + Math.floor(index / perMonth)
    const days = new Date(Date.UTC(data.year, month + 1, 0)).getUTCDate()
    const slot = index % perMonth
    const boundary = (i: number) => Date.UTC(data.year, month, 1 + Math.ceil(i * days / perMonth))
    return {from: boundary(slot), to: boundary(slot + 1) - dayMs, seconds: 0}
  })
  const totals = Array<number>(12).fill(0)
  let peak = 0
  let busiest = first
  for (const [date, seconds] of entries) {
    const stamp = Date.parse(date)
    const point = new Date(stamp)
    const month = point.getUTCMonth()
    totals[month] += seconds
    const days = new Date(Date.UTC(data.year, month + 1, 0)).getUTCDate()
    const index = length === 1 ? (stamp - first) / dayMs :
      (month - start) * perMonth + Math.floor((point.getUTCDate() - 1) * perMonth / days)
    intervals[index].seconds = Math.max(seconds, intervals[index].seconds)
    if (seconds > peak) {
      peak = seconds
      busiest = stamp
    }
  }
  const months = totals.slice(start, start + length)
    .map((seconds, index) => ({name: names[start + index], seconds}))

  return {first, last, busiest, peak, months, intervals, profile: intervals.map(({seconds}) => seconds / peak)}
}

// The outer line is the measured profile. Each contour below is an offset
// echo of that line. Both the animated SVG and the PNG use this geometry.
export const axis = {start: 50, width: 1100}
export function contours(profile: number[]) {
  const step = axis.width / profile.length
  const x = (i: number) => axis.start + step * (i + .5)
  const points = [
    {x: -70, v: 0},
    ...profile.map((v, i) => ({x: x(i), v})),
    {x: 1270, v: 0},
  ]
  const paths = Array.from({length: 29}, (_, i) => {
    const depth = i / 28
    const y = (v: number) => Math.round(208 + 87 * depth - 184 * v * (1 - depth ** 1.6))
    const skew = (v: number) => Math.min(76, step * .46) * v * Math.sin(depth * Math.PI)
    let path = 'M-70 ' + y(0)
    for (let j = 1; j < points.length; j++) {
      const a = points[j - 1]
      const b = points[j]
      const mid = Math.round((a.x + b.x) / 2 + skew((a.v + b.v) / 2))
      path += `C${mid} ${y(a.v)} ${mid} ${y(b.v)} ${Math.round(b.x + skew(b.v))} ${y(b.v)}`
    }
    return path
  })
  return {paths, peakX: x(profile.indexOf(1))}
}

export const printColors = {
  dark: {
    paper: "#071b22", ink: "#f9f5de", quiet: "#a4c5c6", rule: "#36505a",
    crest: "#ff8958", contour: "#58e3cd", marker: "#ffb16e",
  },
  light: {
    paper: "#f8f3df", ink: "#092d35", quiet: "#3a6062", rule: "#a6bcb3",
    crest: "#bc3d17", contour: "#007568", marker: "#bf3915",
  },
}
