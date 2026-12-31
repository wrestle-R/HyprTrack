use chrono::{DateTime, Datelike, Duration, FixedOffset, SubsecRound, TimeZone, Timelike, Utc};
use rusqlite::{Connection, OpenFlags};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap, VecDeque};
use std::rc::Rc;

const RANGE_TODAY: &str = "today";
const RANGE_7D: &str = "7d";
const RANGE_30D: &str = "30d";

#[derive(Clone)]
pub struct EffectiveRange {
    pub key: String,
    pub start: DateTime<FixedOffset>,
    pub end: DateTime<FixedOffset>,
    pub label: String,
}

#[derive(Clone)]
struct ActivitySample {
    sampled_at: DateTime<FixedOffset>,
    ended_at: Option<DateTime<FixedOffset>>,
    labels: Rc<DisplayLabels>,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MappingRule {
    #[serde(rename = "id")]
    pub _id: String,
    pub match_text: String,
    pub display_label: String,
    pub enabled: bool,
    pub is_default: bool,
}

fn normalize_native_app_label(class_key: &str) -> Option<&'static str> {
    match class_key {
        "tauri" => Some("HyprTrack Desktop App"),
        "com.microsoft.vscode" | "code" | "code-oss" | "vscode" | "visual studio code" => {
            Some("VS Code")
        }
        _ => None,
    }
}

fn browser_suffixes(class_key: &str) -> &'static [&'static str] {
    match class_key {
        "zen" => &[" — Zen Browser"],
        "brave" | "brave-browser" => &[" - Brave"],
        "brave-origin" | "brave-origin-nightly" => &[" - Brave Origin"],
        _ => &[],
    }
}

fn strip_browser_suffix(class_key: &str, value: &str) -> String {
    let mut title = value.trim().to_string();
    for suffix in browser_suffixes(class_key) {
        if title.ends_with(suffix) {
            title.truncate(title.len() - suffix.len());
            title = title.trim().to_string();
            break;
        }
    }
    title
}

fn resolve_browser_source_title(
    class_key: &str,
    window_title: &str,
    window_full: Option<&str>,
) -> String {
    let Some(full_title) = window_full.map(str::trim).filter(|value| !value.is_empty()) else {
        return window_title.to_string();
    };

    if browser_suffixes(class_key)
        .iter()
        .any(|suffix| full_title.ends_with(suffix))
    {
        full_title.to_string()
    } else {
        window_title.to_string()
    }
}

fn is_probable_chatgpt_conversation_title(title: &str) -> bool {
    let stripped = title.trim();
    !stripped.is_empty()
        && !stripped.starts_with('(')
        && !stripped.contains(" - ")
        && !stripped.contains(" | ")
        && !stripped.contains(" · ")
        && stripped.split_whitespace().count() >= 3
}

struct PreparedRule<'a> {
    pattern: String,
    label: &'a str,
    is_default: bool,
}

fn prepare_rules(rules: &[MappingRule]) -> Vec<PreparedRule<'_>> {
    // Custom matches take priority. Preserve input order within each group.
    let mut prepared = Vec::new();
    for is_default in [false, true] {
        for rule in rules {
            let pattern = rule.match_text.trim();
            if rule.enabled && rule.is_default == is_default && !pattern.is_empty() {
                prepared.push(PreparedRule {
                    pattern: pattern.to_lowercase(),
                    label: rule.display_label.trim(),
                    is_default,
                });
            }
        }
    }
    prepared
}

// The app and title always travel together, including in the group key.
#[derive(Hash, PartialEq, Eq)]
struct DisplayLabels {
    app_class: String,
    window_title: String,
}

struct CachedLabels {
    class: String,
    title: String,
    full: Option<String>,
    labels: (Rc<DisplayLabels>, bool),
}

// Windows often regain focus with the same title. Limit both the number
// of entries and the size of retained keys. Each query owns its rules.
struct LabelCache<'a> {
    rules: Vec<PreparedRule<'a>>,
    app: Option<&'a str>,
    search: &'a str,
    slots: [Option<CachedLabels>; 128],
    consecutive_misses: usize,
}

impl<'a> LabelCache<'a> {
    fn new(rules: &'a [MappingRule], filter: Option<&ActivityFilter<'a>>) -> Self {
        Self {
            rules: prepare_rules(rules),
            app: filter.and_then(|f| f.app),
            search: filter.map_or("", |f| f.search),
            slots: [const { None }; 128],
            consecutive_misses: 0,
        }
    }

    fn resolve(
        &mut self,
        class: &str,
        title: &str,
        full: Option<&str>,
    ) -> (Rc<DisplayLabels>, bool) {
        use std::hash::{DefaultHasher, Hash, Hasher};
        let normalize = || {
            let (app, label) =
                normalize_display_labels_with_mappings(class, title, full, &self.rules);
            // These filters are fixed for the lifetime of this query.
            let matches = self.app.is_none_or(|filter| filter == app)
                && matches_search(&app, &label, self.search);
            (
                Rc::new(DisplayLabels {
                    app_class: app,
                    window_title: label,
                }),
                matches,
            )
        };
        // Sparse titles should not disable reuse for the rest of the report.
        // Skip two cache lengths, then sample another window of eligible rows.
        if self.consecutive_misses >= self.slots.len() {
            self.consecutive_misses += 1;
            if self.consecutive_misses == 3 * self.slots.len() {
                self.consecutive_misses = 0;
            }
            return normalize();
        }
        if class.len() + title.len() + full.map_or(0, str::len) > 2048 {
            return normalize();
        }

        let mut hash = DefaultHasher::new();
        (class, title, full).hash(&mut hash);
        let index = hash.finish() as usize % self.slots.len();
        let slot = &mut self.slots[index];
        // A collision may evict an entry but must never change its mapping.
        if let Some(entry) = slot {
            if entry.class == class && entry.title == title && entry.full.as_deref() == full {
                self.consecutive_misses = 0;
                return entry.labels.clone();
            }
        }
        self.consecutive_misses += 1;
        let labels = normalize();
        *slot = Some(CachedLabels {
            class: class.to_owned(),
            title: title.to_owned(),
            full: full.map(str::to_owned),
            labels: labels.clone(),
        });
        labels
    }
}

#[test]
fn cache_recovers_after_unique_titles() {
    let mut cache = LabelCache::new(&[], None);
    for i in 0..384 {
        cache.resolve("app", &format!("Title {i}"), None);
    }
    let (first, _) = cache.resolve("app", "Repeated", None);
    let (second, _) = cache.resolve("app", "Repeated", None);
    assert!(Rc::ptr_eq(&first, &second));
}

