import * as React from "react"
import { useDesktopQuery } from "../hooks/use-desktop-query"
import { getActivity, getApplications } from "../lib/desktop-api"
import { formatDate, formatDuration, formatTimestamp } from "../lib/format"
import type { MappingRule } from "../lib/mappings"
import type { ActivityData, ApplicationsData, RangeKey } from "../lib/types"
import { DataPageSkeleton, RefreshStatus } from "./data-loading"
import { hasLoginControl } from "./login-recording"
import { EmptyState, ErrorState, Metric } from "./analytics-pages"
import "./analytics-tables.css"

function ReportTime({ value, date = formatDate(value) }: { value: string; date?: string | null }) {
  return (
    <time dateTime={value}>
      {date && <>{date}, </>}
      <span className="report-clock">{formatTimestamp(value)}</span>
    </time>
  )
}

function TimeRange({ start, end }: { start: string; end: string }) {
  // Compare the displayed dates in IST, including when the source uses UTC.
  const firstDay = formatDate(start)
  const lastDay = formatDate(end)
  return (
    <>
      <ReportTime value={start} date={firstDay} /> –{" "}
      <ReportTime value={end} date={firstDay === lastDay ? null : lastDay} />
    </>
  )
}

function LastHourCoverageBox({
  coverage,
}: {
  coverage: ActivityData["lastHourCoverage"]
}) {
  const tracked = Math.round(coverage.trackedMinutes)
  const untracked = Math.round(coverage.untrackedMinutes)
  const missing = "Activity during untracked minutes is unknown." +
    (hasLoginControl ? " Check Record at login in Settings → General." : "")

  return (
    <section className="panel coverage-panel">
      <div className="panel-header">
        <div>
          <h2>Last 60 minutes</h2>
          <p>
            <TimeRange start={coverage.windowStart} end={coverage.windowEnd} />
          </p>
        </div>
        <span className="pill">{coverage.coveragePercent}% covered</span>
      </div>
      <details className="coverage-summary">
        <summary>{tracked} min tracked · {untracked} min untracked</summary>
        <p>Tracked minutes have saved checkpoints. {missing}</p>
      </details>
      <div className="coverage-grid">
        <Metric
          label="Tracked"
          value={`${tracked} minutes tracked`}
          detail="Confirmed by saved last-seen checkpoints"
        />
        <Metric
          label="Untracked"
          value={`${untracked} minutes untracked`}
          detail={missing}
        />
      </div>
    </section>
  )
}

type ReportProps = {
  range: RangeKey
  refreshVersion: number
  mappingRules: MappingRule[]
}

function SearchField({ label, value, onChange, inputRef }: {
  label: string
  value: string
  onChange: (value: string) => void
  inputRef: React.RefObject<HTMLInputElement | null>
}) {
  return (
    <input
      className="input"
      ref={inputRef}
      value={value}
      onChange={event => onChange(event.currentTarget.value)}
      onKeyDown={event => {
        if (event.key === "Escape" && value && !event.nativeEvent.isComposing) {
          event.preventDefault()
          event.stopPropagation()
          onChange("")
        }
      }}
      placeholder="Search"
      aria-description="Search by application class or title"
      aria-label={label}
      data-page-search
    />
  )
}

