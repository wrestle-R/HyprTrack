import { expect, it } from "vitest"
import { formatDate, formatTimestamp } from "./format"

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
