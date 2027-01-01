import type { MappingRule } from "../../tauri/src/lib/mappings";
import type { NetworkApplication, NetworkData, NetworkSummaryData } from "../../tauri/src/lib/network";
import type {
  ActivityData, ApplicationUsage, ApplicationsData, EffectiveRange, FocusQuality,
  InsightsData, OverviewData, RangeKey, RankedApplication, RhythmCell,
} from "../../tauri/src/lib/types";
import type { YearData } from "../../tauri/src/lib/wrapped";

export const demoDate = "2026-12-31";
const now = 21 * 60 + 45;
const months = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(" ");
const weekdays = "Mon Tue Wed Thu Fri Sat Sun".split(" ");
const pad = (n: number) => String(n).padStart(2, "0");
const round = (n: number) => Math.round(n * 100) / 100;
const timestamp = (day: string, minute: number) =>
  `${day}T${pad(Math.floor(minute / 60))}:${pad(minute % 60)}:00+05:30`;
const hourLabel = (hour: number) => `${hour % 12 || 12} ${hour < 12 ? "am" : "pm"}`;

// App, fictional source title, download and upload rates in KB per active minute.
const windows = {
  editor: ["VS Code", "route-map.tsx · Paper Comet · VS Code", 390, 130],
  tests: ["VS Code", "palette.test.ts · Paper Comet · VS Code", 235, 90],
  issues: ["Firefox", "Paper Comet · Issues · GitHub", 930, 220],
  video: ["Firefox", "Building a tiny planetarium · YouTube", 28600, 430],
  docs: ["Firefox", "CSS grid layouts · MDN", 510, 71],
  plans: ["Firefox", "Field guide outline · Notion", 470, 125],
  design: ["Figma", "Night bus · Map symbols", 2400, 880],
  draw: ["Krita", "Lantern festival.kra", 22, 12],
  render: ["Blender", "Rooftop observatory.blend", 75, 20],
  chat: ["Discord", "Sketch club · #show-and-tell", 3400, 780],
  music: ["Spotify", "Quiet orbits · Evening mix", 2220, 35],
  mail: ["Thunderbird", "Inbox · Zine submissions", 730, 210],
  notes: ["Obsidian", "Ideas for the winter issue", 75, 55],
  game: ["Minecraft", "Cloud Harbor · Survival", 1300, 490],
  shell: ["Terminal", "paper-comet · npm test", 6250, 125],
  call: ["Zoom", "Weekly design critique", 11500, 5400],
} as const;

type Slot = { start: number; minutes: number; window: keyof typeof windows; rate: number };

// Keep times in IST minutes since midnight. UTC calendar arithmetic avoids the
// visitor's local time zone and daylight saving changes.
function makeDay(index: number) {
  const date = new Date(Date.UTC(2026, 0, 1 + index));
  const day = date.toISOString().slice(0, 10);
  const weekday = (date.getUTCDay() + 6) % 7;
  const month = months[date.getUTCMonth()];
  const slots: Slot[] = [];
  let seed = (index + 1) * 9151;
  function pick(count: number) {
    seed = (seed * 48271) % 2147483647;
    return seed % count;
  }

  const pace = (weekday === 4 ? 58 : 69) + pick(49);
  function block(hour: number, ...tasks: [keyof typeof windows, number][]) {
    let start = hour * 60 + pick(hour === 8 || hour === 19 ? 6 : 16);
    for (const [window, length] of tasks) {
      const minutes = Math.min(now - start, Math.round(length * (pace + pick(31) - 15) / 100));
      if (minutes <= 0) break;
      slots.push({ start, minutes, window, rate: 50 + pick(120) });
      start += minutes + 2 + pick(4);
    }
  }

  if (weekday < 5) {
    block(8, ["mail", 10], ["plans", 14], ["music", 8]);
    block(9, ["issues", 10], ["editor", 51], ["shell", 8]);
    block(11, ["docs", 9], ["tests", 36], ["issues", 12]);
    block(13, ["chat", 8], [weekday === 1 ? "call" : "design", 42], ["notes", 11]);
    block(15, ["editor", 39], ["shell", 6], ["issues", 14]);
    block(17, [pick(2) ? "design" : "render", 30], ["mail", 8]);
  } else if (index % 5 !== 2) {
    block(10, ["music", 11], ["draw", 36], ["chat", 9]);
    block(14, [pick(2) ? "render" : "game", 58], ["video", 13]);
    if (weekday === 5) block(17, ["design", 26], ["notes", 12]);
  }
  if (slots.length) {
    block(19, ["music", 8], [pick(2) ? "video" : "draw", 24]);
    block(20.5, ["chat", 9], [weekday >= 4 ? "game" : "video", 36], ["notes", 12]);
  }
  return { day, weekday, month, label: `${month} ${date.getUTCDate()}`, slots };
}