export function ActivityPage({
  range,
  refreshVersion,
  compact,
  mappingRules,
}: ReportProps & { compact: boolean }) {
  const searchRef = React.useRef<HTMLInputElement>(null)
  const resultsRef = React.useRef<HTMLElement>(null)
  const [search, setSearch] = React.useState("")
  const [app, setApp] = React.useState("")
  const [settledSearch, setSettledSearch] = React.useState("")
  const term = search.trim()
  const submitted = term ? settledSearch : ""
  React.useEffect(() => {
    if (!term) {
      setSettledSearch("")
      return
    }
    const timer = window.setTimeout(() => setSettledSearch(term), 180)
    return () => window.clearTimeout(timer)
  }, [term])

  const filterKey = JSON.stringify([range, app, submitted, mappingRules])
  const [pageState, setPageState] = React.useState({ filterKey, page: 1 })
  const page = pageState.filterKey === filterKey ? pageState.page : 1
  // Coverage and classes belong to the whole range. Retain those controls
  // while replacing only the sessions that belong to a different request.
  const query = useDesktopQuery(
    async () => ({
      filterKey,
      ...await getActivity({
        range, app: app || undefined, search: submitted || undefined,
        page, pageSize: 15, mappingRules,
      }),
    }),
    [range, app, submitted, page, refreshVersion, mappingRules],
    JSON.stringify([range, mappingRules])
  )
  const data = query.data
  const current = data?.filterKey === filterKey && data.pagination.page === page && submitted === term
  const lastPage = current ? data.pagination.totalPages : undefined

  React.useEffect(() => {
    if (pageState.filterKey !== filterKey || (lastPage && page > lastPage)) {
      setPageState({ filterKey, page: lastPage ? Math.min(page, lastPage) : 1 })
    }
  }, [filterKey, pageState.filterKey, page, lastPage])

  if (!data) {
    return query.error ? <ErrorState message={query.error} /> : <DataPageSkeleton variant="table" />
  }

  const { totalItems, totalPages } = data.pagination
  const ready = current && page <= totalPages
  const updating = query.refreshing || (!ready && !query.error)
  const goToPage = (page: number) => {
    setPageState({ filterKey, page })
    resultsRef.current?.focus()
    resultsRef.current?.scrollIntoView?.({ block: "start" })
  }
  const filtered = Boolean(term || app)
  const clearFilters = () => {
    setSearch("")
    setApp("")
    searchRef.current?.focus()
  }

  return (
    <div className="page-stack analytics-table-page" aria-busy={updating}>
      <LastHourCoverageBox coverage={data.lastHourCoverage} />
      <section className="panel filters-panel">
        <div className="panel-header">
          <div>
            <h2>Activity</h2>
            <p>See which apps and windows you used, in order.</p>
          </div>
          <span className="pill">{data.range.label}</span>
        </div>
        <div className="filters-row">
          <SearchField label="Search activity" value={search} onChange={setSearch} inputRef={searchRef} />
          <select
            className="select"
            aria-label="Filter by application"
            value={app}
            onChange={(event) => setApp(event.currentTarget.value)}
          >
            <option value="">All apps</option>
            {app && !data.appClasses.includes(app) && <option value={app}>{app}</option>}
            {data.appClasses.map((appClass) => (
              <option key={appClass} value={appClass}>
                {appClass}
              </option>
            ))}
          </select>
          {filtered && <button className="button secondary" type="button" onClick={clearFilters}>Clear filters</button>}
          <span className="subtle-copy" role="status">
            {updating ? "Updating…" : ready && `${totalItems} grouped ${totalItems === 1 ? "session" : "sessions"}`}
          </span>
        </div>
      </section>

      <RefreshStatus refreshing={false} error={query.error} />
      {ready && data.sessions.length === 0 ? (
        <EmptyState
          title={filtered ? "No matching sessions" : "No sessions recorded"}
          description={filtered ? "Clear the filters or try a different date range." : "Choose another date range to see earlier activity."}
        />
      ) : (
        <section className="panel activity-results" ref={resultsRef} tabIndex={-1} aria-label={`Activity results, page ${page}`}>
          {ready ? (
            <div className="table-scroll">
              <table className={`data-table ${compact ? "compact" : ""}`}>
                <thead>
                  <tr>
                    <th>Window title</th>
                    <th>Class</th>
                    <th>Time</th>
                    <th className="report-number">Duration</th>
                    <th className="report-number">Intervals</th>
                  </tr>
                </thead>
                <tbody>
                  {data.sessions.map((session, index) => (
                    <tr key={`${session.startAt}-${index}`}>
                      <td data-label="Window title"><strong>{session.windowTitle}</strong></td>
                      <td data-label="Class">{session.appClass}</td>
                      <td data-label="Time">
                        <TimeRange start={session.startAt} end={session.endAt} />
                      </td>
                      <td className="report-number" data-label="Duration">{formatDuration(session.durationMinutes)}</td>
                      <td className="report-number" data-label="Intervals">{session.sampleCount}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          ) : query.error ? (
            <p>Refresh to retry or change the filters.</p>
          ) : (
            <span className="skeleton-block skeleton-row" />
          )}
        </section>
      )}

      {totalPages > 1 && (
        <div className="pager">
          <span role="status">{ready && `Page ${page} of ${totalPages}`}</span>
          <div className="pager-actions">
            <button className="button secondary" type="button" disabled={!ready || page <= 1}
              onClick={() => goToPage(page - 1)}>
              Previous
            </button>
            <button className="button secondary" type="button" disabled={!ready || page >= totalPages}
              onClick={() => goToPage(page + 1)}>
              Next
            </button>
          </div>
        </div>
      )}
    </div>
  )
}

// Search keystrokes and refresh status can change while the results stay put.
const ApplicationsTable = React.memo(function ApplicationsTable({
  items,
}: {
  items: ApplicationsData["items"]
}) {
  return (
    <section className="panel full-width-panel">
      <div className="table-scroll">
        <table className="data-table ranked-applications">
          <thead>
            <tr>
              <th>Rank</th>
              <th>Application</th>
              <th>Class</th>
              <th className="report-number">Usage</th>
              <th>Sessions</th>
              <th>Last active</th>
            </tr>
          </thead>
          <tbody>
            {items.map((item, index) => (
              <tr key={JSON.stringify([item.appClass, item.windowTitle])}>
                <td data-label="Rank">{String(index + 1).padStart(2, "0")}</td>
                <td data-label="Application">
                  <strong>{item.windowTitle}</strong>
                  <div className="usage-bar inline">
                    <div style={{ width: `${item.share}%` }} />
                  </div>
                </td>
                <td data-label="Class">{item.appClass}</td>
                <td className="report-number" data-label="Usage">
                  {formatDuration(item.minutes)} · {item.share}%
                </td>
                {/* The report caps the session count at five. */}
                <td data-label="Sessions">{item.sessionCount === 5 ? "5+" : item.sessionCount}</td>
                <td data-label="Last active"><ReportTime value={item.lastSeen} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}, (previous, next) => previous.items === next.items || (
  previous.items.length === next.items.length && previous.items.every((item, index) => {
    const other = next.items[index]
    return item.appClass === other.appClass &&
      item.windowTitle === other.windowTitle &&
      item.minutes === other.minutes &&
      item.share === other.share &&
      item.sessionCount === other.sessionCount &&
      item.lastSeen === other.lastSeen
  })
))

const INITIAL_ROWS = 50

export function ApplicationsPage({ range, refreshVersion, mappingRules }: ReportProps) {
  const searchRef = React.useRef<HTMLInputElement>(null)
  const [search, setSearch] = React.useState("")
  const [limit, setLimit] = React.useState(INITIAL_ROWS)
  const term = React.useDeferredValue(search.trim().toLowerCase())
  const query = useDesktopQuery(
    () => getApplications(range, mappingRules),
    [range, refreshVersion, mappingRules],
    JSON.stringify([range, mappingRules])
  )
  // Applications already has the complete ranked report. Search its display
  // labels without regrouping sessions or recalculating the usage shares.
  const items = query.data?.items
  const matches = React.useMemo(() => {
    if (!items || !term) return items ?? []
    return items.filter(item =>
      item.appClass.toLowerCase().includes(term) || item.windowTitle.toLowerCase().includes(term)
    )
  }, [items, term])
  const visible = React.useMemo(() => matches.slice(0, limit), [matches, limit])
  function changeSearch(value: string) {
    setSearch(value)
    setLimit(INITIAL_ROWS)
  }

  if (!query.data) {
    return query.error ? <ErrorState message={query.error} /> : <DataPageSkeleton variant="table" />
  }
  const remaining = matches.length - visible.length
  const filtered = Boolean(term && items?.length)
  return (
    <div className="page-stack analytics-table-page" aria-busy={query.refreshing}>
      <RefreshStatus refreshing={query.refreshing} error={query.error} />
      <section className="panel filters-panel">
        <div className="panel-header">
          <div>
            <h2>Applications</h2>
            <p>The tools you spend time with, ranked by usage.</p>
          </div>
          <span className="pill">{query.data.range.label}</span>
        </div>
        <div className="filters-row">
          <SearchField label="Search applications" value={search} onChange={changeSearch} inputRef={searchRef} />
          {search && (
            <button className="button secondary" type="button" onClick={() => {
              changeSearch("")
              searchRef.current?.focus()
            }}>
              Clear search
            </button>
          )}
          <span className="subtle-copy" role="status">
            {remaining > 0 && `${visible.length} of `}{matches.length} {matches.length === 1 ? "application" : "applications"}
          </span>
        </div>
      </section>
      {visible.length ? <ApplicationsTable items={visible} /> : (
        <EmptyState
          title={filtered ? "No matching applications" : "No applications recorded"}
          description={filtered ? "Clear the search or try another class or title." : "Choose another date range to see earlier activity."}
        />
      )}
      {remaining > 0 && (
        <div className="pager">
          <span>Showing {visible.length} of {matches.length}</span>
          <div className="pager-actions">
            {remaining > INITIAL_ROWS && (
              <button className="button secondary" type="button" onClick={() => setLimit(limit + INITIAL_ROWS)}>
                Show {INITIAL_ROWS} more
              </button>
            )}
            <button className="button secondary" type="button" onClick={() => setLimit(Infinity)}>Show all</button>
          </div>
        </div>
      )}
    </div>
  )
}
