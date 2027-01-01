import { act, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { getActivity, getApplications } from "../lib/desktop-api"
import type { ActivityData, ApplicationsData } from "../lib/types"
import { ActivityPage, ApplicationsPage } from "./analytics-pages-tables"

vi.mock("../lib/desktop-api", () => ({
  getActivity: vi.fn(),
  getApplications: vi.fn(),
}))

const props = { range: "7d" as const, refreshVersion: 0, mappingRules: [] }
const range = {
  key: "7d",
  label: "Last 7 days",
  start: "2026-06-01T00:00:00+05:30",
  end: "2026-06-07T12:00:00+05:30",
} as const
const item = {
  appClass: "editor", windowTitle: "Résumé", minutes: 45, share: 37.5,
  sessionCount: 5, lastSeen: range.end,
}
const applications: ApplicationsData = {
  range, items: [item, { ...item, appClass: "mail", windowTitle: "Inbox", sessionCount: 2 }],
}
const activity: ActivityData = {
  range, appClasses: ["editor", "mail"],
  sessions: [{ ...item, durationMinutes: 45, startAt: range.start, endAt: range.end, sampleCount: 1 }],
  pagination: { page: 1, pageSize: 15, totalItems: 16, totalPages: 2 },
  lastHourCoverage: {
    trackedMinutes: 45, untrackedMinutes: 15, coveragePercent: 75,
    windowStart: range.start, windowEnd: range.end,
  },
}

beforeEach(() => {
  vi.mocked(getApplications).mockReset().mockResolvedValue(applications)
  vi.mocked(getActivity).mockReset().mockResolvedValue(activity)
})

describe("Applications", () => {
  it("searches the whole ranking locally without changing shares, and Escape clears it", async () => {
    const user = userEvent.setup()
    render(<ApplicationsPage {...props} />)
    const input = await screen.findByLabelText("Search applications")
    expect(input).toHaveAccessibleDescription("Search by application class or title")
    await user.type(input, " RÉSU ")
    expect(screen.queryByText("Inbox")).toBeNull()
    expect(screen.getByText("Résumé")).toBeVisible()
    expect(screen.getByText(/37.5%/)).toBeVisible()
    expect(screen.getByText("5+")).toBeVisible()
    await user.keyboard("{Escape}MAIL")
    expect(screen.queryByText("Résumé")).toBeNull()
    expect(screen.getByText("Inbox")).toBeVisible()
    await user.keyboard("zzz")
    expect(screen.getByText("No matching applications")).toBeVisible()
    await user.click(screen.getByRole("button", { name: "Clear search" }))
    expect(input).toHaveFocus()
    expect(screen.getByText("Résumé")).toBeVisible()
    expect(getApplications).toHaveBeenCalledTimes(1)
  })

  it("keeps every result reachable and searches beyond the first batch", async () => {
    const user = userEvent.setup()
    vi.mocked(getApplications).mockResolvedValue({
      range, items: Array.from({ length: 101 }, (_, i) => ({ ...item, windowTitle: `App ${i}` })),
    })
    render(<ApplicationsPage {...props} />)
    const input = await screen.findByLabelText("Search applications")
    expect(screen.queryByText("App 100")).toBeNull()
    await user.type(input, "App 100")
    expect(screen.getByText("App 100")).toBeVisible()
    await user.keyboard("{Escape}")
    await user.click(screen.getByRole("button", { name: "Show all" }))
    expect(screen.getByText("App 100")).toBeVisible()
  })

  it("distinguishes a range without records from an unsuccessful search", async () => {
    vi.mocked(getApplications).mockResolvedValue({ range, items: [] })
    render(<ApplicationsPage {...props} />)
    expect(await screen.findByText("No applications recorded")).toBeVisible()
    expect(screen.queryByRole("table")).toBeNull()
  })
})

describe("Activity", () => {
  it("keeps filters and coverage available during a pending search, then clears both filters", async () => {
    const user = userEvent.setup()
    let complete!: (data: ActivityData) => void
    const pending = new Promise<ActivityData>(resolve => { complete = resolve })
    vi.mocked(getActivity).mockResolvedValueOnce(activity).mockReturnValueOnce(pending)
    render(<ActivityPage {...props} compact={false} />)
    const input = await screen.findByLabelText("Search activity")
    expect(input).toHaveAccessibleDescription("Search by application class or title")
    await user.type(input, "code")
    await waitFor(() => expect(getActivity).toHaveBeenLastCalledWith(expect.objectContaining({ search: "code" })))
    expect(getActivity).toHaveBeenCalledTimes(2)
    expect(input).toHaveFocus()
    expect(screen.getByText("Last 60 minutes")).toBeVisible()
    expect(screen.queryByText("Résumé")).toBeNull()
    await user.selectOptions(screen.getByLabelText("Filter by application"), "mail")
    const empty = { ...activity, sessions: [], pagination: { ...activity.pagination, totalItems: 0, totalPages: 1 } }
    vi.mocked(getActivity).mockResolvedValueOnce(empty)
    await act(async () => complete(activity))
    expect(await screen.findByText("No matching sessions")).toBeVisible()
    await user.click(screen.getByRole("button", { name: "Clear filters" }))
    expect(input).toHaveFocus()
    expect(input).toHaveValue("")
    expect(screen.getByLabelText("Filter by application")).toHaveValue("")
    expect(await screen.findByText("Résumé")).toBeVisible()
  })

  it("keeps a failed filter editable without presenting stale sessions as matches", async () => {
    const user = userEvent.setup()
    vi.mocked(getActivity).mockResolvedValueOnce(activity).mockRejectedValueOnce(new Error("Busy"))
    render(<ActivityPage {...props} compact={false} />)
    const input = await screen.findByLabelText("Search activity")
    await user.type(input, "mail")
    expect(await screen.findByText(/Could not refresh: Busy/)).toBeVisible()
    expect(input).toHaveFocus()
    expect(screen.queryByText("Résumé")).toBeNull()
    await user.keyboard("{Escape}")
    expect(await screen.findByText("Résumé")).toBeVisible()
    expect(screen.queryByText(/Could not refresh/)).toBeNull()
  })

  it("recovers when a refresh shrinks the result set below the requested page", async () => {
    const user = userEvent.setup()
    vi.mocked(getActivity).mockResolvedValueOnce(activity).mockResolvedValueOnce({
      ...activity, sessions: [], pagination: { ...activity.pagination, page: 2, totalPages: 1, totalItems: 1 },
    })
    render(<ActivityPage {...props} compact />)
    await user.click(await screen.findByRole("button", { name: "Next" }))
    await waitFor(() => expect(getActivity).toHaveBeenCalledTimes(3))
    expect(getActivity).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1 }))
    expect(screen.getByText("Résumé")).toBeVisible()
  })
})

