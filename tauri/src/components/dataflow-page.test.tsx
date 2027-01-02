import { invoke } from "@tauri-apps/api/core"
import { cloneElement, type ReactElement } from "react"
import { act, fireEvent, render, screen, within } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, beforeEach, expect, it, vi } from "vitest"
import { getNetwork } from "../lib/desktop-api"
import type { NetworkApplication, NetworkData } from "../lib/network"
import { DataflowPage } from "./dataflow-page"

const platform = vi.hoisted(() => ({ isMac: false, isWindows: true }))
vi.mock("./login-recording", () => platform)
vi.mock("@tauri-apps/api/core", () => ({ invoke: vi.fn() }))
vi.mock("../lib/desktop-api", () => ({ getNetwork: vi.fn() }))
// Give the chart a fixed viewport in jsdom so it can draw the transfer paths.
vi.mock("recharts", async importOriginal => ({
  ...await importOriginal<typeof import("recharts")>(),
  ResponsiveContainer: ({ children }: { children: ReactElement<{ width: number; height: number }> }) =>
    cloneElement(children, { width: 480, height: 240 }),
}))

const browser: NetworkApplication = { appId: "windows:browser.exe", appName: "Browser", scope: "app", rxBytes: 800, txBytes: 20 }
const adapter: NetworkApplication = { appId: "adapter:wi-fi", appName: "Wi-Fi", scope: "system", rxBytes: 100, txBytes: 60 }
const unknown: NetworkApplication = { appId: "unknown", appName: "Unattributed", scope: "unknown", rxBytes: 10, txBytes: 10 }
function network(detail: string, applications = [browser, adapter, unknown]): NetworkData {
  return {
    rangeLabel: "Today", observedSeconds: 60, coveragePercent: 5,
    health: { state: "recording", detail, updatedAt: null },
    rxBytes: applications.reduce((sum, app) => sum + app.rxBytes, 0),
    txBytes: applications.reduce((sum, app) => sum + app.txBytes, 0),
    timeline: [], applications, archivedDays: 0, archivedActivityDays: 0,
  }
}

const load = vi.mocked(getNetwork)
const helper = vi.mocked(invoke)
beforeEach(() => {
  platform.isWindows = true
  platform.isMac = false
  load.mockReset()
  helper.mockReset()
})
afterEach(() => { vi.useRealTimers() })

it("distinguishes historical Windows sources, filters by scope and searches executable names", async () => {
  const user = userEvent.setup()
  load.mockResolvedValue(network("windows:apps"))
  render(<DataflowPage range="today" refreshVersion={0} />)
  const table = await screen.findByRole("table")
  expect(within(table).getByRole("row", { name: /Browser/ })).toHaveTextContent("Application")
  expect(within(table).getByRole("row", { name: /Wi-Fi/ })).toHaveTextContent("Network adapter")
  expect(within(table).getByRole("row", { name: /Unattributed/ })).toBeVisible()
  expect(screen.getByText(/both per-app and adapter totals/)).toBeVisible()
  expect(screen.getByText(/20 B could not be linked/)).toBeVisible()
  expect(screen.getByText(/include LAN traffic.*VPN/)).toBeVisible()
  expect(screen.getByText(/TCP and UDP.*loopback.*no network addresses/)).toBeVisible()
  expect(screen.queryByRole("button", { name: /Enable per-app/ })).toBeNull()

  await user.selectOptions(screen.getByLabelText("Sort by usage"), "upload")
  expect(within(table).getAllByRole("row")[1]).toHaveTextContent("Wi-Fi")
  const filter = screen.getByLabelText("Filter by type")
  for (const [scope, name] of [["system", "Wi-Fi"], ["unknown", "Unattributed"], ["app", "Browser"]]) {
    await user.selectOptions(filter, scope)
    expect(within(table).getAllByRole("row")).toHaveLength(2)
    expect(within(table).getAllByRole("row")[1]).toHaveTextContent(name)
  }
  const search = screen.getByRole("searchbox")
  await user.type(search, "BROWSER.EXE")
  expect(screen.getByText("Browser")).toBeVisible()
  await user.selectOptions(filter, "system")
  await user.click(await screen.findByRole("button", { name: "Clear filters" }))
  expect(search).toHaveValue("")
  expect(filter).toHaveValue("all")
  expect(await screen.findByText("Browser")).toBeVisible()
  expect(screen.getByText("Wi-Fi")).toBeVisible()
  expect(helper).not.toHaveBeenCalled()
})

