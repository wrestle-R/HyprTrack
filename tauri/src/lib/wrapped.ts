export type YearData = {
  year: number
  days: Record<string, number>
  apps: Record<string, number>
  hours: number[]
  detailDays: number
  rx: number
  tx: number
}

export function wrappedLive(now: Date) {
  const india = new Date(now.getTime() + 330 * 60_000)
  return india.getUTCMonth() === 11 && india.getUTCDate() >= 30
}

const aliases: Record<string, string> = {
  zen: "Zen", "zen-bin": "Zen", "zen-browser": "Zen",
  "com.stremio.stremio": "Stremio", stremio: "Stremio",
  "com.t3tools.t3code": "T3 Code", t3code: "T3 Code",
  code: "VS Code", "com.microsoft.vscode": "VS Code",
  "com.mojang.minecraft": "Minecraft", minecraft: "Minecraft",
  discord: "Discord", chatgpt: "ChatGPT", "google-chrome": "Chrome",
}

export function yearStats(data: YearData) {
  const days = Object.entries(data.days).sort(([a], [b]) => a.localeCompare(b))
  const total = days.reduce((sum, [, seconds]) => sum + seconds, 0)
  const grouped = new Map<string, number>()
  for (const [id, seconds] of Object.entries(data.apps)) {
    const key = id.toLowerCase()
    const name = /^minecraft\*? \d/.test(key) ? "Minecraft"
      : Object.prototype.hasOwnProperty.call(aliases, key) ? aliases[key] : id || "Unknown"
    grouped.set(name, (grouped.get(name) ?? 0) + seconds)
  }
  const apps = [...grouped].sort((a,b) => b[1] - a[1]).slice(0,5)
  const bestHour = data.hours.indexOf(Math.max(...data.hours))
  let run = 0, longest = 0, previous = 0, endIndex = 0
  for (const [index, [day]] of days.entries()) {
    const date = Date.parse(day)
    run = date - previous === 86400000 ? run + 1 : 1
    if (run > longest) { longest = run; endIndex = index }
    previous = date
  }
  const median = [...days].sort((a,b) => a[1]-b[1])
  const typical = days.length ? (median[Math.floor((days.length-1)/2)][1] + median[Math.floor(days.length/2)][1])/2 : 0
  return { days, apps, bestHour, total, longest, typical, streak: days.slice(endIndex + 1 - longest, endIndex + 1) }
}
