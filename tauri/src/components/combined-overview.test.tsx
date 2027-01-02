import { act, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, expect, it, vi } from "vitest"
import type { RangeKey } from "../lib/types"
import { CombinedOverview } from "./combined-overview"

const invoke = vi.hoisted(() => vi.fn())
vi.mock("@tauri-apps/api/core", () => ({ invoke }))

const phone = { id: "phone-a", name: "Test phone", online: true, paused: false, lastConnected: Date.now() }
const calendar = new Intl.DateTimeFormat("sv-SE", { year: "numeric", month: "2-digit", day: "2-digit" })
const zone = calendar.resolvedOptions().timeZone
const minute = 60_000

type Payload =
  | { op: "status"; revision: number }
  | { op: "query" | "localReport"; id: string; request: string }
type Request = { kind: "summary" | "day" | "intervals"; from: string; through: string; zone: string }

function mockConnect(devices = [phone], mode = "local") {
  let status = { mode, devices, revision: 1 }
  const watchers = new Map<string, (next: typeof status) => void>()
  const held = new Map<string, () => void>()
  const reports: (Request & { op: string; id: string })[] = []
  const data = { phoneMinutes: 45, missingDay: false, holdIntervals: false, fail: false }
  const today = new Date()
  const dates = Array.from({ length: 30 }, (_, i) => {
    const ago = 29 - i
    const noon = new Date(today.getFullYear(), today.getMonth(), today.getDate() - ago, 12)
    return { ago, noon: +noon, date: calendar.format(noon) }
  })

  invoke.mockReset().mockImplementation(async (command: string, args: { payload: Payload; requestId: string }) => {
    const { payload, requestId } = args
    if (command === "connect_cancel") {
      watchers.delete(requestId)
      // Deliberately let held replies arrive after cancellation.
      return
    }
    if (command !== "connect_read") throw new Error(`Unexpected command ${command}`)
    if (payload.op === "status") {
      if (payload.revision !== status.revision) return status
      return new Promise<typeof status>(resolve => watchers.set(requestId, resolve))
    }

    const { id, op } = payload
    const request: Request = JSON.parse(payload.request)
    reports.push({ ...request, op, id })
    if (data.fail) throw new Error("Synthetic network failure")
    const mobile = op === "query"
    const intervals: number[][] = []
    // Index by days ago. Yesterday's sessions overlap for 15 minutes.
    const minutes = mobile ? [0, data.phoneMinutes] : [0, 60, 10]
    const days = dates.filter(({ date }) => date >= request.from && date <= request.through)
      .map(({ date, ago, noon }) => {
        const ms = (minutes[ago] ?? 0) * minute
        const start = noon + (mobile ? 0 : 30 * minute)
        if (ms) intervals.push([start, start + ms])
        const detail = !(mobile && data.missingDay && ago === 2)
        const apps = ms ? { [mobile ? "Pocket Reader" : "Editor"]: ms } : {}
        return { date, ms, apps, detail, network: false }
      })
    const page = { v: 1, zone, now: Date.now(), more: false }
    if (request.kind !== "intervals") return { ...page, days }
    if (data.holdIntervals) await new Promise<void>(resolve => held.set(requestId, resolve))
    return { ...page, detail: true, intervals, next: intervals.length }
  })

  return {
    data, reports, held, dates,
    setOnline(online: boolean) {
      status = { ...status, devices: [{ ...phone, online }], revision: status.revision + 1 }
      watchers.forEach(resolve => resolve(status))
      watchers.clear()
    },
    removePhone() {
      status = { ...status, devices: [], revision: status.revision + 1 }
      watchers.forEach(resolve => resolve(status))
      watchers.clear()
    },
  }
}

afterEach(() => { vi.restoreAllMocks() })

function overview(range: RangeKey = "7d", refreshVersion = 0) {
  return <CombinedOverview range={range} refreshVersion={refreshVersion}>
    <p>Desktop overview</p>
  </CombinedOverview>
}

async function selectCombined() {
  fireEvent.click(await screen.findByRole("button", { name: "Combined" }))
}

function hideWindow() {
  vi.spyOn(document, "hidden", "get").mockReturnValue(true)
  vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden")
  fireEvent(document, new Event("visibilitychange"))
}

it.each([
  { reason: "unpaired", devices: [], mode: "local" },
  { reason: "offline", devices: [{ ...phone, online: false }], mode: "local" },
  { reason: "paused", devices: [{ ...phone, paused: true }], mode: "local" },
  { reason: "disabled", devices: [phone], mode: "off" },
])("keeps the desktop alone when the phone is $reason", async ({ devices, mode }) => {
  const { reports } = mockConnect(devices, mode)
  await act(async () => { render(overview()) })
  expect(invoke).toHaveBeenCalledWith("connect_read", {
    payload: { op: "status", revision: 0 }, requestId: expect.any(String),
  })
  expect(screen.getByText("Desktop overview")).toBeVisible()
  expect(screen.queryByRole("button", { name: /^(Combined|This desktop)$/ })).toBeNull()
  expect(reports).toHaveLength(0)
})

