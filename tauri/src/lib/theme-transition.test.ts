import { afterEach, expect, it, vi } from "vitest"
import { changeAppearance } from "./theme-transition"

const original = Object.getOwnPropertyDescriptor(document, "startViewTransition")

function display(compositing: boolean, reducedMotion = false) {
  vi.useFakeTimers()
  const start = vi.fn((update: () => void) => {
    update()
    return { finished: Promise.resolve(), skipTransition: vi.fn() }
  })
  Object.defineProperty(document, "startViewTransition", { configurable: true, value: start })
  vi.spyOn(window, "matchMedia").mockImplementation(query => ({
    matches: query === "(-webkit-transform-3d: 0)" ? !compositing
      : query === "(prefers-reduced-motion: reduce)" && reducedMotion,
  } as MediaQueryList))
  return start
}

afterEach(() => {
  vi.runOnlyPendingTimers()
  vi.useRealTimers()
  vi.restoreAllMocks()
  if (original) Object.defineProperty(document, "startViewTransition", original)
  else Reflect.deleteProperty(document, "startViewTransition")
})

it("changes themes without starting a native transition on software WebKit", () => {
  const start = display(false)
  const update = vi.fn()
  changeAppearance(update)
  expect(start).not.toHaveBeenCalled()
  expect(update).toHaveBeenCalledOnce()
  expect(document.documentElement).toHaveClass("theme-fading")
  vi.advanceTimersByTime(450)
  expect(document.documentElement).not.toHaveClass("theme-fading")
})

it("keeps the animated reveal when compositing is available", async () => {
  const start = display(true)
  const update = vi.fn()
  changeAppearance(update)
  expect(start).toHaveBeenCalledOnce()
  expect(update).toHaveBeenCalledOnce()
  await Promise.resolve()
  expect(document.documentElement).not.toHaveClass("theme-transition")
})

it("applies reduced motion immediately without either effect", () => {
  const start = display(true, true)
  const update = vi.fn()
  changeAppearance(update)
  expect(start).not.toHaveBeenCalled()
  expect(update).toHaveBeenCalledOnce()
  expect(document.documentElement).not.toHaveClass("theme-transition")
  expect(document.documentElement).not.toHaveClass("theme-fading")
})
