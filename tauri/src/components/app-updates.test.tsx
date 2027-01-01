import { render, screen, cleanup } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { openUrl } from "@tauri-apps/plugin-opener"
import { afterEach, expect, it, vi } from "vitest"
import type { AppUpdateState } from "../hooks/use-app-update"
import { UpdateControl } from "./app-updates"

vi.mock("@tauri-apps/plugin-opener", () => ({ openUrl: vi.fn(async () => undefined) }))

afterEach(() => { cleanup(); vi.clearAllMocks() })
const state = (availableVersion: string | null, platform = "linux", updateSupported = true): AppUpdateState => ({
  info: { version: "2.4.0", updateSupported, platform, updateNotificationsEnabled: true }, infoLoaded: true,
  availableVersion, checking: false, busy: false, checked: true, error: null, progress: null,
  check: vi.fn(), install: vi.fn(),
  notificationError: null, notificationSaving: false, setNotifications: vi.fn(),
})

it("shows a top-bar button only for an available update", () => {
  const { rerender } = render(<UpdateControl update={state(null)} compact />)
  expect(screen.queryByRole("button")).toBeNull()
  rerender(<UpdateControl update={state("2.4.1")} compact />)
  expect(screen.getByRole("button", { name: "Update to v2.4.1" })).toBeTruthy()
  rerender(<UpdateControl update={state(null)} compact />)
  expect(screen.queryByRole("button")).toBeNull()
})

it("checks manually and lets users turn off desktop notifications in Settings", async () => {
  const update = state(null, "windows", false)
  render(<UpdateControl update={update} />)
  const user = userEvent.setup()
  expect(screen.getByText("v2.4.0")).toBeTruthy()
  await user.click(screen.getByRole("button", { name: "Check for updates" }))
  expect(update.check).toHaveBeenCalledOnce()
  const checkbox = screen.getByRole("checkbox", { name: "Desktop update notifications" })
  expect(checkbox).toBeChecked()
  await user.click(checkbox)
  expect(update.setNotifications).toHaveBeenCalledWith(false)
  expect(screen.queryByRole("button", { name: "Install & restart" })).toBeNull()
})

it.each([
  ["linux", "/releases"],
  ["macos", "/docs/mac"],
  ["windows", "/docs/windows"],
])("opens the official %s update page from the badge and Settings", async (platform, path) => {
  const update = state("2.4.1", platform, false)
  render(<><UpdateControl update={update} compact /><UpdateControl update={update} /></>)
  const user = userEvent.setup()
  await user.click(screen.getByRole("button", { name: "Update available · v2.4.1" }))
  await user.click(screen.getByRole("button", { name: "Get update" }))
  expect(openUrl).toHaveBeenCalledTimes(2)
  expect(vi.mocked(openUrl).mock.calls).toEqual(Array(2).fill([`https://gethyprtrack.vercel.app${path}`]))
  expect(update.install).not.toHaveBeenCalled()
})

it("replaces an earlier success with the pending check, error and retry result", async () => {
  const user = userEvent.setup()
  const update = state(null)
  const { rerender } = render(<UpdateControl update={update} />)
  expect(screen.getByRole("status")).toHaveTextContent(/latest published version/)
  rerender(<UpdateControl update={{ ...update, checking: true }} />)
  expect(screen.getByRole("status")).toHaveTextContent("Checking for updates")
  expect(screen.queryByText(/latest published version/)).toBeNull()
  expect(screen.getByRole("button", { name: /Checking/ })).toBeDisabled()

  rerender(<UpdateControl update={{ ...update, error: "Unable to check right now." }} />)
  expect(screen.getByRole("alert")).toHaveTextContent("Unable to check right now.")
  expect(screen.queryByText(/latest published version/)).toBeNull()
  await user.click(screen.getByRole("button", { name: /Retry/ }))
  expect(update.check).toHaveBeenCalledOnce()

  rerender(<UpdateControl update={{ ...update, checking: true, error: "Unable to check right now." }} />)
  expect(screen.queryByRole("alert")).toBeNull()
  expect(screen.getByRole("status")).toHaveTextContent("Checking for updates")
  rerender(<UpdateControl update={{ ...update, availableVersion: "2.4.1" }} />)
  expect(screen.getByRole("status")).toHaveTextContent("Version 2.4.1 is available.")
  await user.click(screen.getByRole("button", { name: "Install & restart" }))
  expect(update.install).toHaveBeenCalledOnce()
  rerender(<UpdateControl update={{ ...update, availableVersion: "2.4.1", busy: true,
    progress: { phase: "downloading", downloaded: 20, total: 40, version: "2.4.1" } }} />)
  expect(screen.getByRole("progressbar")).toHaveAttribute("aria-valuenow", "50")
  expect(screen.getByRole("status")).toHaveTextContent("Downloading 50%")
})