it("shows a pending state when opening a report from Devices until the connection is known", async () => {
  mockConnect()
  render(<CombinedOverview range="7d" refreshVersion={0} initialPhone={phone.id}>
    <p>Desktop overview</p>
  </CombinedOverview>)
  expect(screen.getByRole("status")).toHaveTextContent("Checking phone connection")
  expect(screen.queryByText("Desktop overview")).toBeNull()
  expect(await screen.findByText("Live from Test phone")).toBeVisible()
  expect(screen.queryByText(/Phone unavailable/)).toBeNull()
})

it("waits for opt-in, counts shared minutes once and returns to the desktop", async () => {
  const { reports } = mockConnect()
  const view = render(overview())
  await screen.findByRole("button", { name: "Combined" })
  expect(screen.getByText("Desktop overview")).toBeVisible()
  view.rerender(overview("7d", 1))
  expect(reports).toHaveLength(0)

  await selectCombined()
  expect(await screen.findByRole("img", { name: "Phone only 30 min, Both 15 min, Desktop only 55 min" })).toBeVisible()
  expect(screen.getByText("Combined screen time").parentElement).toHaveTextContent("1 h 40 min")
  expect(screen.getByText("Phone total").parentElement).toHaveTextContent("45 min")
  expect(screen.getByText("Desktop total").parentElement).toHaveTextContent("1 h 10 min")
  expect(screen.getByText("Overlap").parentElement).toHaveTextContent("15 min")
  expect(screen.getByText("Pocket Reader")).toBeVisible()
  expect(screen.getByText("Editor")).toBeVisible()

  fireEvent.click(screen.getByRole("button", { name: "This desktop" }))
  expect(screen.getByText("Desktop overview")).toBeVisible()
  expect(screen.queryByText("Pocket Reader")).toBeNull()
})

it("keeps two identically named phones separate when selecting Combined", async () => {
  const { reports } = mockConnect([phone, { ...phone, id: "phone-b" }])
  render(overview())
  const first = await screen.findByRole("button", { name: "1 · Test phone" })
  expect(screen.queryByRole("button", { name: "Combined" })).toBeNull()
  fireEvent.click(screen.getByRole("button", { name: "2 · Test phone" }))
  await screen.findByText("Pocket Reader")
  fireEvent.click(screen.getByRole("button", { name: "Desktop + 2 · Test phone" }))
  await screen.findByText("Overlap")
  expect(reports.length).toBeGreaterThan(0)
  expect(reports.every(r => r.id === "phone-b")).toBe(true)
  fireEvent.click(first)
  await screen.findByText("Pocket Reader")
  expect(reports[reports.length - 1]?.id).toBe(phone.id)
  expect(screen.queryByText("Overlap")).toBeNull()
})

it("shows verified overlap on common dates and keeps full device totals", async () => {
  const { data } = mockConnect()
  data.missingDay = true
  render(overview())
  await selectCombined()
  await screen.findByText("Combined screen time")
  expect(screen.getByText("Combined screen time").parentElement).toHaveTextContent("1 h 30 min")
  expect(screen.getByText("Overlap").parentElement).toHaveTextContent("15 min")
  expect(screen.getAllByText("6 shared days")).toHaveLength(2)
  expect(screen.getByText("Phone total").parentElement).toHaveTextContent("6 of 7 days")
  expect(screen.getByText("Desktop total").parentElement).toHaveTextContent("1 h 10 min")
  expect(screen.getByRole("img", { name: /Phone only/ })).toBeInTheDocument()
})

it("requests the selected calendar range for both devices and shows updated activity on refresh", async () => {
  const { data, dates, reports } = mockConnect()
  const view = render(overview())
  await selectCombined()
  for (const count of [7, 30]) {
    if (count === 30) view.rerender(overview("30d"))
    await waitFor(() => {
      const days = screen.getByRole("group", { name: "Select a day" })
      expect(within(days).getAllByRole("button")).toHaveLength(count)
    })
    for (const op of ["query", "localReport"]) {
      expect(reports).toContainEqual(expect.objectContaining({
        op, id: phone.id, kind: "summary", from: dates[30 - count].date, through: dates[29].date, zone,
      }))
    }
  }
  data.phoneMinutes = 55
  view.rerender(overview("30d", 1))
  expect(await screen.findByRole("img", { name: "Phone only 30 min, Both 25 min, Desktop only 45 min" })).toBeVisible()
})

