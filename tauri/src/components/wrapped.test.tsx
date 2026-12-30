import { act, cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, beforeEach, expect, it, vi } from "vitest"
import { invoke } from "@tauri-apps/api/core"
import type { YearData } from "../lib/wrapped"
import { WrappedEntry } from "./wrapped"

vi.mock("@tauri-apps/api/core", () => ({ invoke: vi.fn() }))

const report: YearData = {
  year: 2026,
  days: { "2026-12-28": 3600, "2026-12-29": 7200 },
  apps: { code: 7200, zen: 3600 },
  hours: Array.from({ length: 24 }, (_, i) => (i === 14 ? 3600 : 0)),
  detailDays: 2,
  rx: 1024,
  tx: 512,
}

const emptyReport: YearData = {
  year: 2026,
  days: {},
  apps: {},
  hours: Array(24).fill(0),
  detailDays: 0,
  rx: 0,
  tx: 0,
}

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

const showModal = vi.fn(function (this: HTMLDialogElement) {
  this.open = true
})
const closeDialog = vi.fn(function (this: HTMLDialogElement) {
  this.open = false
})
const origShowModal = Object.getOwnPropertyDescriptor(HTMLDialogElement.prototype, "showModal")
const origClose = Object.getOwnPropertyDescriptor(HTMLDialogElement.prototype, "close")

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] })
  vi.setSystemTime(new Date("2026-12-30T12:00:00Z"))
  vi.mocked(invoke).mockReset()
  showModal.mockClear()
  closeDialog.mockClear()
  Object.defineProperty(HTMLDialogElement.prototype, "showModal", { configurable: true, value: showModal })
  Object.defineProperty(HTMLDialogElement.prototype, "close", { configurable: true, value: closeDialog })
})

afterEach(() => {
  cleanup()
  vi.useRealTimers()
  if (origShowModal) Object.defineProperty(HTMLDialogElement.prototype, "showModal", origShowModal)
  else Reflect.deleteProperty(HTMLDialogElement.prototype, "showModal")
  if (origClose) Object.defineProperty(HTMLDialogElement.prototype, "close", origClose)
  else Reflect.deleteProperty(HTMLDialogElement.prototype, "close")
})

function openWrapped() {
  const view = render(<WrappedEntry />)
  fireEvent.click(screen.getByRole("button", { name: "HyprTrack Wrapped" }))
  return view
}

it("keeps the same record node across pending loading and advances only after fetch resolves", async () => {
  const request = deferred<YearData>()
  vi.mocked(invoke).mockReturnValueOnce(request.promise)

  const { container } = openWrapped()
  const dialog = screen.getByRole("dialog", { name: "HyprTrack Wrapped" })
  const stage = container.querySelector(".wrap-stage")!
  const record = container.querySelector(".wp-record")

  expect(showModal).toHaveBeenCalledTimes(1)
  expect(record).not.toBeNull()
  expect(record?.querySelector(".wp-spin")).not.toBeNull()
  expect(screen.getByRole("button", { name: "Close Wrapped" })).toBeVisible()
  expect(screen.getByRole("status")).toHaveTextContent("Adding up your year…")
  expect(stage).toHaveClass("wp-opening")
  expect(container.querySelector(".wrap-progress")).toBeNull()
  expect(screen.queryByRole("button", { name: /Next|Previous story|Pause|Play/ })).toBeNull()

  fireEvent.keyDown(stage, { key: "ArrowRight" })
  fireEvent.keyDown(stage, { key: "ArrowLeft" })
  fireEvent.keyDown(stage, { key: " " })
  expect(screen.getByRole("status")).toHaveTextContent("Adding up your year…")
  expect(container.querySelector(".wrap-progress")).toBeNull()

  const close = screen.getByRole("button", { name: "Close Wrapped" })
  close.focus()
  await act(async () => {
    request.resolve(report)
    await request.promise
  })

  expect(container.querySelector(".wp-record")).toBe(record)
  expect(close).toHaveFocus()
  expect(container.querySelector(".wp-year")).toHaveTextContent("26")
  expect(record?.querySelector(".wp-smile")).not.toBeNull()
  expect(stage).not.toHaveClass("wp-opening")
  expect(screen.getByRole("status")).toHaveTextContent("Your busiest day was 29 Dec.")
  expect(dialog).toHaveTextContent("1 of 9")
  expect(container.querySelector(".wrap-progress")).not.toBeNull()
  expect(screen.getByRole("button", { name: "Next →" })).toBeEnabled()
  expect(screen.getByRole("button", { name: "Previous story" })).toBeDisabled()
})

