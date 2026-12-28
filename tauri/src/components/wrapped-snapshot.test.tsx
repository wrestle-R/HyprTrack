import { fireEvent, render, screen } from "@testing-library/react"
import { afterEach, expect, it, vi } from "vitest"
import { invoke } from "@tauri-apps/api/core"
import { WrappedSnapshot } from "./wrapped-snapshot"

vi.mock("@tauri-apps/api/core", () => ({ invoke: vi.fn() }))

afterEach(() => {
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

it("copies and saves the selected canvas independently of the window size", async () => {
  const labels: string[] = []
  const context = {
    beginPath() {},
    roundRect() {},
    fill() {},
    measureText: (s: string) => ({ width: s.length * 14 }),
    fillText: (s: string) => labels.push(s),
  }
  vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue(
    context as unknown as CanvasRenderingContext2D,
  )
  vi.spyOn(HTMLCanvasElement.prototype, "toDataURL").mockImplementation(function (
    this: HTMLCanvasElement,
  ) {
    return "data:image/png;base64," + this.width + "x" + this.height
  })
  vi.stubGlobal("innerWidth", 1000)
  vi.stubGlobal("innerHeight", 550)
  const fonts = Object.getOwnPropertyDescriptor(document, "fonts")
  Object.defineProperty(document, "fonts", { configurable: true, value: { ready: Promise.resolve() } })
  try {
    const data = {
      year: 2026,
      days: { "2026-09-10": 120 },
      apps: { code: 120 },
      hours: Array(24).fill(0),
      detailDays: 0,
      rx: 0,
      tx: 0,
    }
    render(<WrappedSnapshot data={data} back={vi.fn()} replay={vi.fn()} close={vi.fn()} />)
    const button = (name: string) => screen.getByRole("button", { name })
    expect(labels).toContain("No hourly detail")
    expect(labels).toContain("VS Code")
    expect(labels).toContain("2m")
    expect(button("Landscape")).toHaveAttribute("aria-pressed", "true")
    vi.mocked(invoke).mockResolvedValueOnce("/Downloads/test.png")
    fireEvent.click(button("Save PNG"))
    await screen.findByText("Saved to /Downloads/test.png")
    expect(invoke).toHaveBeenCalledWith("save_snapshot", { payload: "1920x1080" })
    fireEvent.click(button("Portrait"))
    fireEvent.click(button("Light"))
    expect(button("Portrait")).toHaveAttribute("aria-pressed", "true")
    expect(button("Light")).toHaveAttribute("aria-pressed", "true")
    vi.mocked(invoke).mockRejectedValueOnce(new Error("Clipboard unavailable"))
    fireEvent.click(button("Copy image"))
    await screen.findByText("Could not copy. Try Save PNG.")
    fireEvent.click(button("Copy image"))
    await screen.findByText("Image copied")
    expect(invoke).toHaveBeenLastCalledWith("copy_snapshot", { payload: "1080x1600" })
  } finally {
    if (fonts) Object.defineProperty(document, "fonts", fonts)
    else Reflect.deleteProperty(document, "fonts")
  }
})
