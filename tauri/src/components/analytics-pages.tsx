import { memo, useEffect, useLayoutEffect, useRef, useState, type CSSProperties, type KeyboardEvent, type ReactNode } from "react"
import {
  Area,
  AreaChart,
  CartesianGrid,
  DefaultZIndexes,
  Line,
  LineChart,
  ReferenceDot,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
  ZIndexLayer,
  usePlotArea,
  useXAxisInverseScale,
} from "recharts"

import { useDesktopQuery } from "../hooks/use-desktop-query"
import { getInsights, getOverview } from "../lib/desktop-api"
import {
  formatDuration,
  formatTimestamp,
} from "../lib/format"
import type { MappingRule } from "../lib/mappings"
import type {
  RankedApplication,
  ComparisonValue,
  FocusQuality,
  DailyInsightPoint,
  InsightsData,
  OverviewData,
  RangeKey,
  RhythmCell,
  TimelinePoint,
} from "../lib/types"
import { DataPageSkeleton, RefreshStatus } from "./data-loading"
import { NetworkSummary } from "./network-summary"
import "./analytics-pages.css"

type AnalyticsPageProps = {
  range: RangeKey
  refreshVersion: number
  focusThresholdMinutes: number | null
  mappingRules: MappingRule[]
}

export function trackedTimeComparisonLabel(range: RangeKey) {
  return range === "today" ? "Tracked time" : "Average tracked/day"
}

export function EmptyState({
  title,
  description,
  children,
}: {
  title: string
  description: string
  children?: ReactNode
}) {
  return (
    <div className="empty-state">
      <h3>{title}</h3>
      <p>{description}</p>
      {children}
    </div>
  )
}

export function ErrorState({ message }: { message: string }) {
  return (
    <div className="error-state">
      <strong>Could not load data</strong>
      <p>{message}</p>
    </div>
  )
}

export function Metric({
  label,
  value,
  detail,
}: {
  label: string
  value: ReactNode
  detail: string
}) {
  return (
    <div className="metric-card">
      <span className="metric-label">{label}</span>
      <strong className="metric-value">{value}</strong>
      <span className="metric-detail">{detail}</span>
    </div>
  )
}

export function ActivityTooltip({
  active,
  payload,
  average,
}: {
  active?: boolean
  payload?: Array<{ payload?: TimelinePoint; value?: number }>
  average: number
}) {
  const point = payload?.[0]?.payload
  if (!active || !point) {
    return null
  }
  const difference = point.minutes - average
  const comparison =
    Math.abs(difference) < 0.01
      ? "At the range average"
      : `${formatDuration(Math.abs(difference))} ${
          difference > 0 ? "above" : "below"
        } average`

  return (
    <div className="chart-tooltip">
      <span>{bucketLabel(point.bucket)}</span>
      <strong>{formatDuration(point.minutes)}</strong>
      <small>{comparison}</small>
    </div>
  )
}

function TrendTooltip({
  active,
  payload,
}: {
  active?: boolean
  payload?: Array<{ payload?: DailyInsightPoint }>
}) {
  const point = payload?.[0]?.payload
  if (!active || !point) {
    return null
  }

  return (
    <div className="chart-tooltip">
      <span>{bucketLabel(point.bucket)}</span>
      <div className="tooltip-pair">
        <i className="tooltip-swatch tracked" />
        <small>Tracked</small>
        <strong>{formatDuration(point.trackedMinutes)}</strong>
      </div>
      <div className="tooltip-pair">
        <i className="tooltip-swatch focused" />
        <small>Focused</small>
        <strong>{formatDuration(point.focusedMinutes)}</strong>
      </div>
    </div>
  )
}

function ComparisonCard({
  label,
  comparison,
  formatValue,
  lowerIsBetter = false,
}: {
  label: string
  comparison: ComparisonValue
  formatValue: (value: number) => string
  lowerIsBetter?: boolean
}) {
  const change = comparison.percentChange
  const favorable =
    change === null || change === 0
      ? null
      : lowerIsBetter
        ? change < 0
        : change > 0

  return (
    <div className="comparison-card">
      <span>{label}</span>
      <strong>{formatValue(comparison.current)}</strong>
      <div
        className={`comparison-delta ${
          favorable === null ? "neutral" : favorable ? "positive" : "negative"
        }`}
      >
        {comparison.detailArchived ? "Previous detail archived" : change === null
          ? "No prior baseline"
          : `${change > 0 ? "+" : ""}${Math.round(change)}% vs previous`}
      </div>
      <small>{comparison.detailArchived ? "Daily app totals retained" : `Previous: ${formatValue(comparison.previous)}`}</small>
    </div>
  )
}

