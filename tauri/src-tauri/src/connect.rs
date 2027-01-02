//! Settings is the only place that can enable sharing or pair a device.
//! The webview never gets a service port, bearer, arbitrary URL or shell command.
use super::*;
use std::process::{Command, Stdio};
use tauri_plugin_opener::OpenerExt;

const START: &str = "Couldn’t start phone sharing. Reopen HyprTrack and try again.";
const STORE: &str = "Unlock your system keyring and check free disk space, then try again.";
// Matches storageExit in connect/main.go. Never forward stderr to the webview.
const STORAGE_EXIT: i32 = 21;
const NETWORK: &str =
    "Waiting for a network. Check Wi-Fi and any firewall prompts, then try again.";

fn engine_path(desktop: &Path) -> Result<PathBuf> {
    let file = desktop.with_file_name(if cfg!(windows) {
        "hyprtrack-connect.exe"
    } else {
        "hyprtrack-connect"
    });
    let meta = fs::symlink_metadata(&file).map_err(|_| START)?;
    if !file.is_absolute() || !meta.is_file() {
        return Err(START);
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        if meta.file_attributes() & 0x400 != 0 {
            return Err(START);
        }
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if meta.mode() & 0o022 != 0
            || (meta.uid() != 0 && meta.uid() != rustix::process::geteuid().as_raw())
        {
            return Err(START);
        }
    }
    Ok(file)
}

fn command(login: bool) -> Result<Command> {
    let executable = env::current_exe().map_err(|_| START)?;
    let mut command = Command::new(engine_path(&executable)?);
    command
        .arg(if login { "serve" } else { "dashboard" })
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    #[cfg(target_os = "linux")]
    {
        // Do not pass another application's inherited portable-launcher path.
        if env::var_os("APPDIR")
            .map(PathBuf::from)
            .is_none_or(|d| d.join("usr/bin/hyprtrack-desktop") != executable)
        {
            command.env_remove("APPIMAGE").env_remove("APPDIR");
        }
    }
    #[cfg(unix)]
    {
        use std::os::unix::process::CommandExt;
        command.process_group(0);
    }
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        command.creation_flags(0x0800_0200); // CREATE_NO_WINDOW | CREATE_NEW_PROCESS_GROUP
    }
    Ok(command)
}

#[cfg(target_os = "linux")]
pub(crate) fn run_at_login() {
    use std::os::unix::process::CommandExt;
    // Replace this process before Tauri, GTK, tray or single-instance setup.
    // The image stays mounted for as long as its engine is running.
    if let Ok(mut engine) = command(true) {
        let _ = engine.exec();
    }
}

fn has_settings(dir: &Path) -> bool {
    ["devices.enc", "devices.enc.pending"]
        .iter()
        .any(|name| fs::symlink_metadata(dir.join(name)).is_ok())
}

impl Connect {
    async fn ready(&self, dir: &Path, login: bool) -> Result<Instance> {
        let _launch = self.launch.lock().await;
        if let Some(instance) = discover(dir, true) {
            return Ok(instance);
        }
        let mut child = command(login)?.spawn().map_err(|_| START)?;
        // A running service outlives the window. Reap it if the app stays
        // in the tray, including when another instance won the startup lock.
        let (exited, status) = std::sync::mpsc::channel();
        std::thread::spawn(move || {
            if let Ok(result) = child.wait() {
                let _ = exited.send(result);
            }
        });
        for _ in 0..80 {
            tokio::time::sleep(Duration::from_millis(75)).await;
            if let Some(instance) = discover(dir, true) {
                return Ok(instance);
            }
            if let Ok(result) = status.try_recv() {
                if result.code() == Some(STORAGE_EXIT) {
                    return Err(STORE);
                }
                if !result.success() {
                    return Err(START);
                }
                // A clean exit can mean another instance won the lock and
                // will publish its port shortly.
            }
        }
        Err(START)
    }

    pub(super) async fn resume_if_enabled(&self, dir: &Path) {
        // No process, listener, or keyring call for a new or disabled user.
        if private(&dir.join("resume")).is_some_and(|meta| meta.is_file()) && has_settings(dir) {
            let _ = self.ready(dir, true).await;
        }
    }
}

