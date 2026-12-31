import { act, render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, describe, expect, it, onTestFinished, vi } from "vitest"

const invokeMock = vi.hoisted(() => vi.fn())

vi.mock("recharts", async () => {
  const actual = await vi.importActual<typeof import("recharts")>("recharts")
  return {
    ...actual,
    ResponsiveContainer: ({
      children,
    }: {
      children: React.ReactNode
    }) => <div style={{ width: 640, height: 320 }}>{children}</div>,
  }
})

vi.mock("@tauri-apps/api/core", () => ({
  invoke: invokeMock.mockImplementation(async (command: string) => {
    switch (command) {
      case "get_network_summary":
        return { rxBytes: 1500, txBytes: 500, measured: true, setupRequired: false }
      case "get_overview":
        return {
          range: {
            key: "today",
            start: "2026-06-14T00:00:00+05:30",
            end: "2026-06-14T13:37:43+05:30",
            label: "Today",
          },
          trackedMinutes: 120,
          averageTrackedMinutes: 30,
          streakDays: 2,
          timeline: [],
          applications: [
            {
              windowTitle: "VS Code",
              appClass: "code",
              minutes: 60,
            },
          ],
          applicationMinutes: 120,
          latestSampleAt: "2026-06-14T13:37:43.221+05:30",
        }
      case "get_insights":
        return {
          range: {
            key: "today",
            start: "2026-06-14T00:00:00+05:30",
            end: "2026-06-14T13:37:43+05:30",
            label: "Today",
          },
          comparisons: {
            trackedMinutes: { current: 120, previous: 90, percentChange: 33.33 },
            averageTrackedMinutesPerActiveDay: {
              current: 120,
              previous: 90,
              percentChange: 33.33,
            },
            focusContinuity: { current: 50, previous: 40, percentChange: 25 },
            averageSessionMinutes: {
              current: 20,
              previous: 18,
              percentChange: 11.11,
            },
            switchesPerTrackedHour: {
              current: 1.5,
              previous: 2,
              percentChange: -25,
            },
          },
          focusQuality: {
            focusedMinutes: 60, continuityPercent: 50, longestFocusedBlockMinutes: 42,
            averageSessionMinutes: 20, contextSwitches: 3, switchesPerTrackedHour: 1.5,
          },
          rhythm: [],
          dailyTrend: [],
          highlights: {
            peakWorkingWindow: "10:00–11:00",
            strongestFocusDay: "14 Jun",
            mostFragmentedDay: "14 Jun",
            longestFocusedBlockMinutes: 42,
          },
        }
      case "get_activity":
        return {
          range: {
            key: "today",
            start: "2026-06-14T00:00:00+05:30",
            end: "2026-06-14T13:37:43+05:30",
            label: "Today",
          },
          sessions: [],
          appClasses: ["code", "zen"],
          lastHourCoverage: {
            trackedMinutes: 42,
            untrackedMinutes: 18,
            coveragePercent: 70,
            windowStart: "2026-06-14T12:37:43+05:30",
            windowEnd: "2026-06-14T13:37:43+05:30",
          },
          pagination: {
            page: 1,
            pageSize: 15,
            totalItems: 0,
            totalPages: 1,
          },
        }
      case "get_applications":
        return {
          range: {
            key: "today",
            start: "2026-06-14T00:00:00+05:30",
            end: "2026-06-14T13:37:43+05:30",
            label: "Today",
          },
          items: [],
        }
      default:
        return null
    }
  }),
}))

vi.mock("@tauri-apps/api/event", () => ({
  listen: vi.fn(async () => () => undefined),
}))

import App from "./App"