it("labels and searches unattributed traffic without implying a process identity", async () => {
  const user = userEvent.setup()
  const tcp: NetworkApplication = { appId: "unattributed:tcp", appName: "TCP traffic", scope: "unknown", rxBytes: 10, txBytes: 1 }
  const udp: NetworkApplication = { appId: "unattributed:udp", appName: "UDP traffic", scope: "unknown", rxBytes: 20, txBytes: 2 }
  const legacyName: NetworkApplication = { appId: "unknown", appName: "Unattributed", scope: "unknown", rxBytes: 30, txBytes: 3 }
  const legacyId: NetworkApplication = { appId: "unattributed", appName: "unknown", scope: "unknown", rxBytes: 40, txBytes: 4 }
  load.mockResolvedValue(network("windows:apps", [tcp, udp, legacyName, legacyId]))
  render(<DataflowPage range="today" refreshVersion={0} />)
  const table = await screen.findByRole("table")
  const tcpRow = within(table).getByRole("row", { name: /TCP traffic/ })
  expect(within(tcpRow).getByText("Process not identified")).toBeVisible()
  const udpRow = within(table).getByRole("row", { name: /UDP traffic/ })
  expect(within(udpRow).getByText("Process not identified")).toBeVisible()
  const legacyRows = within(table).getAllByRole("row", { name: /Unattributed traffic/ })
  expect(legacyRows).toHaveLength(2)
  for (const row of legacyRows) expect(within(row).getByText("Process not identified")).toBeVisible()
  expect(screen.getByRole("img", { name: /100 B downloaded and 10 B uploaded/ })).toBeVisible()

  const search = screen.getByRole("searchbox")
  await user.type(search, "unknown process")
  expect(within(table).getAllByRole("row")).toHaveLength(5)
  await user.clear(search)
  await user.type(search, "udp")
  expect(within(table).getAllByRole("row")).toHaveLength(2)
  expect(within(table).getByRole("row", { name: /UDP traffic/ })).toBeVisible()
})

it.each(["access", "unavailable"])("requires explicit approval and rechecks after success with auto-refresh off (%s)", async reason => {
  load.mockResolvedValueOnce(network(`windows:adapters:${reason}`, [adapter]))
    .mockResolvedValue(network("windows:apps", [adapter, browser]))
  helper.mockResolvedValue("requested")
  render(<DataflowPage range="7d" refreshVersion={0} />)
  const button = await screen.findByRole("button", { name: "Enable per-app usage" })
  expect(screen.getByText(/only adapter totals/)).toBeVisible()
  expect(screen.getByText(/sign-out or recorder restart.*Login settings/)).toBeVisible()
  if (reason === "unavailable") expect(screen.getByText(/helper may be missing/)).toBeVisible()
  expect(helper).not.toHaveBeenCalled()
  vi.useFakeTimers()
  await act(async () => { fireEvent.click(button) })
  expect(helper.mock.calls).toEqual([["windows_login", { action: "traffic" }]])
  expect(screen.getByText(/Waiting for the first per-app sample/)).toBeVisible()
  expect(button).toBeDisabled()
  await act(async () => { await vi.advanceTimersByTimeAsync(10_000) })
  expect(load.mock.calls).toEqual([["7d"], ["7d"]])
  expect(screen.getByText("Recording by app")).toBeVisible()
  expect(screen.getByText("Wi-Fi")).toBeVisible()
  expect(screen.getByText("Browser")).toBeVisible()
  expect(helper).toHaveBeenCalledTimes(1)
})