function formatHour(hour: number) {
  if (hour === 0) return "12 AM"
  if (hour === 12) return "12 PM"
  return `${hour > 12 ? hour - 12 : hour} ${hour >= 12 ? "PM" : "AM"}`
}

function formatHourWindow(hour: number) {
  const nextHour = (hour + 1) % 24
  const start = hour === 0 ? 12 : hour > 12 ? hour - 12 : hour
  const end = nextHour === 0 ? 12 : nextHour > 12 ? nextHour - 12 : nextHour
  if (hour === 11 || hour === 23) return `${formatHour(hour)}–${formatHour(nextHour)}`
  return `${start}–${end} ${hour >= 12 ? "PM" : "AM"}`
}

// Buckets are already calendar dates or hours in the report timezone.
// Parsing them as local timestamps would move ticks on a different machine.
const months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]

function bucketLabel(bucket: string) {
  const [date, hour] = bucket.split("T")
  if (hour !== undefined) return formatHour(Number(hour))
  const [, month, day] = date.split("-")
  return `${Number(day)} ${months[Number(month) - 1]}`
}

const axisTick = { fill: "var(--muted-foreground)", fontSize: 12 }
const chartMargin = { top: 44, right: 46, left: 10, bottom: 3 }

function MinutesAxis({ maximum }: { maximum: number }) {
  // Near a full day, use six-hour divisions instead of rounding the scale up to 1,600m.
  const fullDay = maximum > 20 * 60 && maximum <= 24 * 60
  return (
    <YAxis
      width="auto"
      domain={fullDay ? [0, 1440] : undefined}
      ticks={fullDay ? [0, 360, 720, 1080, 1440] : undefined}
      tick={axisTick}
      tickMargin={6}
      tickLine={false}
      axisLine={false}
      allowDecimals={false}
      tickFormatter={(value) => `${value}m`}
    />
  )
}

function TimeAxis({ minTickGap }: { minTickGap: number }) {
  return (
    <XAxis
      dataKey="bucket"
      tickFormatter={bucketLabel}
      tickLine={false}
      axisLine={false}
      interval="preserveStartEnd"
      height={44}
      tickMargin={12}
      minTickGap={minTickGap}
      tick={axisTick}
    />
  )
}

function ApplicationRankList({
  applications,
  totalMinutes,
}: {
  applications: RankedApplication[]
  totalMinutes: number
}) {
  if (applications.length === 0) {
    return (
      <div className="mini-empty-state">
        <strong>No applications here</strong>
        <span>Pick another active day from the chart.</span>
      </div>
    )
  }

  const maxMinutes = Math.max(1, ...applications.map((app) => app.minutes))

  return (
    <div className="top-app-list">
      {applications.slice(0, 5).map((app, index) => {
        const share =
          totalMinutes > 0 ? Math.round((app.minutes / totalMinutes) * 100) : 0
        return (
          <div className="top-app-row" key={`${app.appClass}-${app.windowTitle}`}>
            <span className="top-app-rank">{index + 1}</span>
            <div className="top-app-main">
              <div className="top-app-row-header">
                <strong title={app.windowTitle}>{app.windowTitle}</strong>
                <span>{formatDuration(app.minutes)}</span>
              </div>
              <div className="usage-bar inline" aria-hidden="true">
                <div
                  style={{
                    width: `${Math.max(5, (app.minutes / maxMinutes) * 100)}%`,
                  }}
                />
              </div>
              <small>
                {share}% of {formatDuration(totalMinutes)}
              </small>
            </div>
          </div>
        )
      })}
    </div>
  )
}

