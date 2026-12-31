import { act, renderHook, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import {
  checkAppUpdate, getAppInfo, installAppUpdate, setAppUpdateNotifications, subscribeUpdateAvailability,
  subscribeUpdateProgress, type UpdateCheck,
} from "../lib/app-update"
import { useAppUpdate } from "./use-app-update"

vi.mock("../lib/app-update", () => ({
  getAppInfo: vi.fn(), checkAppUpdate: vi.fn(), installAppUpdate: vi.fn(), setAppUpdateNotifications: vi.fn(),
  subscribeUpdateAvailability: vi.fn(), subscribeUpdateProgress: vi.fn(),
}))

const found: UpdateCheck = { availableVersion: "2.4.1", checked: true, error: null }

describe("app updates", () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(getAppInfo).mockResolvedValue({ version: "2.4.0", updateSupported: true, platform: "linux", updateNotificationsEnabled: true })
    vi.mocked(checkAppUpdate).mockResolvedValue(found)
    vi.mocked(subscribeUpdateAvailability).mockResolvedValue(() => undefined)
    vi.mocked(subscribeUpdateProgress).mockResolvedValue(() => undefined)
  })

  it("checks on startup and keeps a discovered update across a failed recheck", async () => {
    const { result } = renderHook(useAppUpdate)
    await waitFor(() => expect(result.current.availableVersion).toBe("2.4.1"))
    expect(result.current.info.version).toBe("2.4.0")
    expect(checkAppUpdate).toHaveBeenCalledWith(false)
    vi.mocked(checkAppUpdate).mockResolvedValue({ ...found, error: "offline" })
    await act(async () => { await result.current.check() })
    expect(checkAppUpdate).toHaveBeenLastCalledWith(true)
    expect(result.current.availableVersion).toBe("2.4.1")
    expect(result.current.error).toContain("offline")
  })

  it("shows a background result on a manual install and retries when the connection returns", async () => {
    vi.mocked(getAppInfo).mockResolvedValue({ version: "2.4.0", updateSupported: false, platform: "macos", updateNotificationsEnabled: true })
    vi.mocked(checkAppUpdate).mockResolvedValueOnce({ availableVersion: null, checked: false, error: "offline" })
    let emitAvailability: (update: UpdateCheck) => void = () => undefined
    vi.mocked(subscribeUpdateAvailability).mockImplementation(async (callback) => {
      emitAvailability = callback
      return () => undefined
    })
    const hidden = vi.spyOn(document, "visibilityState", "get").mockReturnValue("hidden")
    try {
      const { result } = renderHook(useAppUpdate)
      await waitFor(() => expect(result.current.error).toBe("offline"))
      act(() => emitAvailability(found))
      expect(result.current.availableVersion).toBe("2.4.1")
      expect(result.current.error).toBeNull()
      await act(async () => { window.dispatchEvent(new Event("online")) })
      expect(checkAppUpdate).toHaveBeenLastCalledWith(true)
    } finally {
      hidden.mockRestore()
    }
  })

  it("saves the notification opt-out and leaves manual checks available", async () => {
    vi.mocked(setAppUpdateNotifications).mockResolvedValueOnce(undefined).mockRejectedValueOnce(new Error("read only"))
    const { result } = renderHook(useAppUpdate)
    await waitFor(() => expect(result.current.info.updateNotificationsEnabled).toBe(true))
    await act(async () => { await result.current.setNotifications(false) })
    expect(setAppUpdateNotifications).toHaveBeenCalledWith(false)
    expect(result.current.info.updateNotificationsEnabled).toBe(false)
    await act(async () => { await result.current.setNotifications(true) })
    expect(result.current.info.updateNotificationsEnabled).toBe(false)
    expect(result.current.notificationError).toBeTruthy()
    await act(async () => { await result.current.check() })
    expect(checkAppUpdate).toHaveBeenLastCalledWith(true)
  })

  it("deduplicates install clicks and stays busy until the process restarts", async () => {
    let resolve: (value: string) => void = () => undefined
    vi.mocked(installAppUpdate).mockReturnValue(new Promise((done) => { resolve = done }))
    const { result } = renderHook(useAppUpdate)
    await waitFor(() => expect(result.current.availableVersion).toBe("2.4.1"))
    let installation: Promise<void> = Promise.resolve()
    act(() => { installation = result.current.install(); void result.current.install() })
    await waitFor(() => expect(installAppUpdate).toHaveBeenCalledTimes(1))
    await act(async () => { resolve("restarting"); await installation })
    expect(result.current.busy).toBe(true)
    expect(result.current.progress?.phase).toBe("restarting")
    await act(async () => { await result.current.install() })
    expect(installAppUpdate).toHaveBeenCalledTimes(1)
  })

  it("supports a retry after installation failure without clearing the available version", async () => {
    vi.mocked(installAppUpdate).mockRejectedValue(new Error("bad signature"))
    const { result } = renderHook(useAppUpdate)
    await waitFor(() => expect(result.current.availableVersion).toBe("2.4.1"))
    await act(async () => { await result.current.install() })
    expect(result.current.busy).toBe(false)
    expect(result.current.error).toContain("bad signature")
    expect(result.current.availableVersion).toBe("2.4.1")
    vi.mocked(installAppUpdate).mockResolvedValue("current")
    await act(async () => { await result.current.install() })
    expect(result.current.availableVersion).toBeNull()
    expect(result.current.error).toBeNull()
  })
})
