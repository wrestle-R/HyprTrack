import { CombinedOverview } from "./components/combined-overview"
import { ConnectSettings } from "./components/connect-settings"
import { LoginRecording, hasLoginControl } from "./components/login-recording"
import { HistorySettings } from "./components/history-settings"
import { WrappedEntry } from "./components/wrapped"
import * as React from "react"
import {
  Activity01Icon,
  ArrowRight01Icon,
  ComputerIcon,
  DownloadCircle01Icon,
  HistoryIcon,
  Idea01Icon,
  GridViewIcon,
  Home01Icon,
  InternetIcon,
  KeyboardIcon,
  MapsEditingIcon,
  Moon02Icon,
  RefreshIcon,
  Settings01Icon,
  SlidersHorizontalIcon,
  SmartPhone01Icon,
  Timer01Icon,
  Sun03Icon,
} from "@hugeicons/core-free-icons"
import { HugeiconsIcon } from "@hugeicons/react"
import { listen } from "@tauri-apps/api/event"

import "./App.css"
import "./redesign.css"
import "./settings.css"
import { PomodoroTimer } from "./components/pomodoro-timer"
import { cancelSavedPomodoro } from "./lib/pomodoro"
import { changeAppearance } from "./lib/theme-transition"
import {
  ErrorState,
  InsightsPage,
  OverviewPage,
} from "./components/analytics-pages"
import { ActivityPage, ApplicationsPage } from "./components/analytics-pages-tables"
import {
  InlineListSkeleton,
  RefreshStatus,
} from "./components/data-loading"
import { HyprTrackMark } from "./components/hyprtrack-mark"
import { LeaveEditorDialog, type EditorDraft } from "./components/editor-draft"
import { KeybindingsPage } from "./components/keybindings-page"
import { MappingsPage } from "./components/mappings-page"
import { DataflowPage } from "./components/dataflow-page"
import { UpdateControl, ReleaseNoticeDialog } from "./components/app-updates"
import { useReleaseNotice } from "./hooks/use-release-notice"
import { useAppUpdate, type AppUpdateState } from "./hooks/use-app-update"
import { useDesktopQuery } from "./hooks/use-desktop-query"
import { getApplications } from "./lib/desktop-api"
import {
  getApplicationSource,
  getApplicationSourceLabel,
  type ApplicationSource,
} from "./lib/application-source"
import {
  shortcutFromKeyboardEvent,
  type ShortcutActionId,
} from "./lib/keybindings"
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

function isDarkTheme(theme: DesktopPreferences["theme"]) {
  return theme === "dark" || (theme === "system" && window.matchMedia("(prefers-color-scheme: dark)").matches)
}

function toggleTheme(current: DesktopPreferences): DesktopPreferences {
  return { ...current, theme: isDarkTheme(current.theme) ? "light" : "dark" }
}

