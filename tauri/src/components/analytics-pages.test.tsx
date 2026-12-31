import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { describe, expect, it, vi } from "vitest"
import { getOverview } from "../lib/desktop-api"

import type { RankedApplication, RhythmCell, TimelinePoint } from "../lib/types"
import {
  ActivityTooltip,
  OverviewPage,
  TimelineTopApplicationsPanel,
  RhythmRail,
  trackedTimeComparisonLabel,
} from "./analytics-pages"

vi.mock("../lib/desktop-api", () => ({ getOverview: vi.fn() }))

it("only offers recording settings where the desktop supports them", async () => {
  const user = userEvent.setup()
  const props = {
    range: "today" as const, refreshVersion: 0, mappingRules: [], onOpenDataflow: vi.fn(),
  }
  vi.mocked(getOverview).mockResolvedValue({
    range: { key: "today", label: "Today", start: "", end: "" },
    trackedMinutes: 0, averageTrackedMinutes: 0, streakDays: 0, timeline: [],
    applications: [], applicationMinutes: 0, latestSampleAt: null,
  })
  const { rerender } = render(<OverviewPage {...props} />)
  expect(await screen.findByText(/collector is running/)).toBeVisible()
  expect(screen.queryByRole("button", { name: "Open Settings" })).toBeNull()
  const openSettings = vi.fn()
  rerender(<OverviewPage {...props} onOpenSettings={openSettings} />)
  await user.click(screen.getByRole("button", { name: "Open Settings" }))
  expect(openSettings).toHaveBeenCalledOnce()
})

function appUsage(windowTitle: string, minutes: number): RankedApplication {
  return {
    windowTitle,
    appClass: windowTitle.toLowerCase().replace(/\s+/g, "-"),
    minutes,
  }
}

describe("activity rhythm tooltip", () => {
  it("shows duration and difference from the selected-range average", () => {
    render(
      <ActivityTooltip
        active
        average={30}
        payload={[
          {
            payload: {
              bucket: "2026-06-14T10",
              label: "10:00",
              minutes: 45,
              topApplications: [],
            },
            value: 45,
          },
        ]}
      />
    )

    expect(screen.getByText("10:00")).toBeInTheDocument()
    expect(screen.getByText("45m")).toBeInTheDocument()
    expect(screen.getByText("15m above average")).toBeInTheDocument()
  })
})

describe("tracked time comparison label", () => {
  it("uses totals for today and active-day averages for multi-day ranges", () => {
    expect(trackedTimeComparisonLabel("today")).toBe("Tracked time")
    expect(trackedTimeComparisonLabel("7d")).toBe("Average tracked/day")
    expect(trackedTimeComparisonLabel("30d")).toBe("Average tracked/day")
  })
})

describe("timeline top applications panel", () => {
  const timeline: TimelinePoint[] = [
    {
      bucket: "2026-06-13",
      label: "Jun 13",
      minutes: 30,
      topApplications: [appUsage("Terminal", 30)],
    },
    {
      bucket: "2026-06-14",
      label: "14 Jun · 12:00 pm",
      minutes: 90,
      topApplications: [appUsage("VS Code", 60), appUsage("GitHub", 30)],
    },
  ]

  it("shows range top applications until a multi-day timeline point is selected", async () => {
    const user = userEvent.setup()

    render(
      <TimelineTopApplicationsPanel
        applications={[appUsage("Chrome", 120)]}
        applicationMinutes={240}
        timeline={timeline}
        range="7d"
      />
    )

    expect(screen.getByText("Top 5 applications")).toBeInTheDocument()
    expect(screen.getByText("Chrome")).toBeInTheDocument()
    expect(screen.getByText("50% of 4h")).toBeInTheDocument()
    await user.click(screen.getByRole("button", { name: /show jun 13/i }))

    expect(screen.getByText("Jun 13")).toBeInTheDocument()
    expect(screen.getByText("Terminal")).toBeInTheDocument()
    expect(screen.getByText("100% of 30m")).toBeInTheDocument()
    expect(screen.queryByText("Chrome")).not.toBeInTheDocument()
  })
})

describe("weekly rhythm rail", () => {
  const rhythm: RhythmCell[] = Array.from({ length: 24 }, (_, hour) => ({
    dayIndex: 0,
    dayLabel: "Today",
    hour,
    trackedMinutes: hour === 10 ? 52 : hour === 16 ? 31 : 0,
    focusedMinutes: hour === 10 ? 40 : 0,
  }))

  it("keeps all hours in a responsive rail without a scroll container", () => {
    const { container } = render(<RhythmRail cells={rhythm} />)

    expect(container.querySelector(".rhythm-rail")).toBeInTheDocument()
    expect(container.querySelector(".heatmap-scroll")).not.toBeInTheDocument()
    expect(container.querySelectorAll(".rhythm-segment")).toHaveLength(24)
    expect(screen.getByText("12 AM")).toBeInTheDocument()
    expect(screen.getByText("6 PM")).toBeInTheDocument()
  })

  it("groups interleaved days in arrival order and keeps the first tied peak", () => {
    const cells = [
      { ...rhythm[10], dayIndex: 1, dayLabel: "Monday" },
      { ...rhythm[10], hour: 12 },
      { ...rhythm[16], dayIndex: 1, dayLabel: "Monday" },
    ]
    const { container } = render(<RhythmRail cells={cells} />)
    const rows = Array.from(container.querySelectorAll(".rhythm-row"))
    expect(rows.map(row => row.querySelector("strong")?.textContent)).toEqual(["Monday", "Today"])
    expect(rows.map(row => row.querySelectorAll(".rhythm-segment").length)).toEqual([2, 1])
    expect(screen.getByText("10–11 AM")).toBeInTheDocument()
  })

  it("summarizes the strongest hour as the peak window", () => {
    render(<RhythmRail cells={rhythm} />)

    expect(screen.getByText("Peak window")).toBeInTheDocument()
    expect(screen.getByText("10–11 AM")).toBeInTheDocument()
  })
})

describe("rhythm navigation", () => {
  const week: RhythmCell[] = Array.from({ length: 168 }, (_, index) => ({
    dayIndex: Math.floor(index / 24),
    dayLabel: ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"][Math.floor(index / 24)],
    hour: index % 24,
    trackedMinutes: index === 23 ? 45 : 2,
    focusedMinutes: 0,
  }))

  it("uses one tab stop and lets arrow keys inspect hours and days", async () => {
    const user = userEvent.setup()
    render(<><RhythmRail cells={week} /><button>After rhythm</button></>)
    await user.tab()
    expect(screen.getByRole("gridcell", { name: /Mon, 12 AM/ })).toHaveFocus()
    await user.keyboard("{ArrowRight}{ArrowDown}")
    expect(screen.getByRole("gridcell", { name: /Tue, 1 AM/ })).toHaveFocus()
    expect(screen.getByText(/Tue, 1 AM: 2m tracked/)).toBeVisible()
    await user.keyboard("{ArrowUp}{End}")
    expect(screen.getByRole("gridcell", { name: /Mon, 11 PM/ })).toHaveFocus()
    await user.tab()
    expect(screen.getByText("After rhythm")).toHaveFocus()
  })

  it("labels peaks crossing midnight and noon unambiguously", () => {
    const { rerender } = render(<RhythmRail cells={week} />)
    expect(screen.getByText("11 PM–12 AM")).toBeVisible()
    rerender(<RhythmRail cells={[week[11]]} />)
    expect(screen.getByText("11 AM–12 PM")).toBeVisible()
  })
})