export function TimelineTopApplicationsPanel({
  applications,
  applicationMinutes,
  timeline,
  range,
  selectedPoint,
  onSelectPoint,
}: {
  applications: RankedApplication[]
  applicationMinutes: number
  timeline: TimelinePoint[]
  range: RangeKey
  selectedPoint?: TimelinePoint | null
  onSelectPoint?: (point: TimelinePoint | null) => void
}) {
  const [internalBucket, setInternalBucket] = useState<string | null>(null)
  const activePoint = selectedPoint === undefined
    ? timeline.find(point => point.bucket === internalBucket)
    : selectedPoint
  const isMultiDay = range !== "today"
  const visiblePoint = isMultiDay ? activePoint : null
  const visibleApplications = visiblePoint
    ? visiblePoint.topApplications
    : applications
  const totalMinutes = visiblePoint
    ? visiblePoint.minutes
    : applicationMinutes

  const selectPoint = (point: TimelinePoint | null) => {
    if (selectedPoint === undefined) {
      setInternalBucket(point?.bucket ?? null)
    }
    onSelectPoint?.(point)
  }

  const strip = useRef<HTMLDivElement>(null)
  const selectedDay = useRef<HTMLButtonElement>(null)
  const [edges, setEdges] = useState({ earlier: false, later: false })
  function updateEdges() {
    const el = strip.current
    if (!el) return
    const earlier = el.scrollLeft > 1
    const later = el.scrollLeft + el.clientWidth < el.scrollWidth - 1
    setEdges(prev => prev.earlier === earlier && prev.later === later ? prev : { earlier, later })
  }

  useLayoutEffect(() => {
    const el = strip.current
    if (!el) return
    function revealDay() {
      const button = selectedDay.current
      if (el && button) {
        // Restrict the scroll to the strip, so selecting a point keeps the chart in view.
        const bounds = el.getBoundingClientRect()
        const day = button.getBoundingClientRect()
        if (day.left < bounds.left || day.right > bounds.right) {
          el.scrollLeft += day.left - bounds.left - (bounds.width - day.width) / 2
        }
      }
      updateEdges()
    }
    revealDay()
    if (typeof ResizeObserver === "undefined") return
    const observer = new ResizeObserver(revealDay)
    observer.observe(el)
    return () => observer.disconnect()
  }, [range, visiblePoint?.bucket, timeline.length])

  function pageDays(direction: number) {
    const el = strip.current
    if (el) el.scrollLeft += direction * el.clientWidth * .8
  }

  return (
    <section className="panel top-applications-panel">
      <div className="panel-header compact">
        <div>
          <p className="eyebrow">Application mix</p>
          <h2>Top 5 applications</h2>
          <p>
            {visiblePoint
              ? `Showing ${bucketLabel(visiblePoint.bucket)}`
              : "Across the selected range"}
          </p>
        </div>
        {isMultiDay && (
          <div className="timeline-actions">
            {visiblePoint && (
              <button className="button secondary slim" type="button" onClick={() => selectPoint(null)}>
                Range
              </button>
            )}
            {(edges.earlier || edges.later) && <>
              <button type="button" className="button secondary" aria-label="Earlier days"
                disabled={!edges.earlier} onClick={() => pageDays(-1)}>‹</button>
              <button type="button" className="button secondary" aria-label="Later days"
                disabled={!edges.later} onClick={() => pageDays(1)}>›</button>
            </>}
          </div>
        )}
      </div>

      {isMultiDay ? (
        <div className="timeline-day-strip" ref={strip} onScroll={updateEdges} role="group" aria-label="Select day">
          {timeline.map((point) => (
            <button
              className={point.bucket === visiblePoint?.bucket ? "active" : ""}
              ref={point.bucket === visiblePoint?.bucket ? selectedDay : null}
              aria-pressed={point.bucket === visiblePoint?.bucket}
              disabled={point.minutes === 0}
              key={point.bucket}
              type="button"
              onClick={() => selectPoint(point)}
              aria-label={`Show ${bucketLabel(point.bucket)} top applications`}
            >
              <span>{bucketLabel(point.bucket)}</span>
              <strong>{formatDuration(point.minutes)}</strong>
            </button>
          ))}
        </div>
      ) : null}

      <ApplicationRankList
        applications={visibleApplications}
        totalMinutes={totalMinutes}
      />
    </section>
  )
}

function describeHour(cell: RhythmCell, focusEnabled: boolean) {
  const tracked = `${cell.dayLabel}, ${formatHour(cell.hour)}: ${formatDuration(cell.trackedMinutes)} tracked`
  return focusEnabled ? `${tracked}, ${formatDuration(cell.focusedMinutes)} focused` : tracked
}