#[derive(Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "lowercase")]
pub(super) enum Mode {
    Local,
    Direct,
    Tailscale,
    Off,
}

#[derive(Deserialize, Serialize)]
#[serde(tag = "op", rename_all = "camelCase", deny_unknown_fields)]
pub(super) enum Control {
    Status { revision: u64 },
    Mode { mode: Mode },
    Invite {},
    CancelPair {},
    Accept { id: String },
    Reject { id: String },
    Rename { id: String, name: String },
    Disconnect { id: String },
    Reconnect { id: String },
    Revoke { id: String },
    Login { enabled: bool },
    SignIn {},
}

impl Control {
    fn valid(&self) -> bool {
        match self {
            Self::Rename { id, name } => token(id) && safe_name(name),
            Self::Accept { id } | Self::Reject { id } | Self::Reconnect { id } => token(id),
            Self::Disconnect { id } | Self::Revoke { id } => id == "*" || token(id),
            _ => true,
        }
    }
}

fn safe_name(name: &str) -> bool {
    !name.trim().is_empty()
        && name.len() <= 96
        && label(name)
        && !name.contains(['\u{202a}', '\u{202b}', '\u{202c}', '\u{202d}', '\u{202e}'])
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Device {
    id: String,
    name: String,
    online: bool,
    paused: bool,
    route: String,
    latency: i64,
    #[serde(default)]
    last_connected: u64,
}

#[derive(Deserialize, Serialize)]
struct Pending {
    id: String,
    name: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Settings {
    name: String,
    mode: Mode,
    revision: u64,
    devices: Vec<Device>,
    pending: Vec<Pending>,
    direct: bool,
    mesh: bool,
    login: bool,
    login_error: bool,
    #[serde(rename = "authURL", skip_serializing, default)]
    sign_in: String,
    #[serde(skip_deserializing)]
    needs_sign_in: bool,
}

fn auth_url(raw: &str) -> Result<String> {
    let url = reqwest::Url::parse(raw).map_err(|_| UNAVAILABLE)?;
    if url.scheme() != "https"
        || url.host_str() != Some("login.tailscale.com")
        || url.port().is_some()
        || !url.username().is_empty()
        || url.password().is_some()
    {
        return Err(UNAVAILABLE);
    }
    Ok(url.to_string())
}

fn safe_status(mut state: Settings) -> Result<Value> {
    if state.revision == 0
        || state.devices.len() > 16
        || state.pending.len() > 1
        || state.pending.iter().any(|p| !token(&p.id))
    {
        return Err(UNAVAILABLE);
    }
    if !safe_name(&state.name) {
        state.name = "This computer".into();
    }
    for p in &mut state.pending {
        // Still let the user reject or cancel a request with a malformed
        // display name. Only a trusted local action can authorize a phone.
        if !safe_name(&p.name) {
            p.name = "Unnamed phone".into();
        }
    }
    for d in &mut state.devices {
        if !token(&d.id) {
            return Err(UNAVAILABLE);
        }
        // Always leave a way to revoke an existing phone, even if its old
        // name can no longer be displayed safely.
        if !safe_name(&d.name) {
            d.name = format!("Phone {}", &d.id[..6]);
        }
        if !matches!(d.route.as_str(), "local" | "direct" | "tailscale") {
            d.route.clear();
        }
    }
    state.needs_sign_in = state.mode == Mode::Tailscale && !state.sign_in.is_empty();
    serde_json::to_value(state).map_err(|_| UNAVAILABLE)
}

fn problem(reason: &str) -> &'static str {
    match reason {
        "invalid device name" => "Enter a shorter name without special characters.",
        "waiting for a network or authorization" => NETWORK,
        "pairing expired, declined or invalid" => {
            "This code is no longer valid. Start pairing again."
        }
        s if s.starts_with("Connect cannot unlock")
            || s == "cannot read secure device settings" =>
        {
            STORE
        }
        s if s.starts_with("Cannot change Connect at login")
            || s.starts_with("Cannot update connection startup") =>
        {
            "Check your system’s startup settings and try again."
        }
        _ => "Couldn’t complete this action. Check both devices and try again.",
    }
}

fn filtered_response(op: &Control, bytes: &[u8]) -> Result<Value> {
    let value: Value = serde_json::from_slice(bytes).map_err(|_| UNAVAILABLE)?;
    if let Some(reason) = value.get("error").and_then(Value::as_str) {
        return Err(problem(reason));
    }
    match op {
        Control::Status { .. } => {
            safe_status(serde_json::from_value(value).map_err(|_| UNAVAILABLE)?)
        }
        Control::SignIn {} => {
            let status: Settings = serde_json::from_value(value).map_err(|_| UNAVAILABLE)?;
            if status.mode != Mode::Tailscale {
                return Err(UNAVAILABLE);
            }
            Ok(Value::String(auth_url(&status.sign_in)?))
        }
        Control::Invite {} => {
            let image = value["image"].as_str().ok_or(UNAVAILABLE)?;
            let expires = value["expires"].as_u64().ok_or(UNAVAILABLE)?;
            let now = SystemTime::now()
                .duration_since(SystemTime::UNIX_EPOCH)
                .map_err(|_| UNAVAILABLE)?
                .as_secs();
            let png = image
                .strip_prefix("data:image/png;base64,")
                .ok_or(UNAVAILABLE)?;
            if expires <= now
                || expires > now + 150
                || !base64::engine::general_purpose::STANDARD
                    .decode(png)
                    .is_ok_and(|b| b.starts_with(b"\x89PNG\r\n\x1a\n"))
            {
                return Err(UNAVAILABLE);
            }
            let code = value["code"].as_str().filter(|s| {
                s.len() <= 5500
                    && s.strip_prefix("HT1.").is_some_and(|body| {
                        !body.is_empty()
                            && body
                                .bytes()
                                .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'-' | b'_'))
                    })
            });
            Ok(json!({"image":image,"expires":expires,"code":code}))
        }
        _ if value == json!({}) => Ok(value),
        _ => Err(UNAVAILABLE),
    }
}