type Day = ReturnType<typeof makeDay>;
const calendar = Array.from({ length: 365 }, (_, i) => makeDay(i));
const end = timestamp(demoDate, now);
const streakDays = calendar.reduce((streak, day) => day.slots.length ? streak + 1 : 0, 0);
const rangeDays = { today: 1, "7d": 7, "30d": 30 };

function eachHour(slot: Pick<Slot, "start" | "minutes">, visit: (hour: number, minutes: number) => void) {
  const stop = slot.start + slot.minutes;
  for (let h = Math.floor(slot.start / 60); h * 60 < stop; h++) {
    visit(h, Math.min(stop, (h + 1) * 60) - Math.max(slot.start, h * 60));
  }
}

function buckets(days: Day[]) {
  if (days.length === 1) {
    return Array.from({ length: Math.ceil(now / 60) }, (_, h) =>
      ({ bucket: `${demoDate}T${pad(h)}`, label: hourLabel(h) }));
  }
  return days.map(({ day: bucket, label }) => ({ bucket, label }));
}

function sessions(days: Day[], mappingRules: MappingRule[]) {
  const rules = mappingRules.filter(rule => rule.enabled && rule.matchText.trim())
    .sort((a, b) => Number(a.isDefault) - Number(b.isDefault));
  return days.flatMap(({ slots, day, weekday, label }, index) => slots.map(({ window, start, minutes }) => {
    const [appClass, title] = windows[window];
    const match = rules.find(rule => !(rule.isDefault && appClass === "VS Code") &&
      title.toLowerCase().includes(rule.matchText.trim().toLowerCase()));
    const native = appClass === "VS Code" ? appClass : title;
    const fallback = window === "issues" ? "GitHub" : window === "video" ? "YouTube" : native;
    const windowTitle = match?.displayLabel.trim() || fallback;
    return { appClass, windowTitle, start, minutes, day, index, weekday, label };
  }));
}

type Session = ReturnType<typeof sessions>[number];
const total = (rows: Session[]) => rows.reduce((sum, row) => sum + row.minutes, 0);
const activeDays = (rows: Session[]) => new Set(rows.map(row => row.day)).size;
const matches = (row: Pick<RankedApplication, "appClass" | "windowTitle">, search: string) =>
  row.appClass.toLowerCase().includes(search) || row.windowTitle.toLowerCase().includes(search);

function applications(rows: Session[]): ApplicationUsage[] {
  const groups = new Map<string, ApplicationUsage>();
  const minutes = total(rows);
  for (const row of rows) {
    const { appClass, windowTitle } = row;
    const key = JSON.stringify([appClass, windowTitle]);
    const app = groups.get(key) ?? { appClass, windowTitle, minutes: 0, sessionCount: 0, share: 0, lastSeen: "" };
    app.minutes += row.minutes;
    app.sessionCount = Math.min(5, app.sessionCount + 1);
    app.share = round(100 * app.minutes / minutes);
    app.lastSeen = timestamp(row.day, row.start + row.minutes);
    groups.set(key, app);
  }
  return [...groups.values()].sort((a, b) => b.minutes - a.minutes || a.windowTitle.localeCompare(b.windowTitle, "en"));
}

function topFive(rows: Session[]): RankedApplication[] {
  return applications(rows).slice(0, 5).map(({ appClass, windowTitle, minutes }) => ({ appClass, windowTitle, minutes }));
}

function overview(range: EffectiveRange, days: Day[], rows: Session[]): OverviewData {
  const hourly = range.key === "today";
  const timeline = buckets(days).map(({ bucket, label }, i) => ({
    bucket, label: hourly ? `${pad(i)}:00` : label, minutes: 0,
    topApplications: hourly ? [] : topFive(rows.filter(row => row.index === i)),
  }));
  for (const row of rows) {
    eachHour(row, (h, minutes) => { timeline[hourly ? h : row.index].minutes += minutes; });
  }
  timeline[timeline.length - 1].label = "31 Dec · 9:45 pm";
  const trackedMinutes = total(rows);
  return {
    range, trackedMinutes, applicationMinutes: trackedMinutes, applications: topFive(rows), timeline, streakDays,
    averageTrackedMinutes: round(trackedMinutes / (hourly ? timeline.length : activeDays(rows))),
    latestSampleAt: timestamp(demoDate, rows[rows.length - 1].start),
  };
}

