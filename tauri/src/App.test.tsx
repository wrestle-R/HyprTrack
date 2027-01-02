import { act, fireEvent, render, screen, within } from "@testing-library/react"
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
      case "connect_manage":
        return { mode: "off", name: "This computer", devices: [], pending: [], login: false,
          loginError: false, direct: true, mesh: true, needsSignIn: false, revision: 0 }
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
          rhythm: [{ dayIndex: 0, dayLabel: "Today", hour: 10, trackedMinutes: 50, focusedMinutes: 42 }],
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
import { freshPomodoro, POMODORO_KEY } from "./lib/pomodoro"
import { DEFAULT_PREFERENCES, PREFERENCES_KEY } from "./lib/preferences"

// WebKit takes a snapshot before it runs the update. Even a skipped
// transition can still call its update after another input has arrived.
function deferThemeChanges() {
  const original = Object.getOwnPropertyDescriptor(document, "startViewTransition")
  const pending: (() => void)[] = []
  Object.defineProperty(document, "startViewTransition", {
    configurable: true,
    value: (apply: () => void) => ({
      skipTransition: vi.fn(),
      finished: new Promise<void>((resolve) => {
        pending.push(() => { apply(); resolve() })
      }),
    }),
  })
  onTestFinished(() => {
    if (original) Object.defineProperty(document, "startViewTransition", original)
    else Reflect.deleteProperty(document, "startViewTransition")
  })
  return async () => {
    expect(pending.length).toBeGreaterThan(0)
    await act(async () => { pending.splice(0).forEach(finish => finish()) })
  }
}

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
    await user.click(screen.getByRole("checkbox", { name: "Enable Focus" }))
    expect(await screen.findByLabelText("Search productive applications")).toBeInTheDocument()
    expect(viewport.scrollTop).toBe(0)
    await user.click(screen.getByRole("button", { name: "Overview" }))
    await user.click(screen.getByRole("button", { name: "Settings" }))
    expect(screen.getByRole("button", { name: "Compact" })).toHaveAttribute("aria-pressed", "true")
  })

  it("drops a legacy palette on the next save without changing the sidebar or default report range", async () => {
    const user = userEvent.setup()
    localStorage.setItem(PREFERENCES_KEY, JSON.stringify({
      ...DEFAULT_PREFERENCES, colorTheme: "ocean", sidebarWidth: "wide", defaultRange: "30d",
    }))
    render(<App />)
    expect(await screen.findByRole("button", { name: "30 days" })).toHaveAttribute("aria-pressed", "true")
    expect(document.documentElement.style.getPropertyValue("--desktop-sidebar-width")).toBe("320px")
    await user.click(screen.getByRole("button", { name: "Settings" }))
    await user.click(screen.getByRole("button", { name: "Compact" }))
    const saved = JSON.parse(localStorage.getItem(PREFERENCES_KEY)!)
    expect(saved).not.toHaveProperty("colorTheme")
    expect(saved).toMatchObject({ sidebarWidth: "wide", defaultRange: "30d", tableDensity: "compact" })
  })

  it.each(["shortcut", "button"])("counts both theme toggles by %s when the first frame is still pending", async (input) => {
    const finish = deferThemeChanges()
    render(<App />)
    const button = await screen.findByLabelText("Use dark theme")
    for (let i = 0; i < 2; i++) {
      if (input === "shortcut") fireEvent.keyDown(window, { key: "t", ctrlKey: true, altKey: true })
      else fireEvent.click(button)
    }
    await finish()
    expect(screen.getByLabelText("Use dark theme")).toBeInTheDocument()
    expect(JSON.parse(localStorage.getItem(PREFERENCES_KEY)!)).toMatchObject({ theme: "light" })
  })

  it("keeps other settings changed during a pending theme transition", async () => {
    const finish = deferThemeChanges()
    render(<App />)
    fireEvent.click(await screen.findByRole("button", { name: "Settings" }))
    fireEvent.click(screen.getByRole("button", { name: "Dark" }))
    fireEvent.click(screen.getByRole("button", { name: "Large" }))
    await finish()
    expect(screen.getByLabelText("Use light theme")).toBeInTheDocument()
    expect(JSON.parse(localStorage.getItem(PREFERENCES_KEY)!)).toMatchObject({ theme: "dark", fontSize: "large" })
  })

  it("keeps keyboard focus while resizing and preserves display mode without a palette picker", async () => {
    const user = userEvent.setup()
    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Settings" }))
    const large = screen.getByRole("button", { name: "Large" })
    large.focus()
    await user.keyboard("{Enter}")
    expect(large).toHaveFocus()
    expect(large).toHaveAttribute("aria-pressed", "true")
    expect(screen.getByRole("button", { name: "General" })).toHaveAttribute("aria-current", "page")
    expect(screen.queryByText(/color theme/i)).toBeNull()
    expect(screen.queryByRole("button", { name: /orange/i })).toBeNull()
    const mode = within(screen.getByRole("group", { name: "Display mode" }))
    mode.getByRole("button", { name: "System" }).focus()
    await user.keyboard("{End}{Enter}")
    expect(mode.getByRole("button", { name: "Dark" })).toHaveFocus()
    expect(document.documentElement).toHaveClass("dark")
    await user.click(mode.getByRole("button", { name: "Light" }))
    expect(document.documentElement).not.toHaveClass("dark")
    await user.click(mode.getByRole("button", { name: "System" }))
    expect(JSON.parse(localStorage.getItem(PREFERENCES_KEY)!)).toMatchObject({ theme: "system", fontSize: "large" })
  })

  it("identifies the source of matching productive titles and keeps the search focused", async () => {
    const user = userEvent.setup()
    const original = invokeMock.getMockImplementation()!
    const title = "Design".repeat(32)
    await invokeMock.withImplementation(async (command, args) => command === "get_applications"
      ? { items: ["editor", "sketch", "zen"].map(appClass => ({ appClass, windowTitle: title })) }
      : original(command, args), async () => {
      render(<App />)
      await user.click(await screen.findByRole("button", { name: "Settings" }))
      await user.click(screen.getByRole("button", { name: "Focus" }))
      await user.click(screen.getByRole("checkbox", { name: "Enable Focus" }))
      expect(await screen.findByRole("checkbox", { name: /Application · editor$/ })).toBeVisible()
      await user.click(screen.getByRole("checkbox", { name: /Application · sketch$/ }))
      await user.click(screen.getByRole("button", { name: "Browser" }))
      expect(screen.getByRole("checkbox", { name: /Browser window · Zen$/ })).toBeChecked()
      const search = screen.getByRole("searchbox", { name: "Search productive applications" })
      await user.type(search, "other")
      expect(search).toHaveFocus()
      expect(screen.getByRole("status")).toHaveTextContent("No matches")
      await user.clear(search)
      expect(screen.getByRole("checkbox", { name: /Browser window · Zen$/ })).toBeChecked()
    })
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
      await user.click(screen.getByRole("checkbox", { name: "Enable Focus" }))
      await user.click(await screen.findByRole("button", { name: "Retry" }))
      const toggle = await screen.findByRole("checkbox", { name: "Count Text editor as productive · Application · editor" })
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

  it("keeps Focus out of the dashboard, Insights and Activity by default", async () => {
    const user = userEvent.setup()
    render(<App />)
    expect(await screen.findByText("Your screen time")).toBeVisible()
    expect(screen.queryByRole("button", { name: /Pomodoro/ })).toBeNull()
    expect(localStorage.getItem(POMODORO_KEY)).toBeNull()
    await user.click(screen.getByRole("button", { name: "Insights" }))
    expect(await screen.findByText("Average session")).toBeVisible()
    expect(screen.getByRole("gridcell", { name: "Today, 10 AM: 50m tracked" })).toHaveAttribute("title", "Today, 10 AM: 50m tracked")
    expect(screen.queryByText(/focus/i)).toBeNull()
    expect(invokeMock).toHaveBeenCalledWith("get_insights", expect.objectContaining({ focusThresholdMinutes: null }))
    await user.click(screen.getByRole("button", { name: "Activity" }))
    expect(await screen.findByText("42 minutes tracked")).toBeVisible()
    expect(screen.queryByText(/focus/i)).toBeNull()
    await user.click(screen.getByRole("button", { name: "Settings" }))
    await user.click(screen.getByRole("button", { name: "Focus" }))
    expect(screen.getByRole("checkbox", { name: "Enable Focus" })).not.toBeChecked()
    expect(screen.queryByText("Focus threshold")).toBeNull()
    expect(screen.queryByText("Productive applications")).toBeNull()
    expect(invokeMock.mock.calls.some(([command]) => command === "get_applications")).toBe(false)
  })

  it("keeps Overview activity-led and shows focus quality in Insights after opt-in", async () => {
    const user = userEvent.setup()
    localStorage.setItem(PREFERENCES_KEY, JSON.stringify({ ...DEFAULT_PREFERENCES, focusEnabled: true }))
    render(<App />)

    expect(await screen.findByRole("button", { name: "Open Dataflow internet usage" })).toBeInTheDocument()
    expect(screen.queryByRole("heading", { name: "Focus quality" })).not.toBeInTheDocument()
    await user.click(screen.getByRole("button", { name: "Insights" }))
    expect(await screen.findByRole("heading", { name: "Focus quality" })).toBeInTheDocument()
    expect(screen.getByRole("heading", { name: "Focus quality" }).closest("section")).toHaveTextContent("50%")
    expect(screen.getByRole("gridcell", { name: /50m tracked, 42m focused/ })).toBeVisible()
    expect(screen.getByRole("heading", { name: "Focus trend" })).toBeVisible()
    expect(screen.queryByRole("heading", { name: "Application usage" })).not.toBeInTheDocument()
  })

  it("restores opt-in across restarts and cancels a running timer without a reminder or lost history", async () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(2026, 5, 14, 10))
    onTestFinished(() => { vi.useRealTimers() })
    const chime = vi.fn()
    vi.stubGlobal("AudioContext", chime)
    onTestFinished(() => { vi.unstubAllGlobals() })
    // A pre-opt-in installation may have saved a timer and completed sessions.
    localStorage.setItem(POMODORO_KEY, JSON.stringify({
      ...freshPomodoro(), deadline: Date.now() - 1000, completed: 7, completedToday: 2, sound: true,
    }))
    const openFocusSettings = () => {
      fireEvent.click(screen.getByRole("button", { name: "Settings" }))
      fireEvent.click(screen.getByRole("button", { name: "Focus" }))
      return screen.getByRole("checkbox", { name: "Enable Focus" })
    }

    let app = render(<App />)
    fireEvent.click(openFocusSettings())
    fireEvent.click(screen.getByRole("button", { name: "45m" }))
    fireEvent.click(screen.getByRole("button", { name: /Pomodoro timer: Focus, 25:00/ }))
    expect(screen.getByText("2 sessions completed today")).toBeVisible()
    fireEvent.click(screen.getByRole("button", { name: "Start focus" }))
    app.unmount()

    await act(async () => vi.advanceTimersByTimeAsync(60_000))
    app = render(<App />)
    expect(screen.getByRole("button", { name: /Focus, 24:00, running/ })).toBeVisible()
    const enabled = openFocusSettings()
    expect(enabled).toBeChecked()
    fireEvent.click(enabled)
    expect(screen.queryByRole("button", { name: /Pomodoro/ })).toBeNull()
    expect(screen.queryByText("Productive applications")).toBeNull()
    await act(async () => vi.advanceTimersByTimeAsync(25 * 60_000))
    fireEvent.focus(window)
    expect(screen.queryByText(/Focus complete/)).toBeNull()
    expect(chime).not.toHaveBeenCalled()
    app.unmount()

    render(<App />)
    expect(screen.queryByRole("button", { name: /Pomodoro/ })).toBeNull()
    const disabled = openFocusSettings()
    expect(disabled).not.toBeChecked()
    await act(async () => { fireEvent.click(disabled) })
    expect(screen.getByRole("button", { name: "45m" })).toHaveAttribute("aria-pressed", "true")
    fireEvent.click(screen.getByRole("button", { name: /Pomodoro timer: Focus, 25:00/ }))
    expect(screen.getByRole("button", { name: "Start focus" })).toBeVisible()
    expect(screen.getByText("2 sessions completed today")).toBeVisible()
    expect(screen.getByRole("checkbox", { name: "Gentle chime" })).toBeChecked()
    expect(JSON.parse(localStorage.getItem(POMODORO_KEY)!)).toMatchObject({ completed: 7, deadline: null })
  })

  it("opens Devices from General and moves keyboard focus to the active section", async () => {
    const user = userEvent.setup()
    vi.stubGlobal("isTauri", true)
    onTestFinished(() => { vi.unstubAllGlobals() })
    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Settings" }))
    const shortcut = screen.getByRole("button", { name: "Connect phone" })
    shortcut.focus()
    await user.keyboard("{Enter}")
    const devices = screen.getByRole("button", { name: "Devices" })
    expect(devices).toHaveAttribute("aria-current", "page")
    expect(devices).toHaveFocus()
    expect(shortcut).not.toBeInTheDocument()
    expect(invokeMock.mock.calls.some(([name]) => name === "open_connect")).toBe(false)
  })

  it("opens phone pairing in the main dashboard and leaves sharing off until consent", async () => {
    const user = userEvent.setup()
    vi.stubGlobal("isTauri", true)
    onTestFinished(() => { vi.unstubAllGlobals() })
    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Settings" }))
    await user.click(screen.getByRole("button", { name: "Devices" }))
    expect(await screen.findByRole("button", { name: "Pair a phone" })).toBeVisible()
    expect(screen.getByRole("radio", { name: /^Off/ })).toBeChecked()
    expect(screen.getByRole("checkbox", { name: "Start sharing at login" })).toBeDisabled()
    expect(invokeMock.mock.calls.some(([name]) => name === "open_connect")).toBe(false)
    expect(invokeMock.mock.calls.filter(([cmd]) => cmd === "connect_manage")
      .map(([, options]) => options.payload.op)).toEqual(["status"])
  })

  it("does not attempt native pairing from a browser", async () => {
    const user = userEvent.setup()
    render(<App />)
    await user.click(await screen.findByRole("button", { name: "Settings" }))
    expect(screen.queryByRole("button", { name: "Devices" })).toBeNull()
    expect(screen.queryByRole("button", { name: "Connect phone" })).toBeNull()
    expect(invokeMock.mock.calls.some(([command]) => command === "connect_read")).toBe(false)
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

    localStorage.setItem(PREFERENCES_KEY, JSON.stringify({ ...DEFAULT_PREFERENCES, focusEnabled: true }))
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
      await user.click(await screen.findByRole("button", { name: "Show 14 Jun top applications" }))
      expect(screen.getByText("Before refresh")).toBeInTheDocument()

      windowTitle = "After refresh"
      await user.click(screen.getByRole("button", { name: "Refresh" }))
      expect(await screen.findByText("After refresh")).toBeInTheDocument()
      expect(screen.queryByText("Before refresh")).not.toBeInTheDocument()

      await user.click(screen.getByRole("button", { name: "Today" }))
      await screen.findByText("Across the selected range")
      await user.click(screen.getByRole("button", { name: "7 days" }))
      await screen.findByRole("button", { name: "Show 14 Jun top applications" })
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
    await user.click(screen.getByRole("checkbox", { name: "Enable Focus" }))
    expect(screen.getByRole("group", { name: "Focus threshold" })).toBeVisible()
    await user.click(screen.getByRole("button", { name: "45m" }))
    await user.click(screen.getByRole("button", { name: /Pomodoro timer/ }))
    expect(screen.getByRole("combobox", { name: "Focus timer duration" })).toHaveValue("25")
    await user.keyboard("{Escape}")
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
    await user.click(screen.getByRole("checkbox", { name: "Enable Focus" }))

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

    const match = screen.getAllByRole("textbox", { name: "Match text" })[0]
    expect(match).toHaveFocus()
    expect(screen.queryByText(/is required/)).toBeNull()
    await user.click(screen.getByRole("button", { name: "Save mappings" }))
    expect(match).toHaveFocus()
    expect(match).toHaveAccessibleDescription("Match text is required.")
    expect(screen.getByText("Display label is required.")).toBeInTheDocument()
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

describe("Editor navigation", () => {
  const button = (name: string) => screen.getByRole("button", { name })
  beforeEach(() => {
    localStorage.setItem(PREFERENCES_KEY, JSON.stringify({ ...DEFAULT_PREFERENCES, mappingRules: [] }))
    // jsdom doesn't implement native dialog methods.
    const proto = HTMLDialogElement.prototype
    for (const method of ["showModal", "close"] as const) {
      if (typeof proto[method] === "function") continue
      Object.defineProperty(proto, method, { configurable: true, value(this: HTMLDialogElement) {
        this.open = method === "showModal"
      } })
      onTestFinished(() => { Reflect.deleteProperty(proto, method) })
    }
    render(<App />)
  })

  it("keeps a mapping on cancel, validates before leaving and saves to the requested page", async () => {
    const user = userEvent.setup()
    await user.click(button("Mappings"))
    await user.click(button("Add mapping"))
    const match = screen.getByRole("textbox", { name: "Match text" })
    await user.type(match, "notes")
    await user.click(button("Overview"))
    const dialog = screen.getByRole("dialog", { name: "Save changes to Mappings?" })
    expect(button("Keep editing")).toHaveFocus()
    fireEvent(dialog, new Event("cancel", { cancelable: true }))
    expect(match).toHaveFocus()
    expect(match).toHaveValue("notes")
    await user.click(button("Overview"))
    await user.click(button("Save and leave"))
    const label = screen.getByRole("textbox", { name: "Display label" })
    expect(label).toHaveFocus()
    expect(label).toHaveAccessibleDescription(/required/)
    await user.type(label, "Work")
    await user.click(button("Settings"))
    await user.click(button("Save and leave"))
    expect(button("Settings")).toHaveAttribute("aria-current", "page")
    await user.click(button("Mappings"))
    expect(screen.getByRole("textbox", { name: "Display label" })).toHaveValue("Work")
  })

  it("doesn’t prompt for untouched or reverted values, the current page, or after saving", async () => {
    const user = userEvent.setup()
    await user.click(button("Keybindings"))
    await user.click(button("Mappings"))
    await user.click(button("Add mapping"))
    await user.click(button("Mappings"))
    expect(screen.queryByRole("dialog")).toBeNull()
    await user.click(button("Delete mapping"))
    await user.click(button("Keybindings"))
    await user.click(button("Clear Open Overview"))
    await user.click(button("Restore defaults"))
    await user.click(button("Overview"))
    expect(button("Overview")).toHaveAttribute("aria-current", "page")
    await user.click(button("Keybindings"))
    await user.click(button("Clear Open Applications"))
    await user.click(button("Save keybindings"))
    await user.click(button("Overview"))
    expect(button("Overview")).toHaveAttribute("aria-current", "page")
    expect(screen.queryByRole("dialog")).toBeNull()
  })

  it("returns to a duplicate, preserves the draft after a failed write and retries the custom binding", async () => {
    const user = userEvent.setup()
    await user.click(button("Keybindings"))
    await user.click(button("Open Overview, Ctrl+Alt+1"))
    await user.keyboard("{Control>}{Alt>}2{/Alt}{/Control}")
    await user.click(button("Overview"))
    await user.click(button("Save and leave"))
    const conflict = button("Open Overview, Ctrl+Alt+2")
    expect(conflict).toHaveFocus()
    expect(conflict).toHaveAccessibleDescription(/Open Applications/)
    await user.click(conflict)
    const chord = { key: "$", code: "Digit4", ctrlKey: true, altKey: true, shiftKey: true }
    fireEvent.keyDown(conflict, chord)
    await user.click(button("Mappings"))
    const write = vi.spyOn(Storage.prototype, "setItem").mockImplementationOnce(() => {
      throw new DOMException("Storage full", "QuotaExceededError")
    })
    onTestFinished(() => write.mockRestore())
    await user.click(button("Save and leave"))
    expect(screen.getByText(/Couldn’t save to local storage/)).toHaveFocus()
    expect(button("Open Overview, Ctrl+Alt+Shift+4")).toBeVisible()
    await user.click(button("Mappings"))
    await user.click(button("Save and leave"))
    expect(button("Mappings")).toHaveAttribute("aria-current", "page")
    fireEvent.keyDown(window, chord)
    expect(button("Overview")).toHaveAttribute("aria-current", "page")
  })

  it("protects a cleared binding from shortcuts, then discards only on request", async () => {
    const user = userEvent.setup()
    await user.click(button("Keybindings"))
    const clear = button("Clear Open Applications")
    await user.click(clear)
    await user.keyboard("{Control>}{Alt>}1{/Alt}{/Control}")
    expect(screen.getByRole("dialog", { name: "Save changes to Keybindings?" })).toBeVisible()
    await user.keyboard("{Control>}{Alt>}5{/Alt}{/Control}")
    await user.click(button("Keep editing"))
    expect(clear).toHaveFocus()
    expect(button("Open Applications, Unassigned")).toBeVisible()
    await user.keyboard("{Control>}{Alt>}1{/Alt}{/Control}")
    await user.click(button("Discard"))
    expect(button("Overview")).toHaveAttribute("aria-current", "page")
    await user.click(button("Keybindings"))
    expect(button("Open Applications, Ctrl+Alt+2")).toBeVisible()
  })
})

describe("Date shortcuts", () => {
  it.each([
    ["US", ["!", "@", "#"]],
    ["French", ["1", "2", "3"]],
  ] as const)("uses the same ranges and report requests as clicks on %s keyboards", async (_, keys) => {
    localStorage.clear()
    render(<App />)
    const user = userEvent.setup()
    const ranges = ["Today", "7 days", "30 days"]
    const controls = within(screen.getByRole("group", { name: "Dashboard date range" }))
    const clickRange = (index: number) => user.click(controls.getByRole("button", { name: ranges[index] }))
    const latestReport = () => invokeMock.mock.calls.filter(([command]) => command === "get_overview").slice(-1)[0]
    for (const [index, key] of keys.entries()) {
      await clickRange((index + 1) % 3)
      await clickRange(index)
      const clickedReport = latestReport()
      expect(clickedReport?.[1].range).toBe(["today", "7d", "30d"][index])
      await clickRange((index + 1) % 3)
      await act(async () => {
        fireEvent.keyDown(window, { key, code: `Digit${index + 1}`, ctrlKey: true, altKey: true, shiftKey: true })
      })
      expect(controls.getByRole("button", { pressed: true })).toHaveTextContent(ranges[index])
      expect(latestReport()).toEqual(clickedReport)
    }
  })
})
