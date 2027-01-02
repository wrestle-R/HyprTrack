import { expect, test } from "@playwright/test";
import { demoReport, studioAt } from "../demo/reports";
import type { ActivityData, ApplicationsData, InsightsData, OverviewData } from "../../tauri/src/lib/types";
import type { NetworkData, NetworkSummaryData } from "../../tauri/src/lib/network";
import type { YearData } from "../../tauri/src/lib/wrapped";

const { demoDate, frameAt, openingMinute } = studioAt(new Date(2026, 11, 31, 16, 18));

type Reports = {
  get_activity: ActivityData;
  get_applications: ApplicationsData;
  get_insights: InsightsData;
  get_overview: OverviewData;
  get_network: NetworkData;
  get_network_summary: NetworkSummaryData;
  get_wrapped: YearData;
};

function report<K extends keyof Reports>(command: K, args: Record<string, unknown> = {}) {
  return demoReport(command, args, frameAt(openingMinute)) as Reports[K];
}

const sum = (values: number[]) => values.reduce((a, b) => a + b, 0);

for (const range of ["today", "7d", "30d"]) {
  test(`${range} screen time, apps and focus agree with the session history`, () => {
    const overview = report("get_overview", { range });
    const insights = report("get_insights", { range, focusThresholdMinutes: 25 });
    const { sessions, pagination } = report("get_activity", { range, pageSize: 2000 });
    const { items } = report("get_applications", { range });
    expect(Date.parse(overview.range.end)).toBe(new Date(2026, 11, 31, 16, 18).getTime());
    expect(overview.timeline).toHaveLength(range === "today" ? 17 : parseInt(range));
    expect(sessions).toHaveLength(pagination.totalItems);
    expect(sessions.every((s, i) =>
      Date.parse(s.endAt) - Date.parse(s.startAt) === s.durationMinutes * 60000 &&
      s.startAt >= overview.range.start && s.endAt <= (i ? sessions[i - 1].startAt : overview.range.end)
    )).toBe(true);
    const minutes = sum(sessions.map(s => s.durationMinutes));
    const focused = sum(sessions.filter(s => s.durationMinutes >= 25).map(s => s.durationMinutes));
    expect(overview.trackedMinutes).toBe(minutes);
    expect(overview.applicationMinutes).toBe(minutes);
    expect(sum(items.map(item => item.minutes))).toBe(minutes);
    expect(overview.applications).toEqual(items.slice(0, 5).map(({ appClass, windowTitle, minutes }) =>
      ({ appClass, windowTitle, minutes })));
    for (const app of items) {
      const visits = sessions.filter(s => s.appClass === app.appClass && s.windowTitle === app.windowTitle);
      expect(app.minutes).toBe(sum(visits.map(s => s.durationMinutes)));
      expect(app.lastSeen).toBe(visits[0].endAt);
      expect(app.sessionCount).toBe(Math.min(visits.length, 5));
      expect(app.share).toBeCloseTo(100 * app.minutes / minutes, 2);
    }
    expect(insights.dailyTrend.map(p => [p.bucket, p.trackedMinutes])).toEqual(
      overview.timeline.map(p => [p.bucket, p.minutes]));
    expect(insights.rhythm).toHaveLength(range === "today" ? 24 : 168);
    for (const chart of [insights.dailyTrend, insights.rhythm]) {
      expect(sum(chart.map(p => p.trackedMinutes))).toBe(minutes);
      expect(sum(chart.map(p => p.focusedMinutes))).toBe(focused);
    }
    expect(insights.focusQuality.focusedMinutes).toBe(focused);
    expect(insights.comparisons.trackedMinutes.current).toBe(minutes);
    expect(insights.comparisons.trackedMinutes.previous).toBeGreaterThan(0);
  });
}

test("a focused session spans hours without losing focus at the boundary", () => {
  const { sessions } = report("get_activity", { pageSize: 100 });
  const { dailyTrend } = report("get_insights", { focusThresholdMinutes: 60 });
  const focused = sessions.filter(s => s.durationMinutes >= 60);
  expect(focused.some(s => s.startAt.slice(0, 13) !== s.endAt.slice(0, 13))).toBe(true);
  for (const point of dailyTrend) {
    const start = Date.parse(`${point.bucket}:00:00`);
    const expected = sum(focused.map(s => Math.max(0,
      Math.min(Date.parse(s.endAt), start + 3600000) - Math.max(Date.parse(s.startAt), start)) / 60000));
    expect(point.focusedMinutes).toBe(expected);
  }
});

test("paging, filters and custom mapping priority preserve overall coverage and app shares", () => {
  const mappingRules = [
    { matchText: "github", displayLabel: "GitHub", enabled: true, isDefault: true },
    { matchText: "issues", displayLabel: "Disabled", enabled: false, isDefault: false },
    { matchText: " ISSUES ", displayLabel: "Bug triage", enabled: true, isDefault: false },
  ];
  const args = { range: "today", mappingRules };
  const all = report("get_activity", { ...args, pageSize: 100 });
  const { lastHourCoverage: hour, sessions } = all;
  const tracked = sum(sessions.map(s => Math.max(0,
    Date.parse(s.endAt) - Math.max(Date.parse(hour.windowStart), Date.parse(s.startAt))) / 60000));
  expect(hour.trackedMinutes).toBe(tracked);
  expect(hour.untrackedMinutes).toBe(60 - tracked);
  expect(hour.coveragePercent).toBeCloseTo(tracked * 100 / 60, 2);
  const filter = { ...args, app: "Firefox", search: "  TRIage " };
  const results = sessions.filter(s => s.appClass === "Firefox" && s.windowTitle === "Bug triage");
  expect(results.length).toBeGreaterThan(1);
  const second = report("get_activity", { ...filter, pageSize: 1, page: 2 });
  expect(second.pagination).toEqual({ page: 2, pageSize: 1, totalPages: results.length, totalItems: results.length });
  expect(second.sessions).toEqual([results[1]]);
  expect(second.appClasses).toEqual(all.appClasses);
  expect(second.lastHourCoverage).toEqual(hour);
  expect(report("get_activity", { ...filter, app: "VS Code" }).sessions).toEqual([]);
  expect(report("get_activity", { ...filter, page: 999 }).sessions).toEqual([]);
  const { items } = report("get_applications", filter);
  expect(items).toHaveLength(1);
  expect(items[0].minutes).toBe(sum(results.map(s => s.durationMinutes)));
  expect(items).toEqual(report("get_applications", args).items.filter(a => a.windowTitle === "Bug triage"));
  expect(report("get_applications", { search: "github" }).items[0].windowTitle).toBe("GitHub");
});