function activity(range: EffectiveRange, rows: Session[], search: string, args: Record<string, unknown>): ActivityData {
  const page = Math.max(1, Math.floor(Number(args.page)) || 1);
  const pageSize = Math.max(1, Math.floor(Number(args.pageSize)) || 15);
  const filtered = rows.filter(row => (!args.app || row.appClass === args.app) && matches(row, search)).reverse();
  const trackedMinutes = rows.reduce((sum, row) => row.day === demoDate
    ? sum + Math.max(0, row.start + row.minutes - Math.max(row.start, now - 60)) : sum, 0);
  return {
    range, appClasses: [...new Set(rows.map(row => row.appClass))].sort(),
    sessions: filtered.slice((page - 1) * pageSize, page * pageSize).map(row => ({
      appClass: row.appClass, windowTitle: row.windowTitle, durationMinutes: row.minutes, sampleCount: row.minutes,
      startAt: timestamp(row.day, row.start), endAt: timestamp(row.day, row.start + row.minutes),
    })),
    pagination: { page, pageSize, totalItems: filtered.length, totalPages: Math.max(1, Math.ceil(filtered.length / pageSize)) },
    lastHourCoverage: {
      trackedMinutes, untrackedMinutes: 60 - trackedMinutes, coveragePercent: round(trackedMinutes * 100 / 60),
      windowStart: timestamp(demoDate, now - 60), windowEnd: end,
    },
  };
}

function quality(rows: Session[], threshold: number) {
  const tracked = total(rows);
  const switches = new Map<string, number>();
  let contextSwitches = 0, focusedMinutes = 0, longestFocusedBlockMinutes = 0;
  rows.forEach((row, index) => {
    const previous = rows[index - 1];
    if (previous && previous.day === row.day && row.start - previous.start - previous.minutes <= 5 &&
        (row.appClass !== previous.appClass || row.windowTitle !== previous.windowTitle)) {
      contextSwitches++;
      switches.set(row.label, (switches.get(row.label) ?? 0) + 1);
    }
    if (row.minutes >= threshold) {
      focusedMinutes += row.minutes;
      longestFocusedBlockMinutes = Math.max(longestFocusedBlockMinutes, row.minutes);
    }
  });
  const focus: FocusQuality = {
    focusedMinutes, longestFocusedBlockMinutes, contextSwitches,
    continuityPercent: round(focusedMinutes * 100 / tracked),
    averageSessionMinutes: round(tracked / rows.length),
    switchesPerTrackedHour: round(contextSwitches * 60 / tracked),
  };
  return { tracked, average: round(tracked / activeDays(rows)), focus, switches };
}

function comparison(current: number, previous: number) {
  return { current, previous, percentChange: previous ? round((current - previous) * 100 / previous) : null };
}

function insights(range: EffectiveRange, days: Day[], rows: Session[], previous: Session[], threshold: number): InsightsData {
  const hourly = range.key === "today";
  const current = quality(rows, threshold);
  const prior = quality(previous, threshold);
  const focusQuality = current.focus;
  const rhythm: RhythmCell[] = Array.from({ length: hourly ? 24 : 168 }, (_, i) => {
    const dayIndex = Math.floor(i / 24);
    return { dayIndex, dayLabel: hourly ? "Today" : weekdays[dayIndex], hour: i % 24, trackedMinutes: 0, focusedMinutes: 0 };
  });
  const dailyTrend = buckets(days).map(point => ({ ...point, trackedMinutes: 0, focusedMinutes: 0 }));
  for (const row of rows) {
    eachHour(row, (hour, minutes) => {
      const cell = rhythm[hourly ? hour : row.weekday * 24 + hour];
      const point = dailyTrend[hourly ? hour : row.index];
      cell.trackedMinutes += minutes;
      point.trackedMinutes += minutes;
      if (row.minutes >= threshold) {
        cell.focusedMinutes += minutes;
        point.focusedMinutes += minutes;
      }
    });
  }
  const peak = rhythm.reduce((a, b) => a.trackedMinutes > b.trackedMinutes ? a : b);
  const strongest = dailyTrend.reduce((a, b) => a.focusedMinutes > b.focusedMinutes ? a : b);
  const fragmented = [...current.switches].sort((a, b) => b[1] - a[1])[0];
  return {
    range, focusQuality, dailyTrend, rhythm,
    comparisons: {
      trackedMinutes: comparison(current.tracked, prior.tracked),
      averageTrackedMinutesPerActiveDay: comparison(current.average, prior.average),
      focusContinuity: comparison(focusQuality.continuityPercent, prior.focus.continuityPercent),
      averageSessionMinutes: comparison(focusQuality.averageSessionMinutes, prior.focus.averageSessionMinutes),
      switchesPerTrackedHour: comparison(focusQuality.switchesPerTrackedHour, prior.focus.switchesPerTrackedHour),
    },
    highlights: {
      peakWorkingWindow: `${peak.dayLabel} · ${pad(peak.hour)}:00–${pad((peak.hour + 1) % 24)}:00`,
      strongestFocusDay: strongest.focusedMinutes ? strongest.label : null,
      mostFragmentedDay: fragmented?.[0] ?? null,
      longestFocusedBlockMinutes: focusQuality.longestFocusedBlockMinutes,
    },
  };
}