function peakHour(cells: RhythmCell[], reportedWindow?: string | null) {
  const reported = reportedWindow?.match(/^(.+) · (\d{2}):00–\d{2}:00$/)
  let peak: RhythmCell | null = null
  for (const cell of cells) {
    if (cell.trackedMinutes <= 0) continue
    // Resolve ties with the report's own peak, including after a refresh.
    const matchesReport = reported && cell.dayLabel === reported[1] && cell.hour === Number(reported[2])
    if (!peak || cell.trackedMinutes > peak.trackedMinutes ||
      (matchesReport && cell.trackedMinutes === peak.trackedMinutes)) peak = cell
  }
  return peak
}

function highlightLabel(label: string | null) {
  if (!label) return "Not enough history"
  return label.replace(/^(\d+) (am|pm)$/i, clock => clock.toUpperCase())
    .replace(/^([A-Za-z]+) (\d{1,2})$/, "$2 $1")
}

export function RhythmRail({ cells, peak = peakHour(cells), focusEnabled = false }: {
  cells: RhythmCell[]
  peak?: RhythmCell | null
  focusEnabled?: boolean
}) {
  const byDay = new Map<number, { label: string; cells: typeof cells }>()
  for (const cell of cells) {
    const row = byDay.get(cell.dayIndex)
    if (row) {
      row.label = cell.dayLabel
      row.cells.push(cell)
    } else {
      byDay.set(cell.dayIndex, { label: cell.dayLabel, cells: [cell] })
    }
  }
  const rows = [...byDay.values()]
  const maxTracked = Math.max(1, peak?.trackedMinutes ?? 0)
  const [cursor, setCursor] = useState<{ row: number; column: number } | null>(null)
  const inspected = cursor && rows[cursor.row]?.cells[cursor.column]
  const selected = inspected ?? rows[0]?.cells[0]
  const detail = inspected ?? peak
  const today = rows.length === 1

  function navigate(event: KeyboardEvent<HTMLDivElement>) {
    if (event.altKey || event.metaKey || event.ctrlKey) return
    let { row, column } = cursor ?? { row: 0, column: 0 }
    switch (event.key) {
      case "ArrowLeft": column--; break
      case "ArrowRight": column++; break
      case "ArrowUp": row--; break
      case "ArrowDown": row++; break
      case "Home": column = 0; break
      case "End": column = rows[row].cells.length - 1; break
      default: return
    }
    event.preventDefault()
    event.currentTarget.querySelectorAll('[role="row"]')[row]
      ?.querySelectorAll<HTMLElement>('[role="gridcell"]')[column]?.focus()
  }

  return (
    <div className={today ? "rhythm-rail single-day" : "rhythm-rail"}>
      <div className="rhythm-rail-summary">
        <div>
          <span>Peak window</span>
          <strong>
            {peak
              ? formatHourWindow(peak.hour)
              : "Not enough activity"}
          </strong>
        </div>
        <div className="rhythm-scale" aria-label="Activity intensity scale">
          <span>Quiet</span>
          <i />
          <span>Active</span>
        </div>
      </div>
      <div className="rhythm-axis" aria-hidden="true">
        <span>12 AM</span>
        <span>6 AM</span>
        <span>12 PM</span>
        <span>6 PM</span>
      </div>
      <div
        className="rhythm-rows"
        role="grid"
        aria-label="Activity by hour. Use arrow keys to explore."
        onKeyDown={navigate}
      >
        {rows.map((row, rowIndex) => (
          <div className="rhythm-row" role="row" key={row.label}>
            <strong role="rowheader">{row.label}</strong>
            <div className="rhythm-band" role="presentation">
              {row.cells.map((cell, column) => {
                const strength = cell.trackedMinutes / maxTracked
                const label = describeHour(cell, focusEnabled)
                return (
                  <span
                    className="rhythm-segment"
                    key={`${cell.dayIndex}-${cell.hour}`}
                    role="gridcell"
                    aria-selected={cell === detail}
                    tabIndex={cell === selected ? 0 : -1}
                    onClick={event => event.currentTarget.focus()}
                    onFocus={() => setCursor({ row: rowIndex, column })}
                    aria-label={label}
                    title={label}
                    style={{
                      "--rhythm-strength": `${Math.round(
                        Math.max(0.035, strength) * 86
                      )}%`,
                      "--rhythm-height": `${Math.round(today ? strength * 100 : 34 + strength * 66)}%`,
                    } as CSSProperties}
                  />
                )
              })}
            </div>
          </div>
        ))}
      </div>
      {detail && (
        <div className="rhythm-detail">
          <strong>{detail === peak ? "Peak" : "Inspecting"}</strong>{" "}
          {describeHour(detail, focusEnabled)}
        </div>
      )}
    </div>
  )
}