impl Connect {
    pub(super) async fn manage(&self, dir: &Path, op: &Control) -> Result<Value> {
        if !op.valid() {
            return Err(UNAVAILABLE);
        }
        let waiting = matches!(op, Control::Status { revision } if *revision != 0);
        let instance = match discover(dir, true) {
            Some(i) => i,
            None if waiting => return Err(UNAVAILABLE),
            None if matches!(op, Control::Status { .. }) && !has_settings(dir) => {
                return Ok(
                    json!({"mode":"off","name":"This computer","devices":[],"pending":[],"login":false,
                    "loginError":false,"mesh":true,"direct":!option_env!("HYPRTRACK_SIGNAL_URL").unwrap_or("").is_empty(),
                    "needsSignIn":false,"revision":0}),
                );
            }
            None if matches!(op, Control::Status { .. } | Control::Mode { .. }) => {
                self.ready(dir, false).await?
            }
            None => return Err(UNAVAILABLE),
        };
        let payload = if matches!(op, Control::SignIn {}) {
            &Control::Status { revision: 0 }
        } else {
            op
        };
        for attempt in 0..2 {
            let session = self
                .session(dir, instance, true)
                .await?
                .ok_or(UNAVAILABLE)?;
            match session.api(payload).await {
                // A 401 is received before the engine reads the command body.
                // Never replay an operation after a timeout or lost response.
                Err(EXPIRED) if attempt == 0 => {
                    let mut auth = self.auth.lock().await;
                    if auth
                        .session
                        .as_ref()
                        .is_some_and(|s| Arc::ptr_eq(s, &session))
                    {
                        auth.session = None;
                    }
                }
                result => return filtered_response(op, &result?),
            }
        }
        Err(UNAVAILABLE)
    }
}

