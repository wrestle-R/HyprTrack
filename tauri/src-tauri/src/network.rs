use chrono::{DateTime, Datelike, Duration, FixedOffset, TimeZone, Timelike, Utc};
use rusqlite::{Connection, OpenFlags, Row};
use serde::Serialize;
use std::collections::{BTreeMap, HashMap};

use crate::analytics::resolve_range;
use crate::storage::COVERAGE_LOOKBACK_SECONDS;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct NetworkPoint {
    bucket: String,
    label: String,
    rx_bytes: Option<u64>,
    tx_bytes: Option<u64>,
    observed_seconds: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct NetworkApplication {
    app_id: String,
    app_name: String,
    scope: String,
    rx_bytes: u64,
    tx_bytes: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct NetworkHealth {
    state: String,
    detail: String,
    updated_at: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct NetworkData {
    pub range_label: String,
    pub rx_bytes: u64,
    pub tx_bytes: u64,
    pub observed_seconds: i64,
    pub coverage_percent: f64,
    pub health: NetworkHealth,
    pub timeline: Vec<NetworkPoint>,
    pub applications: Vec<NetworkApplication>,
    pub archived_days: i64,
    pub archived_activity_days: i64,
}

#[derive(Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct NetworkSummary {
    pub rx_bytes: u64,
    pub tx_bytes: u64,
    pub measured: bool,
    pub setup_required: bool,
}

fn day_start(value: &str) -> Result<DateTime<FixedOffset>, String> {
    DateTime::parse_from_rfc3339(&format!("{value}T00:00:00+05:30"))
        .map_err(|error| error.to_string())
}

fn table_exists(connection: &Connection, name: &str) -> bool {
    connection
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type='table' AND name=?1)",
            [name],
            |row| row.get(0),
        )
        .unwrap_or(false)
}

fn row_text<'a>(row: &'a Row<'_>, index: usize) -> Result<&'a str, String> {
    row.get_ref(index)
        .map_err(|error| error.to_string())?
        .as_str()
        .map_err(|error| error.to_string())
}

fn open_snapshot(database: &str) -> Result<Connection, String> {
    let connection = Connection::open_with_flags(database, OpenFlags::SQLITE_OPEN_READ_ONLY)
        .map_err(|error| error.to_string())?;
    connection
        .busy_timeout(std::time::Duration::from_secs(3))
        .map_err(|e| e.to_string())?;
    // One snapshot: a compaction transaction cannot make rows disappear between
    // reading detail and reading summaries (or make them appear twice).
    connection
        .execute_batch("PRAGMA cache_size = -256; BEGIN DEFERRED")
        .map_err(|e| e.to_string())?;
    Ok(connection)
}

// The collector retains 30 full days plus today. A monthly report typically
// reads almost every detail row, and the timestamp index doesn't contain the
// byte counts. Avoid a second lookup per row unless older detail accumulated
// (e.g. compaction was delayed). Keep the exact bounds in both query plans.
fn detail_index_hint(
    connection: &Connection,
    key: &str,
    start: i64,
    end: i64,
) -> Result<&'static str, String> {
    if !matches!(key, "30d" | "all") {
        return Ok("");
    }
    let compacted: bool = connection
        .query_row(
            "SELECT NOT EXISTS(SELECT 1 FROM network_samples WHERE sampled_at < ?1)
                AND NOT EXISTS(SELECT 1 FROM network_samples WHERE sampled_at > ?2)",
            [start - Duration::days(1).num_seconds(), end],
            |row| row.get(0),
        )
        .map_err(|error| error.to_string())?;
    Ok(if compacted { "NOT INDEXED" } else { "" })
}