function FocusQualityPanel({ quality, focusThresholdMinutes }: { quality: FocusQuality; focusThresholdMinutes: number }) {
  return (
    <section className="panel focus-quality-panel focus-quality-card">
      <div className="panel-header compact">
        <div>
          <p className="eyebrow">Attention continuity</p>
          <h2>Focus quality</h2>
          <p>
            Sessions of at least {focusThresholdMinutes} minutes count as focused.
          </p>
        </div>
        <div className="focus-score">
          <strong>{Math.round(quality.continuityPercent)}%</strong>
          <span>continuity</span>
        </div>
      </div>
      <div className="focus-stack">
        <Metric
          label="Focused time"
          value={formatDuration(quality.focusedMinutes)}
          detail="Inside qualifying focus blocks"
        />
        <Metric
          label="Longest block"
          value={formatDuration(
            quality.longestFocusedBlockMinutes
          )}
          detail="Best uninterrupted session"
        />
        <Metric
          label="Context switches"
          value={String(quality.contextSwitches)}
          detail={`${quality.switchesPerTrackedHour.toFixed(
            1
          )} per tracked hour`}
        />
      </div>
    </section>
  )
}

function samePlottedActivity(previous: TimelinePoint[], next: TimelinePoint[]) {
  return previous.length === next.length && previous.every((point, index) =>
    point.bucket === next[index].bucket && point.minutes === next[index].minutes
  )
}

function DaySelection({ timeline, onSelect }: {
  timeline: TimelinePoint[]
  onSelect: (bucket: string) => void
}) {
  const plot = usePlotArea()
  const bucketAt = useXAxisInverseScale()
  if (!plot || !bucketAt) return null

  // Touch and quick clicks can arrive before Recharts updates the hover tooltip.
  // Read the click on the current chart scale. The day buttons are the keyboard equivalent.
  return (
    <ZIndexLayer zIndex={DefaultZIndexes.activeDot + 1}>
      <rect {...plot} fill="transparent" cursor="pointer" aria-hidden="true"
        onClick={event => {
          const bounds = event.currentTarget.getBoundingClientRect()
          const bucket = bucketAt(plot.x + (event.clientX - bounds.left) * plot.width / bounds.width)
          const point = timeline.find(item => item.bucket === bucket)
          if (point && point.minutes > 0) onSelect(point.bucket)
        }}
      />
    </ZIndexLayer>
  )
}

