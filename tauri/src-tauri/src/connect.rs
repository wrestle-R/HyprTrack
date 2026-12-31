use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

const MISSING: &str = "Install HyprTrack Connect on this computer, then try again.";
const FAILED: &str = "Could not open HyprTrack Connect. Check your default browser and try again.";

#[cfg(target_os = "linux")]
fn installed_path() -> Result<PathBuf, &'static str> {
    // Never run from a temporary AppImage mount. The companion may stay
    // running or register itself at login after the dashboard exits.
    let home = crate::home_dir().map_err(|_| MISSING)?;
    let local = home.join(".local/bin/hyprtrack/hyprtrack-connect");
    if local.is_absolute() && local.is_file() {
        Ok(local)
    } else {
        Ok(PathBuf::from("/usr/bin/hyprtrack-connect"))
    }
}

#[cfg(any(target_os = "macos", windows))]
fn installed_path() -> Result<PathBuf, &'static str> {
    let desktop = std::env::current_exe().map_err(|_| MISSING)?;
    Ok(desktop.with_file_name(if cfg!(windows) {
        "hyprtrack-connect.exe"
    } else {
        "hyprtrack-connect"
    }))
}

fn launch(executable: &Path) -> Result<(), &'static str> {
    if !executable.is_absolute() || !executable.symlink_metadata().is_ok_and(|m| m.is_file()) {
        return Err(MISSING);
    }
    let mut command = Command::new(executable);
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.creation_flags(0x08000000); // CREATE_NO_WINDOW
    }
    // Only wait for the short-lived opener. Connect owns the service lifecycle
    // and passes the private setup URL directly to the user's browser.
    let status = command
        .arg("open")
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map_err(|_| FAILED)?;
    if status.success() {
        Ok(())
    } else {
        Err(FAILED)
    }
}

#[tauri::command]
pub async fn open_connect() -> Result<(), &'static str> {
    tauri::async_runtime::spawn_blocking(|| launch(&installed_path()?))
        .await
        .map_err(|_| FAILED)?
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_relative_and_missing_companions() {
        assert_eq!(launch(Path::new("hyprtrack-connect")), Err(MISSING));
        let dir = tempfile::tempdir().unwrap();
        assert_eq!(launch(&dir.path().join("absent")), Err(MISSING));
        assert_eq!(launch(dir.path()), Err(MISSING));
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn opens_only_the_installed_file_and_reports_launch_failure() {
        use std::fs;
        let dir = tempfile::tempdir().unwrap();
        let file = dir.path().join("HyprTrack Connect");
        std::os::unix::fs::symlink("/usr/bin/true", &file).unwrap();
        assert_eq!(launch(&file), Err(MISSING));
        fs::remove_file(&file).unwrap();
        // 'test' exits successfully for a single non-empty argument.
        fs::copy("/usr/bin/test", &file).unwrap();
        assert_eq!(launch(&file), Ok(()));
        fs::copy("/usr/bin/false", &file).unwrap();
        assert_eq!(launch(&file), Err(FAILED));
    }
}
