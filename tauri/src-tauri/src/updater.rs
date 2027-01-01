use semver::Version;
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::fs;
use std::io;
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter, Manager};
use tauri_plugin_notification::{NotificationExt, PermissionState};
use tauri_plugin_updater::UpdaterExt;

const MANUAL_FEED: &str = "https://gethyprtrack.vercel.app/updates.json";
const MAX_FEED_BYTES: usize = 8192;
const CHECK_INTERVAL: Duration = Duration::from_secs(10 * 60);
const FIRST_RETRY: Duration = Duration::from_secs(60);
const CHECK_ERROR: &str = "Could not check for updates. Check your connection and try again.";
const NOTIFICATION_SETTINGS_ERROR: &str = "Could not save your update notification preference.";

static INSTALLING: AtomicBool = AtomicBool::new(false);

#[derive(Default)]
struct AppUpdates {
    check: tokio::sync::Mutex<CheckState>,
    preferences: Mutex<()>,
    reschedule: tokio::sync::Notify,
}

#[derive(Clone, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateCheck {
    available_version: Option<String>,
    checked: bool,
    error: Option<&'static str>,
}

#[derive(Default)]
struct CheckState {
    result: UpdateCheck,
    finished_at: Option<Instant>,
    delay: Duration,
}

impl CheckState {
    fn is_due(&self, requested_at: Instant, force: bool) -> bool {
        self.finished_at.is_none_or(|finished_at| {
            if force {
                // A check that finished while this request was queued already fetched fresh data.
                finished_at < requested_at
            } else {
                requested_at >= finished_at + self.delay
            }
        })
    }

    fn next_wait(&self, now: Instant) -> Duration {
        self.finished_at
            .map(|at| (at + self.delay).saturating_duration_since(now))
            .unwrap_or_default()
    }

    fn record(&mut self, result: Result<Option<String>, &'static str>, now: Instant) {
        self.finished_at = Some(now);
        match result {
            Ok(version) => {
                self.result = UpdateCheck {
                    available_version: version,
                    checked: true,
                    error: None,
                };
                self.delay = CHECK_INTERVAL;
            }
            Err(error) => {
                self.delay = if self.result.error.is_some() {
                    (self.delay * 2).min(CHECK_INTERVAL)
                } else {
                    FIRST_RETRY
                };
                self.result.error = Some(error);
            }
        }
    }
}

#[derive(Deserialize, Serialize)]
struct NotificationPreferences {
    enabled: bool,
    notified_versions: BTreeSet<String>,
}

impl NotificationPreferences {
    fn read(path: &Path) -> io::Result<Self> {
        match fs::read(path) {
            Ok(contents) => Ok(serde_json::from_slice(&contents)?),
            Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(Self {
                enabled: true,
                notified_versions: BTreeSet::new(),
            }),
            Err(error) => Err(error),
        }
    }

    fn save(&self, path: &Path) -> io::Result<()> {
        let directory = path.parent().ok_or(io::ErrorKind::InvalidInput)?;
        fs::create_dir_all(directory)?;
        let mut file = tempfile::NamedTempFile::new_in(directory)?;
        serde_json::to_writer(&mut file, self)?;
        file.as_file().sync_all()?;
        file.persist(path)?;
        Ok(())
    }

    fn notify_once(path: &Path, version: &str, show: impl FnOnce() -> bool) -> io::Result<()> {
        let mut preferences = Self::read(path)?;
        if !preferences.enabled || !preferences.notified_versions.insert(version.into()) {
            return Ok(());
        }
        // Record the version before sending so a restart cannot repeat a delivered notification.
        preferences.save(path)?;
        if !show() {
            preferences.notified_versions.remove(version);
            preferences.save(path)?;
        }
        Ok(())
    }
}

fn with_notification_preferences<T>(
    app: &AppHandle,
    action: impl FnOnce(&Path) -> io::Result<T>,
) -> Option<T> {
    let updates = app.state::<AppUpdates>();
    let _guard = updates.preferences.lock().ok()?;
    let path = app
        .path()
        .app_config_dir()
        .ok()?
        .join("update-notifications.json");
    action(&path).ok()
}

fn notify_update(app: &AppHandle, version: &str) {
    let notification = app.notification();
    // The desktop OS applies its own notification settings when the plugin submits the alert.
    if !matches!(
        notification.permission_state(),
        Ok(PermissionState::Granted)
    ) {
        return;
    }
    with_notification_preferences(app, |path| {
        NotificationPreferences::notify_once(path, version, || {
            notification
                .builder()
                .title("HyprTrack update available")
                .body("Open HyprTrack to see the update.")
                .show()
                .is_ok()
        })
    });
}

