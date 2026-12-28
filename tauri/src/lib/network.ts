export type NetworkPoint = {
  bucket: string
  label: string
  rxBytes: number | null
  txBytes: number | null
  observedSeconds: number
}

export type NetworkApplication = {
  appId: string
  appName: string
  scope: "app" | "system" | "unknown"
  rxBytes: number
  txBytes: number
}

export type NetworkData = {
  rangeLabel: string
  rxBytes: number
  txBytes: number
  observedSeconds: number
  coveragePercent: number
  health: { state: string; detail: string; updatedAt: string | null }
  timeline: NetworkPoint[]
  applications: NetworkApplication[]
  archivedDays: number
  archivedActivityDays: number
}

export type NetworkSummaryData = {
  rxBytes: number
  txBytes: number
  measured: boolean
  setupRequired: boolean
}

const byteUnits = ["B", "KB", "MB", "GB", "TB", "PB"]
const wholeBytes = new Intl.NumberFormat("en-IN", { maximumFractionDigits: 0 })
const fractionalBytes = new Intl.NumberFormat("en-IN", { maximumFractionDigits: 1 })

export function formatBytes(bytes: number) {
  if (!Number.isFinite(bytes) || bytes <= 0) return "0 B"
  const exponent = Math.min(Math.floor(Math.log10(bytes) / 3), byteUnits.length - 1)
  const value = bytes / 1000 ** exponent
  const formatter = exponent === 0 || value >= 100 ? wholeBytes : fractionalBytes
  return `${formatter.format(value)} ${byteUnits[exponent]}`
}

export function rankedApplications(
  applications: NetworkApplication[], search: string,
  scope: "all" | NetworkApplication["scope"], sort: "total" | "download" | "upload"
) {
  const query = search.trim().toLocaleLowerCase()
  const value = (app: NetworkApplication) => sort === "download" ? app.rxBytes : sort === "upload" ? app.txBytes : app.rxBytes + app.txBytes
  return applications.filter((app) =>
    (scope === "all" || app.scope === scope) &&
    (!query || `${app.appName} ${app.appId}`.toLocaleLowerCase().includes(query))
  ).sort((a, b) => value(b) - value(a) || a.appName.localeCompare(b.appName))
}
