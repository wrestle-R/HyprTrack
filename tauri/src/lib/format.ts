export function formatDuration(minutes: number) {
  const totalSeconds = Math.max(0, Math.round(minutes * 60))
  if (totalSeconds === 0) {
    return "0m"
  }

  const hours = Math.floor(totalSeconds / 3600)
  const remainingSeconds = totalSeconds % 3600
  const wholeMinutes = Math.floor(remainingSeconds / 60)
  const seconds = remainingSeconds % 60
  const parts = [
    hours > 0 ? `${hours}h` : "",
    wholeMinutes > 0 ? `${wholeMinutes}m` : "",
    seconds > 0 ? `${seconds}s` : "",
  ].filter(Boolean)

  return parts.join(" ")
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

export function formatTimestamp(value: string, includeDate = false) {
  return (includeDate ? dateTime : timeOnly).format(new Date(value))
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
