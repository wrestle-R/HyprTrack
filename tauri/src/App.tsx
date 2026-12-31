import { LoginRecording, hasLoginControl } from "./components/login-recording"
import { HistorySettings } from "./components/history-settings"
import { WrappedEntry } from "./components/wrapped"
import * as React from "react"
import {
  Activity01Icon,
  Idea01Icon,
  GridViewIcon,
  Home01Icon,
  InternetIcon,
  KeyboardIcon,
  MapsEditingIcon,
  Moon02Icon,
  RefreshIcon,
  Settings01Icon,
  Sun03Icon,
} from "@hugeicons/core-free-icons"
import { HugeiconsIcon } from "@hugeicons/react"
import { listen } from "@tauri-apps/api/event"

import "./App.css"
import "./themes.css"
import "./redesign.css"
import "./settings.css"
import { PomodoroTimer } from "./components/pomodoro-timer"
import { ThemeOptions, ThemePicker } from "./components/theme-picker"
import { changeAppearance } from "./lib/theme-transition"
import {
  InsightsPage,
  OverviewPage,
} from "./components/analytics-pages"
import {
  DataPageSkeleton,
  InlineListSkeleton,
  RefreshStatus,
} from "./components/data-loading"
import { HyprTrackMark } from "./components/hyprtrack-mark"
import { KeybindingsPage } from "./components/keybindings-page"
import { MappingsPage } from "./components/mappings-page"
import { DataflowPage } from "./components/dataflow-page"
import { UpdateControl, ReleaseNoticeDialog } from "./components/app-updates"
import { useReleaseNotice } from "./hooks/use-release-notice"
import { useAppUpdate, type AppUpdateState } from "./hooks/use-app-update"
import { useDesktopQuery } from "./hooks/use-desktop-query"
import {
  getActivity,
  getApplications,
} from "./lib/desktop-api"
import {
  getApplicationSource,
  getApplicationSourceLabel,
  type ApplicationSource,
} from "./lib/application-source"
import {
  shortcutFromKeyboardEvent,
  type ShortcutActionId,
} from "./lib/keybindings"
import type { MappingRule } from "./lib/mappings"
import {
  formatDuration,
  formatTimestamp,
} from "./lib/format"
import {
  FOCUS_THRESHOLD_OPTIONS,
  FONT_SIZE_PIXELS,
  getPreferencesSnapshot,
  getServerPreferencesSnapshot,
  SIDEBAR_WIDTH_PIXELS,
  subscribePreferences,
  writePreferences,
  type DesktopPreferences,
} from "./lib/preferences"
import type {
  ActivityData,
  ApplicationsData,
  DesktopPage,
  RangeKey,
} from "./lib/types"

const AUTO_REFRESH_INTERVAL_MS = 60_000

const PAGES: Array<{
  id: DesktopPage
  label: string
  icon: typeof Home01Icon
}> = [
  { id: "overview", label: "Overview", icon: Home01Icon },
  { id: "insights", label: "Insights", icon: Idea01Icon },
  { id: "applications", label: "Applications", icon: GridViewIcon },
  { id: "dataflow", label: "Dataflow", icon: InternetIcon },
  { id: "activity", label: "Activity", icon: Activity01Icon },
  { id: "mappings", label: "Mappings", icon: MapsEditingIcon },
  { id: "settings", label: "Settings", icon: Settings01Icon },
]

const KEYBINDINGS_PAGE = {
  id: "keybindings" as const,
  label: "Keybindings",
  icon: KeyboardIcon,
}

function useDesktopPreferences() {
  const preferences = React.useSyncExternalStore(
    subscribePreferences,
    getPreferencesSnapshot,
    getServerPreferencesSnapshot
  )

  const updatePreferences = React.useCallback(
    (
      update:
        | Partial<DesktopPreferences>
        | ((current: DesktopPreferences) => DesktopPreferences)
    ) => {
      const current = getPreferencesSnapshot()
      const next =
        typeof update === "function"
          ? update(current)
          : { ...current, ...update, version: 4 as const }
      const save = () => {
        const dark = next.theme === "dark" || (next.theme === "system" && window.matchMedia("(prefers-color-scheme: dark)").matches)
        document.documentElement.classList.toggle("dark", dark)
        document.documentElement.dataset.palette = next.colorTheme
        writePreferences(next)
      }
      if (next.theme !== current.theme || next.colorTheme !== current.colorTheme) changeAppearance(save)
      else save()
    },
    []
  )

  return { preferences, updatePreferences }
}

