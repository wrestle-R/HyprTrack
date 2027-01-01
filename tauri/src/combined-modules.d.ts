// The companion and Tauri deliberately use the same in-memory page reader.
declare module "*/connect/web/data.js" {
  export function today(): string
  export type ReportPayload = { op: "query" | "localReport"; id: string; request: string }
  export type Pages = Map<string, unknown>
  export type ReportResult = {
    next: Pages
    changed: boolean
    phone: { days: unknown[]; labels: Map<string, string> }
    desktop: unknown
    comparison: unknown
    reason: string
  }
  export function fetchReport(
    call: (payload: ReportPayload, signal: AbortSignal) => Promise<unknown>,
    id: string, count: number, through: string, signal: AbortSignal, pages: Pages, combined: boolean
  ): Promise<ReportResult>
}

declare module "*/connect/web/combined.js" {
  export function renderCombined(result: unknown, selection?: string): DocumentFragment
}

declare module "*/connect/web/report.js" {
  export function loadingReport(both: boolean): HTMLElement
  export function renderPhone(days: unknown[], labels: Map<string, string>, selection?: string): DocumentFragment
}
