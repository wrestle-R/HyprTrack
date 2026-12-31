import { memo, useEffect, useState, type CSSProperties, type KeyboardEvent, type ReactNode } from "react"
import {
  Area,
  AreaChart,
  CartesianGrid,
  Line,
  LineChart,
  ReferenceDot,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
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
  value: string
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
      <span>{point.label}</span>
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
      <span>{point.label}</span>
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

function chartEventPoint(event: unknown): TimelinePoint | null {
  if (
    typeof event !== "object" ||
    event === null ||
    !("activePayload" in event)
  ) {
    return null
  }

  const activePayload = (event as { activePayload?: unknown }).activePayload
  if (!Array.isArray(activePayload)) {
    return null
  }

  const payload = activePayload[0] as { payload?: TimelinePoint } | undefined
  return payload?.payload ?? null
}

function compactTimelineLabel(label: string) {
  return label.split(" · ")[0] ?? label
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
                <strong>{app.windowTitle}</strong>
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
  const [internalPoint, setInternalPoint] = useState<TimelinePoint | null>(null)
  const activePoint = selectedPoint === undefined ? internalPoint : selectedPoint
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
      setInternalPoint(point)
    }
    onSelectPoint?.(point)
  }

  return (
    <section className="panel top-applications-panel">
      <div className="panel-header compact">
        <div>
          <p className="eyebrow">Application mix</p>
          <h2>Top 5 applications</h2>
          <p>
            {visiblePoint
              ? `Showing ${compactTimelineLabel(visiblePoint.label)}`
              : "Across the selected range"}
          </p>
        </div>
        {visiblePoint ? (
          <button
            className="button secondary slim"
            type="button"
            onClick={() => selectPoint(null)}
          >
            Range
          </button>
        ) : null}
      </div>

      {isMultiDay ? (
        <div className="timeline-day-strip" aria-label="Select day">
          {timeline.map((point) => (
            <button
              className={point.bucket === visiblePoint?.bucket ? "active" : ""}
              disabled={point.minutes === 0}
              key={point.bucket}
              type="button"
              onClick={() => selectPoint(point)}
              aria-label={`Show ${compactTimelineLabel(
                point.label
              )} top applications`}
            >
              <span>{compactTimelineLabel(point.label)}</span>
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

function describeHour(cell: InsightsData["rhythm"][number], focusEnabled: boolean) {
  const tracked = `${cell.dayLabel}, ${formatHour(cell.hour)}: ${formatDuration(cell.trackedMinutes)} tracked`
  return focusEnabled ? `${tracked}, ${formatDuration(cell.focusedMinutes)} focused` : tracked
}

export function RhythmRail({ cells, focusEnabled = false }: { cells: InsightsData["rhythm"]; focusEnabled?: boolean }) {
  const byDay = new Map<number, { label: string; cells: typeof cells }>()
  let peak: (typeof cells)[number] | null = null
  for (const cell of cells) {
    if (!peak || cell.trackedMinutes > peak.trackedMinutes) peak = cell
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
  const [cursor, setCursor] = useState({ row: 0, column: 0 })
  const [inspecting, setInspecting] = useState(false)
  const selected = rows[cursor.row]?.cells[cursor.column] ?? rows[0]?.cells[0]
  const detail = inspecting ? selected : peak
  const today = rows.length === 1

  function navigate(event: KeyboardEvent<HTMLDivElement>) {
    if (event.altKey || event.metaKey || event.ctrlKey) return
    let { row, column } = cursor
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
            {peak && peak.trackedMinutes > 0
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
        onBlur={event => {
          if (!event.currentTarget.contains(event.relatedTarget)) setInspecting(false)
        }}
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
                    tabIndex={cell === selected ? 0 : -1}
                    onClick={event => event.currentTarget.focus()}
                    onFocus={() => {
                      setCursor({ row: rowIndex, column })
                      setInspecting(true)
                    }}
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
        <div className="rhythm-detail" aria-hidden="true">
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
  const [animation, setAnimation] = useState({ timeline, enabled: true })
  if (animation.timeline !== timeline) {
    // The current bucket's time label can advance without its plotted value changing.
    setAnimation({ timeline, enabled: !samePlottedActivity(animation.timeline, timeline) })
  }

  const peak = timeline.reduce<TimelinePoint | null>(
    (current, point) =>
      current === null || point.minutes > current.minutes ? point : current,
    null
  )

  return (
    <section className="chart-panel panel rhythm-panel">
      <div className="panel-header">
        <div>
          <p className="eyebrow">The shape of your day</p>
          <h2>Activity rhythm</h2>
          <p>Tracked minutes across the selected range.</p>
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
        aria-label="Activity rhythm line chart"
      >
        <ResponsiveContainer
          width="100%"
          height="100%"
          minWidth={0}
          initialDimension={{ width: 900, height: 336 }}
        >
          <AreaChart
            data={timeline}
            margin={{ top: 28, right: 24, left: -12, bottom: 0 }}
            onClick={(event) => {
              if (range === "today") {
                return
              }
              const point = chartEventPoint(event)
              if (point && point.minutes > 0) {
                onSelectBucket(point.bucket)
              }
            }}
          >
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
            <XAxis
              dataKey="label"
              tickLine={false}
              axisLine={false}
              minTickGap={range === "30d" ? 34 : 24}
              tick={{ fill: "var(--muted-foreground)", fontSize: 12 }}
            />
            <YAxis
              tickLine={false}
              axisLine={false}
              width={44}
              tick={{ fill: "var(--muted-foreground)", fontSize: 12 }}
              tickFormatter={(value) => `${Math.round(value)}m`}
            />
            <ReferenceLine
              y={average}
              stroke="var(--signal)"
              strokeDasharray="5 6"
              label={{
                value: "Average",
                position: "insideTopRight",
                fill: "var(--muted-foreground)",
                fontSize: 11,
              }}
            />
            {peak && peak.minutes > 0 ? (
              <ReferenceDot
                x={peak.label}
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
              isAnimationActive={animation.enabled ? "auto" : false}
              animationDuration={650}
            />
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
  samePlottedActivity(previous.timeline, next.timeline) &&
  // The chart emits the bucket. Overview reads its rankings from the latest response.
  previous.timeline.every((point, index) => point.label === next.timeline[index].label)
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
    : query.data?.timeline.find((point) => point.bucket === selectedBucket) ?? null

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
          <h1>Your screen time</h1>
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
          value={topApplication?.windowTitle ?? "None"}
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
            margin={{ top: 16, right: 18, left: -12, bottom: 0 }}
          >
            <CartesianGrid
              vertical={false}
              stroke="var(--border)"
              strokeDasharray="2 7"
            />
            <XAxis
              dataKey="label"
              tickLine={false}
              axisLine={false}
              minTickGap={32}
              tick={{ fill: "var(--muted-foreground)", fontSize: 12 }}
            />
            <YAxis
              tickLine={false}
              axisLine={false}
              width={44}
              tick={{ fill: "var(--muted-foreground)", fontSize: 12 }}
              tickFormatter={(value) => `${Math.round(value)}m`}
            />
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
      point.label === nextPoint.label &&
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
  const focusEnabled = focusThresholdMinutes !== null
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
          <h1>Find your own rhythm.</h1>
          <p className="hero-copy">
            {focusEnabled
              ? "Notice when focus comes naturally, and how your days compare."
              : "Compare your screen time and see when you were most active."}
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
          <RhythmRail cells={data.rhythm} focusEnabled={focusEnabled} />
        </section>
      </div>

      {focusEnabled && <FocusTrend points={data.dailyTrend} />}

      <section className="highlight-grid">
        <Metric
          label="Peak working window"
          value={data.highlights.peakWorkingWindow ?? "Not enough history"}
          detail="Highest recurring tracked-time cell"
        />
        {focusEnabled && <Metric
          label="Strongest focus period"
          value={data.highlights.strongestFocusDay ?? "Not enough history"}
          detail="Most qualifying focus time"
        />}
        <Metric
          label="Most fragmented day"
          value={data.highlights.mostFragmentedDay ?? "Not enough history"}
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
