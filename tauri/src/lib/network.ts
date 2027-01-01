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
  const scale = 1000 ** exponent
  const value = bytes / scale
  // Most table cells are integer byte counts below a terabyte. Round in
  // whole bytes to avoid double rounding, and let Intl handle grouping
  // (including a rounded 1,000), larger values and fractional chart ticks.
  if (Number.isInteger(bytes) && bytes < 1e12 && value < 999.5) {
    const rounded = exponent === 0 || value >= 100
      ? Math.round(value)
      : Math.round(bytes / (scale / 10)) / 10
    return `${rounded} ${byteUnits[exponent]}`
  }
  const formatter = exponent === 0 || value >= 100 ? wholeBytes : fractionalBytes
  return `${formatter.format(value)} ${byteUnits[exponent]}`
}

export function sortApplications(
  applications: NetworkApplication[], sort: "total" | "download" | "upload"
) {
  const value = (app: NetworkApplication) => sort === "download" ? app.rxBytes : sort === "upload" ? app.txBytes : app.rxBytes + app.txBytes
  return applications.slice().sort((a, b) => value(b) - value(a) || a.appName.localeCompare(b.appName))
}

export function applicationSearchText(app: NetworkApplication) {
  const aliases = app.scope === "unknown" ? "unattributed traffic process not identified unknown process" : ""
  return `${app.appName} ${app.appId} ${aliases}`.toLocaleLowerCase()
}

export function filterApplications(
  ranked: NetworkApplication[], search: string,
  scope: "all" | NetworkApplication["scope"], labels: string[] | null
) {
  const query = search.trim().toLocaleLowerCase()
  if (!query && scope === "all") return ranked
  return ranked.filter((app, index) =>
    (scope === "all" || app.scope === scope) &&
    (!query || (labels?.[index] ?? applicationSearchText(app)).includes(query))
  )
}
