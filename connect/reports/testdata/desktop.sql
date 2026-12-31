-- Activity schema from collector/hyprtrack-monitor.py and partial indexes
-- from tauri/src-tauri/src/storage.rs. Load collector/network-schema.sql first.
CREATE TABLE activity_samples (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    sampled_at TEXT NOT NULL,
    app_class TEXT NOT NULL,
    window_title TEXT NOT NULL,
    window_full TEXT NOT NULL,
    ended_at TEXT,
    last_seen_at TEXT,
    window_address TEXT
);
CREATE INDEX activity_samples_by_start ON activity_samples(sampled_at);
CREATE INDEX activity_samples_by_end ON activity_samples(ended_at);
CREATE INDEX activity_samples_crossing_date ON activity_samples(sampled_at)
    WHERE substr(ended_at, 1, 10) > substr(sampled_at, 1, 10)
       OR substr(last_seen_at, 1, 10) > substr(sampled_at, 1, 10);
CREATE INDEX network_long_coverage ON network_coverage(ended_at)
    WHERE ended_at > started_at + 86400;