it("shows the IST date once within a day and both dates across midnight", async () => {
  const startAt = "2026-06-01T18:20:00Z"
  const endAt = "2026-06-01T18:35:00Z"
  vi.mocked(getActivity).mockResolvedValue({
    ...activity,
    sessions: [
      { ...activity.sessions[0], startAt, endAt: "2026-06-01T18:25:00Z" },
      { ...activity.sessions[0], startAt, endAt },
    ],
    lastHourCoverage: {
      ...activity.lastHourCoverage, windowStart: startAt, windowEnd: "2026-06-01T19:20:00Z",
    },
  })
  render(<ActivityPage {...props} compact />)
  const [, sameDay, overnight] = await screen.findAllByRole("row")
  expect(sameDay).toHaveTextContent(/1 Jun 2026.*11:50 pm.*11:55 pm/i)
  expect(sameDay.textContent?.match(/1 Jun 2026/g)).toHaveLength(1)
  expect(overnight).toHaveTextContent(/1 Jun 2026.*11:50 pm.*2 Jun 2026.*12:05 am/i)
  expect(screen.getByText("Last 60 minutes").closest("section")).toHaveTextContent(/1 Jun 2026.*2 Jun 2026.*12:50 am/i)
})

it("explains missing coverage and reaches the last page of a filtered search", async () => {
  const user = userEvent.setup()
  vi.mocked(getActivity).mockImplementation(async ({ page }) => ({
    ...activity,
    sessions: [{ ...activity.sessions[0], windowTitle: page === 2 ? "Final result" : "First result" }],
    pagination: { ...activity.pagination, page },
    lastHourCoverage: { ...activity.lastHourCoverage, trackedMinutes: 0, untrackedMinutes: 60, coveragePercent: 0 },
  }))
  render(<ActivityPage {...props} compact={false} />)
  const search = await screen.findByLabelText("Search activity")
  const details = screen.getByText(/60 min untracked/).closest("summary")!
  await user.click(details)
  expect(screen.getByText(/unknown/i, { selector: "details p" })).toBeVisible()
  await user.type(search, "result")
  await screen.findByText("First result")
  expect(search).toHaveFocus()
  await user.click(screen.getByRole("button", { name: "Next" }))
  expect(await screen.findByText("Final result")).toBeVisible()
  expect(screen.getByRole("region", { name: /Activity results, page 2/ })).toHaveFocus()
  expect(screen.getByRole("button", { name: "Next" })).toBeDisabled()
  expect(getActivity).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2, search: "result" }))
})