function useResolvedTheme(theme: DesktopPreferences["theme"]) {
  const [systemDark, setSystemDark] = React.useState(() =>
    window.matchMedia("(prefers-color-scheme: dark)").matches
  )

  React.useEffect(() => {
    const media = window.matchMedia("(prefers-color-scheme: dark)")
    const onChange = (event: MediaQueryListEvent) => setSystemDark(event.matches)
    media.addEventListener("change", onChange)
    return () => media.removeEventListener("change", onChange)
  }, [])

  return theme === "system" ? (systemDark ? "dark" : "light") : theme
}

function EmptyState({
  title,
  description,
}: {
  title: string
  description: string
}) {
  return (
    <div className="empty-state">
      <h3>{title}</h3>
      <p>{description}</p>
    </div>
  )
}

function LastHourCoverageBox({
  coverage,
}: {
  coverage: ActivityData["lastHourCoverage"]
}) {
  return (
    <section className="panel coverage-panel">
      <div className="panel-header">
        <div>
          <h2>Last 60 minutes</h2>
          <p>
            {formatTimestamp(coverage.windowStart, true)} to{" "}
            {formatTimestamp(coverage.windowEnd, true)}
          </p>
        </div>
        <span className="pill">{coverage.coveragePercent}% covered</span>
      </div>
      <div className="coverage-grid">
        <Metric
          label="Tracked"
          value={`${Math.round(coverage.trackedMinutes)} minutes tracked`}
          detail="Confirmed by saved last-seen checkpoints"
        />
        <Metric
          label="Untracked"
          value={`${Math.round(coverage.untrackedMinutes)} minutes untracked`}
          detail={hasLoginControl ? "Enable recording in Settings → General" : "No recorded collector coverage"}
        />
      </div>
    </section>
  )
}

function ErrorState({ message }: { message: string }) {
  return (
    <div className="error-state">
      <strong>Could not load data</strong>
      <p>{message}</p>
    </div>
  )
}

