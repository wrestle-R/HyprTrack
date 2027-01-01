mod analytics;
mod combined;
#[cfg(target_os = "linux")]
mod desktop_integration;
#[cfg(target_os = "macos")]
mod mac_login;
mod network;
mod snapshot;
mod storage;
mod updater;
#[cfg(windows)]
mod windows_login;
mod wrapped;

#[cfg(target_os = "linux")]
use std::fs;
use std::path::PathBuf;

use analytics::{
    read_activity, read_applications, read_insights, read_overview, ActivityData, ApplicationsData,
    InsightsData, MappingRule, OverviewData,
};
#[cfg(target_os = "linux")]
use desktop_integration::configure_appimage_desktop_integration;
use storage::{prepare_database, MigrationResult};
use tauri::{
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    AppHandle, Emitter, Manager, State, WindowEvent,
};

#[cfg(target_os = "linux")]
const COLLECTOR_SCRIPT_BYTES: &[u8] = include_bytes!("../../../collector/hyprtrack-monitor.py");
#[cfg(target_os = "linux")]
const COLLECTOR_SCRIPT_NAME: &str = "hyprtrack-monitor.py";
const COLLECTOR_DATABASE_NAME: &str = "hyprtrack.db";
#[cfg(target_os = "linux")]
macro_rules! companion {
    ($name:literal) => {
        ($name, include_bytes!(concat!("../../../collector/", $name)))
    };
}
#[cfg(target_os = "linux")]
const COLLECTOR_COMPANIONS: &[(&str, &[u8])] = &[
    companion!("hyprtrack_network.py"),
    companion!("network-schema.sql"),
    companion!("setup-network.sh"),
    companion!("linux_focus.py"),
    companion!("wayland_focus.py"),
    companion!("bridges/gnome/extension.js"),
    companion!("bridges/gnome/metadata.json"),
    companion!("bridges/plasma/metadata.json"),
    companion!("bridges/plasma/contents/code/main.js"),
];

struct AppState {
    database_path: PathBuf,
}

fn database_string(state: &AppState) -> String {
    state.database_path.to_string_lossy().into_owned()
}

// SQLite reads can take hundreds of milliseconds. Keep them off the window
// thread, but still run one at a time so rapid refreshes cannot multiply the
// number of open snapshots, page caches or blocking workers.
async fn read_report<T: Send + 'static>(
    read: impl FnOnce() -> Result<T, String> + Send + 'static,
) -> Result<T, String> {
    static QUEUE: tauri::async_runtime::Mutex<()> = tauri::async_runtime::Mutex::const_new(());
    let slot = QUEUE.lock().await;
    tauri::async_runtime::spawn_blocking(move || {
        let _slot = slot;
        read()
    })
    .await
    .map_err(|error| error.to_string())?
}

#[tauri::command]
async fn get_wrapped(state: State<'_, AppState>) -> Result<wrapped::Wrapped, String> {
    let database = database_string(&state);
    read_report(move || wrapped::read(&database).map_err(|e| e.to_string())).await
}

