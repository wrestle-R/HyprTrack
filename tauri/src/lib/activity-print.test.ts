import { expect, it } from "vitest"
import { activityPrint, screenTime } from "./activity-print"
import type { YearData } from "./wrapped"

const makeYear = (year: number, days: Record<string, number>): YearData => ({
  year, days, apps: {}, hours: [], detailDays: 0, rx: 0, tx: 0,
})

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
})

it("handles a partial year with stable tied maxima", () => {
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
})

it("keeps empty days within a single-month partial span", () => {
  const result = activityPrint(makeYear(2026, { "2026-05-03": 20, "2026-05-01": 10 }))
  expect(result.months).toEqual([{ name: "May", seconds: 30 }])
  expect(result.intervals.map(item => item.seconds)).toEqual([10, 0, 20])
  expect(result.intervals[1].from).toBe(Date.parse("2026-05-02"))
})

it("handles a single active day", () => {
  const result = activityPrint(makeYear(2026, { "2026-06-15": 120 }))
  expect(result.first).toBe(Date.parse("2026-06-15"))
  expect(result.last).toBe(Date.parse("2026-06-15"))
  expect(result.busiest).toBe(Date.parse("2026-06-15"))
  expect(result.peak).toBe(120)
  expect(result.months).toEqual([{ name: "Jun", seconds: 120 }])
  expect(result.intervals).toEqual([{from: result.first, seconds: 120}])
})

it("keeps short sessions visible and switches units at a minute", () => {
  expect(screenTime(0.5)).toEqual({amount: 1, unit: "second"})
  expect(screenTime(26)).toEqual({amount: 26, unit: "seconds"})
  expect(screenTime(60)).toEqual({amount: 1, unit: "minute"})
  expect(screenTime(115)).toEqual({amount: 2, unit: "minutes"})
})