it("shows the empty-year state and lets the user close", async () => {
  const request = deferred<YearData>()
  vi.mocked(invoke).mockReturnValueOnce(request.promise)

  const { container } = openWrapped()
  const record = container.querySelector(".wp-record")

  await act(async () => {
    request.resolve(emptyReport)
    await request.promise
  })

  expect(container.querySelector(".wp-record")).toBe(record)
  expect(screen.getByRole("status")).toHaveTextContent("No screen time recorded this year.")
  expect(container.querySelector(".wrap-progress")).toBeNull()

  fireEvent.click(screen.getByRole("button", { name: "Close" }))
  expect(screen.queryByRole("dialog", { name: "HyprTrack Wrapped" })).toBeNull()
  expect(closeDialog).toHaveBeenCalledTimes(1)
})

it("recovers from a rejected fetch via Try again", async () => {
  const first = deferred<YearData>()
  const second = deferred<YearData>()
  vi.mocked(invoke).mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)

  const { container } = openWrapped()
  const record = container.querySelector(".wp-record")

  await act(async () => {
    first.reject(new Error("db offline"))
    await first.promise.catch(() => undefined)
  })

  expect(container.querySelector(".wp-record")).toBe(record)
  expect(screen.getByRole("status")).toHaveTextContent("Couldn’t load your history.")
  expect(container.querySelector(".wrap-progress")).toBeNull()

  const retry = screen.getByRole("button", { name: "Try again" })
  retry.focus()
  fireEvent.click(retry)
  expect(container.querySelector(".wrap-stage")).toHaveFocus()
  expect(invoke).toHaveBeenCalledTimes(2)
  expect(container.querySelector(".wp-record")).toBe(record)
  expect(screen.getByRole("status")).toHaveTextContent("Adding up your year…")
  expect(screen.queryByRole("button", { name: "Try again" })).toBeNull()

  await act(async () => {
    second.resolve(report)
    await second.promise
  })

  expect(container.querySelector(".wp-record")).toBe(record)
  expect(screen.getByRole("status")).toHaveTextContent("Your busiest day was 29 Dec.")
  expect(container.querySelector(".wrap-progress")).not.toBeNull()
})

it("ignores late resolution after close or unmount", async () => {
  const first = deferred<YearData>()
  const second = deferred<YearData>()
  vi.mocked(invoke).mockReturnValueOnce(first.promise).mockReturnValueOnce(second.promise)
  const consoleError = vi.spyOn(console, "error")

  const view = openWrapped()
  fireEvent.click(screen.getByRole("button", { name: "Close Wrapped" }))
  expect(screen.queryByRole("dialog", { name: "HyprTrack Wrapped" })).toBeNull()
  expect(closeDialog).toHaveBeenCalledTimes(1)

  await act(async () => {
    first.resolve(report)
    await first.promise
  })
  expect(screen.queryByRole("dialog", { name: "HyprTrack Wrapped" })).toBeNull()

  fireEvent.click(screen.getByRole("button", { name: "HyprTrack Wrapped" }))
  view.unmount()
  expect(closeDialog).toHaveBeenCalledTimes(2)

  await act(async () => {
    second.resolve(report)
    await second.promise
  })
  expect(consoleError).not.toHaveBeenCalled()
  consoleError.mockRestore()
})