function network(days: Day[], rangeLabel: string): NetworkData {
  const hourly = days.length === 1;
  const monthly = days.length === calendar.length;
  const points = monthly ? months.map((month, i) => ({ bucket: `2026-${pad(i + 1)}`, label: `${month} 2026` }))
    : buckets(days).map(({ bucket, label }, i) => ({
      bucket, label: hourly ? label.toUpperCase() : `${bucket.slice(-2)} ${days[i].month}`,
    }));
  const timeline = points.map(point => ({ ...point, rxBytes: 0, txBytes: 0, observedSeconds: 0 }));
  const apps = new Map<string, NetworkApplication>();
  function transfer(index: number, appName: string, scope: NetworkApplication["scope"], rx: number, tx: number) {
    const appId = appName.toLowerCase().replaceAll(" ", "-");
    const app = apps.get(appId) ?? { appId, appName, scope, rxBytes: 0, txBytes: 0 };
    app.rxBytes += rx;
    app.txBytes += tx;
    apps.set(appId, app);
    timeline[index].rxBytes += rx;
    timeline[index].txBytes += tx;
  }

  days.forEach(({ month, slots }, i) => {
    for (const slot of slots) {
      const [name, , down, up] = windows[slot.window];
      eachHour(slot, (hour, minutes) => {
        const index = hourly ? hour : monthly ? months.indexOf(month) : i;
        timeline[index].observedSeconds += minutes * 60;
        const scale = minutes * slot.rate * 10;
        transfer(index, name, "app", down * scale, up * scale);
        transfer(index, "Software updates", "system", 108 * scale, 4 * scale);
        transfer(index, "Unattributed", "unknown", 32 * scale, 8 * scale);
      });
    }
  });

  const observedSeconds = timeline.reduce((sum, point) => sum + point.observedSeconds, 0);
  const elapsed = ((days.length - 1) * 1440 + now) * 60;
  return {
    rangeLabel, observedSeconds, coveragePercent: Math.round(observedSeconds * 1000 / elapsed) / 10,
    rxBytes: timeline.reduce((sum, point) => sum + point.rxBytes, 0),
    txBytes: timeline.reduce((sum, point) => sum + point.txBytes, 0),
    timeline: timeline.map(point => point.observedSeconds ? point : { ...point, rxBytes: null, txBytes: null }),
    applications: [...apps.values()].sort((a, b) => (b.rxBytes + b.txBytes) - (a.rxBytes + a.txBytes)),
    health: { state: "recording", detail: "Simulated activity", updatedAt: end },
    archivedDays: 0, archivedActivityDays: 0,
  };
}

function wrapped(): YearData {
  const days: Record<string, number> = {};
  const apps: Record<string, number> = {};
  const hours: number[] = Array(24).fill(0);
  for (const { day, slots } of calendar) {
    for (const slot of slots) {
      const app = windows[slot.window][0];
      days[day] = (days[day] ?? 0) + slot.minutes * 60;
      apps[app] = (apps[app] ?? 0) + slot.minutes * 60;
      eachHour(slot, (hour, minutes) => { hours[hour] += minutes * 60; });
    }
  }
  const { rxBytes: rx, txBytes: tx } = network(calendar, "All recorded history");
  return { year: 2026, days, apps, hours, detailDays: Object.keys(days).length, rx, tx };
}

export function demoReport(command: string, args: Record<string, unknown>): unknown {
  if (command === "get_wrapped") return wrapped();
  if (command === "get_network" && args.range === "all") return network(calendar, "All recorded history");

  const key: RangeKey = args.range === "7d" || args.range === "30d" ? args.range : "today";
  const count = rangeDays[key];
  const days = calendar.slice(-count);
  const range = { key, start: timestamp(days[0].day, 0), end, label: count === 1 ? "Today" : `${count} days` };
  if (command === "get_network") return network(days, range.label);
  if (command === "get_network_summary") {
    const { rxBytes, txBytes } = network(days, range.label);
    return { rxBytes, txBytes, measured: true, setupRequired: false } satisfies NetworkSummaryData;
  }

  const rules = (args.mappingRules ?? []) as MappingRule[];
  const rows = sessions(days, rules);
  const search = String(args.search ?? "").trim().toLowerCase();
  switch (command) {
    case "get_overview": return overview(range, days, rows);
    case "get_activity": return activity(range, rows, search, args);
    case "get_applications":
      return { range, items: applications(rows).filter(row => matches(row, search)) } satisfies ApplicationsData;
    case "get_insights":
      return insights(range, days, rows, sessions(calendar.slice(-2 * count, -count), rules),
        args.focusThresholdMinutes === null ? Infinity : Number(args.focusThresholdMinutes ?? 25));
    default: throw new Error(`Unknown demo report: ${command}`);
  }
}