it("keeps adapter history after cancellation or an error and lets the user retry", async () => {
  const user = userEvent.setup()
  load.mockResolvedValue(network("windows:adapters:access", [adapter]))
  helper.mockRejectedValueOnce("Windows did not approve per-app usage. Adapter totals are still recording.")
    .mockRejectedValueOnce(new Error("Could not connect to the recorder."))
  render(<DataflowPage range="today" refreshVersion={0} />)
  await user.click(await screen.findByRole("button", { name: "Enable per-app usage" }))
  expect(await screen.findByRole("alert")).toHaveTextContent(/cancelled.*Adapter recording continues/)
  await user.click(screen.getByRole("button", { name: /Retry/ }))
  expect(await screen.findByRole("alert")).toHaveTextContent("Could not connect to the recorder")
  expect(screen.getByRole("button", { name: /Retry/ })).toBeEnabled()
  expect(screen.getByText("Wi-Fi")).toBeVisible()
  expect(helper).toHaveBeenCalledTimes(2)
})

it("reports dropped events and flags old recorders without offering elevation", async () => {
  const user = userEvent.setup()
  load.mockResolvedValueOnce(network("windows:partial", [browser]))
    .mockResolvedValueOnce(network("", [adapter]))
    .mockResolvedValueOnce(network("windows:apps", [browser]))
  render(<DataflowPage range="30d" refreshVersion={0} />)
  expect(await screen.findByText(/dropped some network events/)).toBeVisible()
  await user.click(screen.getByRole("button", { name: "All history" }))
  expect(await screen.findByText(/older recorder.*Restart/)).toBeVisible()
  expect(screen.queryByRole("button", { name: /Enable per-app/ })).toBeNull()
  await user.click(screen.getByRole("button", { name: "Back to 30 days" }))
  expect(await screen.findByText("Recording by app")).toBeVisible()
  expect(load.mock.calls).toEqual([["30d"], ["all"], ["30d"]])
  expect(helper).not.toHaveBeenCalled()
})

it("searches and sorts the complete list before limiting the visible rows", async () => {
  const user = userEvent.setup()
  const apps = Array.from({ length: 52 }, (_, index) => ({
    ...browser, appName: `Program ${index}`, appId: `windows:program${index}.exe`, rxBytes: 200 - 2 * index, txBytes: index,
  }))
  load.mockResolvedValue(network("windows:apps", apps))
  render(<DataflowPage range="today" refreshVersion={0} />)
  const table = await screen.findByRole("table")
  expect(within(table).getAllByRole("row")).toHaveLength(51)
  expect(screen.queryByText("Program 51")).toBeNull()
  await user.type(screen.getByRole("searchbox"), "51.exe")
  expect(await screen.findByText("Program 51")).toBeVisible()
  await user.clear(screen.getByRole("searchbox"))
  await user.click(await screen.findByRole("button", { name: "Show 2 more" }))
  expect(within(table).getAllByRole("row")).toHaveLength(53)
  await user.selectOptions(screen.getByLabelText("Sort by usage"), "upload")
  expect(within(table).getAllByRole("row")[1]).toHaveTextContent("Program 51")
})

it("distinguishes no samples from a measured zero and explains Mac login", async () => {
  platform.isWindows = false
  platform.isMac = true
  load.mockResolvedValueOnce({ ...network("", []), observedSeconds: 0, health: { state: "not_running", detail: "", updatedAt: null } })
    .mockResolvedValueOnce(network("", []))
    .mockResolvedValueOnce(network("", [browser]))
  const { rerender } = render(<DataflowPage range="today" refreshVersion={0} />)
  expect(await screen.findByText(/No measurements/)).toBeVisible()
  expect(screen.getByText(/Record at login.*Login Items/)).toBeVisible()
  expect(screen.queryByText("0 B")).toBeNull()
  rerender(<DataflowPage range="today" refreshVersion={1} />)
  expect(await screen.findByText(/No transfers recorded/)).toBeVisible()
  expect(screen.getByRole("img", { name: /0 B downloaded and 0 B uploaded/ })).toBeVisible()
  rerender(<DataflowPage range="today" refreshVersion={2} />)
  expect(await screen.findByRole("row", { name: /Browser/ })).toHaveTextContent("Process")
  expect(screen.queryByLabelText("Filter by type")).toBeNull()
  expect(screen.getByText(/nettop.*Short transfers/)).toBeVisible()
  expect(helper).not.toHaveBeenCalled()
})