#[tauri::command]
pub fn set_app_update_notifications(app: AppHandle, enabled: bool) -> Result<(), &'static str> {
    with_notification_preferences(&app, |path| {
        let mut preferences = NotificationPreferences::read(path)?;
        preferences.enabled = enabled;
        preferences.save(path)
    })
    .ok_or(NOTIFICATION_SETTINGS_ERROR)
}

struct InstallGuard;
impl Drop for InstallGuard {
    fn drop(&mut self) {
        INSTALLING.store(false, Ordering::Release);
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AppInfo {
    version: &'static str,
    update_supported: bool,
    has_existing_activity: bool,
    platform: &'static str,
    update_notifications_enabled: Option<bool>,
}

fn is_appimage() -> bool {
    cfg!(target_os = "linux") && std::env::var_os("APPIMAGE").is_some()
}

#[tauri::command]
pub fn get_app_info(app: AppHandle) -> AppInfo {
    let mut info = AppInfo {
        version: env!("CARGO_PKG_VERSION"),
        update_supported: is_appimage(),
        has_existing_activity: false,
        platform: std::env::consts::OS,
        update_notifications_enabled: with_notification_preferences(&app, |path| {
            Ok(NotificationPreferences::read(path)?.enabled)
        }),
    };
    let state = app.state::<crate::AppState>();
    info.has_existing_activity = rusqlite::Connection::open_with_flags(
        &state.database_path, rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY,
    ).and_then(|connection| connection.query_row(
        "SELECT EXISTS(SELECT 1 FROM activity_samples LIMIT 1) OR EXISTS(SELECT 1 FROM activity_daily_summaries LIMIT 1)",
        [], |row| row.get(0),
    )).unwrap_or(false);
    info
}

fn updater(app: &AppHandle) -> Result<tauri_plugin_updater::Updater, String> {
    app.updater_builder()
        .timeout(Duration::from_secs(30))
        .header("Cache-Control", "no-cache")
        .map_err(|_| "Could not prepare the update check.")?
        .build()
        .map_err(|_| "Could not prepare the updater.".into())
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct ManualReleaseFeed {
    linux: Version,
    macos: Version,
    windows: Version,
}

fn manual_update_version(
    body: &[u8],
    platform: &str,
    installed: &Version,
) -> Result<Option<String>, &'static str> {
    let releases: ManualReleaseFeed = serde_json::from_slice(body).map_err(|_| CHECK_ERROR)?;
    let latest = match platform {
        "linux" => releases.linux,
        "macos" => releases.macos,
        "windows" => releases.windows,
        _ => return Ok(None),
    };
    Ok(latest
        .cmp_precedence(installed)
        .is_gt()
        .then(|| latest.to_string()))
}

async fn check_manual_feed() -> Result<Option<String>, &'static str> {
    if rustls::crypto::CryptoProvider::get_default().is_none() {
        let _ = rustls::crypto::ring::default_provider().install_default();
    }
    let client = reqwest::Client::builder()
        .https_only(true)
        .redirect(reqwest::redirect::Policy::none())
        .timeout(Duration::from_secs(15))
        .build()
        .map_err(|_| CHECK_ERROR)?;
    let mut response = client
        .get(MANUAL_FEED)
        .header(reqwest::header::CACHE_CONTROL, "no-cache")
        .send()
        .await
        .map_err(|_| CHECK_ERROR)?;
    if !response.status().is_success() {
        return Err(CHECK_ERROR);
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| CHECK_ERROR)? {
        if chunk.len() > MAX_FEED_BYTES - body.len() {
            return Err(CHECK_ERROR);
        }
        body.extend_from_slice(&chunk);
    }
    let installed = Version::parse(env!("CARGO_PKG_VERSION")).map_err(|_| CHECK_ERROR)?;
    manual_update_version(&body, std::env::consts::OS, &installed)
}

async fn fetch_update(app: &AppHandle) -> Result<Option<String>, &'static str> {
    if !is_appimage() {
        return check_manual_feed().await;
    }
    updater(app)
        .map_err(|_| CHECK_ERROR)?
        .check()
        .await
        .map(|update| update.map(|value| value.version))
        .map_err(|_| CHECK_ERROR)
}