it.each(["phone removal", "window hide"])("clears visible phone data immediately on %s", async reason => {
  const bridge = mockConnect()
  render(overview())
  await selectCombined()
  expect(await screen.findByText("Pocket Reader")).toBeVisible()
  if (reason === "phone removal") {
    await act(async () => { bridge.removePhone() })
    expect(screen.queryByRole("button", { name: "Combined" })).toBeNull()
    expect(screen.getByText("Desktop overview")).toBeVisible()
  } else hideWindow()
  expect(screen.queryByText("Pocket Reader")).toBeNull()
  expect(screen.queryByText("Phone total")).toBeNull()
})

it("clears old names and reserves the new report grid across failures and retries", async () => {
  const { data, held } = mockConnect()
  const view = render(overview())
  await selectCombined()
  expect(await screen.findByText("Pocket Reader")).toBeVisible()
  data.fail = true
  view.rerender(overview("30d"))
  expect(await screen.findByRole("button", { name: "Try again" })).toBeVisible()
  expect(screen.queryByText("Pocket Reader")).toBeNull()
  data.fail = false
  data.holdIntervals = true
  fireEvent.click(screen.getByRole("button", { name: "Try again" }))
  await waitFor(() => expect(held.size).toBe(2))
  const region = screen.getByRole("region", { name: "Combined report" })
  expect(within(region).getByRole("status")).toHaveTextContent("Reading both devices")
  expect(region.querySelector(".ht-pair")).toHaveAttribute("aria-busy", "true")
  expect(region.querySelectorAll(".placeholder-stat")).toHaveLength(4)
  expect(region.querySelector(".placeholder-plot")).not.toBeNull()
  expect(region.querySelectorAll(".placeholder-list")).toHaveLength(2)
  expect(region).not.toHaveTextContent(/Pocket Reader|Editor|0 min/)
  await act(async () => { held.forEach(resolve => resolve()) })
  expect(await screen.findByText("Pocket Reader")).toBeVisible()
  expect(region.querySelector(".placeholder")).toBeNull()
  expect(region.querySelector(".ht-pair")).toHaveAttribute("aria-busy", "false")
})

it.each(["remove", "hide", "switch", "unmount", "range change"])("cancels pending reads and ignores late replies on %s", async action => {
  const { data, held, removePhone } = mockConnect()
  data.holdIntervals = true
  const view = render(overview())
  await selectCombined()
  await waitFor(() => expect(held.size).toBe(2))
  expect(document.querySelector(".ht-pair .placeholder")).toHaveAttribute("aria-hidden", "true")
  if (action === "remove") await act(async () => { removePhone() })
  if (action === "hide") hideWindow()
  if (action === "switch") fireEvent.click(screen.getByRole("button", { name: "This desktop" }))
  if (action === "unmount") view.unmount()
  if (action === "range change") {
    data.holdIntervals = false
    view.rerender(overview("today"))
    await screen.findByRole("group", { name: "Select an hour" })
  }

  for (const requestId of held.keys()) {
    expect(invoke).toHaveBeenCalledWith("connect_cancel", { requestId })
  }
  await act(async () => { held.forEach(resolve => resolve()) })
  expect(screen.queryByText("Pocket Reader")).toBeNull()
  if (action === "range change") expect(screen.getByRole("group", { name: "Select an hour" })).toBeVisible()
  else expect(screen.queryByText("Phone total")).toBeNull()
})

it("preserves Combined across report pages, disconnect and reconnect, then drops it on removal", async () => {
  const bridge = mockConnect()
  const section = (page: string) => <CombinedOverview page={page} range="7d" refreshVersion={0}>
    <p>Desktop overview</p>
  </CombinedOverview>
  const view = render(section("overview"))
  await selectCombined()
  await screen.findByText("Pocket Reader")
  const initial = bridge.reports.length
  await act(async () => bridge.setOnline(false))
  expect(screen.getByText("Offline")).toBeVisible()
  for (const [page,heading] of [["insights","Most active days"],["applications","Screen time by app"],
    ["dataflow","Traffic by app"],["activity","Sessions"],["overview","Combined screen time"]]) {
    view.rerender(section(page))
    expect(screen.getByText(heading)).toBeVisible()
    expect(screen.getByRole("button",{name:"Combined"})).toHaveAttribute("aria-pressed","true")
  }
  expect(bridge.reports).toHaveLength(initial)
  bridge.data.phoneMinutes = 55
  await act(async () => bridge.setOnline(true))
  await screen.findByRole("img", {name:/Both 25 min/})
  expect(screen.queryByText("Offline")).toBeNull()
  await act(async () => bridge.removePhone())
  expect(screen.queryByText("Pocket Reader")).toBeNull()
})