it("keeps Linux setup, services, and independent chart toggles", async () => {
  platform.isWindows = false
  const user = userEvent.setup()
  load.mockResolvedValue({
    ...network("", [{ ...adapter, appId: "service", appName: "Service" }]),
    health: { state: "setup_required", detail: "Missing NetHogs", updatedAt: null },
  })
  render(<DataflowPage range="today" refreshVersion={0} />)
  expect(await screen.findByText(/setup-network.sh/)).toBeVisible()
  expect(screen.getByRole("row", { name: /Service/ })).toHaveTextContent("System service")
  await user.click(screen.getByRole("button", { name: "Upload" }))
  expect(screen.getByRole("button", { name: "Upload" })).toHaveAttribute("aria-pressed", "true")
  expect(load).toHaveBeenCalledTimes(1)
  expect(helper).not.toHaveBeenCalled()
})

it("keeps coverage and the active period with the selected transfer series", async () => {
  const user = userEvent.setup()
  const week = { ...network("windows:apps", [browser]), rangeLabel: "7 days" }
  load.mockResolvedValueOnce(week)
    .mockResolvedValueOnce({ ...week, rangeLabel: "All recorded history", coveragePercent: 12.5 })
    .mockResolvedValueOnce(week)
  render(<DataflowPage range="7d" refreshVersion={0} />)
  const graph = await screen.findByRole("img", { name: /800 B downloaded and 20 B uploaded/ })
  expect(screen.getByText(/7 days · IST · 5% recorded/)).toHaveTextContent("Gaps mean no samples.")
  await user.click(screen.getByRole("button", { name: "Download" }))
  expect(graph).toHaveAccessibleName(/800 B downloaded/)
  expect(graph).not.toHaveAccessibleName(/uploaded/)
  await user.click(screen.getByRole("button", { name: "Upload" }))
  expect(graph).toHaveAccessibleName(/20 B uploaded/)
  expect(graph).not.toHaveAccessibleName(/downloaded/)
  await user.click(screen.getByRole("button", { name: "Both" }))
  expect(graph).toHaveAccessibleName(/800 B downloaded and 20 B uploaded/)
  await user.click(screen.getByRole("button", { name: "All history" }))
  expect(await screen.findByText(/All recorded history · IST · 12.5% recorded/)).toBeVisible()
  expect(screen.getByRole("heading", { level: 2, name: /Internet usage/ })).toHaveTextContent("All recorded history")
  await user.click(screen.getByRole("button", { name: "Back to 7 days" }))
  expect(await screen.findByText(/7 days · IST · 5% recorded/)).toBeVisible()
  expect(load.mock.calls).toEqual([["7d"], ["all"], ["7d"]])
})

it("draws separate transfer segments and shows an isolated measured zero between gaps", async () => {
  const user = userEvent.setup()
  const timeline = [200, 200, null, 0, null, 200, 200].map((rxBytes, index) => ({
    bucket: `2026-12-31T0${index}`, label: `${index}:00`, rxBytes,
    txBytes: rxBytes === null ? null : 4, observedSeconds: rxBytes === null ? 0 : 12,
  }))
  load.mockResolvedValue({ ...network("windows:apps", [browser]), timeline })
  render(<DataflowPage range="today" refreshVersion={0} />)
  const chart = await screen.findByRole("img", { name: /800 B downloaded/ })
  await user.click(screen.getByRole("button", { name: "Download" }))
  const line = chart.querySelector("path[fill='none']")!
  // Each SVG move starts a new segment. Connecting across either gap would remove one.
  expect(line.getAttribute("d")?.match(/M/g)).toHaveLength(3)
  expect(chart.querySelectorAll("circle")).toHaveLength(1)
  await user.click(screen.getByRole("button", { name: "Both" }))
  expect(chart.querySelectorAll("circle")).toHaveLength(2)
})