#[tauri::command]
pub async fn check_app_update(app: AppHandle, force: Option<bool>) -> UpdateCheck {
    let requested_at = Instant::now();
    let updates = app.state::<AppUpdates>();
    let mut check = updates.check.lock().await;
    if INSTALLING.load(Ordering::Acquire) || !check.is_due(requested_at, force.unwrap_or(false)) {
        return check.result.clone();
    }
    let result = fetch_update(&app).await;
    if !INSTALLING.load(Ordering::Acquire) {
        let available = result.as_ref().ok().and_then(|version| version.clone());
        check.record(result, Instant::now());
        if force.unwrap_or(false) {
            updates.reschedule.notify_one();
        }
        let _ = app.emit("hyprtrack://update-availability", &check.result);
        if let Some(version) = available {
            let app = app.clone();
            tauri::async_runtime::spawn_blocking(move || notify_update(&app, &version));
        }
    }
    check.result.clone()
}

pub fn start_background_checks(app: AppHandle) {
    if !app.manage(AppUpdates::default()) {
        return;
    }
    tauri::async_runtime::spawn(async move {
        // The webview can suspend its timers when the main window is hidden.
        let updates = app.state::<AppUpdates>();
        loop {
            check_app_update(app.clone(), None).await;
            // Sleep until the next real check. A manual check can change the
            // retry deadline. Keep a floor while installation is in progress.
            let wait = updates.check.lock().await.next_wait(Instant::now());
            let _ = tokio::time::timeout(
                wait.max(Duration::from_secs(1)),
                updates.reschedule.notified(),
            )
            .await;
        }
    });
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct UpdateProgress {
    phase: &'static str,
    downloaded: u64,
    total: Option<u64>,
    version: Option<String>,
}

fn emit(
    app: &AppHandle,
    phase: &'static str,
    downloaded: u64,
    total: Option<u64>,
    version: Option<String>,
) {
    let _ = app.emit(
        "hyprtrack://update-progress",
        UpdateProgress {
            phase,
            downloaded,
            total,
            version,
        },
    );
}

#[tauri::command]
pub async fn install_app_update(app: AppHandle) -> Result<String, String> {
    if !is_appimage() {
        return Err("In-app updates require the Linux AppImage. Update DEB/RPM installations through their package manager.".into());
    }
    INSTALLING
        .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
        .map_err(|_| "An update is already in progress.")?;
    let _guard = InstallGuard;
    emit(&app, "checking", 0, None, None);
    // Re-check in Rust; never accept a download URL or signature from the webview.
    let update = updater(&app)?
        .check()
        .await
        .map_err(|_| "Could not reach the release service. Try again.")?;
    let Some(mut update) = update else {
        let updates = app.state::<AppUpdates>();
        updates.check.lock().await.record(Ok(None), Instant::now());
        emit(&app, "current", 0, None, None);
        return Ok("current".into());
    };
    update.timeout = Some(Duration::from_secs(600));
    let version = update.version.clone();
    emit(&app, "downloading", 0, None, Some(version.clone()));
    let mut downloaded = 0;
    let mut last_event = Instant::now();
    update.download_and_install(|chunk, total| {
        downloaded += chunk as u64;
        if last_event.elapsed() >= Duration::from_millis(150) || total == Some(downloaded) {
            emit(&app, "downloading", downloaded, total, Some(version.clone()));
            last_event = Instant::now();
        }
    }, || emit(&app, "installing", 0, None, Some(version.clone())))
        .await.map_err(|_| "The update could not be verified or installed. Your usage history is safe. Check installation permissions and try again.")?;
    emit(&app, "restarting", 0, None, Some(version));
    tauri::async_runtime::spawn(async move {
        let _ =
            tauri::async_runtime::spawn_blocking(|| std::thread::sleep(Duration::from_millis(700)))
                .await;
        tauri_plugin_single_instance::destroy(&app);
        app.restart();
    });
    Ok("restarting".into())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::io::{Read, Write};
    use std::net::{TcpListener, TcpStream};

    #[test]
    fn manual_feed_compares_the_installed_version_to_the_current_os_release() {
        let installed = Version::parse("2.4.0").unwrap();
        let feed = br#"{"linux":"2.4.1","macos":"2.5.0","windows":"2.3.9"}"#;
        assert_eq!(
            manual_update_version(feed, "linux", &installed),
            Ok(Some("2.4.1".into()))
        );
        assert_eq!(
            manual_update_version(feed, "macos", &installed),
            Ok(Some("2.5.0".into()))
        );
        assert_eq!(manual_update_version(feed, "windows", &installed), Ok(None));
        assert_eq!(
            manual_update_version(feed, "linux", &Version::parse("2.4.1").unwrap()),
            Ok(None)
        );
    }

    #[test]
    fn manual_feed_rejects_incomplete_manifests_and_values_other_than_versions() {
        let installed = Version::parse("2.4.0").unwrap();
        for feed in [
            r#"{"linux":"2.4.1","macos":"2.4.1"}"#,
            r#"{"linux":"https://example.invalid/update","macos":"2.4.1","windows":"2.4.1"}"#,
            r#"{"linux":"2.4.1","macos":"2.4.1","windows":"2.4.1","url":"https://example.invalid/"}"#,
        ] {
            assert!(manual_update_version(feed.as_bytes(), "linux", &installed).is_err());
        }
    }

    #[test]
    fn checks_back_off_after_offline_errors_keep_the_badge_and_allow_a_manual_retry() {
        let mut check = CheckState::default();
        let start = Instant::now();
        assert!(check.is_due(start, false));
        check.record(Ok(Some("2.4.1".into())), start);
        assert_eq!(check.next_wait(start), CHECK_INTERVAL);
        assert_eq!(
            check.next_wait(start + Duration::from_secs(599)),
            Duration::from_secs(1)
        );
        assert!(!check.is_due(start + Duration::from_secs(599), false));
        let offline = start + Duration::from_secs(600);
        assert!(check.is_due(offline, false));
        check.record(Err(CHECK_ERROR), offline);
        assert_eq!(check.result.available_version.as_deref(), Some("2.4.1"));
        assert!(check.result.error.is_some());
        assert_eq!(check.next_wait(offline), FIRST_RETRY);
        assert!(!check.is_due(offline + Duration::from_secs(59), false));
        let retry = offline + Duration::from_secs(60);
        assert!(check.is_due(retry, false));
        check.record(Err(CHECK_ERROR), retry);
        assert!(!check.is_due(retry + Duration::from_secs(119), false));
        assert!(check.is_due(retry + Duration::from_secs(120), false));
        let manual_retry = retry + Duration::from_secs(1);
        assert!(check.is_due(manual_retry, true));
        check.record(Ok(None), manual_retry);
        assert!(check.result.available_version.is_none());
        assert!(check.result.error.is_none());
        assert!(!check.is_due(manual_retry + Duration::from_secs(599), false));
    }

    #[test]
    fn notifications_persist_across_reads_and_respect_the_users_preference() {
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("update-notifications.json");
        let delivered = RefCell::new(Vec::new());
        let offer = |version| {
            NotificationPreferences::notify_once(&path, version, || {
                delivered.borrow_mut().push(version);
                true
            })
            .unwrap()
        };

        offer("2.4.1");
        offer("2.4.1");
        let mut preferences = NotificationPreferences::read(&path).unwrap();
        preferences.enabled = false;
        preferences.save(&path).unwrap();
        offer("2.4.2");
        assert_eq!(*delivered.borrow(), ["2.4.1"]);

        let mut preferences = NotificationPreferences::read(&path).unwrap();
        assert!(!preferences.enabled);
        preferences.enabled = true;
        preferences.save(&path).unwrap();
        offer("2.4.2");
        offer("2.4.1");
        assert_eq!(*delivered.borrow(), ["2.4.1", "2.4.2"]);
    }

    #[test]
    fn a_failed_notification_dispatch_can_be_retried() {
        let root = tempfile::tempdir().unwrap();
        let path = root.path().join("update-notifications.json");
        NotificationPreferences::notify_once(&path, "2.4.1", || false).unwrap();
        let mut delivered = false;
        NotificationPreferences::notify_once(&path, "2.4.1", || {
            delivered = true;
            true
        })
        .unwrap();
        assert!(delivered);
    }

    // A nonblocking listener bounds accept(), but its accepted sockets can
    // inherit that mode on macOS. Wait for the complete, bounded HTTP header
    // before choosing the fixture, even if the request spans multiple reads.
    fn read_update_path(mut stream: &TcpStream) -> String {
        stream.set_nonblocking(false).unwrap();
        stream
            .set_read_timeout(Some(Duration::from_secs(3)))
            .unwrap();
        let mut request = [0; 4096];
        let mut used = 0;
        while !request[..used].windows(4).any(|w| w == b"\r\n\r\n") {
            assert!(used < request.len(), "Oversized updater test request");
            let n = stream.read(&mut request[used..]).unwrap();
            assert_ne!(n, 0, "Incomplete updater test request");
            used += n;
        }
        let request = std::str::from_utf8(&request[..used]).unwrap();
        let mut line = request.split_ascii_whitespace();
        assert_eq!(line.next(), Some("GET"));
        line.next().unwrap().to_owned()
    }

    #[test]
    fn updater_fixture_handles_a_fragmented_request_on_a_nonblocking_socket() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let mut client = TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (server, _) = listener.accept().unwrap();
        server.set_nonblocking(true).unwrap();
        client.write_all(b"GET /late").unwrap();
        let sender = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(20));
            client
                .write_all(b"st.json HTTP/1.1\r\nHost: localhost\r\n\r\n")
                .unwrap();
        });
        assert_eq!(read_update_path(&server), "/latest.json");
        sender.join().unwrap();
    }

    fn verify_download(tamper: bool) {
        let root = tempfile::tempdir().unwrap();
        let target = root.path().join("installed.AppImage");
        std::fs::write(&target, b"original installation").unwrap();
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        listener.set_nonblocking(true).unwrap();
        let address = listener.local_addr().unwrap();
        let endpoint = format!("http://{address}/latest.json");
        let config: serde_json::Value =
            serde_json::from_str(include_str!("../tauri.conf.json")).unwrap();
        let signature = include_str!("../tests/fixtures/update.bin.sig").trim();
        let manifest = serde_json::json!({"version":"2.2.0", "platforms":{"linux-x86_64":{
            "signature":signature, "url":format!("http://{address}/update.AppImage")
        }}})
        .to_string();
        let server = std::thread::spawn(move || {
            for _ in 0..2 {
                let deadline = Instant::now() + Duration::from_secs(10);
                let mut stream = loop {
                    match listener.accept() {
                        Ok((stream, _)) => break stream,
                        Err(error)
                            if error.kind() == std::io::ErrorKind::WouldBlock
                                && Instant::now() < deadline =>
                        {
                            std::thread::sleep(Duration::from_millis(5))
                        }
                        Err(error) => panic!("Local updater test transport failed: {error}"),
                    }
                };
                let body: &[u8] = match read_update_path(&stream).as_str() {
                    "/latest.json" => manifest.as_bytes(),
                    "/update.AppImage" if tamper => b"damaged download",
                    "/update.AppImage" => include_bytes!("../tests/fixtures/update.bin"),
                    path => panic!("Unexpected updater test path: {path}"),
                };
                write!(stream, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n", body.len()).unwrap();
                stream.write_all(body).unwrap();
            }
        });
        let mut context = tauri::test::mock_context(tauri::test::noop_assets());
        context.package_info_mut().version = "2.1.0".parse().unwrap();
        // Insecure transport is enabled ONLY for this disposable loopback test.
        context.config_mut().plugins.0.insert("updater".into(), serde_json::json!({
            "pubkey":config["plugins"]["updater"]["pubkey"], "endpoints":[endpoint], "dangerousInsecureTransportProtocol":true
        }));
        let app = tauri::test::mock_builder()
            .plugin(tauri_plugin_updater::Builder::new().build())
            .build(context)
            .unwrap();
        let updater = app
            .updater_builder()
            .target("linux-x86_64")
            .executable_path(&target)
            .timeout(Duration::from_secs(5))
            .build()
            .unwrap();
        let update = tauri::async_runtime::block_on(updater.check())
            .unwrap()
            .unwrap();
        let bytes = tauri::async_runtime::block_on(update.download(|_, _| {}, || {}));
        server.join().unwrap();
        if tamper {
            assert!(
                bytes.is_err(),
                "Tampered bytes must fail signature verification"
            );
        } else {
            assert_eq!(
                bytes.unwrap(),
                include_bytes!("../tests/fixtures/update.bin")
            );
        }
        assert_eq!(std::fs::read(target).unwrap(), b"original installation");
    }

    #[test]
    fn native_sdk_verifies_a_signed_download_without_changing_the_installation() {
        verify_download(false);
    }

    #[test]
    fn native_sdk_rejects_tampered_bytes_and_preserves_the_installation() {
        verify_download(true);
    }
}
