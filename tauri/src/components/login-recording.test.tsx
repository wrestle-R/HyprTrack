import { invoke } from "@tauri-apps/api/core"
import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, expect, it, vi } from "vitest"
import { LoginRecording } from "./login-recording"

vi.mock("@tauri-apps/api/core", () => ({ invoke: vi.fn() }))
const login = vi.mocked(invoke)
beforeEach(() => { login.mockReset() })

it("checks the saved state and only changes recording when asked", async () => {
  const user = userEvent.setup()
  login.mockResolvedValueOnce("disabled").mockResolvedValueOnce("enabled").mockResolvedValueOnce("disabled")
  render(<LoginRecording windows={false} />)
  await screen.findByText(/Off\. Your history/)
  expect(screen.getByText(/network usage by process/)).toBeVisible()
  expect(screen.getByText(/optional window titles.*Accessibility/)).toBeVisible()
  expect(login.mock.calls).toEqual([["mac_login", { action: "status" }]])

  await user.click(screen.getByRole("button", { name: "Start recording at login" }))
  await screen.findByText("Enabled for this Mac user.")
  expect(login).toHaveBeenLastCalledWith("mac_login", { action: "enable" })

  await user.click(screen.getByRole("button", { name: "Stop recording and remove login item" }))
  await screen.findByText(/Off\. Your history/)
  expect(login).toHaveBeenLastCalledWith("mac_login", { action: "disable" })
})

it("lets you retry a failed read and repair a moved login item", async () => {
  const user = userEvent.setup()
  login.mockRejectedValueOnce("Check Login Items").mockResolvedValueOnce("repair")
    .mockRejectedValueOnce("Allow background activity").mockResolvedValueOnce("enabled")
  render(<LoginRecording windows={false} />)
  expect(await screen.findByRole("alert")).toHaveTextContent("Check Login Items")
  await user.click(screen.getByRole("button", { name: "Retry" }))
  expect(login).toHaveBeenLastCalledWith("mac_login", { action: "status" })
  const repair = await screen.findByRole("button", { name: "Repair login item" })
  await user.click(repair)
  expect(await screen.findByRole("alert")).toHaveTextContent("Allow background activity")
  expect(screen.getByRole("status")).toHaveTextContent("needs attention")
  await user.click(repair)
  await screen.findByText("Enabled for this Mac user.")
  expect(screen.queryByRole("alert")).toBeNull()
})

it("explains the Windows recording scope and manages sign-in through the installed recorder", async () => {
  const user = userEvent.setup()
  login.mockResolvedValueOnce("disabled").mockResolvedValueOnce("enabled").mockResolvedValueOnce("disabled")
  render(<LoginRecording windows />)
  await screen.findByText("Off. Your history stays on this PC.")
  expect(screen.getByText(/foreground apps, window titles and network usage/)).toBeVisible()
  expect(screen.getByText(/by app.*adapter totals.*Windows approval.*sign-out or recorder restart/)).toBeVisible()
  await user.click(screen.getByRole("button", { name: "Start recording at login" }))
  await screen.findByText("Enabled for this Windows user.")
  await user.click(screen.getByRole("button", { name: "Stop recording and remove login item" }))
  await screen.findByText("Off. Your history stays on this PC.")
  expect(login.mock.calls).toEqual(["status", "enable", "disable"].map(action => ["windows_login", { action }]))
})