const ActivityRhythmChart = memo(function ActivityRhythmChart({
  range,
  timeline,
  average,
  onSelectBucket,
}: {
  range: RangeKey
  timeline: TimelinePoint[]
  average: number
  onSelectBucket: (bucket: string) => void
}) {
  const peak = timeline.reduce<TimelinePoint | null>(
    (current, point) =>
      current === null || point.minutes > current.minutes ? point : current,
    null
  )

  return (
    <section className="chart-panel panel rhythm-panel">
      <div className="panel-header">
        <div>
          <p className="eyebrow">{range === "today" ? "Today by hour" : range === "7d" ? "Last 7 days" : "Last 30 days"}</p>
          <h2>Activity rhythm</h2>
          <p>{range === "today" ? "Tracked minutes per hour." : "Select a day to see its top applications."}</p>
        </div>
        <div className="chart-summary">
          <span>
            {range === "today"
              ? "Average per interval"
              : "Average active day"}
          </span>
          <strong>{formatDuration(average)}</strong>
        </div>
      </div>
      <div
        className="chart-frame"
        role="img"
        aria-label={`Activity rhythm line chart. Average ${formatDuration(average)}.${peak && peak.minutes > 0
          ? ` Peak ${formatDuration(peak.minutes)} at ${bucketLabel(peak.bucket)}.` : ""}`}
      >
        <ResponsiveContainer
          width="100%"
          height="100%"
          minWidth={0}
          initialDimension={{ width: 900, height: 336 }}
        >
          <AreaChart data={timeline} margin={chartMargin}>
            <defs>
              <linearGradient id="activityArea" x1="0" y1="0" x2="0" y2="1">
                <stop
                  offset="0%"
                  stopColor="var(--primary)"
                  stopOpacity={0.28}
                />
                <stop
                  offset="72%"
                  stopColor="var(--primary)"
                  stopOpacity={0.06}
                />
                <stop
                  offset="100%"
                  stopColor="var(--primary)"
                  stopOpacity={0}
                />
              </linearGradient>
            </defs>
            <CartesianGrid
              vertical={false}
              stroke="var(--border)"
              strokeDasharray="2 7"
            />
            <TimeAxis minTickGap={range === "30d" ? 34 : 24} />
            <MinutesAxis maximum={peak?.minutes ?? 0} />
            <ReferenceLine
              y={average}
              stroke="var(--signal)"
              strokeDasharray="5 6"
            />
            {peak && peak.minutes > 0 ? (
              <ReferenceDot
                x={peak.bucket}
                y={peak.minutes}
                r={5}
                fill="var(--card)"
                stroke="var(--primary)"
                strokeWidth={3}
                label={{
                  value: "Peak",
                  position: "top",
                  fill: "var(--foreground)",
                  fontSize: 11,
                  style: { textAnchor: peak === timeline[0] ? "start" : peak === timeline[timeline.length - 1] ? "end" : "middle" },
                }}
              />
            ) : null}
            <Tooltip
              cursor={{
                stroke: "var(--primary)",
                strokeOpacity: 0.24,
                strokeWidth: 1,
              }}
              content={<ActivityTooltip average={average} />}
            />
            <Area
              type="monotone"
              dataKey="minutes"
              stroke="var(--primary)"
              fill="url(#activityArea)"
              strokeWidth={3}
              activeDot={{
                r: 6,
                fill: "var(--card)",
                stroke: "var(--primary)",
                strokeWidth: 3,
              }}
              dot={false}
              isAnimationActive="auto"
              animationDuration={650}
            />
            {range !== "today" && <DaySelection timeline={timeline} onSelect={onSelectBucket} />}
          </AreaChart>
        </ResponsiveContainer>
      </div>
    </section>
  )
}, (previous, next) =>
  // Recharts animates new point references. Keep the chart when its values match.
  previous.range === next.range &&
  previous.average === next.average &&
  previous.onSelectBucket === next.onSelectBucket &&
  // The chart emits only the bucket. Overview reads rankings from the latest response.
  samePlottedActivity(previous.timeline, next.timeline)
)