test("a higher focus threshold changes focus without changing tracked time or switches", () => {
  const low = report("get_insights", { focusThresholdMinutes: 15 });
  const high = report("get_insights", { focusThresholdMinutes: 60 });
  const off = report("get_insights", { focusThresholdMinutes: null });
  expect(off.focusQuality.focusedMinutes).toBe(0);
  expect(off.comparisons.trackedMinutes).toEqual(low.comparisons.trackedMinutes);
  expect(off.rhythm.every(hour => hour.focusedMinutes === 0)).toBe(true);
  expect(high.focusQuality.focusedMinutes).toBeLessThan(low.focusQuality.focusedMinutes);
  expect(high.focusQuality.contextSwitches).toBe(low.focusQuality.contextSwitches);
  expect(high.comparisons.trackedMinutes).toEqual(low.comparisons.trackedMinutes);
  const { sessions } = report("get_activity", { pageSize: 100 });
  expect(high.focusQuality.focusedMinutes).toBe(sum(sessions.filter(s => s.durationMinutes >= 60).map(s => s.durationMinutes)));
  expect(high.highlights.longestFocusedBlockMinutes).toBe(Math.max(...sessions.map(s => s.durationMinutes)));
});

test("network totals agree across charts, apps, Overview and Wrapped", () => {
  for (const range of ["today", "7d", "30d", "all"]) {
    const data = report("get_network", { range });
    expect(data.observedSeconds).toBe(sum(data.timeline.map(p => p.observedSeconds)));
    expect(data.coveragePercent).toBeGreaterThan(0);
    expect(data.coveragePercent).toBeLessThanOrEqual(100);
    for (const key of ["rxBytes", "txBytes"] as const) {
      expect(data[key]).toBeGreaterThan(0);
      expect(data[key]).toBe(sum(data.timeline.map(point => point[key] ?? 0)));
      expect(data[key]).toBe(sum(data.applications.map(app => app[key])));
    }
    if (range === "all") {
      expect(data.timeline).toHaveLength(12);
      expect(data.observedSeconds).toBe(sum(report("get_wrapped").hours));
      expect(report("get_wrapped")).toMatchObject({ rx: data.rxBytes, tx: data.txBytes });
    } else {
      expect(data.observedSeconds).toBe(report("get_overview", { range }).trackedMinutes * 60);
      expect(report("get_network_summary", { range })).toEqual({
        rxBytes: data.rxBytes, txBytes: data.txBytes, measured: true, setupRequired: false,
      });
      expect(data.timeline.map(p => p.bucket)).toEqual(report("get_overview", { range }).timeline.map(p => p.bucket));
    }
  }
});

test("Wrapped uses local dates and seconds from the same deterministic year", () => {
  expect(demoDate).toBe("2026-12-31");
  const year = report("get_wrapped");
  expect(year.year).toBe(2026);
  expect(Object.keys(year.days).length).toBeGreaterThanOrEqual(60);
  expect(sum(Object.values(year.apps))).toBe(sum(Object.values(year.days)));
  expect(sum(year.hours)).toBe(sum(Object.values(year.days)));
  expect(year.days[demoDate]).toBe(report("get_overview").trackedMinutes * 60);
  const overview = report("get_overview", { range: "30d" });
  for (const day of overview.timeline) {
    expect(year.days[day.bucket] ?? 0).toBe(day.minutes * 60);
  }
  expect(report("get_wrapped")).toEqual(year);
});

test("the studio clock advances in real time without creating activity or future sessions", () => {
  let previous = 0;
  for (let minute = openingMinute; minute < 1440; minute++) {
    const frame = frameAt(minute);
    const overview = demoReport("get_overview", {}, frame) as OverviewData;
    const flow = demoReport("get_network", {}, frame) as NetworkData;
    const activity = demoReport("get_activity", { pageSize: 100 }, frame) as ActivityData;
    const latest = activity.sessions[0];
    expect(latest.endAt <= frame.end).toBe(true);
    expect(overview.latestSampleAt).toBe(latest.endAt);
    expect(overview.trackedMinutes).toBe(sum(overview.timeline.map(p => p.minutes)));
    expect(flow.observedSeconds).toBe(overview.trackedMinutes * 60);
    if (previous) expect(overview.trackedMinutes - previous).toBe(1);
    previous = overview.trackedMinutes;
  }
  const last = frameAt(1440);
  expect(last.time).toBe("23:59");
  expect((demoReport("get_wrapped", {}, last) as YearData).days[demoDate]).toBe(previous * 60);
});