pub fn read_network_summary(database: &str, key: &str) -> Result<NetworkSummary, String> {
    let range = resolve_range(key)?;
    let connection = open_snapshot(database)?;
    if !table_exists(&connection, "network_samples") {
        return Ok(NetworkSummary::default());
    }
    let start = range.start.timestamp();
    let end = range.end.timestamp();
    let first_day = range.start.format("%Y-%m-%d").to_string();
    let last_day = range.end.format("%Y-%m-%d").to_string();
    let bounds = rusqlite::named_params! {
        ":start": start,
        ":end": end,
        ":first_day": first_day,
        ":last_day": last_day,
    };
    // Aggregate the high-volume detail rows. HAVING keeps an empty range
    // distinct from measured zero traffic. Archived rows are already grouped.
    let read_totals = |sql: &str| -> rusqlite::Result<NetworkSummary> {
        let mut totals = NetworkSummary::default();
        let mut statement = connection.prepare(sql)?;
        let mut rows = statement.query(bounds)?;
        while let Some(row) = rows.next()? {
            let rx: i64 = row.get(0)?;
            let tx: i64 = row.get(1)?;
            totals.rx_bytes += rx.max(0) as u64;
            totals.tx_bytes += tx.max(0) as u64;
            totals.measured = true;
        }
        Ok(totals)
    };
    let hint = detail_index_hint(&connection, key, start, end)?;
    let mut summary = match read_totals(&format!(
        "SELECT SUM(CASE WHEN rx_bytes < 0 THEN 0 ELSE rx_bytes END) AS rx,
                SUM(CASE WHEN tx_bytes < 0 THEN 0 ELSE tx_bytes END) AS tx
         FROM network_samples {hint}
         WHERE sampled_at BETWEEN :start AND :end HAVING rx IS NOT NULL OR tx IS NOT NULL
         UNION ALL
         SELECT rx_bytes, tx_bytes FROM network_daily_summaries WHERE day BETWEEN :first_day AND :last_day",
    )) {
        // SQLite SUM stops at i64::MAX. Retry with the original unsigned
        // accumulator in the same snapshot, without converting to floats.
        Err(rusqlite::Error::SqliteFailure(_, Some(message))) if message == "integer overflow" => {
            read_totals(
                "SELECT rx_bytes, tx_bytes FROM network_samples WHERE sampled_at BETWEEN :start AND :end
                 UNION ALL
                 SELECT rx_bytes, tx_bytes FROM network_daily_summaries WHERE day BETWEEN :first_day AND :last_day",
            )
        }
        result => result,
    }.map_err(|error| error.to_string())?;
    if !summary.measured {
        summary.measured = connection
            .query_row(
                "SELECT EXISTS(
                    SELECT 1 FROM network_coverage
                    WHERE :start < :end AND ended_at>:start AND started_at<:end AND ended_at>started_at
                 ) OR EXISTS(
                    SELECT 1 FROM network_daily_coverage
                    WHERE day BETWEEN :first_day AND :last_day AND observed_seconds>0
                 )",
                bounds,
                |row| row.get(0),
            )
            .map_err(|e| e.to_string())?;
    }
    summary.setup_required = connection
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM network_status WHERE id=1 AND state='setup_required')",
            [],
            |row| row.get(0),
        )
        .map_err(|e| e.to_string())?;
    Ok(summary)
}