function Metric({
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

function RangeControl({
  range,
  onChange,
}: {
  range: RangeKey
  onChange: (range: RangeKey) => void
}) {
  return (
    <div className="segmented-control" aria-label="Dashboard date range">
      {(["today", "7d", "30d"] as const).map((option) => (
        <button
          key={option}
          className={range === option ? "active" : ""}
          aria-pressed={range === option}
          type="button"
          onClick={() => onChange(option)}
        >
          {option === "today" ? "Today" : option === "7d" ? "7 days" : "30 days"}
        </button>
      ))}
    </div>
  )
}

function AutoRefreshControl({
  enabled,
  onChange,
}: {
  enabled: boolean
  onChange: (enabled: boolean) => void
}) {
  const labelId = React.useId()

  return (
    <div className="auto-refresh-control">
      <span id={labelId}>
        <span aria-hidden="true" className="auto-refresh-label">
          Auto 1m
        </span>
        <span className="sr-only">Refresh dashboard every minute</span>
      </span>
      <label className="switch compact">
        <input
          type="checkbox"
          checked={enabled}
          onChange={(event) => onChange(event.currentTarget.checked)}
          aria-labelledby={labelId}
        />
        <span />
      </label>
    </div>
  )
}

function ThemeIconToggle({
  isDark,
  onToggle,
}: {
  isDark: boolean
  onToggle: () => void
}) {
  return (
    <button
      className="button icon-button theme-icon-button"
      type="button"
      aria-label={isDark ? "Use light theme" : "Use dark theme"}
      onClick={onToggle}
      title={isDark ? "Use light theme" : "Use dark theme"}
    >
      <span className="theme-icon-frame">
        <HugeiconsIcon
          key={isDark ? "sun" : "moon"}
          icon={isDark ? Sun03Icon : Moon02Icon}
          strokeWidth={1.8}
          className="theme-icon"
        />
      </span>
    </button>
  )
}

function ActivityPage({
  range,
  refreshVersion,
  compact,
  mappingRules,
}: {
  range: RangeKey
  refreshVersion: number
  compact: boolean
  mappingRules: MappingRule[]
}) {
  const [search, setSearch] = React.useState("")
  const deferredSearch = React.useDeferredValue(search)
  const [app, setApp] = React.useState("")
  const filterKey = `${range}\u0000${deferredSearch}\u0000${app}`
  const [pageState, setPageState] = React.useState({
    filterKey,
    page: 1,
  })
  const page = pageState.filterKey === filterKey ? pageState.page : 1
  const pageSize = 15
  const scopeKey = JSON.stringify([
    range,
    app,
    deferredSearch,
    page,
    pageSize,
    mappingRules,
  ])

  const query = useDesktopQuery<ActivityData>(
    () =>
      getActivity({
        range,
        app: app || undefined,
        search: deferredSearch || undefined,
        page,
        pageSize,
        mappingRules,
      }),
    [range, app, deferredSearch, page, refreshVersion, mappingRules],
    scopeKey
  )

  React.useEffect(() => {
    setPageState((current) =>
      current.filterKey === filterKey ? current : { filterKey, page: 1 }
    )
  }, [filterKey])

  if (query.loading && !query.data) {
    return <DataPageSkeleton variant="table" />
  }
  if (query.error && !query.data) {
    return <ErrorState message={query.error} />
  }
  if (!query.data) {
    return null
  }

  const totalPages = query.data.pagination.totalPages

  return (
    <div className="page-stack" aria-busy={query.refreshing}>
      <RefreshStatus refreshing={query.refreshing} error={query.error} />
      <LastHourCoverageBox coverage={query.data.lastHourCoverage} />
      <section className="panel filters-panel">
        <div className="panel-header">
          <div>
            <h2>Activity</h2>
            <p>A timeline of your apps, windows, and focus sessions.</p>
          </div>
          <span className="pill">{query.data.range.label}</span>
        </div>
        <div className="filters-row">
          <input
            className="input"
            value={search}
            onChange={(event) => setSearch(event.currentTarget.value)}
            placeholder="Search application class or title"
            aria-label="Search activity"
            data-page-search
          />
          <select
            className="select"
            aria-label="Filter by application"
            value={app}
            onChange={(event) => setApp(event.currentTarget.value)}
          >
            <option value="">All application classes</option>
            {query.data.appClasses.map((appClass) => (
              <option key={appClass} value={appClass}>
                {appClass}
              </option>
            ))}
          </select>
          <span className="subtle-copy">
            {query.data.pagination.totalItems} grouped{" "}
            {query.data.pagination.totalItems === 1 ? "session" : "sessions"}
          </span>
        </div>
      </section>

      {query.data.sessions.length === 0 ? (
        <EmptyState
          title="No matching sessions"
          description="Change the search, application filter, or date range."
        />
      ) : (
        <section className="panel">
          <div className="table-scroll">
          <table className={`data-table ${compact ? "compact" : ""}`}>
            <thead>
              <tr>
                <th>Window title</th>
                <th>Class</th>
                <th>Started</th>
                <th>Ended</th>
                <th>Duration</th>
                <th>Intervals</th>
              </tr>
            </thead>
            <tbody>
              {query.data.sessions.map((session) => (
                <tr
                  key={`${session.startAt}-${session.appClass}-${session.windowTitle}`}
                >
                  <td><strong>{session.windowTitle}</strong></td>
                  <td>{session.appClass}</td>
                  <td>{formatTimestamp(session.startAt, true)}</td>
                  <td>{formatTimestamp(session.endAt, true)}</td>
                  <td>{formatDuration(session.durationMinutes)}</td>
                  <td>{session.sampleCount}</td>
                </tr>
              ))}
            </tbody>
          </table>
          </div>
        </section>
      )}

      <div className="pager">
        <span>
          Page {query.data.pagination.page} of{" "}
          {query.data.pagination.totalPages}
        </span>
        <div className="pager-actions">
          <button
            className="button secondary"
            type="button"
            disabled={page <= 1}
            onClick={() =>
              setPageState((current) => ({
                filterKey,
                page: Math.max(1, current.page - 1),
              }))
            }
          >
            Previous
          </button>
          <button
            className="button secondary"
            type="button"
            disabled={page >= totalPages}
            onClick={() =>
              setPageState((current) => ({
                filterKey,
                page: Math.min(totalPages, current.page + 1),
              }))
            }
          >
            Next
          </button>
        </div>
      </div>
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
        <table className="data-table">
          <thead>
            <tr>
              <th>Rank</th>
              <th>Application</th>
              <th>Class</th>
              <th>Usage</th>
              <th>Sessions</th>
              <th>Last active</th>
            </tr>
          </thead>
          <tbody>
            {items.map((item, index) => (
              <tr key={`${item.appClass}-${item.windowTitle}`}>
                <td>{String(index + 1).padStart(2, "0")}</td>
                <td>
                  <strong>{item.windowTitle}</strong>
                  <div className="usage-bar inline">
                    <div style={{ width: `${item.share}%` }} />
                  </div>
                </td>
                <td>{item.appClass}</td>
                <td>
                  {formatDuration(item.minutes)} · {item.share}%
                </td>
                <td>{item.sessionCount}</td>
                <td>{formatTimestamp(item.lastSeen, true)}</td>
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

function ApplicationsPage({
  range,
  refreshVersion,
  mappingRules,
}: {
  range: RangeKey
  refreshVersion: number
  mappingRules: MappingRule[]
}) {
  const [search, setSearch] = React.useState("")
  const deferredSearch = React.useDeferredValue(search)
  const scopeKey = JSON.stringify([range, deferredSearch, mappingRules])
  const query = useDesktopQuery<ApplicationsData>(
    () => getApplications(range, mappingRules, deferredSearch || undefined),
    [range, deferredSearch, refreshVersion, mappingRules],
    scopeKey
  )

  if (query.loading && !query.data) {
    return <DataPageSkeleton variant="table" />
  }
  if (query.error && !query.data) {
    return <ErrorState message={query.error} />
  }
  if (!query.data) {
    return null
  }

  return (
    <div className="page-stack" aria-busy={query.refreshing}>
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
          <input
            className="input"
            value={search}
            onChange={(event) => setSearch(event.currentTarget.value)}
            placeholder="Search applications"
            aria-label="Search applications"
            data-page-search
          />
          <span className="subtle-copy">
            {query.data.items.length} normalized{" "}
            {query.data.items.length === 1 ? "label" : "labels"}
          </span>
        </div>
      </section>

      <ApplicationsTable items={query.data.items} />
    </div>
  )
}

type UpdatePreferences = ReturnType<typeof useDesktopPreferences>["updatePreferences"]

const ProductiveRow = React.memo(function ProductiveRow({
  application, checked, updatePreferences,
}: {
  application: ApplicationsData["items"][number]
  checked: boolean
  updatePreferences: UpdatePreferences
}) {
  const title = application.windowTitle
  return (
    <div className="toggle-row productive-app-row">
      <div className="productive-app-copy">
        <strong>{title}</strong>
        <p>{getApplicationSourceLabel(application.appClass)}</p>
      </div>
      <label className="switch">
        <input
          type="checkbox"
          aria-label={`Count ${title} as productive`}
          checked={checked}
          onChange={(event) => {
            const nextChecked = event.currentTarget.checked
            updatePreferences((current) => ({
              ...current,
              productiveTitles: nextChecked
                ? [...new Set([...current.productiveTitles, title])]
                : current.productiveTitles.filter((candidate) => candidate !== title),
            }))
          }}
        />
        <span />
      </label>
    </div>
  )
})

const ProductiveList = React.memo(function ProductiveList({
  items, refreshing, productiveTitles, updatePreferences,
}: {
  items: ApplicationsData["items"] | undefined
  refreshing: boolean
  productiveTitles: string[]
  updatePreferences: UpdatePreferences
}) {
  const selected = new Set(productiveTitles)
  return (
    <div className="toggle-list productive-app-list" aria-busy={refreshing}>
      {items?.map((application) => (
        <ProductiveRow
          key={`${application.appClass}-${application.windowTitle}`}
          application={application}
          checked={selected.has(application.windowTitle)}
          updatePreferences={updatePreferences}
        />
      ))}
    </div>
  )
})

function ProductiveSettings({preferences, updatePreferences}: {
  preferences: DesktopPreferences
  updatePreferences: UpdatePreferences
}) {
  const [applicationSource, setApplicationSource] =
    React.useState<ApplicationSource>("app")
  const applicationsScopeKey = JSON.stringify(preferences.mappingRules)
  const applications = useDesktopQuery<ApplicationsData>(
    () => getApplications("30d", preferences.mappingRules),
    [preferences.mappingRules],
    applicationsScopeKey
  )

  const [search, setSearch] = React.useState("")
  const items = React.useMemo(() => {
    const needle = search.trim().toLowerCase()
    return applications.data?.items.filter(item =>
      getApplicationSource(item.appClass) === applicationSource &&
      (!needle || item.windowTitle.toLowerCase().includes(needle) || item.appClass.toLowerCase().includes(needle))
    )
  }, [search, applications.data, applicationSource])
  return <section className="settings-section">
    <h2>Productive applications</h2>
    <p>Choose which labels count toward productive time. This list covers the last 30 days.</p>
    <div className="choice-row">
      <div className="setting-options" role="group" aria-label="Application source">
        {(["app", "browser"] as const).map(source => <button key={source} aria-pressed={applicationSource === source}
          onClick={() => {setApplicationSource(source); setSearch("")}}>{source === "app" ? "Apps" : "Browser"}</button>)}
      </div>
      <input className="input" type="search" data-page-search aria-label="Search productive applications"
        placeholder="Search by name" value={search} onChange={e => setSearch(e.target.value)}/>
    </div>
    {applications.loading && !applications.data ? <InlineListSkeleton /> :
      applications.error && !applications.data ? <ErrorState message={applications.error}/> :
      <>
        <RefreshStatus refreshing={applications.refreshing} error={applications.error}/>
        {items?.length ? <ProductiveList items={items} refreshing={applications.refreshing}
          productiveTitles={preferences.productiveTitles} updatePreferences={updatePreferences}/> :
          <p>{search ? "No matches. Try a different name." : "No activity in this category yet."}</p>}
      </>}
  </section>
}

function Choice<T extends string | number>({label, detail, options, value, onChange}: {
  label: string
  detail?: string
  options: readonly (readonly [T,string])[]
  value: T
  onChange: (next: T) => void
}) {
  return <div className="choice-row">
    <div><strong>{label}</strong>{detail && <p>{detail}</p>}</div>
    <div className="setting-options" role="group" aria-label={label}>
      {options.map(([key, name]) => <button type="button" key={key} aria-pressed={key === value}
        onClick={() => onChange(key)}>{name}</button>)}
    </div>
  </div>
}

function SettingsPage({preferences, updatePreferences, update}: {
  preferences: DesktopPreferences
  update: AppUpdateState
  updatePreferences: UpdatePreferences
}) {
  const sections = ["General", "Focus", "History", "Updates"] as const
  const [section, setSection] = React.useState<typeof sections[number]>("General")
  const [historyVisited, setHistoryVisited] = React.useState(false)
  return <div className="settings-page">
    <nav aria-label="Settings sections" className="settings-nav">
      {sections.map(name => <button key={name} aria-current={name === section ? "page" : undefined}
        onClick={() => {setSection(name); if(name === "History") setHistoryVisited(true)}}>{name}</button>)}
    </nav>
    {section === "General" && <>
      {hasLoginControl && <LoginRecording/>}
      <section className="settings-section">
        <h2>Appearance</h2>
        <Choice label="Display mode" options={[["system","System"],["light","Light"],["dark","Dark"]]}
          value={preferences.theme} onChange={theme => updatePreferences({theme})}/>
        <ThemeOptions value={preferences.colorTheme} onChange={colorTheme => updatePreferences({colorTheme})}/>
        <Choice label="Text size" options={[["small","Small"],["default","Default"],["large","Large"]]}
          value={preferences.fontSize} onChange={fontSize => updatePreferences({fontSize})}/>
        <Choice label="Sidebar width" options={[["narrow","Narrow"],["default","Default"],["wide","Wide"]]}
          value={preferences.sidebarWidth} onChange={sidebarWidth => updatePreferences({sidebarWidth})}/>
      </section>
      <section className="settings-section">
        <h2>Dashboard</h2>
        <Choice label="Default date range" detail="Used when you open HyprTrack."
          options={[["today","Today"],["7d","7 days"],["30d","30 days"]]} value={preferences.defaultRange}
          onChange={defaultRange => updatePreferences({defaultRange})}/>
      </section>
    </>}
    {section === "Focus" && <>
      <section className="settings-section">
        <h2>Focused time</h2>
        <Choice label="Minimum session length" detail="Shorter sessions still count toward screen time."
          options={FOCUS_THRESHOLD_OPTIONS.map(m => [m, m+"m"] as const)} value={preferences.focusThresholdMinutes}
          onChange={focusThresholdMinutes => updatePreferences({focusThresholdMinutes})}/>
      </section>
      <ProductiveSettings preferences={preferences} updatePreferences={updatePreferences}/>
    </>}
    {historyVisited && <div hidden={section !== "History"}><HistorySettings/></div>}
    {section === "Updates" && <section className="settings-section" aria-label="Version and updates">
      <UpdateControl update={update}/>
    </section>}
  </div>
}

function App() {
  const { preferences, updatePreferences } = useDesktopPreferences()
  const update = useAppUpdate()
  const releaseNotice = useReleaseNotice(update.infoLoaded ? update.info.version : null, update.info.hasExistingActivity ?? false)
  const [page, setPage] = React.useState<DesktopPage>("overview")
  const openDataflow = React.useCallback(() => setPage("dataflow"), [])
  const [rangeOverride, setRangeOverride] = React.useState<RangeKey | null>(null)
  const [refreshVersion, setRefreshVersion] = React.useState(0)
  const [refreshRequestedAt, setRefreshRequestedAt] =
    React.useState<Date | null>(null)
  const [autoRefreshEnabled, setAutoRefreshEnabled] = React.useState(true)
  const contentAreaRef = React.useRef<HTMLElement>(null)
  const range = rangeOverride ?? preferences.defaultRange
  const resolvedTheme = useResolvedTheme(preferences.theme)

  React.useEffect(() => {
    if (contentAreaRef.current) {
      contentAreaRef.current.scrollTop = 0
    }
  }, [page])

  React.useLayoutEffect(() => {
    document.documentElement.classList.toggle("dark", resolvedTheme === "dark")
    document.documentElement.dataset.palette = preferences.colorTheme
    document.documentElement.style.fontSize = FONT_SIZE_PIXELS[preferences.fontSize]
    document.documentElement.style.setProperty(
      "--desktop-sidebar-width",
      SIDEBAR_WIDTH_PIXELS[preferences.sidebarWidth]
    )
    return () => {
      document.documentElement.style.removeProperty("font-size")
      document.documentElement.style.removeProperty("--desktop-sidebar-width")
    }
  }, [preferences.fontSize, preferences.sidebarWidth, preferences.colorTheme, resolvedTheme])

  const requestRefresh = React.useCallback(() => {
    setRefreshRequestedAt(new Date())
    setRefreshVersion((version) => version + 1)
  }, [])

  React.useEffect(() => {
    // Returning to the app can emit a burst of focus events. Explicit refreshes
    // and the regular interval bypass this short coalescing window.
    let lastFocus = -Infinity
    const refreshVisible = () => {
      const now = performance.now()
      if (document.visibilityState === "hidden" || now - lastFocus < 1000) return
      lastFocus = now
      requestRefresh()
    }
    window.addEventListener("focus", refreshVisible)
    return () => window.removeEventListener("focus", refreshVisible)
  }, [requestRefresh])

  const runShortcutAction = React.useCallback(
    (action: ShortcutActionId) => {
      switch (action) {
        case "navigate.overview":
          setPage("overview")
          return
        case "navigate.applications":
          setPage("applications")
          return
        case "navigate.activity":
          setPage("activity")
          return
        case "navigate.mappings":
          setPage("mappings")
          return
        case "navigate.settings":
          setPage("settings")
          return
        case "navigate.keybindings":
          setPage("keybindings")
          return
        case "dashboard.refresh":
          requestRefresh()
          return
        case "theme.toggle":
          updatePreferences({
            theme: resolvedTheme === "dark" ? "light" : "dark",
          })
          return
        case "autoRefresh.toggle":
          setAutoRefreshEnabled((enabled) => !enabled)
          return
        case "range.today":
          setRangeOverride("today")
          return
        case "range.7d":
          setRangeOverride("7d")
          return
        case "range.30d":
          setRangeOverride("30d")
          return
        case "search.focus":
          window.requestAnimationFrame(() => {
            document
              .querySelector<HTMLInputElement>("[data-page-search]")
              ?.focus()
          })
      }
    },
    [requestRefresh, resolvedTheme, updatePreferences]
  )

  React.useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (
        document.activeElement?.getAttribute("data-shortcut-capture") === "true"
      ) {
        return
      }
      const shortcut = shortcutFromKeyboardEvent(event)
      if (!shortcut) {
        return
      }
      const binding = preferences.keybindings.find(
        (candidate) =>
          candidate.shortcut.toLocaleLowerCase() === shortcut.toLocaleLowerCase()
      )
      if (!binding) {
        return
      }
      event.preventDefault()
      runShortcutAction(binding.action)
    }

    window.addEventListener("keydown", onKeyDown)
    return () => window.removeEventListener("keydown", onKeyDown)
  }, [preferences.keybindings, runShortcutAction])

  React.useEffect(() => {
    let unlisten: (() => void) | undefined
    void listen("hyprtrack://refresh", () => {
      requestRefresh()
    }).then((cleanup) => {
      unlisten = cleanup
    })
    return () => {
      unlisten?.()
    }
  }, [requestRefresh])

  React.useEffect(() => {
    if (
      !autoRefreshEnabled ||
      !["overview", "insights", "applications", "activity", "dataflow"].includes(page)
    ) {
      return
    }

    const interval = window.setInterval(() => {
      if (document.visibilityState !== "hidden") requestRefresh()
    }, AUTO_REFRESH_INTERVAL_MS)
    return () => window.clearInterval(interval)
  }, [autoRefreshEnabled, page, requestRefresh])

  const pageTitle =
    PAGES.find((item) => item.id === page)?.label ??
    (page === "keybindings" ? KEYBINDINGS_PAGE.label : "HyprTrack")
  const isDataPage = [
    "overview",
    "insights",
    "applications",
    "activity",
    "dataflow",
  ].includes(page)

  return (
    <div className="desktop-shell">
      {releaseNotice.notice ? <ReleaseNoticeDialog notice={releaseNotice.notice} onDismiss={releaseNotice.dismiss} /> : null}
      <a className="skip-link" href="#main-content">Skip to content</a>
      <aside className="sidebar">
        <div className="brand-block">
          <HyprTrackMark className="brand-mark" title="HyprTrack" />
          <div>
            <strong>HyprTrack</strong>
          </div>
        </div>
        <nav className="nav-stack" aria-label="Primary navigation">
          <WrappedEntry />
          {PAGES.map((item) => (
            <button
              key={item.id}
              className={`nav-item ${page === item.id ? "active" : ""}`}
              type="button"
              onClick={() => setPage(item.id)}
              aria-label={item.label}
              aria-current={page === item.id ? "page" : undefined}
            >
              <HugeiconsIcon icon={item.icon} strokeWidth={1.8} />
              <strong>{item.label}</strong>
            </button>
          ))}
        </nav>
        <nav className="nav-stack utility-nav" aria-label="Utility navigation">
          <button
            className={`nav-item ${page === "keybindings" ? "active" : ""}`}
            type="button"
            onClick={() => setPage("keybindings")}
            aria-label="Keybindings"
            aria-current={page === "keybindings" ? "page" : undefined}
          >
            <HugeiconsIcon icon={KEYBINDINGS_PAGE.icon} strokeWidth={1.8} />
            <strong>Keybindings</strong>
          </button>
        </nav>
        <div className="sidebar-footer"><span className="local-status-dot" /><div><strong>Just on this device</strong><span>Private by default</span></div></div>
      </aside>

      <main className="workspace">
        <header className="topbar">
          <div className="page-heading"><span className="page-breadcrumb">Your workspace</span><h2>{pageTitle}</h2></div>
          <div className="topbar-actions">
            <UpdateControl update={update} compact />
            {isDataPage ? (
              <>
                <RangeControl range={range} onChange={setRangeOverride} />
                <AutoRefreshControl
                  enabled={autoRefreshEnabled}
                  onChange={setAutoRefreshEnabled}
                />
              </>
            ) : null}
            {isDataPage ? (
              <button
                className="button secondary header-button"
                type="button"
                onClick={requestRefresh}
                title={
                  refreshRequestedAt
                    ? `Last requested ${refreshRequestedAt.toLocaleTimeString()}`
                    : "Refresh dashboard data"
                }
              >
                <HugeiconsIcon
                  icon={RefreshIcon}
                  data-icon="inline-start"
                  strokeWidth={1.8}
                />
                <span className="header-button-label">Refresh</span>
              </button>
            ) : null}
            <PomodoroTimer />
            <ThemePicker value={preferences.colorTheme} onChange={(colorTheme) => updatePreferences({ colorTheme })} />
            <ThemeIconToggle
              isDark={resolvedTheme === "dark"}
              onToggle={() =>
                updatePreferences({
                  theme: resolvedTheme === "dark" ? "light" : "dark",
                })
              }
            />
          </div>
        </header>

        <section className="content-area" id="main-content" tabIndex={-1} ref={contentAreaRef}>
          {page === "dataflow" ? <DataflowPage range={range} refreshVersion={refreshVersion} /> : null}
          {page === "overview" ? (
            <OverviewPage
              range={range}
              refreshVersion={refreshVersion}
              onOpenDataflow={openDataflow}
              mappingRules={preferences.mappingRules}
            />
          ) : null}
          {page === "insights" ? (
            <InsightsPage
              range={range}
              refreshVersion={refreshVersion}
              focusThresholdMinutes={preferences.focusThresholdMinutes}
              mappingRules={preferences.mappingRules}
            />
          ) : null}
          {page === "activity" ? (
            <ActivityPage
              range={range}
              refreshVersion={refreshVersion}
              compact={preferences.tableDensity === "compact"}
              mappingRules={preferences.mappingRules}
            />
          ) : null}
          {page === "applications" ? (
            <ApplicationsPage
              range={range}
              refreshVersion={refreshVersion}
              mappingRules={preferences.mappingRules}
            />
          ) : null}
          {page === "mappings" ? (
            <MappingsPage
              rules={preferences.mappingRules}
              onSave={(mappingRules) => updatePreferences({ mappingRules })}
            />
          ) : null}
          {page === "settings" ? (
            <SettingsPage
              preferences={preferences}
              updatePreferences={updatePreferences}
              update={update}
            />
          ) : null}
          {page === "keybindings" ? (
            <KeybindingsPage
              bindings={preferences.keybindings}
              onSave={(keybindings) => updatePreferences({ keybindings })}
            />
          ) : null}
        </section>
      </main>
    </div>
  )
}

export default App
