export function formatDuration(minutes: number) {
  const totalSeconds = Math.max(0, Math.round(minutes * 60))
  if (totalSeconds === 0) {
    return "0m"
  }

  const hours = Math.floor(totalSeconds / 3600)
  const remainingSeconds = totalSeconds % 3600
  const wholeMinutes = Math.floor(remainingSeconds / 60)
  const seconds = remainingSeconds % 60
  let label = hours > 0 ? `${hours}h` : ""
  if (wholeMinutes > 0) label += `${label ? " " : ""}${wholeMinutes}m`
  if (seconds > 0) label += `${label ? " " : ""}${seconds}s`
  return label
}

const dateOptions = {
  timeZone: "Asia/Kolkata", day: "numeric", month: "short", year: "numeric",
} as const
const timeOptions = {
  timeZone: "Asia/Kolkata", hour: "numeric", minute: "2-digit",
} as const
const dateOnly = new Intl.DateTimeFormat("en-IN", dateOptions)
const timeOnly = new Intl.DateTimeFormat("en-IN", timeOptions)
const dateTime = new Intl.DateTimeFormat("en-IN", { ...dateOptions, ...timeOptions })

// Applications and Activity usually repeat most timestamps on refresh.
// Bound the cache so paging through older reports cannot retain all history.
const timestampLabels = new Map<string, string>()

export function formatTimestamp(value: string, includeDate = false) {
  if (!includeDate) return timeOnly.format(new Date(value))
  const cached = timestampLabels.get(value)
  if (cached !== undefined) return cached
  const label = dateTime.format(new Date(value))
  if (timestampLabels.size >= 1024) {
    const oldest = timestampLabels.keys().next()
    if (!oldest.done) timestampLabels.delete(oldest.value)
  }
  timestampLabels.set(value, label)
  return label
}

export function formatDate(value: string) {
  return dateOnly.format(new Date(value))
}

export function calculateProductiveMinutes(
  applications: Array<{ windowTitle: string; minutes: number }>,
  productiveTitles: string[]
) {
  const productive = new Set(productiveTitles)
  return applications.reduce(
    (total, application) =>
      total +
      (productive.has(application.windowTitle) ? application.minutes : 0),
    0
  )
}