export const OverviewPage = memo(function OverviewPage({
  range,
  refreshVersion,
  onOpenDataflow,
  onOpenSettings,
  mappingRules,
}: Omit<AnalyticsPageProps, "focusThresholdMinutes"> & { onOpenDataflow: () => void; onOpenSettings?: () => void }) {
  const scopeKey = JSON.stringify([range, mappingRules])
  const query = useDesktopQuery<OverviewData>(
    () => getOverview(range, mappingRules),
    [range, refreshVersion, mappingRules],
    scopeKey
  )
  const [selectedBucket, setSelectedBucket] = useState<string | null>(null)
  const selectedTimelinePoint = range === "today"
    ? null
    : query.data?.timeline.find((point) => point.bucket === selectedBucket && point.minutes > 0) ?? null

  useEffect(() => {
    if (!selectedTimelinePoint) {
      setSelectedBucket(null)
    }
  }, [selectedTimelinePoint])

  if (query.loading && !query.data) {
    return <DataPageSkeleton variant="overview" />
  }
  if (query.error && !query.data) {
    return <ErrorState message={query.error} />
  }
  if (!query.data || query.data.trackedMinutes === 0) {
    return (
      <EmptyState
        title="No activity yet"
        description={onOpenSettings
          ? "Try a longer date range or check that recording is enabled in Settings."
          : "Try a longer date range or check that the HyprTrack collector is running."}
      >
        {onOpenSettings && (
          <button type="button" className="button secondary" onClick={onOpenSettings}>
            Open Settings
          </button>
        )}
      </EmptyState>
    )
  }

  const data = query.data
  const topApplication = data.applications[0]
  const average = data.averageTrackedMinutes

  return (
    <div className="page-stack overview-layout" aria-busy={query.refreshing}>
      <RefreshStatus refreshing={query.refreshing} error={query.error} />
      <section className="hero-panel overview-hero">
        <div>
          <p className="eyebrow"><span className="hero-kicker-line" />{data.range.label}</p>
          <h2>Your screen time</h2>
          <p className="hero-copy">
            See when you were active and which apps you used most.
          </p>
        </div>
        <div className="hero-meta">
          <span className="hero-status"><i className="local-status-dot" />Latest activity</span>
          <strong>
            {data.latestSampleAt
              ? formatTimestamp(data.latestSampleAt, true)
              : "Unavailable"}
          </strong>
        </div>
      </section>

      <section className="metrics-grid overview-metrics">
        <Metric
          label="Tracked time"
          value={formatDuration(data.trackedMinutes)}
          detail="Time spent in your active windows"
        />
        <Metric
          label={range === "today" ? "Average tracked/hour" : "Average tracked/day"}
          value={formatDuration(average)}
          detail={range === "today" ? "Across elapsed hours today" : "Across days with recorded activity"}
        />
        <Metric
          label="Top application"
          value={topApplication
            ? <span className="overview-top-app" title={topApplication.windowTitle}>{topApplication.windowTitle}</span>
            : "None"}
          detail={
            topApplication
              ? `${formatDuration(topApplication.minutes)} tracked`
              : "No activity"
          }
        />
        <Metric
          label="Active streak"
          value={`${data.streakDays} ${data.streakDays === 1 ? "day" : "days"}`}
          detail="Consecutive days of activity"
        />
        <NetworkSummary range={range} refreshVersion={refreshVersion} onOpen={onOpenDataflow} />
      </section>

      <ActivityRhythmChart
        range={range}
        timeline={data.timeline}
        average={average}
        onSelectBucket={setSelectedBucket}
      />

      <div className="overview-insight-grid">
        <TimelineTopApplicationsPanel
          applications={data.applications}
          applicationMinutes={data.applicationMinutes}
          timeline={data.timeline}
          range={range}
          selectedPoint={selectedTimelinePoint}
          onSelectPoint={(point) => setSelectedBucket(point?.bucket ?? null)}
        />
      </div>
    </div>
  )
})

const FocusTrend = memo(function FocusTrend({ points }: { points: DailyInsightPoint[] }) {
  return (
    <section className="panel trend-panel">
      <div className="panel-header">
        <div>
          <p className="eyebrow">Continuity over time</p>
          <h2>Focus trend</h2>
          <p>Tracked time compared with qualifying focused time.</p>
        </div>
        <div className="chart-legend" aria-label="Chart legend">
          <span><i className="tracked" />Tracked</span>
          <span><i className="focused" />Focused</span>
        </div>
      </div>
      <div
        className="chart-frame insight-chart-frame"
        role="img"
        aria-label="Tracked and focused time trend chart"
      >
        <ResponsiveContainer
          width="100%"
          height="100%"
          minWidth={0}
          initialDimension={{ width: 900, height: 304 }}
        >
          <LineChart
            data={points}
            margin={{ ...chartMargin, top: 22 }}
          >
            <CartesianGrid
              vertical={false}
              stroke="var(--border)"
              strokeDasharray="2 7"
            />
            <TimeAxis minTickGap={32} />
            <MinutesAxis maximum={Math.max(0, ...points.map(point => point.trackedMinutes))} />
            <Tooltip content={<TrendTooltip />} />
            <Line
              type="monotone"
              dataKey="trackedMinutes"
              stroke="var(--muted-foreground)"
              strokeWidth={2}
              dot={false}
              activeDot={{ r: 5 }}
            />
            <Line
              type="monotone"
              dataKey="focusedMinutes"
              stroke="var(--primary)"
              strokeWidth={3}
              dot={false}
              activeDot={{ r: 6 }}
            />
          </LineChart>
        </ResponsiveContainer>
      </div>
    </section>
  )
}, (previous, next) =>
  previous.points.length === next.points.length &&
  previous.points.every((point, index) => {
    const nextPoint = next.points[index]
    return (
      point.bucket === nextPoint.bucket &&
      point.trackedMinutes === nextPoint.trackedMinutes &&
      point.focusedMinutes === nextPoint.focusedMinutes
    )
  })
)

