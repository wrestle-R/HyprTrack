# Desktop Connect report benchmarks

The current one-day dashboard returned **1,167 bytes of JSON** from both the 10 MiB and 5 GiB synthetic histories. The app asks the device that owns the database to run the query. It never copies the SQLite file.

## Current provider on an isolated Linux machine

The Dec 31, 2026 run used [f95a9d3](https://github.com/wrestle-R/HyprTrack/commit/f95a9d3abba95264ac5b88008c16f4537a392150) on Debian amd64 with four virtual CPUs, Go 1.27.5 and two Go workers. Times below are median / p95 for 21 reads after the first read, in milliseconds. Each dashboard exchange was 1,281 bytes including the request and frame headers. The 10 MiB history has only 11 days of records.

| Target | First day query | Day | Week | 30 days |
|---|---:|---:|---:|---:|
| 10 MiB | 11.38 | 9.07 / 9.91 | 47.10 / 48.40 | 74.54 / 77.64 |
| 100 MiB | 9.47 | 9.07 / 9.95 | 47.99 / 50.98 | 199.91 / 204.53 |
| 500 MiB | 10.19 | 8.96 / 9.53 | 49.40 / 50.83 | 204.35 / 207.78 |
| 1 GiB | 10.52 | 10.50 / 13.76 | 50.14 / 50.84 | 202.00 / 207.70 |
| 5 GiB | 11.01 | 9.89 / 10.82 | 52.20 / 53.20 | 211.07 / 216.23 |

At 5 GiB the process used 10.79 ms of CPU per day query and 222.08 ms per 30-day query. The 30-day reply had 24,907 bytes of JSON. Fast DEFLATE reduced it to 6,538 bytes. The default level took it to 5,841 bytes. The connection leaves small replies uncompressed. Process peak RSS for the sweep was 29.28 MiB.

## A full year on the same machine

The [year test](year_scale_test.go) checks each date and interval against a schedule generated independently of the query. It grows a fresh 375 MiB fixture and then applies the collector’s Smart storage maintenance as of January 1, 2026. These are single runs. Elapsed time includes all pages on the provider, excluding network latency, client decoding and drawing.

| Request for 2025 | Pages | Records | Elapsed | CPU | JSON bytes |
|---|---:|---:|---:|---:|---:|
| Keep everything, summaries | 12 | 365 | 2,492 ms | 2,573 ms | 303,294 |
| Smart storage, summaries | 12 | 365 | 318 ms | 340 ms | 289,497 |
| All intervals, same year requested on every page | 17 | 17,263 | 6,016 ms | 6,946 ms | 519,242 |
| All intervals, Android’s shorter date ranges | 19 | 17,263 | 363 ms | 406 ms | 519,391 |

Android divides selections longer than a month into groups of at most 20 days. The desktop then scans only that group for the next interval page. The test checked the same 17,263 start and end pairs in order. Two extra round trips can matter on a slow connection. Smart storage withheld the annual overlap because older intervals had been summarized. It still provided the 365 daily totals and 1,426 detailed intervals for the last 30 days.

The full report with per-app network rankings missed two seconds under Keep everything.

## What the story needs

Wrapped shows how much data moved each day. The first page still includes network rankings and advertises support for daily totals. A new phone can then request totals for the remaining days. Dataflow still gets the rankings.

On December 31, 2026 UTC I ran the same test on Arch Linux amd64 with Go 1.27.5 and two Go workers. Each of three runs generated a fresh 375 MiB history. The full report ran first, then Wrapped, in each storage mode. Filesystem caches and other work on the machine can affect the results. Each variant served all 365 days in 12 pages.

| Storage and request | Median elapsed | Elapsed range | Median CPU | Response bytes |
|---|---:|---:|---:|---:|
| Keep everything, full | 3,215 ms | 3,211–3,324 ms | 3,258 ms | 303,315 |
| Keep everything, Wrapped | 1,477 ms | 1,384–1,492 ms | 1,528 ms | 193,755 |
| Smart storage, full | 355 ms | 335–411 ms | 366 ms | 289,518 |
| Smart storage, Wrapped | 193 ms | 186–196 ms | 206 ms | 179,958 |

These are provider times and uncompressed JSON bytes. They exclude interval requests for Combined, the connection, and drawing on the phone. Both formats check each date against the generated schedule. Rerun from the `connect` directory with `GOMAXPROCS=2 go test -count=1 -v -timeout=6m -run '^TestYearScale$/^(keep|smart)$/^summary$' ./reports -args -year-scale`.

## Earlier laptop measurements

The original day report used 1,150 bytes before the provider exposed the difference between missing activity and a recorded zero. The laptop and isolated machine have different hardware and workloads. Their timings do not measure a code change in isolation.

Each cell shows median / p95 in milliseconds for 21 calls after one separately timed warm-up. Each call opens its own read-only SQLite snapshot. Times include parsing, SQL, aggregation, labels and JSON encoding. Compression runs outside the timer. Timeline and intervals measure the first page of a seven-day request.

### First run

| Database, MiB | History, days | Dashboard, 1 day | Summary, 7 days | Summary, 30 days | Timeline | Intervals |
|---:|---:|---:|---:|---:|---:|---:|
| 10.289 | 11 | 29.41 / 37.95 | 204.34 / 304.30 | 197.19 / 236.79 | 19.46 / 23.33 | 22.15 / 23.14 |
| 100.871 | 108 | 16.25 / 25.35 | 105.38 / 148.59 | 384.86 / 448.31 | 19.58 / 21.48 | 19.34 / 22.84 |
| 500.051 | 533 | 15.25 / 17.49 | 104.53 / 132.56 | 536.32 / 608.46 | 13.58 / 20.80 | 18.51 / 20.65 |
| 1,024.527 | 1,087 | 32.47 / 38.81 | 127.70 / 148.70 | 712.45 / 855.32 | 34.67 / 50.81 | 25.50 / 44.34 |
| 5,120.215 | 5,381 | 16.25 / 22.99 | 99.07 / 170.36 | 343.48 / 494.59 | 8.65 / 9.74 | 8.79 / 12.44 |

On the first run the dashboard met the 50 ms local target at p95 on all five sizes. **The 30-day query missed 500 ms at both 500 MiB and 1 GiB**, even at the median. The 10 MiB fixture covered only 11 of the 30 days. The machine had other workloads, and timings varied within and between runs. These measurements do not establish that larger histories are faster.

### Repeat after time-zone and cancellation changes

The second sweep included cancellation support and the final time-zone and identifier handling. It generated a new database at the same sizes. The 100 MiB case missed both latency targets at p95. On that size, the 30-day median was under 500 ms. Both runs are shown because machine load varied, so the difference between runs cannot be attributed to the code changes.

| Target, MiB | Dashboard, 1 day | Summary, 7 days | Summary, 30 days | Timeline | Intervals |
|---:|---:|---:|---:|---:|---:|
| 10 | 16.36 / 25.87 | 106.98 / 130.94 | 186.34 / 282.06 | 22.93 / 37.43 | 20.19 / 23.40 |
| 100 | 29.11 / 61.92 | 186.90 / 233.63 | 446.98 / 624.13 | 9.43 / 16.29 | 8.38 / 9.98 |
| 500 | 14.60 / 22.23 | 78.50 / 95.47 | 289.08 / 308.21 | 8.40 / 10.41 | 8.35 / 11.77 |
| 1,024 | 14.30 / 20.29 | 73.71 / 89.98 | 278.82 / 321.83 | 7.89 / 8.33 | 7.98 / 8.57 |
| 5,120 | 13.52 / 18.07 | 79.40 / 93.37 | 327.91 / 363.00 | 8.79 / 11.30 | 9.00 / 12.02 |

## Payloads

All counts are bytes. The two DEFLATE columns show the compressed response at Go's fastest and default levels. Connect sends a response under 4,096 bytes as plain JSON. For larger responses, it uses the fastest level only if that reduces the size. The last column applies that rule, then adds the uncompressed request and two 9-byte headers. Small differences between runs come from the response timestamp.

| Request | Request JSON | Response JSON | Fastest | Default | Both frames |
|---|---:|---:|---:|---:|---:|
| Dashboard | 96 | 1,150 | 573–574 | 547–549 | 1,264 |
| 7 days | 100 | 6,036 | 1,900 | 1,739–1,740 | 2,018 |
| 30 days, 11 recorded | 100 | 12,645 | 2,842 | 2,542 | 2,960 |
| 30 days, all recorded | 100 | 24,397 | 6,519 | 5,825–5,829 | 6,637 |
| Timeline | 101 | 40,813 | 7,953–7,969 | 7,077–7,079 | 8,072–8,088 |
| Intervals | 102 | 10,009 | 2,614–2,615 | 2,113–2,114 | 2,734–2,735 |

A separate comparison on the 10.289 MiB fixture requested the same week 21 times. One weekly query averaged 105.09 ms, allocated 1,907,851 Go bytes per operation and took 2,018 framed bytes. Seven daily requests averaged 121.19 ms in total, allocated 2,935,912 bytes and took 8,920 framed bytes. The weekly response shares labels and crosses the compression threshold.

## CPU and memory

CPU time is the mean user plus system time in milliseconds per call from Linux getrusage for the Go process. The last two columns show cumulative allocated Go heap bytes per call in MiB, including memory the garbage collector reclaims. Peak resident memory was 26.27 MiB on the first run and 28.92 MiB on the repeat. Each high-water mark includes test infrastructure and excludes the separate Python fixture generator.

| Run, target MiB | Dashboard CPU | 7-day CPU | 30-day CPU | Timeline CPU | Intervals CPU | Dashboard allocation | 30-day allocation |
|---:|---:|---:|---:|---:|---:|---:|---:|
| First, 10 | 26.48 | 162.84 | 192.09 | 18.64 | 21.56 | 0.37 | 2.53 |
| First, 100 | 17.12 | 110.79 | 392.30 | 18.41 | 18.15 | 0.37 | 7.97 |
| First, 500 | 15.80 | 105.61 | 521.17 | 15.63 | 17.47 | 0.37 | 7.97 |
| First, 1,024 | 30.20 | 122.16 | 609.39 | 24.09 | 24.25 | 0.37 | 7.97 |
| First, 5,120 | 16.90 | 110.83 | 357.47 | 9.19 | 9.48 | 0.37 | 7.97 |
| Repeat, 10 | 18.30 | 104.13 | 189.85 | 21.92 | 17.91 | 0.37 | 2.53 |
| Repeat, 100 | 28.68 | 162.26 | 450.70 | 11.23 | 8.95 | 0.37 | 7.97 |
| Repeat, 500 | 15.69 | 80.31 | 293.69 | 9.06 | 9.08 | 0.37 | 7.97 |
| Repeat, 1,024 | 16.10 | 74.66 | 288.55 | 8.07 | 8.24 | 0.37 | 7.97 |
| Repeat, 5,120 | 14.28 | 81.80 | 334.45 | 9.68 | 9.89 | 0.37 | 7.97 |

## Reproduce

Run from the desktop Connect module on Linux with Python 3 and at least 6 GiB free on the project filesystem.

```sh
GOMAXPROCS=2 go test -mod=readonly -run '^TestScale$' -count=1 -v -timeout=20m ./reports -args -scale
GOMAXPROCS=2 go test -p 2 -mod=readonly -run '^TestYearScale$' -count=1 -v -timeout=10m ./reports -args -year-scale
GOMAXPROCS=2 go test -mod=readonly -run '^$' -bench '^BenchmarkWeek$' -benchtime=21x -benchmem -count=1 ./reports
```

- Linux amd64, Intel Core i7-1360P, local NVMe, Go 1.27.5, modernc.org/sqlite 1.64.0. Python 3.14.10 with SQLite 3.55.0 wrote the fixture.
- The generator loads the collector's network schema and the desktop activity schema and indexes. It grows one disposable database by inserting older days in whole-day increments. No padding or real history is used. The runs took 246.58 and 141.63 seconds. Both removed their databases.
- The fixture uses Keep everything. It simulates workdays with eight hours of network coverage, six on weekends, a lunch gap, application switches, idle gaps and multiple processes sending or receiving traffic at five-second flushes. Each workday has 1,101 activity rows and about 10,600 network rows. All requests end on December 31, 2025 in Asia/Kolkata with cursor zero. Unit tests cover mixed summaries and detail separately.
- Each series records the first call separately, then uses the 11th and 20th sorted times for median and p95. The first dashboard calls were 22.06, 22.80, 18.92, 32.28 and 27.26 ms in ascending database size. The repeat measured 18.78, 26.74, 18.14, 13.34 and 15.07 ms. OS caches were left intact. This is a local provider benchmark. It excludes TLS, connection establishment, transport latency, radio use and battery consumption.
