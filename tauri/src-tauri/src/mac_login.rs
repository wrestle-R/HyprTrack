use std::process::Command;
use tauri::Manager;

#[tauri::command]
pub async fn mac_login(app: tauri::AppHandle, action: String) -> Result<String, String> {
    if !matches!(action.as_str(), "status" | "enable" | "disable") {
        return Err("Unknown login action.".into());
    }
    let executable = app
        .path()
        .resource_dir()
        .map_err(|e| e.to_string())?
        .join("collector/hyprtrack-recorder");

    tauri::async_runtime::spawn_blocking(move || {
        let result = Command::new(executable)
            .args(["--login", &action])
            .output()
            .map_err(|_| "Cannot find the bundled recorder. Open the complete app in Applications.")?;
        if !result.status.success() {
            return Err("Check Login Items & Extensions in System Settings. Open HyprTrack from Applications and try again.".to_string());
        }
        let status = String::from_utf8_lossy(&result.stdout).trim().to_owned();
        if !matches!(status.as_str(), "enabled" | "disabled" | "repair") {
            return Err("The recorder returned an unknown status.".to_string());
        }
        Ok(status)
    })
    .await
    .map_err(|e| e.to_string())?
}
