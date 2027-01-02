//! Read-only report bridge. Device setup uses a separate set of commands.
//! Only the one-time launch hash goes on disk. Credentials stay in this process.
#[path = "connect.rs"]
pub(crate) mod devices;
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use chrono::{Datelike, NaiveDate};
use futures_util::future::{abortable, AbortHandle};
use reqwest::{Client, RequestBuilder, StatusCode};
use ring::{
    digest,
    rand::{SecureRandom, SystemRandom},
};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::{
    collections::{HashMap, VecDeque},
    env, fs,
    io::{Read, Write},
    path::{Path, PathBuf},
    sync::{Arc, Mutex},
    time::{Duration, SystemTime},
};
use tokio::sync::Mutex as AsyncMutex;

const UNAVAILABLE: &str = "Connect unavailable.";
const EXPIRED: &str = "Session expired.";
const MAX_PAGE: usize = 96 * 1024;
type Result<T> = std::result::Result<T, &'static str>;

#[derive(Default)]
pub(crate) struct Connect {
    auth: AsyncMutex<Auth>,
    launch: AsyncMutex<()>,
    changes: AsyncMutex<()>,
    requests: Mutex<Requests>,
}

#[derive(Default)]
struct Requests {
    running: HashMap<String, AbortHandle>,
    // A synchronous cancel command can beat the asynchronous command to registration.
    early: VecDeque<String>,
}

#[derive(Default)]
struct Auth {
    session: Option<Arc<Session>>,
    disabled: Option<Instance>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
struct Instance {
    port: u16,
    started: SystemTime,
    settings: SystemTime,
}

fn directory() -> Option<PathBuf> {
    #[cfg(windows)]
    let base = {
        use std::path::{Component, Prefix};
        let base = PathBuf::from(env::var_os("LOCALAPPDATA")?);
        // A UNC share must never receive the one-time proof.
        match base.components().next()? {
            Component::Prefix(p) if matches!(p.kind(), Prefix::Disk(_)) => base,
            _ => return None,
        }
    };
    #[cfg(target_os = "macos")]
    let base = PathBuf::from(env::var_os("HOME")?).join("Library/Application Support");
    #[cfg(not(any(windows, target_os = "macos")))]
    let base = env::var_os("XDG_CONFIG_HOME")
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .or_else(|| Some(PathBuf::from(env::var_os("HOME")?).join(".config")))?;
    base.is_absolute().then(|| base.join("HyprTrackConnect"))
}

fn private(path: &Path) -> Option<fs::Metadata> {
    let meta = fs::symlink_metadata(path).ok()?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        if meta.uid() != rustix::process::geteuid().as_raw() || meta.mode() & 0o077 != 0 {
            return None;
        }
    }
    #[cfg(windows)]
    {
        use std::os::windows::fs::MetadataExt;
        // Reject reparse points, including junctions.
        if meta.file_attributes() & 0x400 != 0 {
            return None;
        }
    }
    Some(meta)
}

fn discover(dir: &Path, setup: bool) -> Option<Instance> {
    let path = dir.join("port");
    if !private(dir)?.is_dir() {
        return None;
    }
    let info = private(&path)?;
    if !info.is_file() || !(1..=5).contains(&info.len()) {
        return None;
    }
    // First-time setup has no vault. Overview only discovers configured
    // devices. Neither path reads the encrypted settings.
    let settings = match private(&dir.join("devices.enc")) {
        Some(v) if v.is_file() && v.len() > 0 => v.modified().ok()?,
        _ if setup => SystemTime::UNIX_EPOCH,
        _ => return None,
    };
    // The launcher holds this lock for the life of the service. A crash can
    // leave an old port behind, which must not receive a cached credential.
    let lock = dir.join("service.lock");
    if !private(&lock)?.is_file()
        || !matches!(
            fs::File::open(lock).ok()?.try_lock_shared(),
            Err(std::fs::TryLockError::WouldBlock)
        )
    {
        return None;
    }
    let mut raw = String::new();
    fs::File::open(path)
        .ok()?
        .take(6)
        .read_to_string(&mut raw)
        .ok()?;
    let port = raw.parse::<u16>().ok()?;
    (port != 0 && port.to_string() == raw).then_some(Instance {
        port,
        started: info.modified().ok()?,
        settings,
    })
}