fn normalize_display_labels_with_mappings(
    app_class: &str,
    window_title: &str,
    window_full: Option<&str>,
    mapping_rules: &[PreparedRule<'_>],
) -> (String, String) {
    let class_key = app_class.trim().to_lowercase();
    let native_label = normalize_native_app_label(&class_key);
    if !mapping_rules.is_empty() {
        let folded_title = window_full
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .unwrap_or(window_title)
            .to_lowercase();
        for rule in mapping_rules {
            // Repository names in editor titles should not become browser labels.
            if rule.is_default && native_label == Some("VS Code") {
                break;
            }
            if folded_title.contains(&rule.pattern) {
                return (
                    native_label.unwrap_or(app_class).to_string(),
                    rule.label.to_string(),
                );
            }
        }
    }

    if let Some(label) = native_label {
        let next_title =
            if label == "VS Code" || window_title.trim().eq_ignore_ascii_case(&class_key) {
                label.to_string()
            } else {
                window_title.to_string()
            };
        return (label.to_string(), next_title);
    }

    if browser_suffixes(&class_key).is_empty() {
        return (app_class.to_string(), window_title.to_string());
    }

    let raw_title = strip_browser_suffix(
        &class_key,
        &resolve_browser_source_title(&class_key, window_title, window_full),
    );
    let folded_title = raw_title.to_lowercase();

    if folded_title == "your repositories" {
        return (app_class.to_string(), "GitHub".to_string());
    }

    if matches!(
        folded_title.as_str(),
        "home | blogs" | "running out of excuses" | "russel daniel paul"
    ) {
        return (app_class.to_string(), "Personal Websites".to_string());
    }

    if folded_title == "x"
        || folded_title.starts_with("x ")
        || folded_title.ends_with(" on x:")
        || folded_title.contains(" on x: ")
    {
        return (app_class.to_string(), "X".to_string());
    }

    for (marker, label) in [
        ("chatgpt", "ChatGPT"),
        ("claude", "Claude"),
        ("github", "GitHub"),
        ("leetcode", "LeetCode"),
        ("vercel", "Vercel"),
        ("whatsapp", "WhatsApp"),
        ("x.com", "X"),
        ("youtube", "YouTube"),
    ] {
        if folded_title.contains(marker) {
            return (app_class.to_string(), label.to_string());
        }
    }

    let is_repo = regex_like_repository(&raw_title)
        || regex_like_repository_context(&raw_title)
        || raw_title
            .split_once(':')
            .is_some_and(|(repository, _)| regex_like_repository(repository.trim()));
    if is_repo {
        return (app_class.to_string(), "GitHub".to_string());
    }

    if let Some((_, service)) = raw_title.rsplit_once(" - ") {
        let service = service.trim();
        if !service.is_empty() {
            return (app_class.to_string(), service.to_string());
        }
    }

    if is_probable_chatgpt_conversation_title(&raw_title) {
        return (app_class.to_string(), "ChatGPT".to_string());
    }

    (app_class.to_string(), window_title.to_string())
}

fn regex_like_repository(value: &str) -> bool {
    let mut parts = value.split('/');
    matches!(
        (parts.next(), parts.next(), parts.next()),
        (Some(left), Some(right), None)
            if !left.is_empty()
                && !right.is_empty()
                && left.chars().all(is_repository_char)
                && right.chars().all(is_repository_char)
    )
}

fn regex_like_repository_context(value: &str) -> bool {
    if let Some((_, repository)) = value.rsplit_once(" · ") {
        return regex_like_repository(repository);
    }
    false
}

fn is_repository_char(value: char) -> bool {
    value.is_ascii_alphanumeric() || matches!(value, '_' | '.' | '-')
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RangePayload {
    pub key: String,
    pub start: String,
    pub end: String,
    pub label: String,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ActivitySession {
    pub start_at: String,
    pub end_at: String,
    pub app_class: String,
    pub window_title: String,
    pub duration_minutes: f64,
    pub sample_count: usize,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ApplicationUsage {
    pub window_title: String,
    pub app_class: String,
    pub minutes: f64,
    pub share: f64,
    pub session_count: usize,
    pub last_seen: String,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RankedApplication {
    pub window_title: String,
    pub app_class: String,
    pub minutes: f64,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TimelinePoint {
    pub bucket: String,
    pub label: String,
    pub minutes: f64,
    pub top_applications: Vec<RankedApplication>,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FocusQuality {
    pub focused_minutes: f64,
    pub continuity_percent: f64,
    pub longest_focused_block_minutes: f64,
    pub average_session_minutes: f64,
    pub context_switches: usize,
    pub switches_per_tracked_hour: f64,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ComparisonValue {
    pub current: f64,
    pub previous: f64,
    pub percent_change: Option<f64>,
    pub detail_archived: bool,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InsightComparisons {
    pub tracked_minutes: ComparisonValue,
    pub average_tracked_minutes_per_active_day: ComparisonValue,
    pub focus_continuity: ComparisonValue,
    pub average_session_minutes: ComparisonValue,
    pub switches_per_tracked_hour: ComparisonValue,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RhythmCell {
    pub day_index: usize,
    pub day_label: String,
    pub hour: u32,
    pub tracked_minutes: f64,
    pub focused_minutes: f64,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DailyInsightPoint {
    pub bucket: String,
    pub label: String,
    pub tracked_minutes: f64,
    pub focused_minutes: f64,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InsightHighlights {
    pub peak_working_window: Option<String>,
    pub strongest_focus_day: Option<String>,
    pub most_fragmented_day: Option<String>,
    pub longest_focused_block_minutes: f64,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct InsightsData {
    pub range: RangePayload,
    pub comparisons: InsightComparisons,
    pub rhythm: Vec<RhythmCell>,
    pub daily_trend: Vec<DailyInsightPoint>,
    pub highlights: InsightHighlights,
    pub focus_quality: FocusQuality,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LastHourCoverage {
    pub tracked_minutes: f64,
    pub untracked_minutes: f64,
    pub coverage_percent: f64,
    pub window_start: String,
    pub window_end: String,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct OverviewData {
    pub range: RangePayload,
    pub tracked_minutes: f64,
    pub average_tracked_minutes: f64,
    pub streak_days: usize,
    pub timeline: Vec<TimelinePoint>,
    pub applications: Vec<RankedApplication>,
    pub application_minutes: f64,
    pub latest_sample_at: Option<String>,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Pagination {
    pub page: usize,
    pub page_size: usize,
    pub total_items: usize,
    pub total_pages: usize,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ActivityData {
    pub range: RangePayload,
    pub sessions: Vec<ActivitySession>,
    pub app_classes: Vec<String>,
    pub last_hour_coverage: LastHourCoverage,
    pub pagination: Pagination,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ApplicationsData {
    pub range: RangePayload,
    pub items: Vec<ApplicationUsage>,
}

fn ist() -> FixedOffset {
    FixedOffset::east_opt(5 * 3600 + 30 * 60).expect("valid IST offset")
}

fn parse_time(value: &str) -> Result<DateTime<FixedOffset>, String> {
    DateTime::parse_from_rfc3339(value).map_err(|error| error.to_string())
}

fn format_seconds(value: DateTime<FixedOffset>) -> String {
    value.to_rfc3339_opts(chrono::SecondsFormat::Secs, false)
}

fn open_database(database_path: &str) -> Result<Connection, String> {
    let connection = Connection::open_with_flags(
        database_path,
        OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX,
    )
    .map_err(|error| error.to_string())?;
    connection
        .busy_timeout(std::time::Duration::from_secs(3))
        .map_err(|error| error.to_string())?;
    connection
        .execute_batch("PRAGMA cache_size = -256; BEGIN DEFERRED")
        .map_err(|error| error.to_string())?;

    Ok(connection)
}

pub fn resolve_range(range: &str) -> Result<EffectiveRange, String> {
    let key = match range {
        RANGE_TODAY | RANGE_7D | RANGE_30D => range,
        _ => return Err("Invalid range".into()),
    };
    let now = Utc::now().with_timezone(&ist());
    let days = match key {
        RANGE_TODAY => 1,
        RANGE_7D => 7,
        RANGE_30D => 30,
        _ => unreachable!(),
    };
    let midnight = ist()
        .with_ymd_and_hms(now.year(), now.month(), now.day(), 0, 0, 0)
        .single()
        .ok_or_else(|| "Could not resolve IST midnight.".to_string())?;

    Ok(EffectiveRange {
        key: key.to_string(),
        start: midnight - Duration::days((days - 1) as i64),
        end: now,
        label: match key {
            RANGE_TODAY => "Today".to_string(),
            RANGE_7D => "7 days".to_string(),
            RANGE_30D => "30 days".to_string(),
            _ => unreachable!(),
        },
    })
}

fn range_payload(range: &EffectiveRange) -> RangePayload {
    RangePayload {
        key: range.key.clone(),
        start: format_seconds(range.start),
        end: format_seconds(range.end),
        label: range.label.clone(),
    }
}

fn add_minute(sampled_at: &DateTime<FixedOffset>) -> DateTime<FixedOffset> {
    *sampled_at + Duration::minutes(1)
}

fn read_samples(
    connection: &Connection,
    range: &EffectiveRange,
    mapping_rules: &[MappingRule],
) -> Result<Vec<ActivitySample>, String> {
    let mut samples = Vec::new();
    query_samples(connection, range, mapping_rules, None, |sample| {
        samples.push(sample)
    })?;
    Ok(samples)
}

fn matches_search(app: &str, title: &str, search: &str) -> bool {
    search.is_empty()
        || app.to_lowercase().contains(search)
        || title.to_lowercase().contains(search)
}

struct ActivityFilter<'a> {
    stop_on_disorder: bool,
    ordered: bool,
    app: Option<&'a str>,
    search: &'a str,
    classes: BTreeSet<String>,
    hour_start: DateTime<FixedOffset>,
    hour_bound: String,
    hour_minutes: f64,
}

fn query_samples(
    connection: &Connection,
    range: &EffectiveRange,
    mapping_rules: &[MappingRule],
    activity: Option<&mut ActivityFilter<'_>>,
    mut observe: impl FnMut(ActivitySample),
) -> Result<(), String> {
    scan_samples(connection, range, mapping_rules, activity, |sample| {
        observe(sample);
        true
    })?;
    Ok(())
}

// A visitor may stop the scan to retry in chronological order.
fn scan_samples(
    connection: &Connection,
    range: &EffectiveRange,
    mapping_rules: &[MappingRule],
    mut activity: Option<&mut ActivityFilter<'_>>,
    mut observe: impl FnMut(ActivitySample) -> bool,
) -> Result<bool, String> {
    let mut statement = connection
        .prepare("PRAGMA table_info(activity_samples)")
        .map_err(|error| error.to_string())?;
    let columns = statement
        .query_map([], |row| row.get::<_, String>(1))
        .map_err(|error| error.to_string())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|error| error.to_string())?;
    let required = ["sampled_at", "app_class", "window_title"];
    if columns.is_empty()
        || required
            .iter()
            .any(|column| !columns.iter().any(|candidate| candidate == column))
    {
        return Err("The activity database schema is not supported.".into());
    }
    let has_intervals = columns.iter().any(|column| column == "ended_at")
        && columns.iter().any(|column| column == "last_seen_at");

    let has_window_full = columns.iter().any(|column| column == "window_full");

    let full_title = if has_window_full {
        "window_full"
    } else {
        "NULL"
    };
    let query = if has_intervals {
        // Scan from the first calendar date, plus earlier rows that can
        // cross into it. The two sets cannot overlap. Keep the exact text
        // bounds for partial days, fractional seconds and different offsets.
        let fields =
            format!("sampled_at, app_class, window_title, {full_title}, ended_at, last_seen_at");
        format!(
            "SELECT {fields} FROM activity_samples
             WHERE sampled_at BETWEEN substr(?1, 1, 10) AND ?2
               AND (sampled_at >= ?1 OR ended_at >= ?1 OR last_seen_at >= ?1)
             UNION ALL
             SELECT {fields} FROM activity_samples
             WHERE sampled_at < substr(?1, 1, 10)
               AND ({}) AND (ended_at >= ?1 OR last_seen_at >= ?1)
             ORDER BY sampled_at ASC",
            crate::storage::CROSSES_DATE
        )
    } else {
        format!(
            "SELECT sampled_at, app_class, window_title, {full_title}, NULL, NULL
             FROM activity_samples WHERE sampled_at BETWEEN ?1 AND ?2 ORDER BY sampled_at ASC"
        )
    };
    let mut statement = connection
        .prepare(&query)
        .map_err(|error| error.to_string())?;
    let mut rows = statement
        .query([format_seconds(range.start), format_seconds(range.end)])
        .map_err(|error| error.to_string())?;
    let mut labels = LabelCache::new(mapping_rules, activity.as_deref());
    // Adjacent sessions often share an exact timestamp. Keep the original
    // spelling as the key so offsets and fractional seconds stay intact.
    let mut previous_end = String::new();
    let mut previous_time = None;
    let mut previous_start = i64::MIN;
    while let Some(row) = rows.next().map_err(|error| error.to_string())? {
        // Borrow SQLite text until the cursor advances. The caches own
        // the keys they need to compare against later rows.
        let cell = |index: usize| row.get_ref(index).map_err(|error| error.to_string());
        let text = |index| cell(index)?.as_str().map_err(|error| error.to_string());
        let optional = |index| {
            cell(index)?
                .as_str_or_null()
                .map_err(|error| error.to_string())
        };
        let sampled_at_raw = text(0)?;
        let app_class = text(1)?;
        let window_title = text(2)?;
        let window_full = optional(3)?;
        let ended_at = optional(4)?;
        let last_seen = optional(5)?;
        let sampled_at = match previous_time {
            Some(time) if previous_end == sampled_at_raw => time,
            _ => parse_time(sampled_at_raw)?,
        };
        let effective_end = match ended_at.or(last_seen) {
            Some(end) => {
                let time = parse_time(end)?;
                end.clone_into(&mut previous_end);
                previous_time = Some(time);
                time
            }
            None => add_minute(&sampled_at),
        };

        let clipped_start = if sampled_at > range.start {
            sampled_at
        } else {
            range.start
        };
        let clipped_end = if effective_end < range.end {
            effective_end
        } else {
            range.end
        };
        if clipped_end <= clipped_start {
            continue;
        }

        let (display, matches) = labels.resolve(app_class, window_title, window_full);

        if let Some(filter) = activity.as_deref_mut() {
            // The hour and app dropdown cover all rows, before filtering.
            // Match the narrower SQL query's text bounds too, since mixed
            // offsets can sort differently from the parsed timestamps.
            let bound = filter.hour_bound.as_str();
            if clipped_end > filter.hour_start
                && (sampled_at_raw >= bound
                    || ended_at.is_some_and(|end| end >= bound)
                    || last_seen.is_some_and(|seen| seen >= bound))
            {
                let from = clipped_start.max(filter.hour_start);
                filter.hour_minutes +=
                    (clipped_end.timestamp_millis() - from.timestamp_millis()) as f64 / 60_000.0;
            }
            if !filter.classes.contains(&display.app_class) {
                filter.classes.insert(display.app_class.clone());
            }
            if !matches {
                continue;
            }
            let start = clipped_start.timestamp_millis();
            filter.ordered &= start >= previous_start;
            if !filter.ordered && filter.stop_on_disorder {
                break;
            }
            previous_start = start;
        }

        if !observe(ActivitySample {
            sampled_at: clipped_start,
            ended_at: Some(clipped_end),
            labels: display,
        }) {
            return Ok(false);
        }
    }

    Ok(true)
}

impl ActivitySample {
    fn end(&self) -> DateTime<FixedOffset> {
        self.ended_at
            .unwrap_or_else(|| add_minute(&self.sampled_at))
    }
}

fn sample_minutes(sample: &ActivitySample) -> f64 {
    let end = sample.end();
    ((end.timestamp_millis() - sample.sampled_at.timestamp_millis()) as f64) / 60_000.0
}

fn round_minutes(value: f64) -> f64 {
    (value * 100.0).round() / 100.0
}

fn samples_by_time(samples: &[ActivitySample]) -> Vec<&ActivitySample> {
    let mut ordered: Vec<_> = samples.iter().collect();
    ordered.sort_by_key(|sample| sample.sampled_at.timestamp_millis());
    ordered
}

fn continues_session(previous: &ActivitySample, current: &ActivitySample) -> bool {
    if previous.labels != current.labels {
        return false;
    }
    within_session_gap(
        previous.end().timestamp_millis(),
        current.sampled_at.timestamp_millis(),
    )
}

fn within_session_gap(end: i64, start: i64) -> bool {
    // Session boundaries use the preceding end at second precision.
    start - end.div_euclid(1000) * 1000 <= 90_000
}

fn session_minutes(group: &[impl std::borrow::Borrow<ActivitySample>]) -> f64 {
    // Preserve chronological rounding even when paging newest-first.
    group.iter().fold(0.0, |total, sample| {
        round_minutes(total + sample_minutes(sample.borrow()))
    })
}

fn session_from_group(group: &[impl std::borrow::Borrow<ActivitySample>]) -> ActivitySession {
    let first = group[0].borrow();
    let last = group[group.len() - 1].borrow();
    let end = last.end();
    ActivitySession {
        start_at: format_seconds(first.sampled_at),
        end_at: format_seconds(end),
        app_class: first.labels.app_class.clone(),
        window_title: first.labels.window_title.clone(),
        duration_minutes: session_minutes(group),
        sample_count: group.len(),
    }
}

// Insights needs session boundaries and labels, but never returns session rows.
// Keep the whole-second precision of the Activity page's serialized timestamps.
#[derive(Clone)]
struct InsightSession {
    start_at: DateTime<FixedOffset>,
    end_at: DateTime<FixedOffset>,
    labels: Rc<DisplayLabels>,
    duration_minutes: f64,
}

fn insight_session(
    first: &ActivitySample,
    last: &ActivitySample,
    duration_minutes: f64,
) -> InsightSession {
    InsightSession {
        start_at: first.sampled_at.trunc_subsecs(0),
        end_at: last.end().trunc_subsecs(0),
        labels: first.labels.clone(),
        duration_minutes,
    }
}

fn is_context_switch(previous: &InsightSession, current: &InsightSession) -> bool {
    let gap = current.start_at.timestamp_millis() - previous.end_at.timestamp_millis();
    (0..=300_000).contains(&gap) && previous.labels != current.labels
}

struct FocusTotals {
    tracked_minutes: f64,
    focused_minutes: f64,
    longest_focused_block_minutes: f64,
    context_switches: usize,
    count: usize,
    previous: Option<InsightSession>,
}

impl FocusTotals {
    fn new() -> Self {
        Self {
            tracked_minutes: -0.0,
            focused_minutes: -0.0,
            longest_focused_block_minutes: 0.0,
            context_switches: 0,
            count: 0,
            previous: None,
        }
    }

    fn observe(&mut self, session: InsightSession, threshold: f64) {
        self.count += 1;
        self.tracked_minutes += session.duration_minutes;
        if session.duration_minutes >= threshold {
            self.focused_minutes += session.duration_minutes;
            self.longest_focused_block_minutes = self
                .longest_focused_block_minutes
                .max(session.duration_minutes);
        }
        if self
            .previous
            .as_ref()
            .is_some_and(|last| is_context_switch(last, &session))
        {
            self.context_switches += 1;
        }
        self.previous = Some(session);
    }

    fn finish(self) -> FocusQuality {
        let Self {
            tracked_minutes,
            focused_minutes,
            longest_focused_block_minutes,
            context_switches,
            count,
            ..
        } = self;
        FocusQuality {
            focused_minutes: round_minutes(focused_minutes),
            continuity_percent: if tracked_minutes == 0.0 {
                0.0
            } else {
                round_minutes((focused_minutes / tracked_minutes) * 100.0)
            },
            longest_focused_block_minutes: round_minutes(longest_focused_block_minutes),
            average_session_minutes: if count == 0 {
                0.0
            } else {
                round_minutes(tracked_minutes / count as f64)
            },
            context_switches,
            switches_per_tracked_hour: if tracked_minutes == 0.0 {
                0.0
            } else {
                round_minutes(context_switches as f64 / (tracked_minutes / 60.0))
            },
        }
    }
}

fn calculate_focus_quality(
    sessions: impl IntoIterator<Item = InsightSession>,
    threshold: f64,
) -> FocusQuality {
    let mut totals = FocusTotals::new();
    for session in sessions {
        totals.observe(session, threshold);
    }
    totals.finish()
}

fn summarize_sessions(
    samples: &[ActivitySample],
    threshold: f64,
    observe: impl FnMut(&InsightSession),
) -> FocusQuality {
    let ordered = samples_by_time(samples);
    let sessions = ordered
        .chunk_by(|a, b| continues_session(a, b))
        .map(|g| insight_session(g[0], g[g.len() - 1], session_minutes(g)));
    calculate_focus_quality(sessions.inspect(observe), threshold)
}

fn comparison_value(current: f64, previous: f64) -> ComparisonValue {
    ComparisonValue {
        detail_archived: false,
        current: round_minutes(current),
        previous: round_minutes(previous),
        percent_change: if previous == 0.0 {
            None
        } else {
            Some(round_minutes(((current - previous) / previous) * 100.0))
        },
    }
}

fn average_active_buckets(minutes: &[f64]) -> f64 {
    let active = minutes
        .iter()
        .copied()
        .filter(|minutes| *minutes > 0.0)
        .collect::<Vec<_>>();
    if active.is_empty() {
        0.0
    } else {
        round_minutes(active.iter().sum::<f64>() / active.len() as f64)
    }
}

fn average_timeline_minutes(points: &[TimelinePoint], range: &EffectiveRange) -> f64 {
    if points.is_empty() {
        return 0.0;
    }
    if range.key == RANGE_TODAY {
        round_minutes(points.iter().map(|point| point.minutes).sum::<f64>() / points.len() as f64)
    } else {
        average_active_buckets(&points.iter().map(|point| point.minutes).collect::<Vec<_>>())
    }
}

fn previous_range(range: &EffectiveRange) -> EffectiveRange {
    let duration = range.end - range.start;
    let (start, end) = if range.key == RANGE_TODAY {
        let start = range.start - Duration::days(1);
        (start, start + duration)
    } else {
        (range.start - duration, range.start)
    };

    EffectiveRange {
        key: range.key.clone(),
        start,
        end,
        label: format!("Previous {}", range.label.to_lowercase()),
    }
}

fn overlap_minutes(
    start: DateTime<FixedOffset>,
    end: DateTime<FixedOffset>,
    bucket_start: DateTime<FixedOffset>,
    bucket_end: DateTime<FixedOffset>,
) -> f64 {
    let overlap_start = if start > bucket_start {
        start
    } else {
        bucket_start
    };
    let overlap_end = if end < bucket_end { end } else { bucket_end };
    if overlap_end <= overlap_start {
        0.0
    } else {
        (overlap_end.timestamp_millis() - overlap_start.timestamp_millis()) as f64 / 60_000.0
    }
}

fn add_rhythm_interval(
    cells: &mut [f64],
    start: DateTime<FixedOffset>,
    end: DateTime<FixedOffset>,
) {
    let day_count = cells.len() / 24;
    if start >= end {
        return;
    }
    // IST has no clock changes. Walk its hour boundaries directly, keeping
    // the same millisecond precision and addition order as overlap_minutes.
    if *start.offset() == ist()
        && start.timestamp_subsec_nanos() < 1_000_000_000
        && end.timestamp_subsec_nanos() < 1_000_000_000
    {
        const HOUR: i64 = 3_600_000;
        let shift = i64::from(ist().local_minus_utc()) * 1000;
        let mut cursor = start.timestamp_millis() + shift;
        let stop = end.timestamp_millis() + shift;
        while cursor < stop {
            let hour = cursor.div_euclid(HOUR);
            let next = ((hour + 1) * HOUR).min(stop);
            // The epoch was a Thursday, three days after Monday.
            let index = (hour + 3 * 24).rem_euclid(cells.len() as i64) as usize;
            cells[index] += (next - cursor) as f64 / 60_000.0;
            cursor = next;
        }
        return;
    }

    // Imported timestamps may use another offset. Preserve their original
    // wall-clock bucket and the transition to IST at the next boundary.
    let mut cursor = start;
    while cursor < end {
        let from = ist()
            .with_ymd_and_hms(
                cursor.year(),
                cursor.month(),
                cursor.day(),
                cursor.hour(),
                0,
                0,
            )
            .single()
            .expect("valid hour bucket");
        let until = from + Duration::hours(1);
        let day = if day_count == 1 {
            0
        } else {
            cursor.weekday().num_days_from_monday() as usize
        };
        cells[day * 24 + cursor.hour() as usize] += overlap_minutes(start, end, from, until);
        cursor = if until > cursor {
            until
        } else {
            cursor + Duration::hours(1)
        };
    }
}

#[cfg(test)]
fn build_rhythm(
    samples: &[ActivitySample],
    focused_intervals: &[(DateTime<FixedOffset>, DateTime<FixedOffset>)],
    range: &EffectiveRange,
) -> Vec<RhythmCell> {
    let mut tracked = vec![0.0; if range.key == RANGE_TODAY { 24 } else { 168 }];
    for sample in samples {
        add_rhythm_interval(&mut tracked, sample.sampled_at, sample.end());
    }
    rhythm_cells(&tracked, focused_intervals, range)
}

fn rhythm_cells(
    tracked: &[f64],
    focused_intervals: &[(DateTime<FixedOffset>, DateTime<FixedOffset>)],
    range: &EffectiveRange,
) -> Vec<RhythmCell> {
    let day_labels = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
    let day_count = if range.key == RANGE_TODAY { 1 } else { 7 };

    let mut focused = vec![0.0; day_count * 24];

    for &(start, end) in focused_intervals {
        add_rhythm_interval(&mut focused, start, end);
    }

    (0..day_count)
        .flat_map(|day_index| {
            let tracked = &tracked;
            let focused = &focused;
            (0..24).map(move |hour| {
                let index = day_index * 24 + hour;
                RhythmCell {
                    day_index,
                    day_label: if day_count == 1 {
                        "Today".to_string()
                    } else {
                        day_labels[day_index].to_string()
                    },
                    hour: hour as u32,
                    tracked_minutes: round_minutes(tracked[index]),
                    focused_minutes: round_minutes(focused[index]),
                }
            })
        })
        .collect()
}

fn bucket_count(range: &EffectiveRange) -> usize {
    if range.key == RANGE_TODAY {
        range.end.hour() as usize + 1
    } else if range.key == RANGE_7D {
        7
    } else {
        30
    }
}

fn add_bucket_minutes(
    totals: &mut [f64],
    range: &EffectiveRange,
    step: Duration,
    start: DateTime<FixedOffset>,
    end: DateTime<FixedOffset>,
) {
    let start = start.max(range.start);
    let end = end.min(range.end);
    // The normal hour/day grid has a fixed UTC offset. Split in integer
    // milliseconds, matching the overlap calculation for each bucket.
    // Preserve chrono's duration semantics for leap seconds.
    if start.timestamp_subsec_nanos() < 1_000_000_000
        && end.timestamp_subsec_nanos() < 1_000_000_000
        && range.start.timestamp_subsec_nanos() == 0
    {
        let base = range.start.timestamp_millis();
        let width = step.num_milliseconds();
        let mut from = start.timestamp_millis();
        let stop = end.timestamp_millis();
        let first = ((from - base) / width) as usize;
        for (i, total) in totals.iter_mut().enumerate().skip(first) {
            if from >= stop {
                break;
            }
            let until = (base + (i as i64 + 1) * width).min(stop);
            *total += (until - from) as f64 / 60_000.0;
            from = until;
        }
        return;
    }
    let first = ((start - range.start).num_seconds() / step.num_seconds()) as usize;
    for (index, total) in totals.iter_mut().enumerate().skip(first) {
        let bucket_start = range.start + step * index as i32;
        if bucket_start >= end {
            break;
        }
        *total += overlap_minutes(start, end, bucket_start, bucket_start + step);
    }
}

#[cfg(test)]
fn tracked_bucket_minutes(
    samples: &[ActivitySample],
    range: &EffectiveRange,
    step: Duration,
) -> Vec<f64> {
    let mut minutes = vec![0.0; bucket_count(range)];
    for sample in samples {
        add_bucket_minutes(&mut minutes, range, step, sample.sampled_at, sample.end());
    }
    minutes
}

#[cfg(test)]
fn build_focus_trend(
    samples: &[ActivitySample],
    focused_intervals: &[(DateTime<FixedOffset>, DateTime<FixedOffset>)],
    range: &EffectiveRange,
) -> Vec<DailyInsightPoint> {
    let bucket_duration = if range.key == RANGE_TODAY {
        Duration::hours(1)
    } else {
        Duration::days(1)
    };
    focus_trend(
        tracked_bucket_minutes(samples, range, bucket_duration),
        focused_intervals,
        range,
    )
}

fn focus_trend(
    tracked: Vec<f64>,
    focused_intervals: &[(DateTime<FixedOffset>, DateTime<FixedOffset>)],
    range: &EffectiveRange,
) -> Vec<DailyInsightPoint> {
    let bucket_duration = if range.key == RANGE_TODAY {
        Duration::hours(1)
    } else {
        Duration::days(1)
    };
    let mut focused = vec![0.0; tracked.len()];
    for &(start, end) in focused_intervals {
        add_bucket_minutes(&mut focused, range, bucket_duration, start, end);
    }
    tracked
        .into_iter()
        .zip(focused)
        .enumerate()
        .map(|(index, (tracked_minutes, focused_minutes))| {
            let bucket_start = range.start + bucket_duration * index as i32;
            DailyInsightPoint {
                bucket: if range.key == RANGE_TODAY {
                    bucket_start.format("%Y-%m-%dT%H").to_string()
                } else {
                    bucket_start.format("%Y-%m-%d").to_string()
                },
                label: if range.key == RANGE_TODAY {
                    bucket_start.format("%-I %P").to_string()
                } else {
                    bucket_start.format("%b %-d").to_string()
                },
                tracked_minutes: round_minutes(tracked_minutes),
                focused_minutes: round_minutes(focused_minutes),
            }
        })
        .collect()
}

// Mixed offsets can interleave local dates. Keep one predecessor per day.
struct DaySwitches {
    first: usize,
    last: InsightSession,
    count: usize,
}

#[derive(Default)]
struct InsightCharts {
    days: HashMap<chrono::NaiveDate, DaySwitches>,
    focused: Vec<(DateTime<FixedOffset>, DateTime<FixedOffset>)>,
}

impl InsightCharts {
    fn observe(&mut self, session: &InsightSession, threshold: f64) {
        if session.duration_minutes >= threshold {
            self.focused.push((session.start_at, session.end_at));
        }
        let first = self.days.len();
        self.days
            .entry(session.start_at.date_naive())
            .and_modify(|day| {
                day.count += usize::from(is_context_switch(&day.last, session));
                day.last = session.clone();
            })
            .or_insert_with(|| DaySwitches {
                first,
                last: session.clone(),
                count: 0,
            });
    }

    fn most_fragmented(&self) -> Option<chrono::NaiveDate> {
        self.days
            .iter()
            .max_by_key(|(_, day)| (day.count, day.first))
            .filter(|(_, day)| day.count > 0)
            .map(|(date, _)| *date)
    }
}

fn build_highlights(
    rhythm: &[RhythmCell],
    daily_trend: &[DailyInsightPoint],
    most_fragmented: Option<chrono::NaiveDate>,
    focus_quality: &FocusQuality,
) -> InsightHighlights {
    let peak = rhythm
        .iter()
        .max_by(|left, right| {
            left.tracked_minutes
                .partial_cmp(&right.tracked_minutes)
                .unwrap_or(std::cmp::Ordering::Equal)
        })
        .filter(|cell| cell.tracked_minutes > 0.0);
    let strongest = daily_trend
        .iter()
        .max_by(|left, right| {
            left.focused_minutes
                .partial_cmp(&right.focused_minutes)
                .unwrap_or(std::cmp::Ordering::Equal)
        })
        .filter(|point| point.focused_minutes > 0.0);

    InsightHighlights {
        peak_working_window: peak.map(|cell| {
            format!(
                "{} · {:02}:00–{:02}:00",
                cell.day_label,
                cell.hour,
                (cell.hour + 1) % 24
            )
        }),
        strongest_focus_day: strongest.map(|point| point.label.clone()),
        most_fragmented_day: most_fragmented.map(|day| day.format("%b %-d").to_string()),
        longest_focused_block_minutes: focus_quality.longest_focused_block_minutes,
    }
}

struct ApplicationMinutes {
    labels: Rc<DisplayLabels>,
    last_seen: DateTime<FixedOffset>,
    minutes: f64,
}

#[derive(Default)]
struct ApplicationGroups {
    entries: Vec<ApplicationMinutes>,
    positions: HashMap<Rc<DisplayLabels>, usize>,
}

impl ApplicationGroups {
    fn add(&mut self, sample: &ActivitySample, end: DateTime<FixedOffset>, minutes: f64) -> usize {
        let key = sample.labels.clone();
        let position = *self.positions.entry(key).or_insert_with(|| {
            let index = self.entries.len();
            self.entries.push(ApplicationMinutes {
                labels: sample.labels.clone(),
                last_seen: end,
                minutes: 0.0,
            });
            index
        });
        let usage = &mut self.entries[position];
        usage.minutes += minutes;
        usage.last_seen = end;
        position
    }
}

#[cfg(test)]
fn group_application_minutes(samples: &[ActivitySample]) -> ApplicationGroups {
    let mut groups = ApplicationGroups::default();
    for sample in samples {
        let end = sample.end();
        groups.add(sample, end, sample_minutes(sample));
    }
    groups
}

// Totals and last_seen follow database order. Session boundaries must
// follow chronological order, so retain just the sort keys and group IDs.
struct AppInterval {
    start: i64,
    end: i64,
    group: usize,
}

struct ApplicationReport {
    groups: ApplicationGroups,
    intervals: Vec<AppInterval>,
    total_minutes: f64,
}

impl ApplicationReport {
    fn new() -> Self {
        Self {
            groups: ApplicationGroups::default(),
            intervals: Vec::new(),
            total_minutes: -0.0,
        }
    }

    fn add(&mut self, sample: &ActivitySample) {
        let minutes = sample_minutes(sample);
        self.total_minutes += minutes;
        self.intervals.push(AppInterval {
            start: sample.sampled_at.timestamp_millis(),
            end: sample.end().timestamp_millis(),
            group: self.groups.add(sample, sample.end(), minutes),
        });
    }

    fn finish(self, search: &str) -> Vec<ApplicationUsage> {
        let Self {
            groups,
            mut intervals,
            total_minutes,
        } = self;
        let ApplicationGroups { entries, positions } = groups;
        drop(positions);
        if !intervals.is_sorted_by_key(|row| row.start) {
            intervals.sort_by_key(|row| row.start);
        }
        let mut counts = vec![0; entries.len()];
        for group in
            intervals.chunk_by(|a, b| a.group == b.group && within_session_gap(a.end, b.start))
        {
            let count = &mut counts[group[0].group];
            *count = (*count + 1).min(5);
        }
        drop(intervals);
        let mut applications = entries
            .into_iter()
            .zip(counts)
            // Filter after grouping so shares and session boundaries still reflect
            // the entire history. Only format and sort visible applications.
            .filter(|(usage, _)| {
                matches_search(&usage.labels.app_class, &usage.labels.window_title, search)
            })
            .map(|(usage, session_count)| ApplicationUsage {
                window_title: usage.labels.window_title.clone(),
                app_class: usage.labels.app_class.clone(),
                minutes: round_minutes(usage.minutes),
                share: if total_minutes == 0.0 {
                    0.0
                } else {
                    ((usage.minutes / total_minutes) * 10_000.0).round() / 100.0
                },
                session_count,
                last_seen: format_seconds(usage.last_seen),
            })
            .collect::<Vec<_>>();

        applications.sort_by(|left, right| {
            right
                .minutes
                .partial_cmp(&left.minutes)
                .unwrap_or(std::cmp::Ordering::Equal)
                .then_with(|| left.window_title.cmp(&right.window_title))
        });
        applications
    }
}

#[cfg(test)]
fn build_applications(samples: &[ActivitySample], search: &str) -> Vec<ApplicationUsage> {
    let mut report = ApplicationReport::new();
    for sample in samples {
        report.add(sample);
    }
    report.finish(search)
}

fn rank_applications(groups: ApplicationGroups) -> (Vec<RankedApplication>, f64) {
    // Release the lookup table before the stable sort allocates its scratch space.
    let mut applications = groups.entries;
    drop(groups.positions);
    // Rank and sum the displayed values, keeping stable ties in input order.
    for usage in &mut applications {
        usage.minutes = round_minutes(usage.minutes);
    }
    applications.sort_by(|left, right| {
        right
            .minutes
            .total_cmp(&left.minutes)
            .then_with(|| left.labels.window_title.cmp(&right.labels.window_title))
    });
    let total_minutes = applications.iter().map(|usage| usage.minutes).sum();
    let top_five = applications
        .into_iter()
        .take(5)
        .map(|usage| RankedApplication {
            window_title: usage.labels.window_title.clone(),
            app_class: usage.labels.app_class.clone(),
            minutes: usage.minutes,
        })
        .collect();
    (top_five, total_minutes)
}

struct TimelineBucket {
    start: DateTime<FixedOffset>,
    end: DateTime<FixedOffset>,
    minutes: f64,
    apps: ApplicationGroups,
}

struct Timeline {
    hourly: bool,
    buckets: Vec<TimelineBucket>,
}

impl Timeline {
    fn new(range: &EffectiveRange) -> Self {
        let hourly = range.key == RANGE_TODAY;
        let step = if hourly {
            Duration::hours(1)
        } else {
            Duration::days(1)
        };
        let buckets = (0..bucket_count(range))
            .map(|index| {
                let start = range.start + step * index as i32;
                TimelineBucket {
                    start,
                    end: start + step,
                    minutes: -0.0,
                    apps: ApplicationGroups::default(),
                }
            })
            .collect();
        Self { hourly, buckets }
    }

    fn add(&mut self, sample: &ActivitySample) {
        // Bucket ends are sorted even when imported samples have mixed offsets.
        // Visit only the overlapping buckets, preserving SQLite order within each.
        let first = self
            .buckets
            .partition_point(|bucket| bucket.end <= sample.sampled_at);
        for bucket in &mut self.buckets[first..] {
            if bucket.start >= sample.end() {
                break;
            }
            let from = sample.sampled_at.max(bucket.start);
            let until = sample.end().min(bucket.end);
            let overlap = (until.timestamp_millis() - from.timestamp_millis()) as f64 / 60_000.0;
            bucket.minutes += overlap;
            if !self.hourly {
                bucket.apps.add(sample, until, overlap);
            }
        }
    }

    fn finish(self, range: &EffectiveRange) -> Vec<TimelinePoint> {
        let count = self.buckets.len();
        self.buckets
            .into_iter()
            .enumerate()
            .map(|(index, bucket)| {
                let label = if index == count - 1 {
                    range.end.format("%-d %b · %-I:%M %P").to_string()
                } else if self.hourly {
                    format!("{index:02}:00")
                } else {
                    bucket.start.format("%b %-d").to_string()
                };
                TimelinePoint {
                    bucket: bucket
                        .start
                        .format(if self.hourly {
                            "%Y-%m-%dT%H"
                        } else {
                            "%Y-%m-%d"
                        })
                        .to_string(),
                    label,
                    minutes: round_minutes(bucket.minutes),
                    top_applications: if self.hourly {
                        Vec::new()
                    } else {
                        rank_applications(bucket.apps).0
                    },
                }
            })
            .collect()
    }
}

#[cfg(test)]
fn build_timeline(samples: &[ActivitySample], range: &EffectiveRange) -> Vec<TimelinePoint> {
    let mut timeline = Timeline::new(range);
    for sample in samples {
        timeline.add(sample);
    }
    timeline.finish(range)
}

fn visit_activity_history(
    connection: &Connection,
    range: &EffectiveRange,
    mapping_rules: &[MappingRule],
    app: Option<&str>,
    search: &str,
    stop_on_disorder: bool,
    observe: impl FnMut(ActivitySample),
) -> Result<Option<(Vec<String>, LastHourCoverage, bool)>, String> {
    let window_start = range.end - Duration::minutes(60);
    let mut filter = ActivityFilter {
        ordered: true,
        stop_on_disorder,
        app,
        search,
        classes: BTreeSet::new(),
        hour_start: window_start,
        hour_bound: format_seconds(window_start),
        // Match the signed zero returned by an empty f64 iterator sum.
        hour_minutes: -0.0,
    };
    query_samples(connection, range, mapping_rules, Some(&mut filter), observe)?;
    if stop_on_disorder && !filter.ordered {
        return Ok(None);
    }
    // During the first hour of the day, Today omits part of the window.
    if range.start > window_start {
        let full_hour = EffectiveRange {
            start: window_start,
            ..range.clone()
        };
        filter.hour_minutes = -0.0;
        query_samples(connection, &full_hour, &[], None, |sample| {
            filter.hour_minutes += sample_minutes(&sample);
        })?;
    }
    let tracked_minutes = round_minutes(filter.hour_minutes);
    let coverage = LastHourCoverage {
        tracked_minutes,
        untracked_minutes: round_minutes((60.0 - tracked_minutes).max(0.0)),
        coverage_percent: round_minutes((tracked_minutes / 60.0) * 100.0),
        window_start: filter.hour_bound,
        window_end: format_seconds(range.end),
    };
    Ok(Some((
        filter.classes.into_iter().collect(),
        coverage,
        filter.ordered,
    )))
}

fn read_activity_history(
    connection: &Connection,
    range: &EffectiveRange,
    mapping_rules: &[MappingRule],
    app: Option<&str>,
    search: &str,
) -> Result<(Vec<ActivitySample>, Vec<String>, LastHourCoverage, bool), String> {
    let mut samples = Vec::new();
    let (classes, coverage, ordered) = visit_activity_history(
        connection,
        range,
        mapping_rules,
        app,
        search,
        false,
        |sample| samples.push(sample),
    )?
    .expect("full collection never stops early");
    Ok((samples, classes, coverage, ordered))
}

fn calculate_streak(connection: &Connection, end: &DateTime<FixedOffset>) -> Result<usize, String> {
    let mut statement = connection
        .prepare("SELECT MAX(sampled_at) FROM activity_samples WHERE sampled_at <= ?")
        .map_err(|error| error.to_string())?;
    let mut before = format_seconds(*end);
    let mut days = Vec::new();
    while let Some(timestamp) = statement
        .query_row([&before], |row| row.get::<_, Option<String>>(0))
        .map_err(|error| error.to_string())?
    {
        let day = parse_time(&timestamp)?.date_naive();
        days.push(day);
        // RFC3339 uses a date prefix, so the bare date bounds the search to
        // previous days. This lets SQLite seek past every row on this day.
        before = day.to_string();
    }
    let has_archive: bool = connection
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name='activity_daily_summaries')",
            [],
            |row| row.get(0),
        )
        .map_err(|error| error.to_string())?;
    if has_archive {
        let mut statement = connection
            .prepare("SELECT DISTINCT day FROM activity_daily_summaries WHERE day<=? AND seconds>0")
            .map_err(|error| error.to_string())?;
        let archived = statement
            .query_map([end.format("%Y-%m-%d").to_string()], |row| {
                row.get::<_, String>(0)
            })
            .map_err(|error| error.to_string())?;
        for day in archived {
            let day = day.map_err(|error| error.to_string())?;
            days.push(
                chrono::NaiveDate::parse_from_str(&day, "%Y-%m-%d")
                    .map_err(|error| error.to_string())?,
            );
        }
    }
    days.sort();
    days.dedup();
    if days.is_empty() {
        return Ok(0);
    }

    let mut streak = 1;
    for index in (1..days.len()).rev() {
        if (days[index] - days[index - 1]).num_days() != 1 {
            break;
        }
        streak += 1;
    }
    Ok(streak)
}

pub fn read_overview(
    database_path: &str,
    range_key: &str,
    mapping_rules: &[MappingRule],
) -> Result<OverviewData, String> {
    let connection = open_database(database_path)?;
    let range = resolve_range(range_key)?;
    let mut groups = ApplicationGroups::default();
    let mut timeline = Timeline::new(&range);
    let mut tracked_minutes = -0.0;
    query_samples(&connection, &range, mapping_rules, None, |sample| {
        let minutes = sample_minutes(&sample);
        tracked_minutes += minutes;
        groups.add(&sample, sample.end(), minutes);
        timeline.add(&sample);
    })?;
    let (applications, application_minutes) = rank_applications(groups);
    let tracked_minutes = round_minutes(tracked_minutes);
    let streak_days = calculate_streak(&connection, &range.end)?;
    let timeline = timeline.finish(&range);
    let latest_sample_at = connection
        .query_row("SELECT MAX(sampled_at) FROM activity_samples", [], |row| {
            row.get::<_, Option<String>>(0)
        })
        .map_err(|error| error.to_string())?;

    Ok(OverviewData {
        range: range_payload(&range),
        tracked_minutes,
        average_tracked_minutes: average_timeline_minutes(&timeline, &range),
        streak_days,
        timeline,
        applications,
        application_minutes,
        latest_sample_at,
    })
}

struct InsightPeriod {
    minutes: f64,
    tracked: Vec<f64>,
    rhythm: Vec<f64>,
    charts: InsightCharts,
    quality: FocusQuality,
}

fn insight_period(
    connection: &Connection,
    range: &EffectiveRange,
    rules: &[MappingRule],
    threshold: f64,
    current: bool,
) -> Result<InsightPeriod, String> {
    let hourly = range.key == RANGE_TODAY;
    let step = if hourly {
        Duration::hours(1)
    } else {
        Duration::days(1)
    };
    let mut minutes = -0.0;
    let mut tracked = vec![0.0; bucket_count(range)];
    let mut rhythm = if current {
        vec![0.0; if hourly { 24 } else { 168 }]
    } else {
        Vec::new()
    };
    let mut charts = InsightCharts::default();
    let mut totals = FocusTotals::new();
    let mut open: Option<PendingSession> = None;
    let mut last_start = i64::MIN;
    let record =
        |sample: &ActivitySample, minutes: &mut f64, tracked: &mut [f64], rhythm: &mut [f64]| {
            *minutes += sample_minutes(sample);
            if current || !hourly {
                add_bucket_minutes(tracked, range, step, sample.sampled_at, sample.end());
            }
            if current {
                add_rhythm_interval(rhythm, sample.sampled_at, sample.end());
            }
        };
    let mut close = |pending: PendingSession| {
        let session = insight_session(&pending.interval, &pending.interval, pending.minutes);
        if current {
            charts.observe(&session, threshold);
        }
        totals.observe(session, threshold);
    };
    let ordered = scan_samples(connection, range, rules, None, |sample| {
        let start = sample.sampled_at.timestamp_millis();
        if start < last_start {
            return false;
        }
        last_start = start;
        record(&sample, &mut minutes, &mut tracked, &mut rhythm);
        if let Some(last) = &mut open {
            if last.extend(&sample) {
                return true;
            }
        }
        if let Some(previous) = open.replace(PendingSession::new(sample)) {
            close(previous);
        }
        true
    })?;
    if !ordered {
        // Imported offsets can invalidate a prefix. Re-read the same SQLite
        // snapshot, accumulating chart minutes in database order and sorting
        // only the session input.
        let samples = read_samples(connection, range, rules)?;
        minutes = -0.0;
        tracked.fill(0.0);
        rhythm.fill(0.0);
        charts = InsightCharts::default();
        for sample in &samples {
            record(sample, &mut minutes, &mut tracked, &mut rhythm);
        }
        let quality = summarize_sessions(&samples, threshold, |session| {
            if current {
                charts.observe(session, threshold)
            }
        });
        return Ok(InsightPeriod {
            minutes,
            tracked,
            rhythm,
            charts,
            quality,
        });
    }
    if let Some(last) = open {
        close(last);
    }
    Ok(InsightPeriod {
        minutes,
        tracked,
        rhythm,
        charts,
        quality: totals.finish(),
    })
}

pub fn read_insights(
    database_path: &str,
    range_key: &str,
    focus_threshold_minutes: Option<f64>,
    mapping_rules: &[MappingRule],
) -> Result<InsightsData, String> {
    // With Focus off, keep session and switch counts but never accumulate
    // qualifying intervals or count any time as focused.
    let focus_threshold_minutes = focus_threshold_minutes.unwrap_or(f64::INFINITY);
    let connection = open_database(database_path)?;
    let range = resolve_range(range_key)?;
    let previous = previous_range(&range);
    let InsightPeriod {
        minutes: tracked_minutes,
        tracked,
        rhythm,
        charts,
        quality,
    } = insight_period(
        &connection,
        &range,
        mapping_rules,
        focus_threshold_minutes,
        true,
    )?;
    let rhythm = rhythm_cells(&rhythm, &charts.focused, &range);
    let daily_trend = focus_trend(tracked, &charts.focused, &range);
    let highlights = build_highlights(&rhythm, &daily_trend, charts.most_fragmented(), &quality);
    drop(charts);
    let InsightPeriod {
        minutes: previous_tracked_minutes,
        tracked: previous_days,
        quality: previous_quality,
        ..
    } = insight_period(
        &connection,
        &previous,
        mapping_rules,
        focus_threshold_minutes,
        false,
    )?;
    let active_day_average = if range.key == RANGE_TODAY {
        comparison_value(tracked_minutes, previous_tracked_minutes)
    } else {
        let current_days = daily_trend
            .iter()
            .map(|point| point.tracked_minutes)
            .collect::<Vec<_>>();
        let previous_days = previous_days
            .into_iter()
            .map(round_minutes)
            .collect::<Vec<_>>();
        comparison_value(
            average_active_buckets(&current_days),
            average_active_buckets(&previous_days),
        )
    };

    let mut data = InsightsData {
        range: range_payload(&range),
        comparisons: InsightComparisons {
            tracked_minutes: comparison_value(tracked_minutes, previous_tracked_minutes),
            average_tracked_minutes_per_active_day: active_day_average,
            focus_continuity: comparison_value(
                quality.continuity_percent,
                previous_quality.continuity_percent,
            ),
            average_session_minutes: comparison_value(
                quality.average_session_minutes,
                previous_quality.average_session_minutes,
            ),
            switches_per_tracked_hour: comparison_value(
                quality.switches_per_tracked_hour,
                previous_quality.switches_per_tracked_hour,
            ),
        },
        rhythm,
        daily_trend,
        highlights,
        focus_quality: quality,
    };
    let has_archive: bool = connection
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE name='activity_daily_summaries')",
            [],
            |row| row.get(0),
        )
        .map_err(|error| error.to_string())?;
    if has_archive {
        let overlaps: bool = connection
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM activity_daily_summaries WHERE day>=?1 AND day<=?2)",
                [
                    previous.start.format("%Y-%m-%d").to_string(),
                    previous.end.format("%Y-%m-%d").to_string(),
                ],
                |row| row.get(0),
            )
            .map_err(|error| error.to_string())?;
        if overlaps {
            // Daily app totals cannot recreate exact sessions or a partial-day
            // comparison. Show unavailable instead of a misleading partial baseline.
            for value in [
                &mut data.comparisons.tracked_minutes,
                &mut data.comparisons.average_tracked_minutes_per_active_day,
                &mut data.comparisons.focus_continuity,
                &mut data.comparisons.average_session_minutes,
                &mut data.comparisons.switches_per_tracked_hour,
            ] {
                value.detail_archived = true;
                value.percent_change = None;
            }
        }
    }
    Ok(data)
}

// Keep just the newest sessions needed for the requested page. The
// interval retains its first start and the most recent end, just as
// session_from_group does. Accumulate minutes in chronological order.
struct PendingSession {
    interval: ActivitySample,
    minutes: f64,
    count: usize,
}

impl PendingSession {
    fn new(sample: ActivitySample) -> Self {
        Self {
            minutes: round_minutes(sample_minutes(&sample)),
            interval: sample,
            count: 1,
        }
    }
    fn extend(&mut self, sample: &ActivitySample) -> bool {
        if !continues_session(&self.interval, sample) {
            return false;
        }
        self.interval.ended_at = sample.ended_at;
        self.count += 1;
        self.minutes = round_minutes(self.minutes + sample_minutes(sample));
        true
    }

    fn finish(self) -> ActivitySession {
        ActivitySession {
            start_at: format_seconds(self.interval.sampled_at),
            end_at: format_seconds(self.interval.end()),
            app_class: self.interval.labels.app_class.clone(),
            window_title: self.interval.labels.window_title.clone(),
            duration_minutes: self.minutes,
            sample_count: self.count,
        }
    }
}

fn activity_page(
    samples: &[impl std::borrow::Borrow<ActivitySample>],
    page: usize,
    page_size: usize,
) -> (Vec<ActivitySession>, usize) {
    let start_index = (page - 1).saturating_mul(page_size);
    let mut total_items = 0;
    let mut paged = Vec::new();
    for group in samples
        .chunk_by(|a, b| continues_session(a.borrow(), b.borrow()))
        .rev()
    {
        if total_items >= start_index && paged.len() < page_size {
            paged.push(session_from_group(group));
        }
        total_items += 1;
    }
    (paged, total_items)
}

pub fn read_activity(
    database_path: &str,
    range_key: &str,
    app: Option<String>,
    search: Option<String>,
    page: usize,
    page_size: usize,
    mapping_rules: &[MappingRule],
) -> Result<ActivityData, String> {
    let connection = open_database(database_path)?;
    let range = resolve_range(range_key)?;
    let normalized_search = search.unwrap_or_default().trim().to_lowercase();
    let page = page.max(1);
    let keep = page.saturating_mul(page_size);
    let mut recent = VecDeque::<PendingSession>::new();
    let mut total = 0;
    // For deep pages the ring would retain most of the history anyway.
    let streamed = if (1..=1024).contains(&keep) {
        visit_activity_history(
            &connection,
            &range,
            mapping_rules,
            app.as_deref(),
            &normalized_search,
            true,
            |sample| {
                if recent.back_mut().is_some_and(|last| last.extend(&sample)) {
                    return;
                }
                if recent.len() == keep {
                    recent.pop_front();
                }
                recent.push_back(PendingSession::new(sample));
                total += 1;
            },
        )?
    } else {
        None
    };
    let (paged, total_items, app_classes, last_hour_coverage) =
        if let Some((classes, coverage, _)) = streamed {
            let paged = recent
                .into_iter()
                .rev()
                .skip(keep - page_size)
                .map(PendingSession::finish)
                .collect();
            (paged, total, classes, coverage)
        } else {
            // SQL text order can differ from chronological order for imported
            // timestamps. Discard the partial page and reread the same snapshot.
            drop(recent);
            let (samples, classes, coverage, ordered) = read_activity_history(
                &connection,
                &range,
                mapping_rules,
                app.as_deref(),
                &normalized_search,
            )?;
            let (paged, total) = if ordered {
                activity_page(&samples, page, page_size)
            } else {
                activity_page(&samples_by_time(&samples), page, page_size)
            };
            (paged, total, classes, coverage)
        };
    let total_pages = total_items.max(1).div_ceil(page_size.max(1));

    Ok(ActivityData {
        range: range_payload(&range),
        sessions: paged,
        app_classes,
        last_hour_coverage,
        pagination: Pagination {
            page,
            page_size,
            total_items,
            total_pages,
        },
    })
}

pub fn read_applications(
    database_path: &str,
    range_key: &str,
    search: Option<String>,
    mapping_rules: &[MappingRule],
) -> Result<ApplicationsData, String> {
    let connection = open_database(database_path)?;
    let range = resolve_range(range_key)?;
    let mut report = ApplicationReport::new();
    query_samples(&connection, &range, mapping_rules, None, |sample| {
        report.add(&sample)
    })?;
    let normalized_search = search.unwrap_or_default().trim().to_lowercase();
    let items = report.finish(&normalized_search);

    Ok(ApplicationsData {
        range: range_payload(&range),
        items,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::initialize_database;
    use rusqlite::Connection;
    use tempfile::tempdir;

    fn labels(app: &str, title: &str) -> Rc<DisplayLabels> {
        Rc::new(DisplayLabels {
            app_class: app.into(),
            window_title: title.into(),
        })
    }

    fn build_insight_sessions(samples: &[ActivitySample]) -> Vec<InsightSession> {
        samples_by_time(samples)
            .chunk_by(|a, b| continues_session(a, b))
            .map(|g| insight_session(g[0], g[g.len() - 1], session_minutes(g)))
            .collect()
    }

    fn charts(sessions: &[InsightSession], threshold: f64) -> InsightCharts {
        let mut charts = InsightCharts::default();
        for session in sessions {
            charts.observe(session, threshold);
        }
        charts
    }

    fn session(
        start_at: &str,
        end_at: &str,
        app_class: &str,
        window_title: &str,
        duration_minutes: f64,
    ) -> InsightSession {
        InsightSession {
            start_at: parse_time(start_at).unwrap(),
            end_at: parse_time(end_at).unwrap(),
            labels: labels(app_class, window_title),
            duration_minutes,
        }
    }

    #[test]
    fn short_sessions_still_count_towards_switches_and_tracked_time() {
        let start = parse_time("2026-06-14T09:00:00+05:30").unwrap();
        let samples =
            [("a", 0, 15), ("b", 15, 16), ("a", 16, 31)].map(|(app, from, until)| ActivitySample {
                sampled_at: start + Duration::minutes(from),
                ended_at: Some(start + Duration::minutes(until)),
                labels: labels(app, app),
            });
        let mut charts = InsightCharts::default();
        let quality = summarize_sessions(&samples, 15.0, |session| charts.observe(session, 15.0));
        assert_eq!(quality.focused_minutes, 30.0);
        assert_eq!(quality.average_session_minutes, 10.33);
        assert_eq!(quality.context_switches, 2);
        assert_eq!(charts.most_fragmented(), Some(start.date_naive()));
        assert_eq!(charts.focused.len(), 2);
        assert_eq!(charts.focused[1].0, samples[2].sampled_at);

        let mut reversed = samples.clone();
        reversed.reverse();
        let mut reordered = InsightCharts::default();
        let comparison = summarize_sessions(&reversed, 15.0, |s| reordered.observe(s, 15.0));
        assert_eq!(reordered.focused, charts.focused);
        assert_eq!(comparison.context_switches, quality.context_switches);
        assert_eq!(comparison.focused_minutes, quality.focused_minutes);
    }

    #[test]
    fn insights_preserve_whole_seconds_at_the_switch_cutoff() {
        let samples = [
            ("a", "09:00:00.000", "09:01:00.001"),
            ("b", "09:06:00.999", "09:07:00.999"),
            ("c", "09:12:01.000", "09:13:00.000"),
        ]
        .map(|(app, start, end)| ActivitySample {
            sampled_at: parse_time(&format!("2026-06-14T{start}+05:30")).unwrap(),
            ended_at: Some(parse_time(&format!("2026-06-14T{end}+05:30")).unwrap()),
            labels: labels(app, app),
        });
        let sessions = build_insight_sessions(&samples);
        let quality = calculate_focus_quality(sessions.iter().cloned(), 0.0);
        assert_eq!(quality.context_switches, 1);
        assert_eq!(sessions[1].duration_minutes, 1.0);
        assert_eq!(sessions[1].start_at.nanosecond(), 0);
        assert_eq!(sessions[1].end_at.nanosecond(), 0);
    }

    #[test]
    fn fragmented_day_keeps_local_dates_and_breaks_ties_by_first_appearance() {
        // Chronological starts alternate between two local dates. The last
        // switch is on June 14, but June 15 was the second day encountered.
        let sessions = [
            session(
                "2026-06-14T23:56:00Z",
                "2026-06-14T23:56:10Z",
                "a",
                "A",
                0.17,
            ),
            session(
                "2026-06-15T00:57:00+01:00",
                "2026-06-15T00:57:10+01:00",
                "a",
                "A",
                0.17,
            ),
            session(
                "2026-06-15T00:58:00+01:00",
                "2026-06-15T00:58:10+01:00",
                "b",
                "B",
                0.17,
            ),
            session(
                "2026-06-14T23:59:00Z",
                "2026-06-14T23:59:10Z",
                "b",
                "B",
                0.17,
            ),
        ];
        let quality = calculate_focus_quality(sessions.iter().cloned(), 15.0);
        assert_eq!(quality.context_switches, 1);
        let highlights = build_highlights(
            &[],
            &[],
            charts(&sessions, 15.0).most_fragmented(),
            &quality,
        );
        assert_eq!(highlights.most_fragmented_day.as_deref(), Some("Jun 15"));
    }

    #[test]
    fn overview_ranks_rounded_ties_stably_and_sums_all_groups() {
        let start = parse_time("2026-06-14T09:00:00+05:30").unwrap();
        let samples = [
            ("z", 10),
            ("a", 240),
            ("b", 90),
            ("c", 100),
            ("d", 120),
            ("e", 200),
        ]
        .map(|(app, extra_ms)| ActivitySample {
            sampled_at: start,
            ended_at: Some(start + Duration::milliseconds(60_000 + extra_ms)),
            labels: labels(app, "Same"),
        });
        let (ranked, total) = rank_applications(group_application_minutes(&samples));
        assert_eq!(total, 6.0);
        assert_eq!(
            ranked
                .iter()
                .map(|row| row.app_class.as_str())
                .collect::<Vec<_>>(),
            ["z", "a", "b", "c", "d"]
        );
    }

    #[test]
    fn focus_quality_uses_threshold_and_ignores_switches_after_long_breaks() {
        let sessions = [
            session(
                "2026-06-14T09:00:00+05:30",
                "2026-06-14T09:30:00+05:30",
                "code",
                "VS Code",
                30.0,
            ),
            session(
                "2026-06-14T09:32:00+05:30",
                "2026-06-14T09:42:00+05:30",
                "zen",
                "GitHub",
                10.0,
            ),
            session(
                "2026-06-14T09:50:00+05:30",
                "2026-06-14T10:15:00+05:30",
                "code",
                "VS Code",
                25.0,
            ),
        ];

        let quality = calculate_focus_quality(sessions.iter().cloned(), 25.0);

        assert_eq!(quality.focused_minutes, 55.0);
        assert_eq!(quality.continuity_percent, 84.62);
        assert_eq!(quality.longest_focused_block_minutes, 30.0);
        assert_eq!(quality.average_session_minutes, 21.67);
        assert_eq!(quality.context_switches, 1);
        assert_eq!(quality.switches_per_tracked_hour, 0.92);
    }

    #[test]
    fn comparison_has_no_percent_change_without_previous_baseline() {
        assert_eq!(comparison_value(20.0, 0.0).percent_change, None);
        assert_eq!(comparison_value(30.0, 20.0).percent_change, Some(50.0));
    }

    #[test]
    fn active_day_average_ignores_empty_days() {
        assert_eq!(average_active_buckets(&[120.0, 0.0, 60.0]), 90.0);
    }

    #[test]
    fn active_day_average_is_zero_when_every_day_is_empty() {
        assert_eq!(average_active_buckets(&[0.0, 0.0, 0.0]), 0.0);
    }

    #[test]
    fn active_day_comparison_excludes_empty_days_in_each_range() {
        let comparison = comparison_value(
            average_active_buckets(&[120.0, 0.0, 60.0]),
            average_active_buckets(&[0.0, 30.0, 0.0]),
        );

        assert_eq!(comparison.current, 90.0);
        assert_eq!(comparison.previous, 30.0);
        assert_eq!(comparison.percent_change, Some(200.0));
    }

    #[test]
    fn overview_average_keeps_today_hourly_buckets_but_excludes_empty_days() {
        let today = EffectiveRange {
            key: RANGE_TODAY.to_string(),
            start: parse_time("2026-06-14T00:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T02:30:00+05:30").unwrap(),
            label: "Today".to_string(),
        };
        let week = EffectiveRange {
            key: RANGE_7D.to_string(),
            start: parse_time("2026-06-08T00:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T02:30:00+05:30").unwrap(),
            label: "7 days".to_string(),
        };
        let points = vec![
            TimelinePoint {
                bucket: "one".to_string(),
                label: "One".to_string(),
                minutes: 120.0,
                top_applications: Vec::new(),
            },
            TimelinePoint {
                bucket: "two".to_string(),
                label: "Two".to_string(),
                minutes: 0.0,
                top_applications: Vec::new(),
            },
            TimelinePoint {
                bucket: "three".to_string(),
                label: "Three".to_string(),
                minutes: 60.0,
                top_applications: Vec::new(),
            },
        ];

        assert_eq!(average_timeline_minutes(&points, &today), 60.0);
        assert_eq!(average_timeline_minutes(&points, &week), 90.0);
    }

    #[test]
    fn timeline_keeps_overlapping_intervals_and_handles_out_of_order_starts() {
        let start = parse_time("2026-06-08T00:00:00+05:30").unwrap();
        let range = EffectiveRange {
            key: RANGE_7D.to_string(),
            start,
            end: start + Duration::days(6),
            label: "7 days".to_string(),
        };
        let interval = |name: &str, from, until| ActivitySample {
            sampled_at: start + Duration::minutes(from),
            ended_at: Some(start + Duration::minutes(until)),
            labels: labels(name, name),
        };
        let mut samples = [
            interval("long", 1380, 1500),
            interval("short", 1390, 1400),
            interval("next", 1440, 1445),
        ];
        for _ in 0..2 {
            let points = build_timeline(&samples, &range);
            assert_eq!(points[0].minutes, 70.0);
            assert_eq!(points[1].minutes, 65.0);
            assert_eq!(points[1].top_applications[0].minutes, 60.0);
            assert_eq!(points[1].top_applications[1].window_title, "next");
            assert!(points[2].top_applications.is_empty());
            samples.reverse();
        }
    }

    #[test]
    fn seven_day_timeline_keeps_empty_days_visible() {
        let range = EffectiveRange {
            key: RANGE_7D.to_string(),
            start: parse_time("2026-06-08T00:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T12:00:00+05:30").unwrap(),
            label: "7 days".to_string(),
        };
        let samples = vec![ActivitySample {
            sampled_at: parse_time("2026-06-10T09:00:00+05:30").unwrap(),
            ended_at: Some(parse_time("2026-06-10T10:00:00+05:30").unwrap()),
            labels: labels("code", "VS Code"),
        }];

        let timeline = build_timeline(&samples, &range);

        assert_eq!(timeline.len(), 7);
        assert_eq!(
            timeline.iter().filter(|point| point.minutes == 0.0).count(),
            6
        );
        assert_eq!(timeline[2].minutes, 60.0);
    }

    #[test]
    fn timeline_points_include_top_applications_for_their_bucket() {
        let range = EffectiveRange {
            key: RANGE_7D.to_string(),
            start: parse_time("2026-06-08T00:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T12:00:00+05:30").unwrap(),
            label: "7 days".to_string(),
        };
        let samples = vec![
            ActivitySample {
                sampled_at: parse_time("2026-06-10T09:00:00+05:30").unwrap(),
                ended_at: Some(parse_time("2026-06-10T10:00:00+05:30").unwrap()),
                labels: labels("code", "VS Code"),
            },
            ActivitySample {
                sampled_at: parse_time("2026-06-10T10:00:00+05:30").unwrap(),
                ended_at: Some(parse_time("2026-06-10T10:45:00+05:30").unwrap()),
                labels: labels("zen", "GitHub"),
            },
            ActivitySample {
                sampled_at: parse_time("2026-06-10T11:00:00+05:30").unwrap(),
                ended_at: Some(parse_time("2026-06-10T11:10:00+05:30").unwrap()),
                labels: labels("terminal", "Terminal"),
            },
        ];

        let timeline = build_timeline(&samples, &range);
        let active_day = &timeline[2];

        assert_eq!(active_day.top_applications.len(), 3);
        assert_eq!(active_day.top_applications[0].window_title, "VS Code");
        assert_eq!(active_day.top_applications[0].minutes, 60.0);
        assert_eq!(active_day.top_applications[1].window_title, "GitHub");
        assert_eq!(active_day.top_applications[1].minutes, 45.0);
    }

    #[test]
    fn insights_split_activity_and_focused_sessions_at_midnight() {
        let range = EffectiveRange {
            key: RANGE_7D.into(),
            start: parse_time("2026-06-08T00:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T12:00:00+05:30").unwrap(),
            label: "7 days".into(),
        };
        let samples = [ActivitySample {
            sampled_at: parse_time("2026-06-10T23:50:00+05:30").unwrap(),
            ended_at: Some(parse_time("2026-06-11T00:20:00+05:30").unwrap()),
            labels: labels("code", "VS Code"),
        }];
        let trend = build_focus_trend(
            &samples,
            &charts(&build_insight_sessions(&samples), 15.0).focused,
            &range,
        );
        assert_eq!(trend[2].tracked_minutes, 10.0);
        assert_eq!(trend[2].focused_minutes, 10.0);
        assert_eq!(trend[3].tracked_minutes, 20.0);
        assert_eq!(trend[3].focused_minutes, 20.0);
        assert_eq!(trend[4].tracked_minutes, 0.0);
        assert_eq!(trend[4].focused_minutes, 0.0);
    }

    #[test]
    fn today_comparison_uses_yesterdays_equivalent_elapsed_window() {
        let range = EffectiveRange {
            key: RANGE_TODAY.to_string(),
            start: parse_time("2026-06-14T00:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T13:30:00+05:30").unwrap(),
            label: "Today".to_string(),
        };

        let previous = previous_range(&range);

        assert_eq!(format_seconds(previous.start), "2026-06-13T00:00:00+05:30");
        assert_eq!(format_seconds(previous.end), "2026-06-13T13:30:00+05:30");
    }

    #[test]
    fn weekly_rhythm_splits_sunday_at_midnight_and_wraps_to_monday() {
        let start = parse_time("2026-06-14T23:30:00+05:30").unwrap();
        let range = EffectiveRange {
            key: RANGE_7D.to_string(),
            start,
            end: start + Duration::days(7),
            label: "Week".into(),
        };
        let samples = [ActivitySample {
            sampled_at: start,
            ended_at: Some(start + Duration::minutes(105)),
            labels: labels("code", "Editor"),
        }];
        let sessions = build_insight_sessions(&samples);
        let cells = build_rhythm(&samples, &charts(&sessions, 25.0).focused, &range);
        for (index, minutes) in [(167, 30.0), (0, 60.0), (1, 15.0), (2, 0.0)] {
            assert_eq!(cells[index].tracked_minutes, minutes);
            assert_eq!(cells[index].focused_minutes, minutes);
        }
    }

    #[test]
    fn today_rhythm_has_24_hour_cells_and_tracks_focused_overlap() {
        let range = EffectiveRange {
            key: RANGE_TODAY.to_string(),
            start: parse_time("2026-06-14T00:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T12:00:00+05:30").unwrap(),
            label: "Today".to_string(),
        };
        let samples = vec![ActivitySample {
            sampled_at: parse_time("2026-06-14T09:00:00+05:30").unwrap(),
            ended_at: Some(parse_time("2026-06-14T09:30:00+05:30").unwrap()),
            labels: labels("code", "VS Code"),
        }];
        let sessions = build_insight_sessions(&samples);

        let rhythm = build_rhythm(&samples, &charts(&sessions, 25.0).focused, &range);

        assert_eq!(rhythm.len(), 24);
        assert_eq!(rhythm[9].tracked_minutes, 30.0);
        assert_eq!(rhythm[9].focused_minutes, 30.0);
    }

    #[test]
    fn sessions_sort_samples_and_measure_gaps_from_whole_second_ends() {
        let samples = [
            ("09:05:00.001", "09:05:30.401"),
            ("09:00:00.125", "09:01:00.875"),
            ("09:02:30.000", "09:03:30.875"),
        ]
        .map(|(start, end)| ActivitySample {
            sampled_at: parse_time(&format!("2026-06-14T{start}+05:30")).unwrap(),
            ended_at: Some(parse_time(&format!("2026-06-14T{end}+05:30")).unwrap()),
            labels: labels("editor", "Document"),
        });

        let sessions: Vec<_> = samples_by_time(&samples)
            .chunk_by(|a, b| continues_session(a, b))
            .map(session_from_group)
            .collect();
        let history: Vec<_> = sessions
            .iter()
            .map(|session| {
                (
                    session.start_at.as_str(),
                    session.end_at.as_str(),
                    session.sample_count,
                    session.duration_minutes,
                )
            })
            .collect();
        assert_eq!(
            history,
            [
                (
                    "2026-06-14T09:00:00+05:30",
                    "2026-06-14T09:03:30+05:30",
                    2,
                    2.02
                ),
                (
                    "2026-06-14T09:05:00+05:30",
                    "2026-06-14T09:05:30+05:30",
                    1,
                    0.51
                ),
            ]
        );
        let applications = build_applications(&samples, "");
        assert_eq!(applications[0].session_count, 2);
        assert_eq!(applications[0].minutes, 2.53);
    }

    #[test]
    fn late_out_of_order_sample_splits_sessions_even_when_filtered_out() {
        let start = parse_time("2026-06-14T09:00:00+05:30").unwrap();
        let samples =
            [("editor", 0), ("editor", 2), ("chat", 1)].map(|(app, minute)| ActivitySample {
                sampled_at: start + Duration::minutes(minute),
                ended_at: Some(start + Duration::minutes(minute + 1)),
                labels: labels(app, app),
            });
        let visible = build_applications(&samples, "editor");
        assert_eq!(visible.len(), 1);
        assert_eq!(visible[0].session_count, 2);
        assert_eq!(visible[0].minutes, 2.0);
        assert_eq!(visible[0].share, 66.67);
    }

    #[test]
    fn activity_orders_mixed_offsets_before_paging() {
        let directory = tempdir().unwrap();
        let database = directory.path().join("offsets.db");
        initialize_database(&database).unwrap();
        let connection = Connection::open(&database).unwrap();
        let day = (Utc::now().with_timezone(&ist()) - Duration::days(1)).date_naive();
        // The UTC sample sorts first as text, but is the newest session.
        for (time, end, app) in [
            ("10:00:00+00:00", "10:01:00+00:00", "chat"),
            ("13:00:00+05:30", "13:01:00+05:30", "editor"),
        ] {
            connection
                .execute(
                    "INSERT INTO activity_samples (sampled_at, app_class, window_title, window_full, ended_at)
                     VALUES (?1, ?2, 'Notes', 'Notes', ?3)",
                    (format!("{day}T{time}"), app, format!("{day}T{end}")),
                )
                .unwrap();
        }
        let page = read_activity(database.to_str().unwrap(), "7d", None, None, 1, 1, &[]).unwrap();
        assert_eq!(page.pagination.total_items, 2);
        assert_eq!(page.sessions[0].app_class, "chat");
    }

    #[test]
    fn activity_pages_count_complete_sessions_after_filtering() {
        let directory = tempdir().unwrap();
        let database = directory.path().join("pages.db");
        initialize_database(&database).unwrap();
        let connection = Connection::open(&database).unwrap();
        let day = (Utc::now().with_timezone(&ist()) - Duration::days(1)).date_naive();
        let base = parse_time(&format!("{day}T10:00:00+05:30")).unwrap();
        for (seconds, app) in [
            (0, "editor"),
            (45, "chat"),
            (120, "editor"),
            (241, "editor"),
            (480, "editor"),
        ] {
            let begin = base + Duration::seconds(seconds);
            connection
                .execute(
                    "INSERT INTO activity_samples (sampled_at, app_class, window_title, window_full, ended_at)
                 VALUES (?1, ?2, 'Notes', 'Notes', ?3)",
                    (
                        format_seconds(begin),
                        app,
                        format_seconds(begin + Duration::seconds(30)),
                    ),
                )
                .unwrap();
        }
        let page = |number, size| {
            read_activity(
                database.to_str().unwrap(),
                "7d",
                Some("editor".into()),
                Some(" nOTes ".into()),
                number,
                size,
                &[],
            )
            .unwrap()
        };
        let first = page(1, 2);
        assert_eq!(first.app_classes, ["chat", "editor"]);
        assert_eq!(first.pagination.total_items, 3);
        assert_eq!(first.pagination.total_pages, 2);
        assert_eq!(first.sessions.len(), 2);
        assert_eq!(
            first.sessions[0].start_at,
            format_seconds(base + Duration::seconds(480))
        );
        assert_eq!(
            first.sessions[1].start_at,
            format_seconds(base + Duration::seconds(241))
        );
        let last = page(2, 2);
        assert_eq!(last.sessions.len(), 1);
        let joined = &last.sessions[0];
        assert_eq!(joined.start_at, format_seconds(base));
        assert_eq!(joined.end_at, format_seconds(base + Duration::seconds(150)));
        assert_eq!(joined.sample_count, 2);
        assert_eq!(joined.duration_minutes, 1.0);
        assert!(page(3, 2).sessions.is_empty());
        assert!(page(1, 0).sessions.is_empty());
    }

    #[test]
    fn mappings_keep_custom_priority_order_and_unicode_matching() {
        let rule = |text: &str, label: &str, enabled, is_default| MappingRule {
            _id: text.into(),
            match_text: text.into(),
            display_label: label.into(),
            enabled,
            is_default,
        };
        let rules = [
            rule("project", "Default", true, true),
            rule("   ", "Empty", true, false),
            rule("project", "Disabled", false, false),
            rule(" CAFÉ ", " First ", true, false),
            rule("project", "Second", true, false),
        ];
        let prepared = prepare_rules(&rules);
        for class in ["zen", "code"] {
            let (_, label) = normalize_display_labels_with_mappings(
                class,
                "short",
                Some("Project Café"),
                &prepared,
            );
            assert_eq!(label, "First");
        }
    }

    #[test]
    fn applications_cap_interleaved_sessions_and_keep_ongoing_activity() {
        let directory = tempdir().unwrap();
        let database = directory.path().join("hyprtrack.db");
        initialize_database(&database).unwrap();
        let connection = Connection::open(&database).unwrap();
        let day = (Utc::now().with_timezone(&ist()) - Duration::days(1)).date_naive();
        let start = parse_time(&format!("{day}T09:00:00+05:30")).unwrap();
        let mut insert = connection
            .prepare("INSERT INTO activity_samples (sampled_at, app_class, window_title, window_full, ended_at, last_seen_at) VALUES (?1, ?2, ?3, ?3, ?4, ?5)")
            .unwrap();
        for minute in 0..6 {
            let draft = start + Duration::minutes(minute);
            let preview = draft + Duration::seconds(30);
            for (begin, title) in [(preview, "Preview"), (draft, "Draft 1")] {
                insert
                    .execute((
                        format_seconds(begin),
                        "editor",
                        title,
                        format_seconds(begin + Duration::seconds(30)),
                        Option::<String>::None,
                    ))
                    .unwrap();
            }
        }
        let ongoing = start + Duration::minutes(6);
        let checkpoint = ongoing + Duration::seconds(20);
        insert
            .execute((
                format_seconds(ongoing),
                "viewer",
                "Preview",
                Option::<String>::None,
                format_seconds(checkpoint),
            ))
            .unwrap();

        let rules = [MappingRule {
            _id: "draft".into(),
            match_text: "Draft".into(),
            display_label: "Document".into(),
            enabled: true,
            is_default: false,
        }];
        let path = database.to_str().unwrap();
        let applications = read_applications(path, "7d", None, &rules).unwrap();
        let rows: Vec<_> = applications
            .items
            .iter()
            .map(|item| {
                (
                    item.app_class.as_str(),
                    item.window_title.as_str(),
                    item.session_count,
                    item.minutes,
                    item.share,
                )
            })
            .collect();
        assert_eq!(
            rows,
            [
                ("editor", "Document", 5, 3.0, 47.37),
                ("editor", "Preview", 5, 3.0, 47.37),
                ("viewer", "Preview", 1, 0.33, 5.26),
            ]
        );
        assert_eq!(applications.items[2].last_seen, format_seconds(checkpoint));
        let filtered = read_applications(path, "7d", Some("  DOCument ".into()), &rules).unwrap();
        assert_eq!(filtered.items.len(), 1);
        assert_eq!(filtered.items[0].window_title, "Document");
        assert_eq!(filtered.items[0].share, 47.37);
        assert_eq!(filtered.items[0].session_count, 5);
        let history = read_activity(path, "7d", None, None, 1, 25, &rules).unwrap();
        assert_eq!(history.pagination.total_items, 13);
        assert_eq!(history.sessions[0].app_class, "viewer");
        assert_eq!(history.sessions[0].start_at, format_seconds(ongoing));
        assert_eq!(history.sessions[0].end_at, format_seconds(checkpoint));
        assert_eq!(history.sessions[0].duration_minutes, 0.33);
    }

    #[test]
    fn vscode_classes_share_one_label_without_rewriting_history() {
        let directory = tempdir().unwrap();
        let database = directory.path().join("hyprtrack.db");
        initialize_database(&database).unwrap();
        let connection = Connection::open(&database).unwrap();
        let now = Utc::now();
        let rules = vec![MappingRule {
            _id: "default-github".into(),
            match_text: "github".into(),
            display_label: "GitHub".into(),
            enabled: true,
            is_default: true,
        }];
        for class in ["com.microsoft.VSCode", "code", "code-oss", "vscode"] {
            connection.execute(
                "INSERT INTO activity_samples (sampled_at, app_class, window_title, window_full, ended_at) VALUES (?1, ?2, ?2, 'GitHub - Visual Studio Code', ?3)",
                ((now - Duration::minutes(30)).to_rfc3339(), class, (now - Duration::minutes(1)).to_rfc3339()),
            ).unwrap();
            assert_eq!(
                normalize_display_labels_with_mappings(
                    class,
                    class,
                    Some("GitHub - Visual Studio Code"),
                    &prepare_rules(&rules)
                ),
                ("VS Code".into(), "VS Code".into())
            );
        }
        let applications =
            read_applications(database.to_str().unwrap(), "30d", None, &rules).unwrap();
        assert_eq!(applications.items.len(), 1);
        assert_eq!(applications.items[0].app_class, "VS Code");
        assert_eq!(applications.items[0].window_title, "VS Code");
        let raw_class: String = connection
            .query_row(
                "SELECT app_class FROM activity_samples ORDER BY id LIMIT 1",
                [],
                |row| row.get(0),
            )
            .unwrap();
        assert_eq!(raw_class, "com.microsoft.VSCode");
    }

    #[test]
    fn github_history_is_normalized_before_the_chatgpt_fallback() {
        assert_eq!(
            normalize_display_labels_with_mappings(
                "zen",
                "Your Repositories",
                Some("Your Repositories — Zen Browser"),
                &[],
            ),
            ("zen".to_string(), "GitHub".to_string()),
        );
        assert_eq!(
            normalize_display_labels_with_mappings(
                "zen",
                "ChatGPT",
                Some("wrestle-R/dots-hyprland: Usability-first dotfiles — Zen Browser"),
                &[],
            ),
            ("zen".to_string(), "GitHub".to_string()),
        );
    }

    #[test]
    fn custom_mapping_rules_override_builtin_normalization() {
        let rules = vec![MappingRule {
            _id: "custom-dotfiles".to_string(),
            match_text: "dots-hyprland".to_string(),
            display_label: "Dotfiles".to_string(),
            enabled: true,
            is_default: false,
        }];

        assert_eq!(
            normalize_display_labels_with_mappings(
                "zen",
                "GitHub",
                Some("wrestle-R/dots-hyprland: Usability-first dotfiles — Zen Browser"),
                &prepare_rules(&rules),
            ),
            ("zen".to_string(), "Dotfiles".to_string()),
        );
    }

    #[test]
    fn disabling_focus_keeps_session_history_and_tracked_minutes() {
        let directory = tempdir().unwrap();
        let database = directory.path().join("hyprtrack.db");
        initialize_database(&database).unwrap();
        let start = resolve_range("7d").unwrap().start + Duration::days(2);
        let end = start + Duration::minutes(45);
        Connection::open(&database)
            .unwrap()
            .execute(
                "INSERT INTO activity_samples (sampled_at, ended_at, app_class, window_title, window_full)
                 VALUES (?1, ?2, 'editor', 'Example', 'Example')",
                [format_seconds(start), format_seconds(end)],
            )
            .unwrap();
        for (threshold, expected) in [(Some(25.0), 45.0), (None, 0.0), (Some(25.0), 45.0)] {
            let report = read_insights(database.to_str().unwrap(), "7d", threshold, &[]).unwrap();
            assert_eq!(report.comparisons.tracked_minutes.current, 45.0);
            assert_eq!(report.comparisons.average_session_minutes.current, 45.0);
            assert_eq!(report.focus_quality.focused_minutes, expected);
            assert_eq!(report.highlights.longest_focused_block_minutes, expected);
            assert_eq!(
                report.rhythm.iter().map(|c| c.focused_minutes).sum::<f64>(),
                expected
            );
        }
    }

    #[test]
    fn archived_days_preserve_streaks_and_do_not_create_partial_baselines() {
        let directory = tempdir().unwrap();
        let database = directory.path().join("hyprtrack.db");
        initialize_database(&database).unwrap();
        let connection = Connection::open(&database).unwrap();
        for day in ["2026-06-12", "2026-06-13"] {
            connection
                .execute(
                    "INSERT INTO activity_daily_summaries VALUES (?1, 'code', 3600, 2)",
                    [day],
                )
                .unwrap();
        }
        connection.execute("INSERT INTO activity_samples (sampled_at, ended_at, app_class, window_title, window_full) VALUES ('2026-06-14T10:00:00+05:30', '2026-06-14T11:00:00+05:30', 'code', 'VS Code', '')", []).unwrap();
        let end = parse_time("2026-06-14T12:00:00+05:30").unwrap();
        assert_eq!(calculate_streak(&connection, &end).unwrap(), 3);
        let previous = previous_range(&resolve_range("30d").unwrap());
        connection
            .execute(
                "INSERT OR IGNORE INTO activity_daily_summaries VALUES (?1, 'code', 3600, 2)",
                [previous.start.format("%Y-%m-%d").to_string()],
            )
            .unwrap();
        drop(connection);
        let insights = read_insights(database.to_str().unwrap(), "30d", Some(25.0), &[]).unwrap();
        assert!(insights.comparisons.focus_continuity.detail_archived);
        assert!(insights
            .comparisons
            .tracked_minutes
            .percent_change
            .is_none());
    }

    #[test]
    fn earlier_activity_tracks_checkpoints_across_dates_without_duplicates() {
        let directory = tempdir().unwrap();
        let db = directory.path().join("crossing.db");
        let conn = Connection::open(&db).unwrap();
        conn.execute_batch(
            "CREATE TABLE activity_samples (
                id INTEGER PRIMARY KEY, sampled_at TEXT NOT NULL, app_class TEXT NOT NULL,
                window_title TEXT NOT NULL, ended_at TEXT, last_seen_at TEXT
             );
             INSERT INTO activity_samples VALUES
               (1, '2026-06-12T23:00:00+05:30', 'a', 'long', '2026-06-14T01:05:00+05:30', NULL),
               (2, '2026-06-13T23:50:00+05:30', 'b', 'open', NULL, '2026-06-13T23:55:00+05:30'),
               (3, '2026-06-14T00:45:00+05:30', 'c', 'same day', '2026-06-14T01:10:00+05:30', NULL),
               (4, '2026-06-14T01:20:00+05:30', 'd', 'new', '2026-06-14T01:21:00+05:30', NULL);",
        )
        .unwrap();
        let range = EffectiveRange {
            start: parse_time("2026-06-14T01:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T02:00:00+05:30").unwrap(),
            ..resolve_range("today").unwrap()
        };
        let durations = || {
            read_samples(&conn, &range, &[])
                .unwrap()
                .iter()
                .map(sample_minutes)
                .collect::<Vec<_>>()
        };
        assert_eq!(durations(), [5.0, 10.0, 1.0]);
        initialize_database(&db).unwrap();
        assert_eq!(durations(), [5.0, 10.0, 1.0]);
        conn.execute(
            "UPDATE activity_samples SET last_seen_at='2026-06-14T01:07:00+05:30' WHERE id=2",
            [],
        )
        .unwrap();
        assert_eq!(durations(), [5.0, 7.0, 10.0, 1.0]);
        conn.execute(
            "UPDATE activity_samples SET ended_at=last_seen_at, last_seen_at=NULL WHERE id=2",
            [],
        )
        .unwrap();
        initialize_database(&db).unwrap();
        assert_eq!(durations(), [5.0, 7.0, 10.0, 1.0]);
        conn.execute(
            "UPDATE activity_samples SET ended_at='2026-06-13T23:58:00+05:30' WHERE id=2",
            [],
        )
        .unwrap();
        assert_eq!(durations(), [5.0, 10.0, 1.0]);
    }

    #[test]
    fn activity_filters_do_not_limit_the_hour_or_app_choices() {
        let directory = tempdir().unwrap();
        let db = directory.path().join("activity.db");
        initialize_database(&db).unwrap();
        let conn = Connection::open(&db).unwrap();
        conn.execute_batch(
            "INSERT INTO activity_samples (sampled_at, ended_at, app_class, window_title, window_full) VALUES
                ('2026-06-13T23:10:00+05:30', '2026-06-13T23:40:00+05:30', 'chat', 'Earlier', ''),
                ('2026-06-14T00:00:00+05:30', '2026-06-14T00:10:00+05:30', 'code', 'Work', ''),
                ('2026-06-14T00:10:00+05:30', '2026-06-14T00:15:00+05:30', 'chat', 'Café', '');",
        )
        .unwrap();
        let mut range = EffectiveRange {
            start: parse_time("2026-06-14T00:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T00:30:00+05:30").unwrap(),
            ..resolve_range("today").unwrap()
        };
        let (rows, classes, hour, _) =
            read_activity_history(&conn, &range, &[], Some("chat"), "café").unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].labels.window_title, "Café");
        assert_eq!(classes, ["VS Code", "chat"]);
        // Ten minutes before midnight plus fifteen from today's visible range.
        assert_eq!(hour.tracked_minutes, 25.0);
        range.start -= Duration::days(6);
        let (rows, classes, hour, _) =
            read_activity_history(&conn, &range, &[], None, "absent").unwrap();
        assert!(rows.is_empty());
        assert_eq!(classes, ["VS Code", "chat"]);
        assert_eq!(hour.tracked_minutes, 25.0);
    }

    #[test]
    fn activity_hour_matches_the_narrow_query_for_mixed_offsets() {
        let directory = tempdir().unwrap();
        let db = directory.path().join("offsets.db");
        initialize_database(&db).unwrap();
        let conn = Connection::open(&db).unwrap();
        conn.execute_batch(
            "INSERT INTO activity_samples (sampled_at, ended_at, app_class, window_title, window_full) VALUES
                ('2026-06-14T05:00:00Z', '2026-06-14T05:05:00Z', 'editor', 'A', ''),
                ('2026-06-14T09:59:30+05:30', '2026-06-14T10:00:15.500+05:30', 'editor', 'B', '');",
        )
        .unwrap();
        let range = EffectiveRange {
            start: parse_time("2026-06-14T00:00:00+05:30").unwrap(),
            end: parse_time("2026-06-14T11:00:00+05:30").unwrap(),
            ..resolve_range("today").unwrap()
        };
        let (rows, _, hour, _) = read_activity_history(&conn, &range, &[], None, "").unwrap();
        assert_eq!(rows.len(), 2);
        let narrow = EffectiveRange {
            start: range.end - Duration::hours(1),
            ..range
        };
        let expected = read_samples(&conn, &narrow, &[]).unwrap();
        assert_eq!(
            hour.tracked_minutes,
            round_minutes(expected.iter().map(sample_minutes).sum())
        );
    }

    #[test]
    fn last_hour_coverage_caps_open_interval_at_last_seen() {
        let directory = tempdir().unwrap();
        let database = directory.path().join("hyprtrack.db");
        initialize_database(&database).unwrap();
        Connection::open(&database)
            .unwrap()
            .execute(
                "INSERT INTO activity_samples (
                    sampled_at, app_class, window_title, window_full,
                    ended_at, last_seen_at, window_address
                 ) VALUES (?1, ?2, ?3, ?4, NULL, ?5, ?6)",
                (
                    "2026-06-14T10:30:00+05:30",
                    "code",
                    "VS Code",
                    "HyprTrack - Visual Studio Code",
                    "2026-06-14T10:45:00+05:30",
                    "abc",
                ),
            )
            .unwrap();

        let connection = open_database(database.to_str().unwrap()).unwrap();
        let window_end = parse_time("2026-06-14T11:00:00+05:30").unwrap();
        let range = EffectiveRange {
            start: window_end - Duration::hours(11),
            end: window_end,
            ..resolve_range("today").unwrap()
        };
        let (_, _, coverage, _) =
            read_activity_history(&connection, &range, &[], None, "").unwrap();

        assert_eq!(coverage.tracked_minutes, 15.0);
        assert_eq!(coverage.untracked_minutes, 45.0);
        assert_eq!(coverage.coverage_percent, 25.0);
        assert_eq!(coverage.window_start, "2026-06-14T10:00:00+05:30");
        assert_eq!(coverage.window_end, "2026-06-14T11:00:00+05:30");
    }

    #[test]
    fn streak_counts_each_recorded_local_date_once_across_offsets_and_archive() {
        let directory = tempdir().unwrap();
        let database = directory.path().join("hyprtrack.db");
        initialize_database(&database).unwrap();
        let connection = Connection::open(&database).unwrap();
        connection
            .execute_batch(
                "INSERT INTO activity_daily_summaries VALUES ('2026-06-01', 'code', 60, 1);
                 INSERT INTO activity_samples (sampled_at, app_class, window_title, window_full)
                 VALUES ('2026-06-02T01:00:00+05:30', 'code', 'Editor', 'Editor'),
                        ('2026-06-02T23:45:00Z', 'code', 'Editor', 'Editor'),
                        ('2026-06-03T10:00:00.500+05:30', 'zen', 'Browser', 'Browser'),
                        ('2026-06-06T10:00:00+05:30', 'code', 'Editor', 'Editor');",
            )
            .unwrap();
        let end = parse_time("2026-06-03T12:00:00+05:30").unwrap();
        assert_eq!(calculate_streak(&connection, &end).unwrap(), 3);
    }
}
