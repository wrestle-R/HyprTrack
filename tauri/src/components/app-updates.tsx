import { useLayoutEffect, useMemo, useRef, useState } from "react"
import type { AppUpdateState } from "../hooks/use-app-update"
import { installedReleaseHistory, type ReleaseNotice } from "../hooks/use-release-notice"
import { openManualUpdates } from "../lib/app-update"
import "./app-updates.css"

function progressLabel(update: AppUpdateState) {
  const progress = update.progress
  if (progress?.phase === "downloading") {
    const percent = progress.total ? Math.min(100, Math.round(progress.downloaded / progress.total * 100)) : null
    return percent === null ? "Downloading…" : `Downloading ${percent}%`
  }
  return progress?.phase === "installing" ? "Verifying & installing…" : progress?.phase === "restarting" ? "Restarting…" : "Checking…"
}

export function UpdateControl({ update, compact = false }: { update: AppUpdateState; compact?: boolean }) {
  const [open, setOpen] = useState(false)
  const [showHistory, setShowHistory] = useState(false)
  const [linkError, setLinkError] = useState<string | null>(null)
  const history = useMemo(
    () => compact ? null : installedReleaseHistory(update.info.version),
    [compact, update.info.version]
  )
  if (compact && !update.availableVersion && !update.busy) return null
  const percent = update.progress?.total ? Math.min(100, Math.round(update.progress.downloaded / update.progress.total * 100)) : null
  const install = () => {
    if (update.info.updateSupported) {
      setOpen(true)
      void update.install()
      return
    }
    setLinkError(null)
    void openManualUpdates(update.info.platform).catch(() => {
      setOpen(true)
      setLinkError("Could not open the HyprTrack update page.")
    })
  }
  const updateError = update.busy || update.checking ? null : linkError ?? update.error
  const status = <div className={compact ? "app-update-popover" : "app-update-status"}
    role={updateError ? "alert" : "status"}>
    {update.busy ? <>
      <strong>{progressLabel(update)}</strong>
      <p>Your usage database and preferences stay in place.</p>
      <div className={`app-update-track ${percent === null ? "indeterminate" : ""}`} role="progressbar"
        aria-label="App update progress" aria-valuemin={0} aria-valuemax={100} aria-valuenow={percent ?? undefined}>
        <span style={{ width: `${percent ?? 35}%` }} />
      </div>
    </> : <p>{updateError || (update.checking ? "Checking for updates…"
      : update.availableVersion ? `Version ${update.availableVersion} is available.`
      : update.checked ? "You have the latest published version."
      : "HyprTrack checks for updates while it runs.")}</p>}
    {compact && !update.busy && <button className="button secondary" type="button" onClick={() => setOpen(false)}>Close</button>}
  </div>
  const updateLabel = update.info.updateSupported ? `Update to v${update.availableVersion}` : `Update available · v${update.availableVersion}`
  return <div className={compact ? "app-update-control" : "app-update-settings"}>
    {compact ? <button className="button primary header-button" type="button" disabled={update.busy || !update.infoLoaded} aria-busy={update.busy} onClick={install}>{update.busy ? progressLabel(update) : updateLabel}</button> : <>
      <div className="app-version-line"><strong>HyprTrack Desktop</strong><span className="pill">v{update.info.version}</span></div>
      {status}
      <div className="app-update-actions">
        <button className="button secondary" type="button" disabled={update.checking || update.busy} onClick={() => {
          setLinkError(null)
          void update.check()
        }}>{update.checking ? "Checking…" : updateError ? "Retry check" : "Check for updates"}</button>
        {history && <button className="button secondary" type="button" onClick={() => setShowHistory(true)}>Release history</button>}
        {update.availableVersion ? <button className="button primary" type="button" disabled={update.busy || !update.infoLoaded} onClick={install}>{update.busy ? progressLabel(update) : update.info.updateSupported ? "Install & restart" : "Get update"}</button> : null}
      </div>
      <label className="app-update-notifications">
        <span>Desktop update notifications</span>
        <span className="switch compact">
          <input type="checkbox" checked={update.info.updateNotificationsEnabled ?? false}
            disabled={update.notificationSaving || update.info.updateNotificationsEnabled === null}
            onChange={(event) => void update.setNotifications(event.currentTarget.checked)} />
          <span />
        </span>
      </label>
      {update.notificationError && <p role="alert">{update.notificationError}</p>}
      {update.infoLoaded && update.info.updateNotificationsEnabled === null && <p>Update notification preferences are unavailable.</p>}
    </>}
    {showHistory && history && <ReleaseNoticeDialog notice={history} history onDismiss={() => setShowHistory(false)} />}
    {compact && open && (update.busy || updateError) ? status : null}
  </div>
}

export function ReleaseNoticeDialog({ notice, history = false, onDismiss }: { notice: ReleaseNotice; history?: boolean; onDismiss: () => void }) {
  const releaseDate = useMemo(() => new Intl.DateTimeFormat("en-IN", { day: "numeric", month: "long", year: "numeric", timeZone: "Asia/Kolkata" }), [])
  const dialog = useRef<HTMLDialogElement>(null)
  const header = useRef<HTMLDivElement>(null)
  useLayoutEffect(() => {
    const element = dialog.current
    element?.showModal()
    header.current?.focus()
    return () => element?.close()
  }, [])
  return <dialog ref={dialog} className="release-notice" aria-labelledby="release-notice-title" onCancel={(event) => { event.preventDefault(); onDismiss() }}>
    <div ref={header} className="release-notice-header" tabIndex={-1}><p className="eyebrow">{history ? "Installed" : "Updated to"} v{notice.version}</p><h1 id="release-notice-title">{history ? "Release history" : "What’s new in HyprTrack"}</h1>
      {!history && <p>{notice.previousVersion ? `Changes since v${notice.previousVersion}.` : "Here’s what changed in this release."} {notice.releases.length > 1 ? `${notice.releases.length} updates included.` : ""}</p>}</div>
    <div className="release-notice-content">{notice.releases.map(release => <article className="release-entry" key={release.version}>
      <div className="release-entry-meta"><span className="pill">v{release.version}</span><time dateTime={release.date}>{releaseDate.format(new Date(`${release.date}T00:00:00+05:30`))}</time></div>
      <h2>{release.title}</h2><ul>{release.highlights.map(highlight => <li key={highlight}>{highlight}</li>)}</ul>
    </article>)}</div>
    <div className="release-notice-footer">{!history && <span>Find these notes again in Settings.</span>}<button className="button primary" type="button" onClick={onDismiss}>{history ? "Close" : "Continue to HyprTrack"}</button></div>
  </dialog>
}