pub fn read_network(database: &str, key: &str) -> Result<NetworkData, String> {
    let connection = open_snapshot(database)?;
    let ist = FixedOffset::east_opt(19_800).unwrap();
    let now = Utc::now().with_timezone(&ist);
    let mut range = resolve_range(if key == "all" { "today" } else { key })?;
    let mut data = NetworkData {
        range_label: range.label.clone(),
        rx_bytes: 0,
        tx_bytes: 0,
        observed_seconds: 0,
        coverage_percent: 0.0,
        health: NetworkHealth {
            state: "not_running".into(),
            detail: "Start the HyprTrack collector to record internet usage.".into(),
            updated_at: None,
        },
        timeline: vec![],
        applications: vec![],
        archived_days: 0,
        archived_activity_days: 0,
    };
    if !table_exists(&connection, "network_samples") {
        return Ok(data);
    }
    if key == "all" {
        let earliest: Option<i64> = connection.query_row(
            "SELECT MIN(ts) FROM (SELECT MIN(sampled_at) ts FROM network_samples UNION ALL SELECT MIN(started_at) FROM network_coverage)",
            [], |r| r.get(0)).map_err(|e| e.to_string())?;
        let archived: Option<String> = connection
            .query_row("SELECT MIN(day) FROM network_daily_summaries", [], |r| {
                r.get(0)
            })
            .map_err(|e| e.to_string())?;
        let mut start = earliest
            .and_then(|ts| ist.timestamp_opt(ts, 0).single())
            .unwrap_or(range.start);
        if let Some(day) = archived {
            start = start.min(day_start(&day)?);
        }
        range.start = start
            .with_hour(0)
            .unwrap()
            .with_minute(0)
            .unwrap()
            .with_second(0)
            .unwrap();
        range.label = "All recorded history".into();
        data.range_label = range.label.clone();
    }
    if let Ok((state, detail, timestamp)) = connection.query_row(
        "SELECT state, detail, updated_at FROM network_status WHERE id=1",
        [],
        |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, i64>(2)?,
            ))
        },
    ) {
        let stale =
            matches!(state.as_str(), "recording" | "starting") && now.timestamp() - timestamp > 20;
        data.health = NetworkHealth {
            state: if stale { "stale".into() } else { state },
            detail: if stale {
                "The collector has stopped reporting. Existing history is safe.".into()
            } else {
                detail
            },
            updated_at: ist
                .timestamp_opt(timestamp, 0)
                .single()
                .map(|dt| dt.to_rfc3339()),
        };
    }
    let monthly = key == "all" && (range.end - range.start).num_days() > 90;
    let bucket_key = |dt: DateTime<FixedOffset>| -> String {
        if key == "today" {
            dt.format("%Y-%m-%dT%H").to_string()
        } else if monthly {
            dt.format("%Y-%m").to_string()
        } else {
            dt.format("%Y-%m-%d").to_string()
        }
    };
    let mut buckets = Vec::new();
    let mut cursor = range.start;
    while cursor < range.end {
        buckets.push((cursor, 0_u64, 0_u64, 0_i64));
        cursor = if key == "today" {
            cursor + Duration::hours(1)
        } else if monthly {
            let (year, month) = if cursor.month() == 12 {
                (cursor.year() + 1, 1)
            } else {
                (cursor.year(), cursor.month() + 1)
            };
            ist.with_ymd_and_hms(year, month, 1, 0, 0, 0)
                .single()
                .ok_or("Invalid month")?
        } else {
            cursor + Duration::days(1)
        };
    }
    // IST hours and days have fixed widths. For all-history months the
    // first bucket can start mid-month, so search the actual boundaries.
    let start = range.start.timestamp();
    let end = range.end.timestamp();
    let starts: Vec<_> = buckets.iter().map(|b| b.0.timestamp()).collect();
    let bucket_index = |timestamp: i64| -> Option<usize> {
        if timestamp < start || starts.is_empty() {
            return None;
        }
        if monthly {
            return starts.partition_point(|&t| t <= timestamp).checked_sub(1);
        }
        let width = if key == "today" { 3600 } else { 86_400 };
        Some(((timestamp - start) / width).min(starts.len() as i64 - 1) as usize)
    };
    // There are usually only three scopes, but thousands of applications.
    // Group by scope first so that we allocate one lookup table per scope.
    let mut apps = BTreeMap::<String, HashMap<Vec<u8>, (i64, NetworkApplication)>>::new();
    let mut add = |timestamp: i64, label_order: i64, row: &Row<'_>| -> Result<(), String> {
        // Validate text on insertion. A matching key has identical UTF-8 bytes.
        let value = row.get_ref(1).map_err(|error| error.to_string())?;
        let rusqlite::types::ValueRef::Text(app_id) = value else {
            return Err("Invalid network application ID".into());
        };
        let scope = row_text(row, 3)?;
        let rx: i64 = row.get(4).map_err(|error| error.to_string())?;
        let tx: i64 = row.get(5).map_err(|error| error.to_string())?;
        let rx = rx.max(0) as u64;
        let tx = tx.max(0) as u64;
        let by_id = match apps.get_mut(scope) {
            Some(by_id) => by_id,
            None => apps.entry(scope.to_owned()).or_default(),
        };
        if let Some((first, app)) = by_id.get_mut(app_id) {
            // A table scan can return detail rows out of timestamp order.
            if label_order < *first {
                row_text(row, 2)?.clone_into(&mut app.app_name);
                *first = label_order;
            }
            app.rx_bytes += rx;
            app.tx_bytes += tx;
        } else {
            by_id.insert(
                app_id.to_owned(),
                (
                    label_order,
                    NetworkApplication {
                        app_id: value
                            .as_str()
                            .map_err(|error| error.to_string())?
                            .to_owned(),
                        app_name: row_text(row, 2)?.to_owned(),
                        scope: scope.to_owned(),
                        rx_bytes: rx,
                        tx_bytes: tx,
                    },
                ),
            );
        }
        if let Some(i) = bucket_index(timestamp) {
            let bucket = &mut buckets[i];
            bucket.1 += rx;
            bucket.2 += tx;
        }
        data.rx_bytes += rx;
        data.tx_bytes += tx;
        Ok(())
    };
    let hint = detail_index_hint(&connection, key, start, end)?;
    let mut statement = connection
        .prepare(&format!(
            "SELECT sampled_at, app_id, app_name, scope, rx_bytes, tx_bytes
             FROM network_samples {hint} WHERE sampled_at BETWEEN ?1 AND ?2"
        ))
        .map_err(|e| e.to_string())?;
    let mut rows = statement.query([start, end]).map_err(|e| e.to_string())?;
    while let Some(row) = rows.next().map_err(|e| e.to_string())? {
        let timestamp = row.get(0).map_err(|e| e.to_string())?;
        add(timestamp, timestamp, row)?;
    }
    let mut statement = connection.prepare("SELECT day, app_id, app_name, scope, rx_bytes, tx_bytes FROM network_daily_summaries WHERE day>=?1 AND day<=?2 ORDER BY day, app_id, scope").map_err(|e| e.to_string())?;
    let mut rows = statement
        .query([
            range.start.format("%Y-%m-%d").to_string(),
            range.end.format("%Y-%m-%d").to_string(),
        ])
        .map_err(|e| e.to_string())?;
    // The archive is ordered by day, with one row per app and scope.
    let mut last_day = String::new();
    let mut midnight = 0;
    while let Some(row) = rows.next().map_err(|e| e.to_string())? {
        let day = row_text(row, 0)?;
        if last_day != day || last_day.is_empty() {
            midnight = day_start(day)?.timestamp();
            day.clone_into(&mut last_day);
        }
        // Detail labels take precedence over the first archived label.
        add(midnight, i64::MAX, row)?;
    }
    drop(add);
    // Seek directly to recent intervals. An older row can only overlap
    // the range if it spans more than the lookback. The strict split keeps
    // those two sets disjoint, even at the exact boundary.
    let mut statement = connection
        .prepare(&format!(
            "SELECT started_at, ended_at FROM network_coverage
             WHERE started_at >= ?1 - {COVERAGE_LOOKBACK_SECONDS} AND started_at < ?2 AND ended_at > ?1
             UNION ALL
             SELECT started_at, ended_at FROM network_coverage
             WHERE started_at < ?1 - {COVERAGE_LOOKBACK_SECONDS} AND ended_at > ?1
               AND ended_at > started_at + {COVERAGE_LOOKBACK_SECONDS}"
        ))
        .map_err(|e| e.to_string())?;
    let rows = statement
        .query_map([start, end], |r| {
            Ok((r.get::<_, i64>(0)?, r.get::<_, i64>(1)?))
        })
        .map_err(|e| e.to_string())?;
    for row in rows {
        let (start, end) = row.map_err(|e| e.to_string())?;
        let mut start = start.max(range.start.timestamp());
        let end = end.min(range.end.timestamp());
        if start >= end {
            continue;
        }
        data.observed_seconds += end - start;
        // Find the bucket containing the start, then split only at chart boundaries.
        if let Some(first) = bucket_index(start) {
            for (i, bucket) in buckets.iter_mut().enumerate().skip(first) {
                let boundary = starts.get(i + 1).copied().unwrap_or(end).min(end);
                bucket.3 += boundary - start;
                if boundary == end {
                    break;
                }
                start = boundary;
            }
        }
    }
    let mut statement = connection
        .prepare(
            "SELECT day, observed_seconds FROM network_daily_coverage WHERE day>=?1 AND day<=?2",
        )
        .map_err(|e| e.to_string())?;
    let rows = statement
        .query_map(
            [
                range.start.format("%Y-%m-%d").to_string(),
                range.end.format("%Y-%m-%d").to_string(),
            ],
            |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?)),
        )
        .map_err(|e| e.to_string())?;
    for row in rows {
        let (day, seconds) = row.map_err(|e| e.to_string())?;
        if let Some(i) = bucket_index(day_start(&day)?.timestamp()) {
            buckets[i].3 += seconds;
        }
        data.observed_seconds += seconds;
    }
    let duration = (range.end - range.start).num_seconds().max(1);
    data.coverage_percent = ((data.observed_seconds as f64 / duration as f64) * 1000.0)
        .round()
        .clamp(0.0, 1000.0)
        / 10.0;
    data.timeline = buckets
        .into_iter()
        .map(|(dt, rx, tx, seconds)| NetworkPoint {
            label: if key == "today" {
                dt.format("%-I %p").to_string()
            } else if monthly {
                dt.format("%b %Y").to_string()
            } else {
                dt.format("%d %b").to_string()
            },
            bucket: bucket_key(dt),
            rx_bytes: (seconds > 0 || rx > 0 || tx > 0).then_some(rx),
            tx_bytes: (seconds > 0 || rx > 0 || tx > 0).then_some(tx),
            observed_seconds: seconds,
        })
        .collect();
    data.applications = apps
        .into_values()
        .flat_map(HashMap::into_values)
        .map(|(_, app)| app)
        .collect();
    // Keep ties deterministic even though the app lookup is unordered.
    let total = |app: &NetworkApplication| u128::from(app.rx_bytes) + u128::from(app.tx_bytes);
    data.applications.sort_unstable_by(|a, b| {
        total(b)
            .cmp(&total(a))
            .then_with(|| a.app_id.cmp(&b.app_id))
            .then_with(|| a.scope.cmp(&b.scope))
    });
    data.archived_days = connection
        .query_row(
            "SELECT COUNT(DISTINCT day) FROM network_daily_summaries",
            [],
            |r| r.get(0),
        )
        .map_err(|e| e.to_string())?;
    data.archived_activity_days = connection
        .query_row(
            "SELECT COUNT(DISTINCT day) FROM activity_daily_summaries",
            [],
            |r| r.get(0),
        )
        .map_err(|e| e.to_string())?;
    Ok(data)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::storage::initialize_database;

    #[test]
    fn summary_retries_signed_overflow_without_double_counting_detail_or_archive() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("network.db");
        initialize_database(&path).unwrap();
        let connection = Connection::open(&path).unwrap();
        let range = resolve_range("7d").unwrap();
        let start = range.start.timestamp();
        connection
            .execute(
                "INSERT INTO network_samples VALUES
             (?1, 'a', 'A', 'app', 11, 5000000000000000000),
             (?2, 'b', 'B', 'app', 17, 5000000000000000000)",
                [start, start + 1],
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO network_daily_summaries VALUES (?1, 'a', 'A', 'app', 9, 12)",
                [range.start.format("%Y-%m-%d").to_string()],
            )
            .unwrap();

        let summary = read_network_summary(path.to_str().unwrap(), "7d").unwrap();
        assert!(summary.measured);
        assert_eq!(
            (summary.rx_bytes, summary.tx_bytes),
            (37, 10_000_000_000_000_000_012)
        );
    }

    #[test]
    fn dataflow_preserves_scope_ties_and_first_label_across_archived_days() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("network.db");
        initialize_database(&path).unwrap();
        let connection = Connection::open(&path).unwrap();
        let range = resolve_range("7d").unwrap();
        let start = range.start;
        connection
            .execute(
                "INSERT INTO network_samples VALUES (?1, 'a', 'Current', 'app', 5, 1)",
                [start.timestamp() + 2 * 86400],
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO network_daily_summaries VALUES
             (?1, 'a', 'Old', 'app', 2, 2),
             (?1, 'a', 'Service', 'system', 4, 6),
             (?2, 'b', 'Other', 'legacy', 7, 3)",
                [
                    start.format("%Y-%m-%d").to_string(),
                    (start + Duration::days(1)).format("%Y-%m-%d").to_string(),
                ],
            )
            .unwrap();

        let data = read_network(path.to_str().unwrap(), "7d").unwrap();
        assert_eq!(data.timeline[0].rx_bytes, Some(6));
        assert_eq!(data.timeline[1].rx_bytes, Some(7));
        assert_eq!(data.timeline[2].rx_bytes, Some(5));
        let labels: Vec<_> = data
            .applications
            .iter()
            .map(|app| (app.app_name.as_str(), app.scope.as_str()))
            .collect();
        assert_eq!(
            labels,
            [
                ("Current", "app"),
                ("Service", "system"),
                ("Other", "legacy")
            ]
        );
    }

    #[test]
    fn combines_archived_and_recent_usage_without_treating_gaps_as_zero() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("network.db");
        initialize_database(&path).unwrap();
        let connection = Connection::open(&path).unwrap();
        connection.execute_batch("INSERT INTO network_daily_summaries VALUES ('2026-01-01', 'zen', 'Zen', 'app', 1000, 100); INSERT INTO network_daily_coverage VALUES ('2026-01-01', 10);").unwrap();
        let now = Utc::now().timestamp() - 2;
        connection
            .execute(
                "INSERT INTO network_samples VALUES (?1, 'zen', 'Zen', 'app', 500, 50)",
                [now],
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO network_coverage VALUES (?1, ?2)",
                [now - 5, now],
            )
            .unwrap();
        let all = read_network(path.to_str().unwrap(), "all").unwrap();
        assert_eq!((all.rx_bytes, all.tx_bytes), (1500, 150));
        assert_eq!(all.applications.len(), 1);
        assert_eq!(all.observed_seconds, 15);
        assert!(all.timeline.iter().any(|point| point.rx_bytes.is_none()));
        assert_eq!(all.archived_days, 1);
        let today = read_network(path.to_str().unwrap(), "today").unwrap();
        assert_eq!(today.rx_bytes, 500);
        assert!(read_network(path.to_str().unwrap(), "invalid").is_err());
    }

    #[test]
    fn daily_buckets_split_coverage_at_ist_midnight() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("network.db");
        initialize_database(&path).unwrap();
        let connection = Connection::open(&path).unwrap();
        let range = resolve_range("7d").unwrap();
        let midnight = (range.start + Duration::days(2)).timestamp();
        connection
            .execute(
                "INSERT INTO network_coverage VALUES (?1, ?2)",
                [midnight - 2, midnight + 3],
            )
            .unwrap();
        connection
            .execute(
                "INSERT INTO network_samples VALUES (?1, 'zen', 'Zen', 'app', 6, 8)",
                [midnight],
            )
            .unwrap();

        let week = read_network(path.to_str().unwrap(), "7d").unwrap();
        assert_eq!(week.observed_seconds, 5);
        assert_eq!(week.timeline[0].rx_bytes, None);
        assert_eq!(week.timeline[1].observed_seconds, 2);
        assert_eq!(week.timeline[1].rx_bytes, Some(0));
        assert_eq!(week.timeline[2].observed_seconds, 3);
        assert_eq!(week.timeline[2].rx_bytes, Some(6));
        assert_eq!(week.timeline[2].tx_bytes, Some(8));
    }

    #[test]
    fn summary_preserves_coverage_only_and_setup_states() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("network.db");
        let database = path.to_str().unwrap();
        let connection = Connection::open(&path).unwrap();
        assert!(!read_network_summary(database, "7d").unwrap().measured);
        initialize_database(&path).unwrap();
        connection
            .execute(
                "INSERT INTO network_status VALUES (1, 'setup_required', '', 0)",
                [],
            )
            .unwrap();
        let summary = read_network_summary(database, "7d").unwrap();
        assert!(!summary.measured);
        assert!(summary.setup_required);

        let start = resolve_range("7d").unwrap().start.timestamp();
        connection
            .execute(
                "INSERT INTO network_coverage VALUES (?1, ?2), (?3, ?3)",
                [start - 5, start, start + 1],
            )
            .unwrap();
        assert!(!read_network_summary(database, "7d").unwrap().measured);
        connection
            .execute(
                "UPDATE network_coverage SET ended_at=?1 WHERE started_at=?2",
                [start + 2, start - 5],
            )
            .unwrap();
        let summary = read_network_summary(database, "7d").unwrap();
        assert!(summary.measured);
        assert_eq!((summary.rx_bytes, summary.tx_bytes), (0, 0));
    }

    #[test]
    fn summary_matches_dataflow_for_zero_samples_and_large_raw_and_archived_totals() {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("network.db");
        let database = path.to_str().unwrap();
        initialize_database(&path).unwrap();
        let connection = Connection::open(&path).unwrap();
        let range = resolve_range("7d").unwrap();
        connection
            .execute(
                "INSERT INTO network_samples VALUES (?1, 'zen', 'Zen', 'app', 0, 0)",
                [range.start.timestamp() + 60],
            )
            .unwrap();
        assert!(read_network_summary(database, "7d").unwrap().measured);
        connection
            .execute_batch("UPDATE network_samples SET rx_bytes=5000000000000000000, tx_bytes=35;")
            .unwrap();
        connection
            .execute(
                "INSERT INTO network_daily_summaries VALUES (?1, 'zen', 'Zen', 'app', 5000000000000000000, 65)",
                [range.start.format("%Y-%m-%d").to_string()],
            )
            .unwrap();
        let summary = read_network_summary(database, "7d").unwrap();
        let dataflow = read_network(database, "7d").unwrap();
        assert_eq!(
            (summary.rx_bytes, summary.tx_bytes),
            (10_000_000_000_000_000_000, 100)
        );
        assert_eq!(
            (summary.rx_bytes, summary.tx_bytes),
            (dataflow.rx_bytes, dataflow.tx_bytes)
        );
    }
}