describe("App", () => {
  beforeEach(() => {
    invokeMock.mockClear()
    localStorage.clear()
  })

  it.each([
    { date: "2026-12-29T18:29:59Z", wrapped: false },
    { date: "2026-12-29T18:30:00Z", wrapped: true },
  ])("renders the dashboard navigation at $date", async ({ date, wrapped }) => {
    vi.setSystemTime(new Date(date))
    onTestFinished(() => { vi.useRealTimers() })
    render(<App />)

    expect(await screen.findByRole("heading", { name: "Overview" })).toBeInTheDocument()
    const primaryNavigation = screen.getByRole("navigation", {
      name: "Primary navigation",
    })
    expect(
      Array.from(primaryNavigation.querySelectorAll("button")).map(
        (button) => button.getAttribute("aria-label")
      )
    ).toEqual([
      ...(wrapped ? ["HyprTrack Wrapped"] : []),
      "Overview",
      "Insights",
      "Applications",
      "Dataflow",
      "Activity",
      "Mappings",
      "Settings",
    ])
    expect(
      screen.getByRole("navigation", { name: "Utility navigation" })
    ).toHaveTextContent("Keybindings")
    expect(screen.getByText("Auto 1m")).toBeInTheDocument()
    expect(screen.getByLabelText("Use dark theme")).toBeInTheDocument()
    expect(screen.queryByText("Recent activity")).not.toBeInTheDocument()
    expect(
      screen.queryByText("Welcome to Tauri + React")
    ).not.toBeInTheDocument()
  })

  it("moves focus through the sidebar without changing pages until activation", async () => {
    const user = userEvent.setup()
    render(<App />)
    const overview = await screen.findByRole("button", { name: "Overview" })
    expect(overview).toHaveAttribute("aria-keyshortcuts", "Control+Alt+1")
    overview.focus()
    await user.keyboard("{ArrowDown}{ArrowDown}{ArrowDown}")
    expect(screen.getByRole("button", { name: "Dataflow" })).toHaveFocus()
    expect(overview).toHaveAttribute("aria-current", "page")
    await user.keyboard("{End}")
    expect(screen.getByRole("button", { name: "Keybindings" })).toHaveFocus()
    await user.keyboard("{ArrowUp}{Enter}")
    expect(screen.getByRole("heading", { name: "Settings" })).toBeInTheDocument()
  })

  it("opens settings sections at the top and saves table spacing across visits", async () => {
    const user = userEvent.setup()
    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Settings" }))
    await user.click(screen.getByRole("button", { name: "Compact" }))
    const viewport = screen.getByRole("region", { name: "Settings" })
    viewport.scrollTop = 280
    screen.getByRole("button", { name: "General" }).focus()
    await user.keyboard("{ArrowRight}{Enter}")
    expect(await screen.findByLabelText("Search productive applications")).toBeInTheDocument()
    expect(viewport.scrollTop).toBe(0)
    await user.click(screen.getByRole("button", { name: "Overview" }))
    await user.click(screen.getByRole("button", { name: "Settings" }))
    expect(screen.getByRole("button", { name: "Compact" })).toHaveAttribute("aria-pressed", "true")
  })

  it("can retry a failed productive app list and toggle a whole row", async () => {
    const user = userEvent.setup()
    const original = invokeMock.getMockImplementation()!
    let failed = false
    await invokeMock.withImplementation(async (command, args) => {
      if (command !== "get_applications") return original(command, args)
      if (!failed) {
        failed = true
        throw new Error("Temporarily unavailable")
      }
      return { items: [{ appClass: "editor", windowTitle: "Text editor" }] }
    }, async () => {
      render(<App />)
      await user.click(await screen.findByRole("button", { name: "Settings" }))
      await user.click(screen.getByRole("button", { name: "Focus" }))
      await user.click(await screen.findByRole("button", { name: "Retry" }))
      const toggle = await screen.findByRole("checkbox", { name: "Count Text editor as productive" })
      expect(toggle).not.toBeChecked()
      await user.click(screen.getByText("Text editor"))
      expect(toggle).toBeChecked()
    })
  })

  it("enables auto refresh by default and accepts clicks on its label", async () => {
    render(<App />)

    const autoRefresh = await screen.findByRole("checkbox", {
      name: /refresh dashboard every minute/i,
    })
    expect(autoRefresh).toBeChecked()
    await userEvent.click(screen.getByText("Auto 1m"))
    expect(autoRefresh).not.toBeChecked()
  })

  it("keeps Overview activity-led and moves focus quality to Insights", async () => {
    const user = userEvent.setup()
    render(<App />)

    expect(await screen.findByRole("button", { name: "Open Dataflow internet usage" })).toBeInTheDocument()
    expect(screen.queryByRole("heading", { name: "Focus quality" })).not.toBeInTheDocument()
    await user.click(screen.getByRole("button", { name: "Insights" }))
    expect(await screen.findByRole("heading", { name: "Focus quality" })).toBeInTheDocument()
    expect(screen.getByRole("heading", { name: "Focus quality" }).closest("section")).toHaveTextContent("50%")
    expect(screen.queryByRole("heading", { name: "Application usage" })).not.toBeInTheDocument()
  })

  it("loads only internet totals on Overview and opens full Dataflow on demand", async () => {
    const user = userEvent.setup()
    render(<App />)
    await screen.findByText("2 KB")
    expect(invokeMock).toHaveBeenCalledWith("get_network_summary", { range: "today" })
    expect(invokeMock.mock.calls.some(([command]) => command === "get_network")).toBe(false)

    await user.click(screen.getByRole("button", { name: "Open Dataflow internet usage" }))
    expect(invokeMock).toHaveBeenCalledWith("get_network", { range: "today" })
    expect(screen.getByRole("region", { name: "Dataflow" })).toHaveFocus()
  })

  it("loads the Insights page with the configured focus threshold", async () => {
    const user = userEvent.setup()

    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Insights" }))

    expect(
      await screen.findByRole("heading", { name: "Hourly rhythm" })
    ).toBeInTheDocument()
    expect(invokeMock).toHaveBeenCalledWith(
      "get_insights",
      expect.objectContaining({
        range: "today",
        focusThresholdMinutes: 25,
      })
    )
  })

  it("uses active-day wording and comparisons for multi-day ranges", async () => {
    const user = userEvent.setup()

    render(<App />)
    await user.click(await screen.findByRole("button", { name: "7 days" }))

    expect(await screen.findByText("Average active day")).toBeInTheDocument()

    await user.click(screen.getByRole("button", { name: "Insights" }))
    expect(await screen.findByText("Average tracked/day")).toBeInTheDocument()
  })

  it("refreshes the selected day's rankings without clearing the selection", async () => {
    const user = userEvent.setup()
    const original = invokeMock.getMockImplementation()!
    let windowTitle = "Before refresh"
    await invokeMock.withImplementation(async (command, args) => {
      const response = await original(command, args)
      if (command === "get_overview" && args.range === "7d") {
        return {
          ...response,
          timeline: [{
            bucket: "2026-06-14",
            label: "Jun 14",
            minutes: 30,
            topApplications: [{ windowTitle, appClass: "code", minutes: 30 }],
          }],
        }
      }
      return response
    }, async () => {
      render(<App />)
      await user.click(await screen.findByRole("button", { name: "7 days" }))
      await user.click(await screen.findByRole("button", { name: "Show Jun 14 top applications" }))
      expect(screen.getByText("Before refresh")).toBeInTheDocument()

      windowTitle = "After refresh"
      await user.click(screen.getByRole("button", { name: "Refresh" }))
      expect(await screen.findByText("After refresh")).toBeInTheDocument()
      expect(screen.queryByText("Before refresh")).not.toBeInTheDocument()

      await user.click(screen.getByRole("button", { name: "Today" }))
      await screen.findByText("Across the selected range")
      await user.click(screen.getByRole("button", { name: "7 days" }))
      await screen.findByRole("button", { name: "Show Jun 14 top applications" })
      expect(screen.getByText("Across the selected range")).toBeInTheDocument()
    })
  })

  it("skips automatic reads while hidden and refreshes when focused again", async () => {
    vi.useFakeTimers()
    const visibility = vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden")
    const overviewRequests = () => invokeMock.mock.calls.filter(([command]) => command === "get_overview").length
    try {
      await act(async () => { render(<App />) })
      const initial = overviewRequests()
      expect(initial).toBeGreaterThan(0)
      await act(async () => { await vi.advanceTimersByTimeAsync(60_000) })
      expect(overviewRequests()).toBe(initial)

      visibility.mockReturnValue("visible")
      await act(async () => { window.dispatchEvent(new Event("focus")) })
      expect(overviewRequests()).toBe(initial + 1)
      await act(async () => { window.dispatchEvent(new Event("focus")) })
      expect(overviewRequests()).toBe(initial + 1)
      await act(async () => { await vi.advanceTimersByTimeAsync(1001) })
      await act(async () => { window.dispatchEvent(new Event("focus")) })
      expect(overviewRequests()).toBe(initial + 2)
    } finally {
      visibility.mockRestore()
      vi.useRealTimers()
    }
  })

  it("uses a changed focus threshold for Insights", async () => {
    const user = userEvent.setup()

    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Settings" }))
    await user.click(screen.getByRole("button", { name: "Focus" }))
    await user.click(screen.getByRole("button", { name: "45m" }))
    await user.click(screen.getByRole("button", { name: "Insights" }))

    expect(invokeMock).toHaveBeenCalledWith(
      "get_insights",
      expect.objectContaining({
        focusThresholdMinutes: 45,
      })
    )
  })

  it("shows version and update controls instead of collector setup", async () => {
    const user = userEvent.setup()

    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Settings" }))
    await user.click(screen.getByRole("button", { name: "Updates" }))

    expect(await screen.findByRole("region", { name: "Version and updates" })).toBeInTheDocument()
    expect(screen.getByRole("button", { name: "Check for updates" })).toBeInTheDocument()
    expect(screen.queryByRole("heading", { name: "Collector" })).not.toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Install Service" })).not.toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Start Service" })).not.toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Restart Service" })).not.toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Uninstall Service" })).not.toBeInTheDocument()
    expect(invokeMock).not.toHaveBeenCalledWith("get_tracking_service_status")
  })

  it("shows an inline loader while productive applications are unavailable", async () => {
    const user = userEvent.setup()
    const defaultImplementation = invokeMock.getMockImplementation()!
    const pendingApplications = new Promise(() => undefined)
    invokeMock.mockImplementation((command: string, args?: unknown) =>
      command === "get_applications"
        ? pendingApplications
        : defaultImplementation(command, args)
    )

    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Settings" }))
    await user.click(screen.getByRole("button", { name: "Focus" }))

    expect(screen.getByRole("status")).toHaveTextContent("Loading applications")
    invokeMock.mockImplementation(defaultImplementation)
  })

  it.each([
    ["Applications", "Search applications"],
    ["Activity", "Search activity"],
  ])("keeps the %s search focused as results change", async (page, name) => {
    const user = userEvent.setup()
    render(<App />)
    await user.click(await screen.findByRole("button", { name: page }))
    const input = await screen.findByLabelText(name)
    await user.type(input, "code")
    expect(screen.getByLabelText(name)).toHaveFocus()
    expect(screen.getByLabelText(name)).toHaveValue("code")
  })

  it("renders the last hour coverage box on the activity page", async () => {
    const user = userEvent.setup()

    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Activity" }))

    expect(await screen.findByText("Last 60 minutes")).toBeInTheDocument()
    expect(screen.getByText("42 minutes tracked")).toBeInTheDocument()
    expect(screen.getByText("18 minutes untracked")).toBeInTheDocument()
  })

  it("validates new mappings before allowing them to be saved", async () => {
    const user = userEvent.setup()

    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Mappings" }))
    await user.click(
      screen.getByRole("button", {
        name: "Add mapping",
      })
    )

    expect(screen.getByText("Match text is required.")).toBeInTheDocument()
    expect(screen.getByText("Display label is required.")).toBeInTheDocument()
    expect(
      screen.getByRole("button", { name: "Save mappings" })
    ).toBeDisabled()
  })

  it("leaves dashboard shortcuts inactive while a modal is open", async () => {
    const user = userEvent.setup()
    render(<App />)
    const dialog = document.createElement("dialog")
    document.body.append(dialog)
    onTestFinished(() => dialog.remove())
    dialog.open = true
    await user.keyboard("{Control>}{Alt>}2{/Alt}{/Control}")
    expect(screen.getByRole("button", { name: "Overview" })).toHaveAttribute("aria-current", "page")
    dialog.open = false
    await user.keyboard("{Control>}{Alt>}2{/Alt}{/Control}")
    expect(screen.getByRole("button", { name: "Applications" })).toHaveAttribute("aria-current", "page")
  })

  it("runs configured shortcuts only inside the app window", async () => {
    const user = userEvent.setup()

    render(<App />)
    await screen.findByRole("heading", { name: "Overview" })
    await user.keyboard("{Control>}{Alt>}2{/Alt}{/Control}")

    expect(
      await screen.findAllByRole("heading", { name: "Applications" })
    ).not.toHaveLength(0)
  })

  it("returns the content viewport to the top when changing pages", async () => {
    const user = userEvent.setup()

    const { container } = render(<App />)
    await screen.findByRole("heading", { name: "Overview" })
    const content = container.querySelector<HTMLElement>(".content-area")
    expect(content).not.toBeNull()
    if (!content) return
    content.scrollTop = 240

    await user.click(screen.getByRole("button", { name: "Mappings" }))

    expect(content.scrollTop).toBe(0)
  })
})