export function InsightsPage({
  range,
  refreshVersion,
  focusThresholdMinutes,
  mappingRules,
}: AnalyticsPageProps) {
  const scopeKey = JSON.stringify([
    range,
    focusThresholdMinutes,
    mappingRules,
  ])
  const query = useDesktopQuery<InsightsData>(
    () => getInsights(range, focusThresholdMinutes, mappingRules),
    [range, refreshVersion, focusThresholdMinutes, mappingRules],
    scopeKey
  )

  if (query.loading && !query.data) {
    return <DataPageSkeleton variant="insights" />
  }
  if (query.error && !query.data) {
    return <ErrorState message={query.error} />
  }
  if (!query.data || query.data.comparisons.trackedMinutes.current === 0) {
    return (
      <EmptyState
        title="Not enough activity"
        description="Insights appear after activity has been recorded in this range."
      />
    )
  }

  const data = query.data
  const peak = peakHour(data.rhythm, data.highlights.peakWorkingWindow)
  const focusEnabled = focusThresholdMinutes !== null
  const trackedComparison =
    range === "today"
      ? data.comparisons.trackedMinutes
      : data.comparisons.averageTrackedMinutesPerActiveDay

  return (
    <div className="page-stack insights-layout" data-focus={focusEnabled} aria-busy={query.refreshing}>
      <RefreshStatus refreshing={query.refreshing} error={query.error} />
      <section className="hero-panel insights-hero">
        <div>
          <p className="eyebrow">{data.range.label}</p>
          <h2>Find your own rhythm.</h2>
          <p className="hero-copy">
            {focusEnabled
              ? "See when you focus and how your days compare."
              : "See when you use your computer most and how your days compare."}
          </p>
        </div>
        {focusEnabled && <div className="hero-meta">
          <span>Focus threshold</span>
          <strong>{focusThresholdMinutes} minutes</strong>
        </div>}
      </section>

      <section className="comparison-grid">
        <ComparisonCard
          label={trackedTimeComparisonLabel(range)}
          comparison={trackedComparison}
          formatValue={formatDuration}
        />
        {focusEnabled && <ComparisonCard
          label="Focus continuity"
          comparison={data.comparisons.focusContinuity}
          formatValue={(value) => `${Math.round(value)}%`}
        />}
        <ComparisonCard
          label="Average session"
          comparison={data.comparisons.averageSessionMinutes}
          formatValue={formatDuration}
        />
        <ComparisonCard
          label="Switches per hour"
          comparison={data.comparisons.switchesPerTrackedHour}
          formatValue={(value) => value.toFixed(1)}
          lowerIsBetter
        />
      </section>

      <div className="insights-focus-grid" data-range={range}>
        {focusEnabled && <FocusQualityPanel quality={data.focusQuality} focusThresholdMinutes={focusThresholdMinutes} />}
        <section className="panel heatmap-panel">
          <div className="panel-header">
            <div>
              <p className="eyebrow">{range === "today" ? "Today" : "Recurring windows"}</p>
              <h2>{range === "today" ? "Hourly rhythm" : "Weekly rhythm"}</h2>
              <p>{range !== "today" ? "Select an hour to see totals for that weekday."
                : focusEnabled ? "Select an hour for tracked and focused time." : "Select an hour to see tracked time."}</p>
            </div>
          </div>
          <RhythmRail key={range} cells={data.rhythm} peak={peak} focusEnabled={focusEnabled} />
        </section>
      </div>

      {focusEnabled && <FocusTrend points={data.dailyTrend} />}

      <section className="highlight-grid">
        <Metric
          label="Peak working window"
          value={peak ? `${peak.dayLabel} · ${formatHourWindow(peak.hour)}` : "Not enough history"}
          detail="Highest recurring tracked-time cell"
        />
        {focusEnabled && <Metric
          label="Strongest focus period"
          value={highlightLabel(data.highlights.strongestFocusDay)}
          detail="Most qualifying focus time"
        />}
        <Metric
          label="Most fragmented day"
          value={highlightLabel(data.highlights.mostFragmentedDay)}
          detail="Most context switches within five minutes"
        />
        {focusEnabled && <Metric
          label="Longest focus block"
          value={formatDuration(
            data.highlights.longestFocusedBlockMinutes
          )}
          detail={`At least ${focusThresholdMinutes} minutes`}
        />}
      </section>
    </div>
  )
}
