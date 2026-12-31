"""Grow only the disposable fixture created by TestScale. No copies of real data."""
import datetime as dt
import pathlib
import sqlite3
import sys

root = pathlib.Path(sys.argv[1]).resolve()
if root.parent != pathlib.Path.cwd() or not root.name.startswith(".scale-"):
    raise ValueError("expected a private test directory")
target = int(sys.argv[2]) * 1024**2
path = root / "synthetic.db"
ist = dt.timezone(dt.timedelta(hours=5, minutes=30))
db = sqlite3.connect(path)
db.executescript("""
PRAGMA journal_mode = OFF;
PRAGMA synchronous = OFF;
PRAGMA cache_size = -16384;
PRAGMA temp_store = MEMORY;
""")
if not db.execute("SELECT 1 FROM sqlite_schema WHERE name='activity_samples'").fetchone():
    db.executescript(pathlib.Path("../../collector/network-schema.sql").read_text())
    db.executescript(pathlib.Path("testdata/desktop.sql").read_text())
    db.execute("UPDATE history_policy SET mode='forever'")

# A five-second collector flush can contain several processes. Lighter weekends
# and a lunch break vary the day's footprint. All strings are synthetic.
apps = ["firefox", "code", "kitty", "spotify", "slack", "obsidian", "nautilus",
        "gimp", "thunderbird", "discord", "signal", "calc", "steam", "zoom",
        "scanner", "syncthing", "updater", "unattributed"]
db.execute("CREATE TEMP TABLE apps(i INTEGER PRIMARY KEY, id TEXT, name TEXT, scope TEXT)")
db.executemany("INSERT INTO apps VALUES (?,?,?,?)", [
    (i, app, app.title(), "app" if i < 15 else "unknown" if i == 17 else "system")
    for i, app in enumerate(apps)])
db.executescript("""
CREATE TEMP TABLE clock AS
WITH RECURSIVE ticks(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM ticks WHERE i < 5759)
SELECT i, i*5 + 32400 + (i >= 2880)*3600 AS sec FROM ticks;
CREATE TEMP TABLE streams(i INTEGER PRIMARY KEY);
INSERT INTO streams VALUES (0),(1),(2),(3);
""")
days = db.execute("SELECT COUNT(*) FROM network_coverage").fetchone()[0] // 2
page = db.execute("PRAGMA page_size").fetchone()[0]
while db.execute("PRAGMA page_count").fetchone()[0] * page < target:
    date = dt.date(2025, 12, 31) - dt.timedelta(days=days)
    start = int(dt.datetime.combine(date, dt.time(), ist).timestamp())
    n = 5760 if date.weekday() < 5 else 4320
    values = dict(t=start, d=days, n=n)
    db.executemany("INSERT INTO network_coverage VALUES (?,?)", [
        (start + 32400, start + 46800), (start + 50400, start + 50400 + (n - 2880) * 5)])
    db.execute("""
        INSERT INTO network_samples
        SELECT :t+c.sec+5, a.id, a.name, a.scope,
               ((c.i*1039 + :d*719 + s.i*4967) % 500000) >> (3*s.i),
               ((c.i*119 + :d*397 + s.i*211) % 80000) >> (2*s.i)
        FROM clock c CROSS JOIN streams s JOIN apps a
          ON a.i = ((c.i/67 + :d) % 7 + 7*s.i + c.i/229) % 18
        WHERE c.i < :n AND (c.i + :d) % 13 < CASE s.i WHEN 0 THEN 12
            WHEN 1 THEN 8 WHEN 2 THEN 3 ELSE 1 END
        """, values)
    db.execute("""
        INSERT INTO activity_samples(sampled_at, app_class, window_title,
                         window_full, ended_at, last_seen_at, window_address)
        SELECT strftime('%Y-%m-%dT%H:%M:%f+05:30',:t+19800+c.sec,'unixepoch'),
               a.id, printf('Example document %d',c.i),
               printf('Example document %d | Sample project %d | %s',c.i,:d,a.name),
               strftime('%Y-%m-%dT%H:%M:%f+05:30',:t+19800+c.sec+25,'unixepoch'),
               strftime('%Y-%m-%dT%H:%M:%f+05:30',:t+19800+c.sec+25,'unixepoch'),
               printf('0x%08x', a.i*29+50124)
        FROM clock c JOIN apps a ON a.i = CASE WHEN c.i%85=0 THEN (c.i/5+:d)%15
                                                 ELSE ((c.i/15)*7+:d)%9 END
        WHERE c.i < :n AND c.i%5=0 AND c.i%115 != 0
        """, values)
    days += 1
    if days % 40 == 0:
        db.commit()
db.commit()
db.close()
print(days)