#[tauri::command]
pub(crate) async fn connect_manage(
    app: tauri::AppHandle,
    state: tauri::State<'_, Connect>,
    request_id: String,
    payload: Value,
) -> std::result::Result<Value, &'static str> {
    let dir = directory().ok_or(START)?;
    let op: Control = serde_json::from_value(payload).map_err(|_| UNAVAILABLE)?;
    if matches!(op, Control::Status { .. }) {
        return state.cancellable(request_id, state.manage(&dir, &op)).await;
    }
    let _changing = state.changes.lock().await;
    let result = state.manage(&dir, &op).await?;
    if matches!(op, Control::SignIn {}) {
        app.opener()
            .open_url(result.as_str().ok_or(UNAVAILABLE)?, None::<&str>)
            .map_err(|_| "Couldn’t open Tailscale sign-in in your browser.")?;
        return Ok(json!({}));
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn first_visit_does_not_spawn_a_service_or_write_to_disk() {
        let root = tempfile::tempdir().unwrap();
        let dir = root.path().join("unconfigured");
        let state = Connect::default();
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let value = runtime
            .block_on(state.manage(&dir, &Control::Status { revision: 0 }))
            .unwrap();
        assert_eq!(value["mode"], "off");
        assert_eq!(value["revision"], 0);
        assert!(!dir.exists());
    }

    #[test]
    fn controls_are_separate_from_reads_and_have_no_open_ended_command() {
        for payload in [
            json!({"op":"query","id":"a","request":"{}"}),
            json!({"op":"status","revision":0,"url":"http://example.invalid"}),
            json!({"op":"mode","mode":"auto"}),
            json!({"op":"signIn","url":"https://example.invalid"}),
            json!({"op":"accept","id":"*"}),
            json!({"op":"rename","id":URL_SAFE_NO_PAD.encode([0;32]),"name":"a\nb"}),
        ] {
            assert!(!serde_json::from_value::<Control>(payload).is_ok_and(|op| op.valid()));
        }
        assert_eq!(
            filtered_response(
                &Control::Invite {},
                br#"{"image":"https://example.invalid","expires":1}"#
            ),
            Err(UNAVAILABLE)
        );
        assert_eq!(
            filtered_response(&Control::Invite {}, br#"{"error":"sensitive diagnostic"}"#),
            Err(problem("unknown"))
        );
    }

    #[test]
    fn an_unsafe_display_name_does_not_hide_an_incoming_request() {
        let id = URL_SAFE_NO_PAD.encode([1; 32]);
        let state = json!({
            "name": "Desktop", "mode": "local", "revision": 1, "devices": [],
            "pending": [{"id": id, "name": "misleading\u{202e}name"}],
            "direct": true, "mesh": true, "login": false, "loginError": false
        });
        let filtered = safe_status(serde_json::from_value(state).unwrap()).unwrap();
        assert_eq!(filtered["pending"][0]["name"], "Unnamed phone");
        assert_eq!(filtered["pending"][0]["id"], id);
    }

    #[test]
    fn sign_in_requires_the_official_tailscale_origin() {
        assert!(auth_url("https://login.tailscale.com/a/test").is_ok());
        for url in [
            "http://login.tailscale.com/a",
            "https://login.tailscale.com.example.org/x",
            "https://fake@login.tailscale.com/",
            "https://login.tailscale.com:8443/",
            "file:///private/file",
            "javascript:alert(1)",
        ] {
            assert!(auth_url(url).is_err());
        }
    }

    #[test]
    fn launches_only_the_bundled_engine() {
        let temp = tempfile::tempdir().unwrap();
        let desktop = temp.path().join("HyprTrack Desktop");
        let sibling = desktop.with_file_name(if cfg!(windows) {
            "hyprtrack-connect.exe"
        } else {
            "hyprtrack-connect"
        });
        assert!(engine_path(&desktop).is_err());
        assert!(engine_path(Path::new("app")).is_err());
        #[cfg(unix)]
        {
            use std::os::unix::fs::{symlink, PermissionsExt};
            symlink("/bin/true", &sibling).unwrap();
            assert!(engine_path(&desktop).is_err());
            fs::remove_file(&sibling).unwrap();
            fs::write(&sibling, "fixture").unwrap();
            fs::set_permissions(&sibling, fs::Permissions::from_mode(0o777)).unwrap();
            assert!(engine_path(&desktop).is_err());
            fs::set_permissions(&sibling, fs::Permissions::from_mode(0o755)).unwrap();
        }
        #[cfg(windows)]
        fs::write(&sibling, "fixture").unwrap();
        assert_eq!(engine_path(&desktop).unwrap(), sibling);
    }
}
