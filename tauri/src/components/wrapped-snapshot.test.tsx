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
  const positions = new Map<string, number>()
  const peaks: number[] = []
  vi.stubGlobal("Path2D", class {})
  const context = {
    beginPath() {},
    arc(x: number) { peaks.push(x) },
    stroke() {},
    save() {},
    restore() {},
    translate() {},
    scale() {},
    fillRect() {},
    fill() {},
    measureText: (s: string) => ({ width: s.length * 14 }),
    fillText(s: string, x: number) {
      positions.set(s, x)
      labels.push(s)
    },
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
    const {rerender} = render(<WrappedSnapshot data={data} back={vi.fn()} replay={vi.fn()} close={vi.fn()} />)
    const button = (name: string) => screen.getByRole("button", { name })
    expect(labels).toContain("No hourly detail")
    expect(labels).toContain("VS Code")
    expect(labels).toContain("2m")
    expect(labels).toContain("10 Sept")
    expect(labels).toContain("1 active day")
    expect(labels).toContain("No recorded traffic")
    expect(screen.getByRole("img")).toHaveAccessibleName(/Sep 2m.*Busiest day, 10 Sept, 2m on screen.*No hourly detail.*No recorded traffic/)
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

    const sparse = {
      ...data,
      days: { "2026-01-01": 60, "2026-02-01": 7200, "2026-12-30": 120 },
      apps: { code: 7380 },
    }
    rerender(<WrappedSnapshot data={sparse} back={vi.fn()} replay={vi.fn()} close={vi.fn()} />)
    expect(screen.getByRole("img")).toHaveAccessibleName(/Jan 1m. Feb 2h. Mar no activity recorded.*Dec 2m.*Busiest day, 1 Feb, 2h on screen/)
    expect(screen.getByRole("row", {name: "1 Feb – 10 Feb 2h"})).toBeInTheDocument()
    expect(screen.getByRole("row", {name: "11 Feb – 19 Feb No activity recorded"})).toBeInTheDocument()
    for (const orientation of ["Portrait", "Landscape"]) {
      fireEvent.click(button(orientation))
      const feb = positions.get("Feb")!
      const jan = positions.get("Jan")!
      // February 1 belongs to the first third of February in a full-year graph.
      expect(peaks[peaks.length - 1]).toBeCloseTo(feb - (feb - jan) / 3)
    }

    const january = (a: number, b: number) => ({
      ...data, apps: {code: 10800 + a + b},
      days: {"2026-01-01": 10800, "2026-01-10": a, "2026-01-20": b},
    })
    for (const [a, b] of [[15, 45], [45, 15], [10.003, 3.000001]]) {
      rerender(<WrappedSnapshot data={january(a, b)} back={vi.fn()} replay={vi.fn()} close={vi.fn()} />)
      expect(screen.getByRole("row", {name: `10 Jan ${a}s`})).toBeInTheDocument()
      expect(screen.getByRole("row", {name: `20 Jan ${b}s`})).toBeInTheDocument()
    }
  } finally {
    if (fonts) Object.defineProperty(document, "fonts", fonts)
    else Reflect.deleteProperty(document, "fonts")
  }
})
