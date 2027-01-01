import { cloneElement, type ReactElement } from "react"
import { render, screen, within } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { describe, expect, it, onTestFinished, vi } from "vitest"
import { getInsights, getNetworkSummary, getOverview } from "../lib/desktop-api"

import type { RankedApplication, RhythmCell, TimelinePoint } from "../lib/types"
import {
  ActivityTooltip,
  InsightsPage,
  OverviewPage,
  TimelineTopApplicationsPanel,
  RhythmRail,
  trackedTimeComparisonLabel,
} from "./analytics-pages"

vi.mock("../lib/desktop-api", () => ({ getOverview: vi.fn(), getNetworkSummary: vi.fn(), getInsights: vi.fn() }))
// Give Recharts a viewport in jsdom, which has no layout or ResizeObserver.
vi.mock("recharts", async importOriginal => ({
  ...await importOriginal<typeof import("recharts")>(),
  ResponsiveContainer: ({ children }: { children: ReactElement<{ width: number; height: number }> }) =>
    cloneElement(children, { width: 480, height: 240 }),
}))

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

    expect(screen.getByText("10 AM")).toBeInTheDocument()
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
    await user.click(screen.getByRole("button", { name: /show 13 jun/i }))

    expect(screen.getByText("Showing 13 Jun")).toBeInTheDocument()
    expect(screen.getByText("Terminal")).toBeInTheDocument()
    expect(screen.getByText("100% of 30m")).toBeInTheDocument()
    expect(screen.queryByText("Chrome")).not.toBeInTheDocument()
    await user.click(screen.getByRole("button", { name: /show 14 jun/i }))
    expect(screen.getByText("Showing 14 Jun")).toBeVisible()
    expect(screen.getByRole("button", { pressed: true })).toHaveTextContent("14 Jun")
    expect(screen.getByText("VS Code")).toBeVisible()
    await user.click(screen.getByRole("button", { name: "Range" }))
    expect(screen.queryByRole("button", { pressed: true })).toBeNull()
    expect(screen.getByText("Chrome")).toBeVisible()
  })

  it.each([600, 1440])("labels both ends and the %im scale, keeping the latest time in the header", async minutes => {
    // Simulate a wide font. Give the actual SVG axis a measured text width
    // and check where Recharts places its right-aligned tick.
    const textWidth = 84
    const bounds = vi.spyOn(SVGElement.prototype, "getBoundingClientRect")
      .mockImplementation(function (this: SVGElement) {
        return new DOMRect(0, 0, this.textContent === `${minutes}m` ? textWidth : 0, 24)
      })
    onTestFinished(() => bounds.mockRestore())
    vi.mocked(getNetworkSummary).mockResolvedValue({ rxBytes: 300, txBytes: 50, measured: true, setupRequired: false })
    vi.mocked(getOverview).mockResolvedValue({
      range: { key: "7d", label: "7 days", start: "", end: "" },
      trackedMinutes: minutes + 30, averageTrackedMinutes: (minutes + 30) / 2, streakDays: 2,
      timeline: [timeline[0], { ...timeline[1], minutes }],
      applications: [], applicationMinutes: minutes + 30, latestSampleAt: "2026-06-14T11:50:00+05:30",
    })
    render(<OverviewPage range="7d" refreshVersion={0} mappingRules={[]} onOpenDataflow={vi.fn()} />)
    const chart = within(await screen.findByRole("img", { name: /Activity rhythm/ }))
    expect(await chart.findByText("13 Jun")).toBeVisible()
    expect(chart.getByText("14 Jun")).toBeVisible()
    const tick = chart.getByText(`${minutes}m`).closest("text")!
    expect(tick).toBeVisible()
    expect(Number(tick.getAttribute("x")) - textWidth).toBeGreaterThanOrEqual(4)
    expect(screen.getByText(/11:50 am/i)).toBeVisible()
    expect(screen.queryByText(/12:00 pm/i)).toBeNull()
    expect(screen.queryByText(/shape of your day/i)).toBeNull()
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
    expect(screen.getByRole("gridcell", { selected: true })).toHaveAccessibleName(/10 AM: 52m tracked/)
    expect(screen.getByText("Peak")).toBeVisible()
  })

  it("does not label an unrecorded hour as the peak", () => {
    render(<RhythmRail cells={rhythm.map(cell => ({ ...cell, trackedMinutes: 0, focusedMinutes: 0 }))} />)
    expect(screen.queryByRole("gridcell", { selected: true })).toBeNull()
    expect(screen.queryByText("Peak")).toBeNull()
    expect(screen.queryByText(/0m tracked/)).toBeNull()
  })

  it("uses the reported tied peak and resets inspection on a different range", async () => {
    const user = userEvent.setup()
    const comparison = { current: 104, previous: 0, percentChange: null }
    const tied = rhythm.map(cell => cell.hour === 15 ? { ...cell, trackedMinutes: 52 } : cell)
    vi.mocked(getInsights).mockImplementation(async key => ({
      range: { key, label: key === "today" ? "Today" : "7 days", start: "", end: "" },
      comparisons: {
        trackedMinutes: comparison, averageTrackedMinutesPerActiveDay: comparison,
        focusContinuity: comparison, averageSessionMinutes: comparison, switchesPerTrackedHour: comparison,
      },
      focusQuality: { focusedMinutes: 40, continuityPercent: 38, longestFocusedBlockMinutes: 40,
        averageSessionMinutes: 26, contextSwitches: 0, switchesPerTrackedHour: 0 },
      rhythm: key === "today" ? tied : rhythm.map(cell => ({ ...cell, dayLabel: "Fri" })),
      dailyTrend: [
        { bucket: "2026-06-14T14", label: "2 pm", trackedMinutes: 0, focusedMinutes: 0 },
        { bucket: "2026-06-14T15", label: "3 pm", trackedMinutes: 52, focusedMinutes: 40 },
      ],
      highlights: {
        peakWorkingWindow: key === "today" ? "Today · 15:00–16:00" : "Fri · 10:00–11:00",
        strongestFocusDay: "3 pm", mostFragmentedDay: "Jun 14", longestFocusedBlockMinutes: 40,
      },
    }))
    const props = { refreshVersion: 0, focusThresholdMinutes: 25, mappingRules: [] }
    const { rerender } = render(<InsightsPage {...props} range="today" />)
    expect(await screen.findByRole("gridcell", { selected: true })).toHaveAccessibleName(/Today, 3 PM/)
    expect(screen.getByText("Today · 3–4 PM")).toBeVisible()
    const trend = within(screen.getByRole("img", { name: /time trend/ }))
    expect(trend.getByText("3 PM")).toBeVisible()
    expect(screen.getAllByText("3 PM")).toHaveLength(2)
    expect(screen.getByText("14 Jun")).toBeVisible()
    await user.click(screen.getByRole("gridcell", { name: /Today, 4 PM/ }))
    expect(screen.getByRole("gridcell", { selected: true })).toHaveAccessibleName(/Today, 4 PM/)
    rerender(<InsightsPage {...props} range="7d" />)
    expect(await screen.findByRole("gridcell", { selected: true })).toHaveAccessibleName(/Fri, 10 AM/)
    expect(screen.queryByText("Inspecting")).toBeNull()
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
    await user.tab()
    expect(screen.getByRole("gridcell", { selected: true })).toHaveAccessibleName(/Tue, 1 AM/)
    expect(screen.getByText("Inspecting")).toBeVisible()
    expect(screen.getByText(/Tue, 1 AM: 2m tracked/)).toBeVisible()
    await user.tab({ shift: true })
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
