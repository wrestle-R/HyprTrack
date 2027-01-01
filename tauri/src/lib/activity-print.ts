import type { YearData } from "./wrapped"

export const dayLabel = (date: number | string) =>
  new Date(date).toLocaleDateString("en-GB", {day: "numeric", month: "short", timeZone: "UTC"})

export const wrappedNumber = new Intl.NumberFormat("en-US", { maximumFractionDigits: 0 }).format

export function duration(seconds: number) {
  if (seconds < 60) return "<1m"
  const minutes = Math.round(seconds / 60)
  const h = Math.floor(minutes / 60)
  return h ? wrappedNumber(h) + "h" + (minutes % 60 ? " " + minutes % 60 + "m" : "") : minutes + "m"
}

export function screenTime(total: number) {
  const amount = total < 60 ? Math.max(1, Math.round(total)) : Math.round(total / 60)
  const unit = total < 60 ? "second" : "minute"
  return {amount, unit: amount === 1 ? unit : unit + "s"}
}

const dayMs = 86_400_000
const names = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(" ")

// The report includes only days with positive screen time in the selected year.
// Use daily bars for a single month and keep gaps in either calendar scale.
export function activityPrint(data: YearData) {
  const dates = Object.keys(data.days).sort()
  const first = Date.parse(dates[0])
  const last = Date.parse(dates[dates.length - 1])
  const start = new Date(first).getUTCMonth()
  const end = new Date(last).getUTCMonth()
  const totals = Array<number>(12).fill(0)
  let peak = 0
  let busiest = first
  for (const date of dates) {
    const seconds = data.days[date]
    const stamp = Date.parse(date)
    totals[new Date(stamp).getUTCMonth()] += seconds
    if (seconds > peak) {
      peak = seconds
      busiest = stamp
    }
  }
  const months = totals.slice(start, end + 1).map((seconds, i) => ({name: names[start + i], seconds}))
  const intervals = start === end ? Array.from({length: (last - first) / dayMs + 1}, (_, index) => {
    const from = first + index * dayMs
    const key = new Date(from).toISOString().slice(0,10)
    return {from, seconds: data.days[key] ?? 0}
  }) : []
  return {first, last, busiest, peak, months, intervals}
}