fn token(s: &str) -> bool {
    s.len() == 43 && URL_SAFE_NO_PAD.decode(s).is_ok()
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

async fn receive(request: RequestBuilder, limit: usize) -> Result<Vec<u8>> {
    let mut response = request.send().await.map_err(|_| UNAVAILABLE)?;
    if response.status() == StatusCode::UNAUTHORIZED {
        return Err(EXPIRED);
    }
    if response.status() != StatusCode::OK
        || response.content_length().is_some_and(|n| n > limit as u64)
    {
        return Err(UNAVAILABLE);
    }
    let mut data = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(|_| UNAVAILABLE)? {
        if chunk.len() > limit - data.len() {
            return Err(UNAVAILABLE);
        }
        data.extend_from_slice(&chunk);
    }
    Ok(data)
}

struct Session {
    client: Client,
    instance: Instance,
    origin: String,
    bearer: String,
}

impl Session {
    async fn open(dir: &Path, instance: Instance) -> Result<Self> {
        if rustls::crypto::CryptoProvider::get_default().is_none() {
            let _ = rustls::crypto::ring::default_provider().install_default();
        }
        let client = Client::builder()
            .http1_only()
            .no_proxy()
            .redirect(reqwest::redirect::Policy::none())
            .retry(reqwest::retry::never())
            .connect_timeout(Duration::from_secs(1))
            .timeout(Duration::from_secs(20))
            .build()
            .map_err(|_| UNAVAILABLE)?;
        let origin = format!("http://127.0.0.1:{}", instance.port);
        let mut random = [0; 64];
        SystemRandom::new()
            .fill(&mut random)
            .map_err(|_| UNAVAILABLE)?;
        let code = URL_SAFE_NO_PAD.encode(&random[..32]);
        let nonce = hex(&random[32..]);
        let proof = hex(digest::digest(&digest::SHA256, code.as_bytes()).as_ref());
        let path = dir.join(format!("open-{nonce}"));
        let mut options = fs::OpenOptions::new();
        options.write(true).create_new(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        let mut file = options.open(&path).map_err(|_| UNAVAILABLE)?;
        // Remove the proof on every failure and also if cancellation drops this future.
        let cleanup = tempfile::TempPath::try_from_path(path).map_err(|_| UNAVAILABLE)?;
        file.write_all(proof.as_bytes()).map_err(|_| UNAVAILABLE)?;
        drop(file);
        let launch = client
            .post(format!("{origin}/launch"))
            .header("X-Connect-Launch", nonce)
            .timeout(Duration::from_secs(2));
        if receive(launch, 64).await? != proof.as_bytes() {
            return Err(UNAVAILABLE);
        }
        drop(cleanup);
        let mut session = Self {
            client,
            instance,
            origin,
            bearer: code,
        };
        let exchange = session.post("session").timeout(Duration::from_secs(2));
        #[derive(Deserialize)]
        struct Credentials {
            token: String,
        }
        let credentials: Credentials =
            serde_json::from_slice(&receive(exchange, 256).await?).map_err(|_| UNAVAILABLE)?;
        if !token(&credentials.token) {
            return Err(UNAVAILABLE);
        }
        session.bearer = credentials.token;
        Ok(session)
    }

    fn post(&self, path: &str) -> RequestBuilder {
        self.client
            .post(format!("{}/{path}", self.origin))
            .header("Origin", &self.origin)
            .header("Content-Type", "application/json")
            .bearer_auth(&self.bearer)
    }

    async fn api(&self, command: &impl Serialize) -> Result<Vec<u8>> {
        let body = serde_json::to_vec(command).map_err(|_| UNAVAILABLE)?;
        if body.len() > 8192 {
            return Err(UNAVAILABLE);
        }
        receive(self.post("api").body(body), MAX_PAGE).await
    }
}

#[derive(Serialize, Deserialize)]
#[serde(tag = "op", rename_all = "camelCase", deny_unknown_fields)]
enum Payload {
    Status {
        #[serde(default)]
        revision: u64,
    },
    Query {
        id: String,
        request: String,
    },
    LocalReport {
        id: String,
        request: String,
    },
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Report {
    v: u8,
    kind: String,
    from: NaiveDate,
    through: NaiveDate,
    zone: String,
    #[serde(default)]
    cursor: u32,
    #[serde(default)]
    tag: String,
}

impl Report {
    fn parse(raw: &str) -> Result<Self> {
        if raw.len() > 1024 {
            return Err(UNAVAILABLE);
        }
        let q: Self = serde_json::from_str(raw).map_err(|_| UNAVAILABLE)?;
        let days = (q.through - q.from).num_days() + 1;
        let valid = match q.kind.as_str() {
            "day" => days == 1 && q.cursor == 0,
            "summary" => (1..=31).contains(&days) && i64::from(q.cursor) < days,
            "timeline" => days == 1 && q.cursor <= 100_000,
            "intervals" => (1..=366).contains(&days) && q.cursor <= 100_000,
            _ => false,
        };
        if !valid
            || q.v != 1
            || q.from.year() < 1970
            || q.through.year() > 9999
            || (!q.tag.is_empty() && !token(&q.tag))
            || q.zone.is_empty()
            || q.zone.len() > 100
            || q.zone == "Local"
            || !q
                .zone
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"/_-+".contains(&b))
        {
            return Err(UNAVAILABLE);
        }
        Ok(q)
    }
}

#[derive(Deserialize, Serialize)]
struct Status {
    mode: String,
    revision: u64,
    devices: Vec<Peer>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct Peer {
    id: String,
    name: String,
    online: bool,
    paused: bool,
    #[serde(default)]
    last_connected: u64,
}

impl Status {
    fn connection(&self, id: &str) -> Result<u64> {
        self.devices
            .iter()
            .find(|p| p.id == id && p.online && !p.paused)
            .map(|p| p.last_connected)
            .ok_or(UNAVAILABLE)
    }
}

fn off() -> Value {
    json!({"mode":"off", "revision":0, "devices":[]})
}

// Only permit named activity for an explicit single-day timeline.
#[derive(Deserialize, Serialize)]
#[serde(untagged)]
enum Span {
    Anonymous([u64; 2]),
    Named(u64, u64, String),
}

#[derive(Deserialize, Serialize)]
struct Day {
    date: NaiveDate,
    ms: u64,
    detail: bool,
    available: Option<bool>,
    network: bool,
    rx: Option<u64>,
    tx: Option<u64>,
    hours: Option<[u64; 24]>,
    pickups: Option<u64>,
    unlocks: Option<u64>,
    #[serde(default)]
    apps: HashMap<String, u64>,
    #[serde(default)]
    traffic: HashMap<String, [u64; 2]>,
}

#[derive(Deserialize)]
struct Page {
    v: u8,
    now: u64,
    tag: Option<String>,
    unchanged: Option<bool>,
    more: Option<bool>,
    next: Option<u32>,
    zone: Option<String>,
    days: Option<Vec<Day>>,
    labels: Option<HashMap<String, String>>,
    detail: Option<bool>,
    intervals: Option<Vec<Span>>,
}

fn label(text: &str) -> bool {
    !text.contains("://") && !text.chars().any(char::is_control)
}

impl Report {
    fn page(&self, bytes: &[u8]) -> Result<Value> {
        let page: Page = serde_json::from_slice(bytes).map_err(|_| UNAVAILABLE)?;
        // The shared reader compares this fresh clock to both ends of its IPC
        // request. Preserve separate device totals even when the clocks differ.
        if page.v != 1 || !(1..=9_007_199_254_740_991).contains(&page.now) {
            return Err(UNAVAILABLE);
        }
        let mut out = json!({"v":1, "now":page.now});
        if page.unchanged == Some(true) {
            if self.tag.is_empty() {
                return Err(UNAVAILABLE);
            }
            out["unchanged"] = json!(true);
            return Ok(out);
        }
        if let Some(tag) = page.tag.filter(|t| token(t)) {
            out["tag"] = json!(tag);
        }
        out["more"] = json!(page.more.ok_or(UNAVAILABLE)?);
        if let Some(next) = page.next {
            out["next"] = json!(next);
        }
        if let Some(zone) = page.zone {
            if zone != self.zone {
                return Err(UNAVAILABLE);
            }
            out["zone"] = json!(zone);
        }
        if self.kind == "intervals" || self.kind == "timeline" {
            let spans = page.intervals.ok_or(UNAVAILABLE)?;
            let named = self.kind == "timeline";
            if spans.len() > 1024
                || spans.iter().any(|span| match span {
                    Span::Anonymous([a, b]) => named || a >= b || *b > page.now,
                    Span::Named(a, b, id) => {
                        !named || a >= b || *b > page.now || !label(id) || id.len() > 1024
                    }
                })
            {
                return Err(UNAVAILABLE);
            }
            out["detail"] = json!(page.detail.ok_or(UNAVAILABLE)?);
            out["intervals"] = json!(spans);
            if named {
                let mut labels = page.labels.unwrap_or_default();
                labels.retain(|id, name| label(id) && label(name));
                out["labels"] = json!(labels);
            }
        } else {
            let mut days = page.days.ok_or(UNAVAILABLE)?;
            if days.is_empty() || days.len() > 31 || out["zone"].is_null() {
                return Err(UNAVAILABLE);
            }
            for day in &mut days {
                day.apps.retain(|id, _| label(id));
                day.traffic.retain(|id, _| label(id));
            }
            let mut labels = page.labels.unwrap_or_default();
            labels.retain(|id, name| label(id) && label(name));
            out["days"] = json!(days);
            out["labels"] = json!(labels);
        }
        Ok(out)
    }
}

impl Connect {
    async fn session(
        &self,
        dir: &Path,
        instance: Instance,
        setup: bool,
    ) -> Result<Option<Arc<Session>>> {
        // Serialize only the one-time exchange. A 15s watch must never block a report.
        let mut auth = self.auth.lock().await;
        if !setup && auth.disabled == Some(instance) {
            return Ok(None);
        }
        auth.disabled = None;
        if let Some(s) = &auth.session {
            if (s.instance.port, s.instance.started) == (instance.port, instance.started) {
                return Ok(Some(s.clone()));
            }
        }
        let session = Arc::new(Session::open(dir, instance).await?);
        auth.session = Some(session.clone());
        Ok(Some(session))
    }

    async fn status(&self, session: &Session, instance: Instance, revision: u64) -> Result<Status> {
        let bytes = session.api(&Payload::Status { revision }).await?;
        let mut status: Status = match serde_json::from_slice(&bytes) {
            Ok(status) => status,
            Err(_) => {
                // A locked vault also counts as inactive in the companion.
                self.auth.lock().await.disabled = Some(instance);
                return Err(UNAVAILABLE);
            }
        };
        match status.mode.as_str() {
            "local" | "direct" | "tailscale" => status.devices.retain(|p| {
                !p.paused
                    && (1..=9_007_199_254_740_991).contains(&p.last_connected)
                    && token(&p.id)
                    && p.name.len() <= 96
                    && label(&p.name)
            }),
            "off" => {
                // Authenticated API calls extend the dashboard's idle lifetime.
                // Do not probe again until the port or encrypted settings change.
                self.auth.lock().await.disabled = Some(instance);
                status.devices.clear();
                status.revision = 0;
            }
            _ => return Err(UNAVAILABLE),
        }
        Ok(status)
    }

    async fn read(&self, dir: Option<&Path>, command: Payload) -> Result<Value> {
        let report = match &command {
            Payload::Status { .. } => None,
            Payload::LocalReport { id, request } | Payload::Query { id, request } => {
                if !token(id) {
                    return Err(UNAVAILABLE);
                }
                Some((id.as_str(), Report::parse(request)?))
            }
        };
        let absent = || {
            if report.is_none() {
                Ok(off())
            } else {
                Err(UNAVAILABLE)
            }
        };
        let Some((dir, instance)) = dir.and_then(|d| discover(d, false).map(|i| (d, i))) else {
            return absent();
        };
        let revision = match &command {
            Payload::Status { revision } => *revision,
            _ => 0,
        };
        for attempt in 0..2 {
            let Some(session) = self.session(dir, instance, false).await? else {
                return absent();
            };
            let before = match self.status(&session, instance, revision).await {
                Err(EXPIRED) if attempt == 0 => {
                    let mut auth = self.auth.lock().await;
                    if auth
                        .session
                        .as_ref()
                        .is_some_and(|s| Arc::ptr_eq(s, &session))
                    {
                        auth.session = None;
                    }
                    continue;
                }
                other => other?,
            };
            let Some((id, query)) = &report else {
                return serde_json::to_value(before).map_err(|_| UNAVAILABLE);
            };
            let connection = before.connection(id)?;
            let bytes = session.api(&command).await?;
            let after = self.status(&session, instance, 0).await?;
            if before.mode != after.mode || after.connection(id)? != connection {
                return Err(UNAVAILABLE);
            }
            return query.page(&bytes);
        }
        Err(UNAVAILABLE)
    }

    async fn run(&self, dir: Option<&Path>, request_id: String, payload: Value) -> Result<Value> {
        let command = serde_json::from_value(payload).map_err(|_| UNAVAILABLE)?;
        self.cancellable(request_id, self.read(dir, command)).await
    }

    async fn cancellable(
        &self,
        request_id: String,
        task: impl std::future::Future<Output = Result<Value>>,
    ) -> Result<Value> {
        if request_id.is_empty() || request_id.len() > 128 {
            return Err(UNAVAILABLE);
        }
        let (read, handle) = abortable(task);
        {
            let mut requests = self.requests.lock().map_err(|_| UNAVAILABLE)?;
            if requests.early.contains(&request_id)
                || requests.running.len() >= 8
                || requests.running.contains_key(&request_id)
            {
                return Err(UNAVAILABLE);
            }
            requests.running.insert(request_id.clone(), handle);
        }
        let result = read.await;
        let mut requests = self.requests.lock().map_err(|_| UNAVAILABLE)?;
        if requests
            .running
            .remove(&request_id)
            .is_some_and(|h| h.is_aborted())
        {
            return Err(UNAVAILABLE);
        }
        result.map_err(|_| UNAVAILABLE)?
    }

    fn cancel(&self, id: String) {
        if id.is_empty() || id.len() > 128 {
            return;
        }
        if let Ok(mut requests) = self.requests.lock() {
            if let Some(handle) = requests.running.get(&id) {
                handle.abort();
            } else {
                requests.early.push_back(id);
                if requests.early.len() > 32 {
                    requests.early.pop_front();
                }
            }
        }
    }
}

#[tauri::command]
pub(crate) async fn connect_read(
    state: tauri::State<'_, Connect>,
    request_id: String,
    payload: Value,
) -> std::result::Result<Value, &'static str> {
    let dir = directory();
    if payload["op"] == "status" && payload["revision"] == 0 {
        if let Some(path) = &dir {
            state.resume_if_enabled(path).await;
        }
    }
    state
        .run(dir.as_deref(), request_id, payload)
        .await
        .map_err(|_| UNAVAILABLE)
}

#[tauri::command]
pub(crate) fn connect_cancel(state: tauri::State<'_, Connect>, request_id: String) {
    state.cancel(request_id);
}

#[cfg(test)]
mod tests {
    use super::*;
    use futures_util::future::join;
    use tokio::{
        io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader},
        net::{TcpListener, TcpStream},
    };

    fn run(test: impl std::future::Future<Output = ()>) {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
            .block_on(async {
                tokio::time::timeout(Duration::from_secs(8), test)
                    .await
                    .unwrap()
            });
    }

    struct Companion {
        _lock: fs::File,
        dir: tempfile::TempDir,
        listener: TcpListener,
        bridge: Connect,
    }

    fn private_file(path: &Path, text: &str) {
        let mut options = fs::OpenOptions::new();
        options.create_new(true).write(true);
        #[cfg(unix)]
        {
            use std::os::unix::fs::OpenOptionsExt;
            options.mode(0o600);
        }
        options
            .open(path)
            .unwrap()
            .write_all(text.as_bytes())
            .unwrap();
    }

    impl Companion {
        async fn new() -> Self {
            let dir = tempfile::tempdir().unwrap();
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                fs::set_permissions(dir.path(), fs::Permissions::from_mode(0o700)).unwrap();
            }
            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let port = listener.local_addr().unwrap().port();
            private_file(&dir.path().join("port"), &port.to_string());
            private_file(&dir.path().join("devices.enc"), "fixture");
            let path = dir.path().join("service.lock");
            private_file(&path, "");
            let lock = fs::OpenOptions::new()
                .read(true)
                .write(true)
                .open(path)
                .unwrap();
            lock.try_lock().unwrap();
            Self {
                _lock: lock,
                dir,
                listener,
                bridge: Connect::default(),
            }
        }

        async fn read(&self, id: &str, command: Value) -> Result<Value> {
            self.bridge
                .run(Some(self.dir.path()), id.into(), command)
                .await
        }

        async fn accept(&self, path: &str) -> (TcpStream, HashMap<String, String>, Vec<u8>) {
            let (stream, _) = self.listener.accept().await.unwrap();
            let mut input = BufReader::new(stream);
            let mut line = String::new();
            input.read_line(&mut line).await.unwrap();
            assert_eq!(line, format!("POST /{path} HTTP/1.1\r\n"));
            let mut headers = HashMap::new();
            loop {
                line.clear();
                assert!(input.read_line(&mut line).await.unwrap() > 0);
                if line == "\r\n" {
                    break;
                }
                let (key, value) = line.trim_end().split_once(": ").unwrap();
                headers.insert(key.to_ascii_lowercase(), value.to_string());
            }
            let n = headers
                .get("content-length")
                .map_or(0, |v| v.parse().unwrap());
            let mut body = vec![0; n];
            input.read_exact(&mut body).await.unwrap();
            if path != "launch" {
                assert_eq!(
                    headers["origin"],
                    format!("http://{}", self.listener.local_addr().unwrap())
                );
                assert_eq!(headers["content-type"], "application/json");
            }
            (input.into_inner(), headers, body)
        }

        async fn authenticate(&self) {
            let (stream, headers, _) = self.accept("launch").await;
            assert!(!headers.contains_key("origin") && !headers.contains_key("authorization"));
            let nonce = &headers["x-connect-launch"];
            assert!(nonce.len() == 64 && nonce.bytes().all(|b| b.is_ascii_hexdigit()));
            let path = self.dir.path().join(format!("open-{nonce}"));
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                assert_eq!(
                    fs::metadata(&path).unwrap().permissions().mode() & 0o777,
                    0o600
                );
            }
            let proof = fs::read_to_string(&path).unwrap();
            fs::remove_file(path).unwrap();
            reply(stream, &proof).await;
            let (stream, headers, _) = self.accept("session").await;
            let code = headers["authorization"].strip_prefix("Bearer ").unwrap();
            assert!(
                token(code)
                    && hex(digest::digest(&digest::SHA256, code.as_bytes()).as_ref()) == proof
            );
            reply(
                stream,
                &json!({"token":URL_SAFE_NO_PAD.encode([7;32])}).to_string(),
            )
            .await;
        }

        async fn api(&self, expected: Value) -> TcpStream {
            let (stream, headers, bytes) = self.accept("api").await;
            assert!(
                headers["authorization"] == format!("Bearer {}", URL_SAFE_NO_PAD.encode([7; 32]))
            );
            assert_eq!(serde_json::from_slice::<Value>(&bytes).unwrap(), expected);
            stream
        }

        async fn answer(&self, expected: Value, response: Value) {
            reply(self.api(expected).await, &response.to_string()).await;
        }

        async fn status(&self, connected: u64) {
            self.answer(json!({"op":"status","revision":0}), json!({
                "mode":"local","revision":3,"authURL":"https://example.invalid","pending":[{"name":"Other"}],
                "devices":[
                    {"id":phone(),"name":"Phone","online":true,"paused":false,"lastConnected":connected,"route":"private"},
                    {"id":URL_SAFE_NO_PAD.encode([2;32]),"name":"Paused","online":true,"paused":true,"lastConnected":1},
                    {"id":URL_SAFE_NO_PAD.encode([3;32]),"name":"Away","online":false,"paused":false,"lastConnected":1}
                ]
            })).await;
        }
    }

    async fn reply(mut stream: TcpStream, body: &str) {
        let message = format!(
            "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: {}\r\n\r\n{body}",
            body.len()
        );
        stream.write_all(message.as_bytes()).await.unwrap();
    }

    fn phone() -> String {
        URL_SAFE_NO_PAD.encode([1; 32])
    }

    fn report(op: &str, kind: &str) -> Value {
        let request = json!({"v":1,"kind":kind,"from":"2026-12-31","through":"2026-12-31",
            "zone":"Asia/Kolkata","cursor":0,"tag":""});
        json!({"op":op,"id":phone(),"request":request.to_string()})
    }

    #[test]
    fn timeline_is_scoped_to_one_day_and_validated_separately() {
        let q = report("query", "timeline");
        let raw = q["request"].as_str().unwrap();
        let timeline = Report::parse(raw).unwrap();
        let mut wide: Value = serde_json::from_str(raw).unwrap();
        wide["from"] = json!("2026-12-30");
        assert!(Report::parse(&wide.to_string()).is_err());
        let page = br#"{"v":1,"now":500,"more":false,"next":1,"detail":true,"intervals":[[2,8,"app"]],"labels":{"app":"Notes","x":"https://example.test"}}"#;
        assert_eq!(
            timeline.page(page).unwrap()["labels"],
            json!({"app":"Notes"})
        );
        let anonymous = Report::parse(&raw.replace("timeline", "intervals")).unwrap();
        assert!(anonymous.page(page).is_err());
        let offline: Status = serde_json::from_value(json!({"mode":"local","revision":1,"devices":[{"id":phone(),"name":"Away","online":false,"paused":false,"lastConnected":1}]})).unwrap();
        assert!(offline.connection(&phone()).is_err());
    }

    #[test]
    fn single_session_only_returns_paired_peers_and_requested_data() {
        run(async {
            let c = Companion::new().await;
            let query = report("query", "day");
            let local = report("localReport", "intervals");
            let server = async {
                c.authenticate().await;
                c.status(12).await;
                c.status(12).await;
                c.answer(
                    query.clone(),
                    json!({"v":1,"now":500,"more":false,"zone":"Asia/Kolkata",
                    "token":"private","labels":{"app":"Browser","url":"https://example.invalid"},
                    "days":[{"date":"2026-12-31","ms":10,"available":true,"detail":true,
                        "network":true,"rx":5,"tx":7,"apps":{"app":10},"debug":"private",
                        "hours":vec![0;24],"pickups":5,"unlocks":3,"traffic":{"app":[5,7]}}]}),
                )
                .await;
                c.status(12).await;
                c.status(12).await;
                c.answer(
                    local.clone(),
                    json!({"v":1,"now":501,"more":false,"detail":true,
                    "intervals":[[100,130]],"next":1}),
                )
                .await;
                c.status(12).await;
            };
            let reader = async {
                let status = c.read("1", json!({"op":"status"})).await.unwrap();
                assert_eq!(
                    status,
                    json!({"mode":"local","revision":3,"devices":[
                    {"id":phone(),"name":"Phone","online":true,"paused":false,"lastConnected":12},
                    {"id":URL_SAFE_NO_PAD.encode([3;32]),"name":"Away","online":false,"paused":false,"lastConnected":1}]})
                );
                let page = c.read("2", query.clone()).await.unwrap();
                assert_eq!(page["now"], 500);
                assert_eq!(page["days"][0]["apps"]["app"], 10);
                assert_eq!(page["days"][0]["traffic"]["app"], json!([5, 7]));
                assert_eq!(page["days"][0]["hours"].as_array().unwrap().len(), 24);
                assert_eq!(page["days"][0]["unlocks"], 3);
                assert_eq!(page["labels"], json!({"app":"Browser"}));
                assert!(!page.to_string().contains("private"));
                let page = c.read("3", local.clone()).await.unwrap();
                assert_eq!(page["intervals"], json!([[100, 130]]));
            };
            join(server, reader).await;
        });
    }

    #[test]
    fn suppresses_reconnected_results_and_stops_touching_disabled_service() {
        run(async {
            let c = Companion::new().await;
            let query = report("query", "intervals");
            let server = async {
                c.authenticate().await;
                c.status(7).await;
                c.answer(
                    query.clone(),
                    json!({"v":1,"now":5,"more":false,"detail":true,
                    "intervals":[[1,3]],"next":1}),
                )
                .await;
                c.status(8).await;
                c.answer(
                    json!({"op":"status","revision":3}),
                    json!({"mode":"off","revision":4,"devices":[]}),
                )
                .await;
            };
            let reader = async {
                assert!(c.read("1", query.clone()).await.is_err());
                assert_eq!(
                    c.read("2", json!({"op":"status","revision":3}))
                        .await
                        .unwrap(),
                    off()
                );
                assert_eq!(c.read("3", json!({"op":"status"})).await.unwrap(), off());
                assert!(c.read("4", query.clone()).await.is_err());
            };
            join(server, reader).await;
        });
    }

    #[test]
    fn cancellation_drops_http_connection_and_handles_early_cancel() {
        run(async {
            let c = Companion::new().await;
            let command = json!({"op":"status","revision":3});
            c.bridge.cancel("early".into());
            assert!(c.read("early", command.clone()).await.is_err());
            let server = async {
                c.authenticate().await;
                let mut stream = c.api(command.clone()).await;
                c.bridge.cancel("watch".into());
                let result = stream.read(&mut [0]).await;
                assert!(
                    matches!(result, Ok(0))
                        || result.unwrap_err().kind() == std::io::ErrorKind::ConnectionReset
                );
            };
            let (_, response) = join(server, c.read("watch", command.clone())).await;
            assert!(response.is_err());
        });
    }

    #[test]
    fn rejects_untrusted_proof_and_cleans_up_private_file() {
        run(async {
            let c = Companion::new().await;
            let server = async {
                let (stream, _, _) = c.accept("launch").await;
                reply(stream, &"0".repeat(64)).await;
            };
            let (_, response) = join(server, c.read("1", json!({"op":"status"}))).await;
            assert!(response.is_err());
            let mut names: Vec<_> = fs::read_dir(c.dir.path())
                .unwrap()
                .map(|e| e.unwrap().file_name().into_string().unwrap())
                .collect();
            names.sort();
            assert_eq!(names, ["devices.enc", "port", "service.lock"]);
        });
    }

    #[test]
    fn refuses_redirects_and_oversized_responses_without_a_length_header() {
        run(async {
            let c = Companion::new().await;
            let server = async {
                c.authenticate().await;
                let mut stream = c.api(json!({"op":"status","revision":0})).await;
                let redirect = format!(
                    "HTTP/1.1 307 Temporary Redirect\r\nLocation: http://{}/bad\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                    c.listener.local_addr().unwrap()
                );
                stream.write_all(redirect.as_bytes()).await.unwrap();
                drop(stream);
                let mut stream = c.api(json!({"op":"status","revision":0})).await;
                stream
                    .write_all(b"HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n")
                    .await
                    .unwrap();
                let mut frame = json!({"mode":"local","revision":3,"devices":[]}).to_string();
                frame.push_str(&" ".repeat(MAX_PAGE));
                stream.write_all(frame.as_bytes()).await.unwrap();
            };
            let reader = async {
                assert!(c.read("redirect", json!({"op":"status"})).await.is_err());
                assert!(c.read("oversize", json!({"op":"status"})).await.is_err());
            };
            join(server, reader).await;
        });
    }

    #[test]
    fn no_io_for_forbidden_operations_or_unconfigured_service() {
        run(async {
            let c = Companion::new().await;
            for payload in [
                json!({"op":"invite"}),
                json!({"op":"status","mode":"direct"}),
                report("query", "raw"),
                report("localReport", "year"),
                json!({"op":"query","id":phone(),"request":"x".repeat(1025)}),
            ] {
                assert!(c.read("bad", payload).await.is_err());
            }
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let path = c.dir.path().join("port");
                fs::set_permissions(&path, fs::Permissions::from_mode(0o644)).unwrap();
                assert_eq!(
                    c.read("unsafe", json!({"op":"status"})).await.unwrap(),
                    off()
                );
                fs::set_permissions(&path, fs::Permissions::from_mode(0o600)).unwrap();
            }
            c._lock.unlock().unwrap();
            assert_eq!(
                c.read("stale", json!({"op":"status"})).await.unwrap(),
                off()
            );
            c._lock.try_lock().unwrap();
            fs::remove_file(c.dir.path().join("devices.enc")).unwrap();
            assert_eq!(
                c.read("setup", json!({"op":"status"})).await.unwrap(),
                off()
            );
            fs::remove_file(c.dir.path().join("port")).unwrap();
            assert_eq!(
                c.read("absent", json!({"op":"status"})).await.unwrap(),
                off()
            );
            let names: Vec<_> = fs::read_dir(c.dir.path())
                .unwrap()
                .map(|e| e.unwrap().file_name().into_string().unwrap())
                .collect();
            assert_eq!(names, ["service.lock"]);
        });
    }

    #[test]
    fn setup_authenticates_before_first_save_and_only_returns_device_fields() {
        run(async {
            let c = Companion::new().await;
            fs::remove_file(c.dir.path().join("devices.enc")).unwrap();
            let server = async {
                c.authenticate().await;
                c.answer(json!({"op":"mode","mode":"local"}), json!({}))
                    .await;
                c.answer(
                    json!({"op":"status","revision":0}),
                    json!({
                        "mode":"local","devices":[],"pending":[{"id":phone(),"name":"Phone"}],
                        "name":"Laptop","mesh":true,"direct":true,"revision":2,
                        "login":false,"loginError":false,"unrelated":"private",
                        "authURL":"https://login.tailscale.com/private",
                    }),
                )
                .await;
                c.answer(json!({"op":"accept","id":phone()}), json!({}))
                    .await;
                c.answer(
                    json!({"op":"rename","id":phone(),"name":"New phone"}),
                    json!({}),
                )
                .await;
                c.answer(json!({"op":"revoke","id":"*"}), json!({})).await;
            };
            let client = async {
                let request = async |value| {
                    let op = serde_json::from_value(value).unwrap();
                    c.bridge.manage(c.dir.path(), &op).await.unwrap()
                };
                request(json!({"op":"mode","mode":"local"})).await;
                let state = request(json!({"op":"status","revision":0})).await;
                assert_eq!(state["pending"][0]["name"], "Phone");
                assert!(!state.to_string().contains("private"));
                assert_eq!(state["needsSignIn"], false);
                request(json!({"op":"accept","id":phone()})).await;
                request(json!({"op":"rename","id":phone(),"name":"New phone"})).await;
                request(json!({"op":"revoke","id":"*"})).await;
            };
            join(server, client).await;
        });
    }
}