function useDesktopPreferences() {
  const preferences = React.useSyncExternalStore(
    subscribePreferences,
    getPreferencesSnapshot,
    getServerPreferencesSnapshot
  )

  // A view transition may defer its callback until the next frame. Keep
  // subsequent inputs in order even if a skipped transition calls back late.
  const pending = React.useRef<DesktopPreferences | null>(null)
  const updatePreferences = React.useCallback(
    (
      update:
        | Partial<DesktopPreferences>
        | ((current: DesktopPreferences) => DesktopPreferences)
    ) => {
      const current = pending.current ?? getPreferencesSnapshot()
      const next =
        typeof update === "function"
          ? update(current)
          : { ...current, ...update, version: 4 as const }
      pending.current = next
      const save = () => {
        if (pending.current !== next) return
        pending.current = null
        document.documentElement.classList.toggle("dark", isDarkTheme(next.theme))
        writePreferences(next)
      }
      if (next.theme !== current.theme) changeAppearance(save)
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

function moveNavigationFocus(event: React.KeyboardEvent<HTMLElement>) {
  if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey || event.defaultPrevented) return
  if (!(event.target instanceof HTMLButtonElement) || event.target.closest("dialog")) return
  const buttons = Array.from(event.currentTarget.querySelectorAll<HTMLButtonElement>(
    ":scope > nav > button, :scope > button"
  ))
  const index = buttons.indexOf(event.target)
  if (index < 0) return

  let next: number
  switch (event.key) {
    case "Home": next = 0; break
    case "End": next = buttons.length - 1; break
    case "ArrowLeft":
    case "ArrowUp": next = (index + buttons.length - 1) % buttons.length; break
    case "ArrowRight":
    case "ArrowDown": next = (index + 1) % buttons.length; break
    default: return
  }
  event.preventDefault()
  buttons[next].focus()
}

function RangeControl({
  range,
  onChange,
}: {
  range: RangeKey
  onChange: (range: RangeKey) => void
}) {
  return (
    <div className="segmented-control" role="group" aria-label="Dashboard date range" onKeyDown={moveNavigationFocus}>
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
  return (
    <label className="auto-refresh-control" title="Refresh dashboard every minute">
      <span className="auto-refresh-label" aria-hidden="true">Auto 1m</span>
      <span className="switch compact">
        <input
          type="checkbox"
          checked={enabled}
          onChange={(event) => onChange(event.currentTarget.checked)}
          aria-label="Refresh dashboard every minute"
        />
        <span />
      </span>
    </label>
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

type UpdatePreferences = ReturnType<typeof useDesktopPreferences>["updatePreferences"]

const ProductiveRow = React.memo(function ProductiveRow({
  application, checked, updatePreferences,
}: {
  application: ApplicationsData["items"][number]
  checked: boolean
  updatePreferences: UpdatePreferences
}) {
  const title = application.windowTitle
  const source = getApplicationSourceLabel(application.appClass)
  return (
    <label className="toggle-row productive-app-row">
      <span className="productive-app-copy">
        <strong>{title}</strong>
        <span>{source}</span>
      </span>
      <span className="switch">
        <input
          type="checkbox"
          aria-label={`Count ${title} as productive · ${source}`}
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
      </span>
    </label>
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
  const [retry, setRetry] = React.useState(0)
  const applicationsScopeKey = JSON.stringify(preferences.mappingRules)
  const applications = useDesktopQuery<ApplicationsData>(
    () => getApplications("30d", preferences.mappingRules),
    [preferences.mappingRules, retry],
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
  const emptyMessage = search.trim()
    ? "No matches. Try a different name."
    : applicationSource === "app"
      ? "Apps will appear here once HyprTrack records your activity."
      : "No browser activity recorded in the last 30 days."

  return <section className="settings-section">
    <h2>Productive applications</h2>
    <p>Choose which titles from the last 30 days count toward productive time. Matching titles share one setting across apps and browsers.</p>
    <div className="choice-row">
      <div className="setting-options" onKeyDown={moveNavigationFocus} role="group" aria-label="Application source">
        {(["app", "browser"] as const).map(source => <button key={source} aria-pressed={applicationSource === source}
          onClick={() => {setApplicationSource(source); setSearch("")}}>{source === "app" ? "Apps" : "Browser"}</button>)}
      </div>
      <input
        className="input"
        type="search"
        data-page-search
        aria-label="Search productive applications"
        placeholder={applicationSource === "app" ? "Search apps" : "Search sites"}
        value={search}
        onChange={event => setSearch(event.currentTarget.value)}
      />
    </div>
    {applications.loading && !applications.data ? <InlineListSkeleton /> :
      applications.error && !applications.data ? <>
        <ErrorState message={applications.error}/>
        <button type="button" className="button secondary" onClick={() => setRetry(n => n + 1)}>Retry</button>
      </> :
      <>
        <RefreshStatus refreshing={applications.refreshing} error={applications.error}/>
        {items?.length ? <ProductiveList items={items} refreshing={applications.refreshing}
          productiveTitles={preferences.productiveTitles} updatePreferences={updatePreferences}/> :
          <p role="status">{emptyMessage}</p>}
      </>}
  </section>
}

function Choice<T extends string | number>({label, detail, options, value, onChange}: {
  label: string
  detail?: string
  options: readonly (readonly [T, string, (typeof Home01Icon)?])[]
  value: T
  onChange: (next: T) => void
}) {
  return <div className="choice-row">
    <div><strong>{label}</strong>{detail && <p>{detail}</p>}</div>
    <div className="setting-options" onKeyDown={moveNavigationFocus} role="group" aria-label={label}>
      {options.map(([key, name, icon]) => <button type="button" key={key} aria-pressed={key === value}
        onClick={() => onChange(key)}>
        {icon && <HugeiconsIcon icon={icon} aria-hidden="true" strokeWidth={1.8}/>}
        {name}
      </button>)}
    </div>
  </div>
}

function nativeShell() {
  return "isTauri" in window && window.isTauri === true
}

const SETTINGS_SECTIONS = [
  { name: "General", icon: SlidersHorizontalIcon, detail: "Appearance and dashboard" },
  { name: "Focus", icon: Timer01Icon, detail: "Timer and productivity" },
  { name: "Devices", icon: SmartPhone01Icon, detail: "Phone connection" },
  { name: "History", icon: HistoryIcon, detail: "Storage and retention" },
  { name: "Updates", icon: DownloadCircle01Icon, detail: "Version and releases" },
] as const

function PhoneShortcut({ onConnect }: { onConnect: () => void }) {
  return <div className="phone-shortcut">
    <svg viewBox="0 0 76 56" fill="none" stroke="currentColor" strokeWidth="2.3"
      strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
      <path d="M45 40H8a5 5 0 0 1-5-5V10a5 5 0 0 1 5-5h45a5 5 0 0 1 5 5v3M30 40v9m-10 0h20"/>
      <rect x="51" y="19" width="22" height="34" rx="4"/>
      <path d="M60 48h4"/>
      <path className="device-pulse" d="M12 23h9l5-10 7 19 4-9h8m11 12h3l2-4 3 8 2-4h2"/>
    </svg>
    <div>
      <strong>Phone activity</strong>
      <p>See Android and desktop usage together in Overview.</p>
    </div>
    <button type="button" className="button secondary" onClick={onConnect}>
      Connect phone
      <HugeiconsIcon icon={ArrowRight01Icon} aria-hidden="true" strokeWidth={2}/>
    </button>
  </div>
}

function SettingsPage({preferences, updatePreferences, update, onViewPhone}: {
  onViewPhone: (id: string) => void
  preferences: DesktopPreferences
  update: AppUpdateState
  updatePreferences: UpdatePreferences
}) {
  const native = nativeShell()
  const [section, setSection] = React.useState<typeof SETTINGS_SECTIONS[number]["name"]>("General")
  const devicesRef = React.useRef<HTMLButtonElement>(null)
  const [historyVisited, setHistoryVisited] = React.useState(false)
  const settingsRef = React.useRef<HTMLDivElement>(null)
  React.useLayoutEffect(() => {
    const viewport = settingsRef.current?.closest(".content-area")
    if (viewport) viewport.scrollTop = 0
  }, [section])

  return <div className="settings-page" ref={settingsRef}>
    <nav aria-label="Settings sections" className="settings-nav" onKeyDown={moveNavigationFocus}>
      {SETTINGS_SECTIONS.filter(({ name }) => native || name !== "Devices").map(({ name, icon, detail }) =>
        <button type="button" key={name} ref={name === "Devices" ? devicesRef : undefined}
          aria-current={name === section ? "page" : undefined}
          onClick={() => {
            setSection(name)
            if (name === "History") setHistoryVisited(true)
          }}>
          <HugeiconsIcon icon={icon} aria-hidden="true" strokeWidth={1.8}/>
          <span>{name}<small aria-hidden="true">{detail}</small></span>
        </button>)}
    </nav>
    <div className="settings-panel">
      {section === "General" && <>
        {native && <PhoneShortcut onConnect={() => {
          setSection("Devices")
          devicesRef.current?.focus({ preventScroll: true })
        }}/>}
        {hasLoginControl && <LoginRecording/>}
        <section className="settings-section">
          <h2>Appearance</h2>
          <Choice label="Display mode" detail="System follows your desktop theme."
            options={[["system", "System", ComputerIcon], ["light", "Light", Sun03Icon], ["dark", "Dark", Moon02Icon]]}
            value={preferences.theme} onChange={theme => updatePreferences({theme})}/>
          <Choice label="Text size" detail={`Base text size is ${FONT_SIZE_PIXELS[preferences.fontSize]}.`} options={[["small","Small"],["default","Default"],["large","Large"]]}
            value={preferences.fontSize} onChange={fontSize => updatePreferences({fontSize})}/>
          <Choice label="Sidebar width" detail="Small windows use icons only." options={[["narrow","Narrow"],["default","Default"],["wide","Wide"]]}
            value={preferences.sidebarWidth} onChange={sidebarWidth => updatePreferences({sidebarWidth})}/>
        </section>
        <section className="settings-section">
          <h2>Dashboard</h2>
          <Choice label="Default date range" detail="Used when you open HyprTrack."
            options={[["today","Today"],["7d","7 days"],["30d","30 days"]]} value={preferences.defaultRange}
            onChange={defaultRange => updatePreferences({defaultRange})}/>
          <Choice label="Activity table spacing" options={[["comfortable","Comfortable"],["compact","Compact"]]}
            value={preferences.tableDensity} onChange={tableDensity => updatePreferences({tableDensity})}/>
        </section>
      </>}
      {section === "Focus" && <>
        <section className="settings-section">
          <h2>Focus</h2>
          <label className="toggle-row settings-toggle-row">
            <span>
              <strong id="focus-label">Enable Focus</strong>
              <span className="setting-detail" id="focus-detail">
                {preferences.focusEnabled
                  ? "Turning this off cancels the current timer and keeps your history."
                  : "Adds a Pomodoro timer to the toolbar and Focus stats to Insights."}
              </span>
            </span>
            <span className="switch">
              <input type="checkbox" checked={preferences.focusEnabled}
                aria-labelledby="focus-label" aria-describedby="focus-detail"
                onChange={event => updatePreferences({focusEnabled: event.currentTarget.checked})}/>
              <span />
            </span>
          </label>
          {preferences.focusEnabled && <Choice label="Focus threshold" detail="Sessions this long count as focused in Insights. The Pomodoro timer runs separately."
            options={FOCUS_THRESHOLD_OPTIONS.map(m => [m, m+"m"] as const)} value={preferences.focusThresholdMinutes}
            onChange={focusThresholdMinutes => updatePreferences({focusThresholdMinutes})}/>}
        </section>
        {preferences.focusEnabled && <ProductiveSettings preferences={preferences} updatePreferences={updatePreferences}/>}
      </>}
      {native && section === "Devices" && <ConnectSettings onViewPhone={onViewPhone}/>}
      {historyVisited && <div hidden={section !== "History"}><HistorySettings/></div>}
      {section === "Updates" && <section className="settings-section" aria-label="Version and updates">
        <h2>Updates</h2>
        <UpdateControl update={update}/>
      </section>}
    </div>
  </div>
}

function App({ externalSkipLink = false }: { externalSkipLink?: boolean } = {}) {
  const { preferences, updatePreferences } = useDesktopPreferences()
  React.useEffect(() => {
    if (!preferences.focusEnabled) cancelSavedPomodoro()
  }, [preferences.focusEnabled])
  const update = useAppUpdate()
  const releaseNotice = useReleaseNotice(update.infoLoaded ? update.info.version : null, update.info.hasExistingActivity ?? false)
  const [page, setPage] = React.useState<DesktopPage>("overview")
  const [destination, setDestination] = React.useState<DesktopPage | null>(null)
  const editor = React.useRef<EditorDraft>(null)
  const lastEditorFocus = React.useRef<HTMLElement | null>(null)
  const navigate = React.useCallback((next: DesktopPage) => {
    if (next === page) return
    if (editor.current?.dirty) setDestination(next)
    else setPage(next)
  }, [page])
  const [requestedPhone, setRequestedPhone] = React.useState<string>()
  const [rangeOverride, setRangeOverride] = React.useState<RangeKey | null>(null)
  const [refreshVersion, setRefreshVersion] = React.useState(0)
  const [refreshRequestedAt, setRefreshRequestedAt] =
    React.useState<Date | null>(null)
  const [autoRefreshEnabled, setAutoRefreshEnabled] = React.useState(true)
  const contentAreaRef = React.useRef<HTMLElement>(null)
  const openDataflow = React.useCallback(() => {
    setPage("dataflow")
    contentAreaRef.current?.focus({ preventScroll: true })
  }, [])
  const openSettings = React.useCallback(() => {
    setPage("settings")
    contentAreaRef.current?.focus({ preventScroll: true })
  }, [])
  const range = rangeOverride ?? preferences.defaultRange
  const resolvedTheme = useResolvedTheme(preferences.theme)

  React.useEffect(() => {
    if (page !== "overview") setRequestedPhone(undefined)
    if (contentAreaRef.current) {
      contentAreaRef.current.scrollTop = 0
    }
  }, [page])

  React.useLayoutEffect(() => {
    document.documentElement.classList.toggle("dark", resolvedTheme === "dark")
    document.documentElement.style.fontSize = FONT_SIZE_PIXELS[preferences.fontSize]
    document.documentElement.style.setProperty(
      "--desktop-sidebar-width",
      SIDEBAR_WIDTH_PIXELS[preferences.sidebarWidth]
    )
    return () => {
      document.documentElement.style.removeProperty("font-size")
      document.documentElement.style.removeProperty("--desktop-sidebar-width")
    }
  }, [preferences.fontSize, preferences.sidebarWidth, resolvedTheme])

  React.useLayoutEffect(() => {
    const active = document.activeElement
    if (active?.closest(".settings-page")) active.scrollIntoView?.({ block: "nearest" })
  }, [preferences.fontSize])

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
          navigate("overview")
          return
        case "navigate.applications":
          navigate("applications")
          return
        case "navigate.activity":
          navigate("activity")
          return
        case "navigate.mappings":
          navigate("mappings")
          return
        case "navigate.settings":
          navigate("settings")
          return
        case "navigate.keybindings":
          navigate("keybindings")
          return
        case "dashboard.refresh":
          requestRefresh()
          return
        case "theme.toggle":
          updatePreferences(toggleTheme)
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
    [navigate, requestRefresh, updatePreferences]
  )

  React.useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (
        event.defaultPrevented || event.isComposing ||
        document.activeElement?.getAttribute("data-shortcut-capture") === "true"
      ) {
        return
      }
      const shortcut = shortcutFromKeyboardEvent(event)
      if (!shortcut || document.querySelector("dialog[open], [aria-modal='true']")) {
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
    const subscription = listen("hyprtrack://refresh", requestRefresh)
    return () => {
      void subscription.then(unlisten => unlisten()).catch(() => undefined)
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

  function navigationButton(item: typeof PAGES[number]) {
    const shortcut = preferences.keybindings.find(binding => binding.action === "navigate." + item.id)?.shortcut
    return (
      <button
        key={item.id}
        className={`nav-item ${page === item.id ? "active" : ""}`}
        type="button"
        onClick={() => navigate(item.id)}
        aria-label={item.label}
        aria-current={page === item.id ? "page" : undefined}
        aria-keyshortcuts={shortcut ? shortcut.replace("Ctrl+", "Control+") : undefined}
        title={shortcut ? `${item.label} (${shortcut})` : item.label}
      >
        <HugeiconsIcon icon={item.icon} strokeWidth={1.8} aria-hidden="true" />
        <strong>{item.label}</strong>
      </button>
    )
  }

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
      {destination && <LeaveEditorDialog
        title={pageTitle}
        onKeep={() => {
          setDestination(null)
          const field = lastEditorFocus.current
          if (field?.isConnected) field.focus()
          else contentAreaRef.current?.focus({ preventScroll: true })
        }}
        onDiscard={() => {
          setDestination(null)
          setPage(destination)
        }}
        onSave={() => {
          setDestination(null)
          if (editor.current?.save()) setPage(destination)
        }}
      />}
      {releaseNotice.notice ? <ReleaseNoticeDialog notice={releaseNotice.notice} onDismiss={releaseNotice.dismiss} /> : null}
      {!externalSkipLink && <a className="skip-link" href="#main-content">Skip to content</a>}
      <aside className="sidebar" onKeyDown={moveNavigationFocus}>
        <div className="brand-block">
          <HyprTrackMark className="brand-mark" title="HyprTrack" />
          <div>
            <strong>HyprTrack</strong>
          </div>
        </div>
        <nav className="nav-stack" aria-label="Primary navigation">
          <WrappedEntry />
          {PAGES.map(navigationButton)}
        </nav>
        <nav className="nav-stack utility-nav" aria-label="Utility navigation">
          {navigationButton(KEYBINDINGS_PAGE)}
        </nav>
        <div className="sidebar-footer">
          <span className="local-status-dot" />
          <span>History stored on this device</span>
        </div>
      </aside>

      <main className="workspace">
        <header className="topbar">
          <div className="page-heading">
            <h1 aria-live="polite">{pageTitle}</h1>
            <UpdateControl update={update} compact />
          </div>
          {isDataPage && (
            <div className="dashboard-actions">
              <RangeControl range={range} onChange={setRangeOverride} />
              <AutoRefreshControl
                enabled={autoRefreshEnabled}
                onChange={setAutoRefreshEnabled}
              />
              <button
                className="button secondary header-button refresh-button"
                type="button"
                onClick={requestRefresh}
                aria-label="Refresh"
                title={refreshRequestedAt
                  ? `Refresh dashboard data. Last requested ${refreshRequestedAt.toLocaleTimeString()}`
                  : "Refresh dashboard data"}
              >
                <HugeiconsIcon
                  key={refreshVersion}
                  icon={RefreshIcon}
                  aria-hidden="true"
                  strokeWidth={1.8}
                />
                <span className="header-button-label">Refresh</span>
              </button>
            </div>
          )}
          <div className="topbar-actions">
            {preferences.focusEnabled && <PomodoroTimer />}
            <ThemeIconToggle
              isDark={resolvedTheme === "dark"}
              onToggle={() => updatePreferences(toggleTheme)}
            />
          </div>
        </header>

        <section className="content-area" id="main-content" aria-label={pageTitle} tabIndex={-1} ref={contentAreaRef}
          onFocusCapture={event => {
            if (editor.current) lastEditorFocus.current = event.target
          }}>
          <CombinedOverview enabled={nativeShell()} page={isDataPage ? page : undefined} active={isDataPage}
            initialPhone={requestedPhone} range={range} refreshVersion={refreshVersion}>
          {page === "dataflow" ? <DataflowPage range={range} refreshVersion={refreshVersion} /> : null}
          {page === "overview" ? (
              <OverviewPage
                range={range}
                refreshVersion={refreshVersion}
                onOpenDataflow={openDataflow}
                onOpenSettings={hasLoginControl ? openSettings : undefined}
                mappingRules={preferences.mappingRules}
              />
          ) : null}
          {page === "insights" ? (
            <InsightsPage
              range={range}
              refreshVersion={refreshVersion}
              focusThresholdMinutes={preferences.focusEnabled ? preferences.focusThresholdMinutes : null}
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
          </CombinedOverview>
          {page === "mappings" ? (
            <MappingsPage
              ref={editor}
              rules={preferences.mappingRules}
              onSave={(mappingRules) => updatePreferences({ mappingRules })}
            />
          ) : null}
          {page === "settings" ? (
            <SettingsPage
              onViewPhone={id => {
                setRequestedPhone(id)
                navigate("overview")
                contentAreaRef.current?.focus({ preventScroll: true })
              }}
              preferences={preferences}
              updatePreferences={updatePreferences}
              update={update}
            />
          ) : null}
          {page === "keybindings" ? (
            <KeybindingsPage
              ref={editor}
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
