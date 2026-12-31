import { useCallback, useEffect, useRef, useState } from "react"
import {
  checkAppUpdate, getAppInfo, installAppUpdate, setAppUpdateNotifications, subscribeUpdateAvailability,
  subscribeUpdateProgress, type AppInfo, type UpdateCheck, type UpdateProgress,
} from "../lib/app-update"
import packageInfo from "../../package.json"

export function useAppUpdate() {
  const [info, setInfo] = useState<AppInfo>({
    version: packageInfo.version, updateSupported: false, platform: "", updateNotificationsEnabled: null,
  })
  const [infoLoaded, setInfoLoaded] = useState(false)
  const [availableVersion, setAvailableVersion] = useState<string | null>(null)
  const [checking, setChecking] = useState(false)
  const [busy, setBusy] = useState(false)
  const [checked, setChecked] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [notificationSaving, setNotificationSaving] = useState(false)
  const [notificationError, setNotificationError] = useState<string | null>(null)
  const [progress, setProgress] = useState<UpdateProgress | null>(null)
  const mounted = useRef(false)
  const generation = useRef(0)
  const pending = useRef<Promise<void> | null>(null)
  const installing = useRef(false)
  const subscription = useRef<Promise<() => void> | null>(null)

  const applyCheck = useCallback((result: UpdateCheck) => {
    setAvailableVersion(result.availableVersion)
    setChecked(result.checked)
    setError(result.error)
  }, [])

  const runCheck = useCallback((force: boolean): Promise<void> => {
    if (installing.current) return Promise.resolve()
    if (pending.current) return pending.current
    const epoch = generation.current
    setChecking(true)
    const request = Promise.resolve().then(async () => {
      try {
        const result = await checkAppUpdate(force)
        if (result && mounted.current && generation.current === epoch) applyCheck(result)
      } catch (error) {
        if (mounted.current && generation.current === epoch) setError(String(error))
      } finally {
        if (mounted.current && generation.current === epoch) setChecking(false)
        if (pending.current === request) pending.current = null
      }
    })
    pending.current = request
    return request
  }, [applyCheck])

  const check = useCallback(() => runCheck(true), [runCheck])

  const setNotifications = useCallback(async (enabled: boolean) => {
    setNotificationSaving(true)
    setNotificationError(null)
    try {
      await setAppUpdateNotifications(enabled)
      if (mounted.current) setInfo((current) => ({ ...current, updateNotificationsEnabled: enabled }))
    } catch {
      if (mounted.current) setNotificationError("Could not save your update notification preference.")
    } finally {
      if (mounted.current) setNotificationSaving(false)
    }
  }, [])

  const install = useCallback(async () => {
    if (installing.current) return
    installing.current = true
    setBusy(true)
    setError(null)
    setProgress({ phase: "checking", downloaded: 0, total: null, version: null })
    // Prevent an older availability response overwriting installation state.
    generation.current++
    pending.current = null
    setChecking(false)
    let restarting = false
    try {
      await subscription.current
      const result = await installAppUpdate()
      if (!mounted.current) return
      if (result === "current") { setAvailableVersion(null); setProgress(null); setChecked(true) }
      if (result === "restarting") {
        restarting = true
        setProgress((current) => ({ phase: "restarting", downloaded: 0, total: null, version: current?.version ?? null }))
      }
    } catch (error) {
      if (mounted.current) { setError(String(error)); setProgress(null) }
    } finally {
      if (!restarting) {
        installing.current = false
        if (mounted.current) setBusy(false)
      }
    }
  }, [])

  useEffect(() => {
    mounted.current = true
    let active = true
    void getAppInfo().then((app) => {
      if (active && app) {
        setInfo(app)
        setInfoLoaded(true)
      }
    }).catch(() => undefined)
    const promise = subscribeUpdateProgress((event) => {
      if (active && installing.current) setProgress(event)
    })
    subscription.current = promise
    const availability = subscribeUpdateAvailability((result) => {
      if (active && !installing.current) applyCheck(result)
    })
    // Subscribe first, then read the native check result in case it completed before the webview loaded.
    void availability.catch(() => undefined).then(() => { if (active) void runCheck(false) })
    const checkWhenOnline = () => { void check() }
    window.addEventListener("online", checkWhenOnline)
    return () => {
      active = false
      mounted.current = false
      generation.current++
      pending.current = null
      window.removeEventListener("online", checkWhenOnline)
      void promise.then((dispose) => dispose()).catch(() => undefined)
      void availability.then((dispose) => dispose()).catch(() => undefined)
    }
  }, [applyCheck, check, runCheck])

  return {
    info, infoLoaded, availableVersion, checking, busy, checked, error, progress, check, install,
    notificationSaving, notificationError, setNotifications,
  }
}

export type AppUpdateState = ReturnType<typeof useAppUpdate>
