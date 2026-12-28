import { expect, it } from "vitest"
import { formatDate, formatDuration, formatTimestamp } from "./format"

it("keeps the three Kolkata date and time formats separate across midnight", () => {
  for (const iso of ["2026-12-31T18:29:00Z", "2026-12-31T18:30:00Z"]) {
    const date = new Date(iso)
    const day = { day: "numeric", month: "short", year: "numeric" } as const
    const time = { hour: "numeric", minute: "2-digit" } as const
    const expected = (options: Intl.DateTimeFormatOptions) =>
      new Intl.DateTimeFormat("en-IN", { timeZone: "Asia/Kolkata", ...options }).format(date)
    expect(formatTimestamp(iso, true)).toBe(expected({ ...day, ...time }))
    expect(formatDate(iso)).toBe(expected(day))
    expect(formatTimestamp(iso)).toBe(expected(time))
  }
})

it("rounds to seconds and omits empty duration units", () => {
  expect(formatDuration(-1)).toBe("0m")
  expect(formatDuration(0.01)).toBe("1s")
  expect(formatDuration(59.999)).toBe("1h")
  expect(formatDuration(60 + 1 / 60)).toBe("1h 1s")
  expect(formatDuration(61.5)).toBe("1h 1m 30s")
})
