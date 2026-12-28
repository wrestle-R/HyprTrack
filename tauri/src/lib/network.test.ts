import { describe, expect, it } from "vitest"
import { applicationSearchText, filterApplications, formatBytes, sortApplications, type NetworkApplication } from "./network"

describe("network measurements", () => {
  it("uses decimal units and handles observed zero without invalid labels", () => {
    expect(formatBytes(0)).toBe("0 B")
    expect(formatBytes(1500)).toBe("1.5 KB")
    expect(formatBytes(100_600)).toBe("101 KB")
    expect(formatBytes(99_600)).toBe("99.6 KB")
    expect(formatBytes(999)).toBe("999 B")
    expect(formatBytes(1_050)).toBe("1.1 KB")
    expect(formatBytes(99_950_000)).toBe("100 MB")
    expect(formatBytes(999_500)).toBe("1,000 KB")
    expect(formatBytes(1_049.9)).toBe("1 KB")
    expect(formatBytes(2_500_000_000)).toBe("2.5 GB")
    expect(formatBytes(Number.NaN)).toBe("0 B")
  })

  it("filters and sorts app totals without mutating the backend snapshot", () => {
    const apps: NetworkApplication[] = [
      { appId: "zen", appName: "Zen", scope: "app", rxBytes: 5000, txBytes: 10 },
      { appId: "resolved", appName: "Resolver", scope: "system", rxBytes: 200, txBytes: 1000 },
    ]
    const ranked = sortApplications(apps, "upload")
    const labels = ranked.map(applicationSearchText)
    expect(ranked[0].appId).toBe("resolved")
    expect(filterApplications(ranked, " ZEN ", "app", labels).map((app) => app.appId)).toEqual(["zen"])
    expect(filterApplications(ranked, "zen", "system", labels)).toEqual([])
    expect(apps[0].appId).toBe("zen")
  })
})
