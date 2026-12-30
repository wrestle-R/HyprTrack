import { expect, it } from "vitest"
import { activityPrint, contours, screenTime } from "./activity-print"
import type { YearData } from "./wrapped"

const makeYear = (year: number, days: Record<string, number>): YearData => ({
  year, days, apps: {}, hours: [], detailDays: 0, rx: 0, tx: 0,
})

const expectValidContours = (result: ReturnType<typeof contours>, profileLength: number) => {
  expect(result.paths).toHaveLength(29)
  expect(Number.isFinite(result.peakX)).toBe(true)
  expect(result.peakX).toBeGreaterThanOrEqual(50)
  expect(result.peakX).toBeLessThanOrEqual(1150)
  const expectedNums = 2 + 6 * (profileLength + 1)
  for (const path of result.paths) {
    expect(path).toMatch(/^M-?\d+(?:\.\d+)? -?\d+(?:\.\d+)?(C(?:-?\d+(?:\.\d+)? ){5}-?\d+(?:\.\d+)?)+$/)
    const values = (path.match(/-?\d+(?:\.\d+)?/g) ?? []).map(Number)
    expect(values).toHaveLength(expectedNums)
    expect(values.every(Number.isFinite)).toBe(true)
  }
}

it("orders entries chronologically, preserves unrecorded months, and keeps leap-day in February", () => {
  const result = activityPrint(makeYear(2024, {
    "2024-04-15": 50,
    "2024-02-29": 100,
    "2024-01-01": 25,
  }))
  expect(result.first).toBe(Date.parse("2024-01-01"))
  expect(result.last).toBe(Date.parse("2024-04-15"))
  expect(result.busiest).toBe(Date.parse("2024-02-29"))
  expect(result.peak).toBe(100)
  expect(result.months).toEqual([
    { name: "Jan", seconds: 25 },
    { name: "Feb", seconds: 100 },
    { name: "Mar", seconds: 0 },
    { name: "Apr", seconds: 50 },
  ])
  expect(result.profile).toHaveLength(36)
  expect(result.profile[0]).toBe(0.25)
  expect(result.profile[17]).toBe(1)
  expect(result.profile.slice(18, 27).every(v => v === 0)).toBe(true)
  expect(result.profile[31]).toBe(0.5)
  expectValidContours(contours(result.profile), result.profile.length)
})

it("handles a partial year with peak pooling and stable tied maxima", () => {
  const result = activityPrint(makeYear(2026, {
    "2026-10-05": 80,
    "2026-09-02": 80,
    "2026-09-01": 20,
  }))
  expect(result.first).toBe(Date.parse("2026-09-01"))
  expect(result.last).toBe(Date.parse("2026-10-05"))
  expect(result.busiest).toBe(Date.parse("2026-09-02"))
  expect(result.peak).toBe(80)
  expect(result.months).toEqual([
    { name: "Sep", seconds: 100 },
    { name: "Oct", seconds: 80 },
  ])
  expect(result.profile[0]).toBe(1)
  expect(result.profile[20]).toBe(1)
  const shape = contours(result.profile)
  expect(shape.peakX).toBeCloseTo(50 + (1100 / result.profile.length) * 0.5)
  expectValidContours(shape, result.profile.length)
})

it("keeps empty days within a single-month partial span", () => {
  const result = activityPrint(makeYear(2026, { "2026-05-03": 20, "2026-05-01": 10 }))
  expect(result.months).toEqual([{ name: "May", seconds: 30 }])
  expect(result.profile).toEqual([0.5, 0, 1])
  expectValidContours(contours(result.profile), 3)
})

it("handles a single day with valid finite contour paths", () => {
  const result = activityPrint(makeYear(2026, { "2026-06-15": 120 }))
  expect(result.first).toBe(Date.parse("2026-06-15"))
  expect(result.last).toBe(Date.parse("2026-06-15"))
  expect(result.busiest).toBe(Date.parse("2026-06-15"))
  expect(result.peak).toBe(120)
  expect(result.months).toEqual([{ name: "Jun", seconds: 120 }])
  expect(result.profile).toEqual([1])
  const shape = contours(result.profile)
  expect(shape.peakX).toBe(600)
  expectValidContours(shape, 1)
})

it("keeps short sessions visible and switches units at a minute", () => {
  expect(screenTime(0.5)).toEqual({amount: 1, unit: "second"})
  expect(screenTime(26)).toEqual({amount: 26, unit: "seconds"})
  expect(screenTime(60)).toEqual({amount: 1, unit: "minute"})
  expect(screenTime(115)).toEqual({amount: 2, unit: "minutes"})
})
