import { invoke } from "@tauri-apps/api/core"
import { listen } from "@tauri-apps/api/event"
import { openUrl } from "@tauri-apps/plugin-opener"

export type AppInfo = {
  version: string
  updateSupported: boolean
  hasExistingActivity?: boolean
  platform: string
  updateNotificationsEnabled: boolean | null
}
export type UpdateCheck = { availableVersion: string | null; checked: boolean; error: string | null }
export type UpdateProgress = {
  phase: "checking" | "downloading" | "installing" | "restarting" | "current"
  downloaded: number
  total: number | null
  version: string | null
}
export function getAppInfo() { return invoke<AppInfo>("get_app_info") }
export function checkAppUpdate(force: boolean) { return invoke<UpdateCheck>("check_app_update", { force }) }
export function installAppUpdate() { return invoke<string>("install_app_update") }
export function setAppUpdateNotifications(enabled: boolean) {
  return invoke<void>("set_app_update_notifications", { enabled })
}
export function subscribeUpdateAvailability(callback: (check: UpdateCheck) => void) {
  return listen<UpdateCheck>("hyprtrack://update-availability", (event) => callback(event.payload))
}
export function subscribeUpdateProgress(callback: (progress: UpdateProgress) => void) {
  return listen<UpdateProgress>("hyprtrack://update-progress", (event) => callback(event.payload))
}

export function openManualUpdates(platform: string) {
  const base = "https://gethyprtrack.vercel.app"
  switch (platform) {
    case "linux": return openUrl(`${base}/releases`)
    case "macos": return openUrl(`${base}/docs/mac`)
    case "windows": return openUrl(`${base}/docs/windows`)
    default: return Promise.reject(new Error("This platform has no update page."))
  }
}
