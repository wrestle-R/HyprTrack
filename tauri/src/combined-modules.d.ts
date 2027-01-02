// The companion and Tauri deliberately use the same in-memory page reader.
declare module "*/connect/web/data.js" {
  export function today(): string
  export type ReportPayload = { op: "query" | "localReport"; id: string; request: string }
  export type Pages = Map<string, unknown>
  export type DeviceDay = {
    date: string; available: boolean; ms: number; hours?: number[]; apps: Record<string, number>
    network: boolean; rx: number; tx: number; traffic?: Record<string, [number, number]>
  }
  export type Source = { days: DeviceDay[]; labels: Map<string, string> }
  type Totals = { phone: number; desktop: number; shared: number; either: number }
  export type Comparison = {total: Totals; hourly: boolean; points: (Totals & {start: number; end: number})[]}
  export type ReportResult = {
    next: Pages
    changed: boolean
    phone: Source
    desktop: Source | false
    comparison?: Comparison
    reason: string
  }
  export function fetchReport(
    call: (payload: ReportPayload, signal: AbortSignal) => Promise<unknown>,
    id: string, count: number, through: string, signal: AbortSignal, pages: Pages, combined: boolean
  ): Promise<ReportResult>
}

declare module "*/connect/web/combined.js" {
  export function renderCombined(result: unknown, selection?: string, integrated?: boolean): DocumentFragment
}

declare module "*/connect/web/report.js" {
  export function duration(ms: number): string
  export function bytes(value: number): string
  export function loadingReport(both: boolean): HTMLElement
  export function renderPhone(days: unknown[], labels: Map<string, string>, selection?: string): DocumentFragment
}
