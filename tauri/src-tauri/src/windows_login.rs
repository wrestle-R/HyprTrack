use std::process::Command;
use tauri::Manager;

// The windowless recorder reports status by exit code. Only expose these
// actions to the dashboard. Stop and resume belong to the installer.
#[tauri::command]
pub async fn windows_login(app: tauri::AppHandle, action: String) -> Result<String, String> {
    if !matches!(action.as_str(), "status" | "enable" | "disable" | "traffic") {
        return Err("Unknown login action.".into());
    }
    let recorder = app
        .path()
        .resource_dir()
        .map_err(|e| e.to_string())?
        .join("collector/hyprtrack-recorder.exe");

    tauri::async_runtime::spawn_blocking(move || {
        let result = Command::new(recorder)
            .args(["--login", &action])
            .status()
            .map_err(|_| "Could not start the recorder. Reinstall HyprTrack Desktop.")?;
        match (action.as_str(), result.code()) {
            ("traffic", Some(5)) => Err("Windows did not approve per-app usage. Adapter totals are still recording.".into()),
            ("traffic", Some(0)) => Ok("requested".into()),
            ("traffic", _) => Err("Could not connect to the recorder. Check Record at login in Settings and try again.".into()),
            ("disable", Some(0)) | ("status", Some(2)) => Ok("disabled".into()),
            ("status", Some(3)) => Ok("repair".into()),
            (_, Some(0)) => Ok("enabled".into()),
            _ => Err(
                "Check HyprTrack Recorder in Windows Settings → Apps → Startup, then retry.".into(),
            ),
        }
    })
    .await
    .map_err(|e| e.to_string())?
}