#[tauri::command]
async fn history_policy(
    mode: Option<String>,
    state: State<'_, AppState>,
) -> Result<String, String> {
    let path = database_string(&state);
    tauri::async_runtime::spawn_blocking(move || {
        let db = rusqlite::Connection::open_with_flags(
            path,
            rusqlite::OpenFlags::SQLITE_OPEN_READ_WRITE,
        )
        .map_err(|e| e.to_string())?;
        if let Some(value) = mode {
            db.execute("UPDATE history_policy SET mode=? WHERE id=1", [value])
                .map_err(|e| e.to_string())?;
        }
        db.query_row("SELECT mode FROM history_policy WHERE id=1", [], |row| {
            row.get::<_, String>(0)
        })
        .map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn get_overview(
    range: String,
    mapping_rules: Vec<MappingRule>,
    state: State<'_, AppState>,
) -> Result<OverviewData, String> {
    let database = database_string(&state);
    read_report(move || read_overview(&database, &range, &mapping_rules)).await
}

#[tauri::command]
async fn get_insights(
    range: String,
    focus_threshold_minutes: Option<f64>,
    mapping_rules: Vec<MappingRule>,
    state: State<'_, AppState>,
) -> Result<InsightsData, String> {
    let database = database_string(&state);
    read_report(move || read_insights(&database, &range, focus_threshold_minutes, &mapping_rules))
        .await
}

#[tauri::command]
async fn get_activity(
    range: String,
    page: usize,
    page_size: usize,
    app: Option<String>,
    search: Option<String>,
    mapping_rules: Vec<MappingRule>,
    state: State<'_, AppState>,
) -> Result<ActivityData, String> {
    let database = database_string(&state);
    read_report(move || {
        read_activity(
            &database,
            &range,
            app,
            search,
            page,
            page_size,
            &mapping_rules,
        )
    })
    .await
}

#[tauri::command]
async fn get_applications(
    range: String,
    search: Option<String>,
    mapping_rules: Vec<MappingRule>,
    state: State<'_, AppState>,
) -> Result<ApplicationsData, String> {
    let database = database_string(&state);
    read_report(move || read_applications(&database, &range, search, &mapping_rules)).await
}

#[tauri::command]
async fn get_network(
    range: String,
    state: State<'_, AppState>,
) -> Result<network::NetworkData, String> {
    let database = database_string(&state);
    read_report(move || network::read_network(&database, &range)).await
}

#[tauri::command]
async fn get_network_summary(
    range: String,
    state: State<'_, AppState>,
) -> Result<network::NetworkSummary, String> {
    let database = database_string(&state);
    read_report(move || network::read_network_summary(&database, &range)).await
}

#[tauri::command]
fn show_main_window(app: AppHandle) {
    show_main_window_impl(&app);
}

fn emit_refresh(app: &AppHandle) {
    let _ = app.emit("hyprtrack://refresh", ());
}

fn show_main_window_impl(app: &AppHandle) {
    if let Some(window) = app.get_webview_window("main") {
        let _ = window.unminimize();
        let _ = window.show();
        let _ = window.set_focus();
    }
}

const DASHBOARD_TRAY: &str = "dashboard";

fn hide_to_tray(app: &AppHandle) -> bool {
    let Some(tray) = app.tray_by_id(DASHBOARD_TRAY) else {
        return false;
    };
    // On Windows, build() can succeed even if Explorer rejected the icon.
    // Updating it confirms registration, including icons in the overflow menu.
    if cfg!(windows) {
        let Some(icon) = app.default_window_icon() else {
            return false;
        };
        if tray.set_icon(Some(icon.clone())).is_err() {
            return false;
        }
    }
    app.get_webview_window("main")
        .is_some_and(|window| window.hide().is_ok())
}

// libappindicator panics if it cannot load its shared library. Only try
// building a tray when the desktop can actually display one.
#[cfg(target_os = "linux")]
fn supports_tray() -> bool {
    use gtk::{gio, glib::variant::ToVariant};
    let has_host = std::env::var_os("HYPRLAND_INSTANCE_SIGNATURE").is_some()
        || gio::bus_get_sync(gio::BusType::Session, gio::Cancellable::NONE)
            .and_then(|bus| {
                bus.call_sync(
                    Some("org.freedesktop.DBus"),
                    "/org/freedesktop/DBus",
                    "org.freedesktop.DBus",
                    "NameHasOwner",
                    Some(&("org.kde.StatusNotifierWatcher",).to_variant()),
                    None,
                    gio::DBusCallFlags::NONE,
                    500,
                    gio::Cancellable::NONE,
                )
            })
            .ok()
            .and_then(|v| v.get::<(bool,)>())
            == Some((true,));
    has_host
        && ["libayatana-appindicator3.so.1", "libappindicator3.so.1"]
            .iter()
            .any(|name| {
                // SAFETY: load only the same system libraries as the tray backend.
                // No symbols or references escape this availability check.
                unsafe { libloading::Library::new(name) }.is_ok()
            })
}

#[cfg(any(target_os = "macos", windows))]
fn supports_tray() -> bool {
    true
}

fn build_tray(app: &AppHandle) -> tauri::Result<()> {
    let show = MenuItem::with_id(app, "show", "Show window", true, None::<&str>)?;
    let hide = MenuItem::with_id(app, "hide", "Hide window", true, None::<&str>)?;
    let refresh = MenuItem::with_id(app, "refresh", "Refresh data", true, None::<&str>)?;
    let quit_label = if cfg!(windows) {
        "Quit dashboard"
    } else {
        "Quit"
    };
    let quit = MenuItem::with_id(app, "quit", quit_label, true, None::<&str>)?;
    let menu = Menu::with_items(app, &[&show, &hide, &refresh, &quit])?;

    let mut tray_builder = TrayIconBuilder::with_id(DASHBOARD_TRAY)
        .menu(&menu)
        .show_menu_on_left_click(!cfg!(windows))
        .on_menu_event(|app, event| match event.id.as_ref() {
            "show" => show_main_window_impl(app),
            "hide" => {
                hide_to_tray(app);
            }
            "refresh" => emit_refresh(app),
            "quit" => app.exit(0),
            _ => {}
        });

    if let Some(icon) = app.default_window_icon().cloned() {
        tray_builder = tray_builder.icon(icon);
    } else if cfg!(windows) {
        return Err(tauri::Error::InvalidIcon(std::io::Error::other(
            "Missing dashboard tray icon",
        )));
    }
    if cfg!(windows) {
        tray_builder = tray_builder
            .tooltip("HyprTrack Desktop")
            .on_tray_icon_event(|tray, event| {
                if let TrayIconEvent::Click {
                    button: MouseButton::Left,
                    button_state: MouseButtonState::Up,
                    ..
                } = event
                {
                    show_main_window_impl(tray.app_handle());
                }
            });
    }
    tray_builder.build(app)?;
    Ok(())
}

#[cfg(any(target_os = "macos", windows))]
fn old_app_data_database_candidate() -> Option<PathBuf> {
    None
}

#[cfg(unix)]
fn home_dir() -> Result<PathBuf, String> {
    std::env::var_os("HOME")
        .map(PathBuf::from)
        .filter(|path| !path.as_os_str().is_empty())
        .ok_or_else(|| "HOME is unavailable; cannot resolve HyprTrack paths.".to_string())
}

#[cfg(target_os = "linux")]
fn collector_dir() -> Result<PathBuf, String> {
    Ok(home_dir()?.join(".local/bin/hyprtrack/collector"))
}

#[cfg(target_os = "linux")]
fn collector_script_path() -> Result<PathBuf, String> {
    Ok(collector_dir()?.join(COLLECTOR_SCRIPT_NAME))
}

fn collector_database_path() -> Result<PathBuf, String> {
    #[cfg(target_os = "macos")]
    let root = home_dir()?.join("Library/Application Support/com.hyprtrack.desktop");
    #[cfg(target_os = "linux")]
    let root = collector_dir()?;
    #[cfg(windows)]
    let root = std::env::var_os("LOCALAPPDATA")
        .map(PathBuf::from)
        .filter(|path| path.is_absolute())
        .ok_or("Windows local application data is unavailable.")?
        .join("com.hyprtrack.desktop");
    Ok(root.join(COLLECTOR_DATABASE_NAME))
}

#[cfg(target_os = "linux")]
fn old_app_data_database_candidate() -> Option<PathBuf> {
    if let Some(path) = std::env::var_os("HYPRTRACK_LEGACY_DB").map(PathBuf::from) {
        return path.is_file().then_some(path);
    }
    let data_home = std::env::var_os("XDG_DATA_HOME")
        .map(PathBuf::from)
        .unwrap_or_else(|| home_dir().unwrap_or_default().join(".local/share"));
    let candidate = data_home
        .join("com.hyprtrack.desktop")
        .join(COLLECTOR_DATABASE_NAME);
    candidate.is_file().then_some(candidate)
}

#[cfg(target_os = "linux")]
fn install_collector_script() -> Result<PathBuf, String> {
    let script_path = collector_script_path()?;
    let Some(parent) = script_path.parent() else {
        return Err("Unable to resolve HyprTrack collector directory.".into());
    };
    fs::create_dir_all(parent).map_err(|error| error.to_string())?;

    for (name, contents) in COLLECTOR_COMPANIONS {
        let path = parent.join(name);
        if let Some(dir) = path.parent() {
            fs::create_dir_all(dir).map_err(|error| error.to_string())?;
        }
        if fs::read(&path)
            .map(|existing| existing != *contents)
            .unwrap_or(true)
        {
            // Atomic replacement prevents a running worker reading a partial module/schema.
            let temporary = path.with_extension("new");
            fs::write(&temporary, contents).map_err(|error| error.to_string())?;
            fs::rename(&temporary, &path).map_err(|error| error.to_string())?;
        }
    }

    let needs_write = fs::read(&script_path)
        .map(|existing| existing != COLLECTOR_SCRIPT_BYTES)
        .unwrap_or(true);
    if needs_write {
        fs::write(&script_path, COLLECTOR_SCRIPT_BYTES).map_err(|error| error.to_string())?;
    }

    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;

        let mut permissions = fs::metadata(&script_path)
            .map_err(|error| error.to_string())?
            .permissions();
        if permissions.mode() & 0o7777 != 0o755 {
            permissions.set_mode(0o755);
            fs::set_permissions(&script_path, permissions).map_err(|error| error.to_string())?;
        }
    }

    Ok(script_path)
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    #[cfg(target_os = "linux")]
    if std::env::args_os().nth(1).as_deref() == Some(std::ffi::OsStr::new("--connect-login")) {
        combined::devices::run_at_login();
        return;
    }
    let app = tauri::Builder::default()
        .manage(combined::Connect::default())
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            show_main_window_impl(app);
        }))
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_notification::init())
        .setup(|app| {
            eprintln!(
                "HyprTrack Desktop v{} is running.",
                env!("CARGO_PKG_VERSION")
            );
            #[cfg(target_os = "linux")]
            {
                if let Err(error) = configure_appimage_desktop_integration() {
                    eprintln!("HyprTrack could not install its application launcher: {error}");
                }

                let collector_script = install_collector_script().map_err(std::io::Error::other)?;
                eprintln!(
                    "HyprTrack collector script is available at {}.",
                    collector_script.display()
                );
            }
            let database_path = collector_database_path().map_err(std::io::Error::other)?;
            let migration =
                prepare_database(&database_path, old_app_data_database_candidate().as_deref())
                    .map_err(std::io::Error::other)?;
            match migration {
                MigrationResult::Imported { rows } => {
                    eprintln!("HyprTrack imported {rows} legacy activity rows.");
                }
                MigrationResult::Created | MigrationResult::Existing => {}
            }

            app.manage(AppState { database_path });
            updater::start_background_checks(app.handle().clone());
            if supports_tray() {
                if let Err(error) = build_tray(app.handle()) {
                    eprintln!("HyprTrack could not create a tray icon: {error}");
                }
            }
            Ok(())
        })
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                if window.label() == "main" && hide_to_tray(window.app_handle()) {
                    api.prevent_close();
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            combined::devices::connect_manage,
            combined::connect_read,
            combined::connect_cancel,
            #[cfg(target_os = "macos")]
            mac_login::mac_login,
            #[cfg(windows)]
            windows_login::windows_login,
            get_wrapped,
            snapshot::copy_snapshot,
            snapshot::save_snapshot,
            history_policy,
            get_overview,
            get_insights,
            get_activity,
            get_applications,
            get_network,
            get_network_summary,
            updater::get_app_info,
            updater::check_app_update,
            updater::set_app_update_notifications,
            updater::install_app_update,
            show_main_window,
        ])
        .build(tauri::generate_context!())
        .expect("error while building HyprTrack Desktop");

    app.run(|_app, _event| {
        #[cfg(target_os = "macos")]
        if let tauri::RunEvent::Reopen { .. } = _event {
            show_main_window_impl(_app);
        }
    });
}
