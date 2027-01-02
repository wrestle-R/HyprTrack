import type { MappingRule } from "../../tauri/src/lib/mappings";
import type { NetworkApplication, NetworkData, NetworkSummaryData } from "../../tauri/src/lib/network";
import type {
  ActivityData, ApplicationUsage, ApplicationsData, EffectiveRange, FocusQuality,
  InsightsData, OverviewData, RangeKey, RankedApplication, RhythmCell,
} from "../../tauri/src/lib/types";
import type { YearData } from "../../tauri/src/lib/wrapped";

export const closingMinute = 23 * 60 + 59;
const months = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(" ");
const weekdays = "Mon Tue Wed Thu Fri Sat Sun".split(" ");
const pad = (n: number) => String(n).padStart(2, "0");
const round = (n: number) => Number.isFinite(n) ? Math.round(n * 100) / 100 : 0;
export const localDay = (date: Date) => `${date.getFullYear()}-${pad(date.getMonth()+1)}-${pad(date.getDate())}`;
function timestamp(day: string, minute: number) {
  const date = new Date(day + "T00:00:00");
  date.setMinutes(minute);
  const offset = -date.getTimezoneOffset();
  return `${localDay(date)}T${pad(date.getHours())}:${pad(date.getMinutes())}:00${offset < 0 ? "-" : "+"}${pad(Math.floor(Math.abs(offset)/60))}:${pad(Math.abs(offset)%60)}`;
}
const hourLabel = (hour: number) => `${hour % 12 || 12} ${hour < 12 ? "am" : "pm"}`;

// App, fictional source title, download and upload rates in KB per active minute.
const windows = {
  editor: ["VS Code", "lantern.gd · Mosslight · VS Code", 390, 130],
  tests: ["VS Code", "collision.test.ts · Mosslight · VS Code", 235, 90],
  issues: ["Firefox", "Mosslight · Issues · GitHub", 930, 220],
  video: ["Firefox", "Painting fog with shaders · YouTube", 28600, 430],
  docs: ["Firefox", "Lighting a scene · Godot Docs", 510, 71],
  plans: ["Firefox", "Playtest checklist · Notion", 470, 125],
  design: ["Figma", "Mosslight · Inventory icons", 2400, 880],
  draw: ["Krita", "Firefly sprites.kra", 22, 12],
  render: ["Blender", "Glass greenhouse.blend", 75, 20],
  chat: ["Discord", "Tiny games · #playtesting", 3400, 780],
  music: ["Spotify", "Rainy arcade · Instrumentals", 2220, 35],
  mail: ["Thunderbird", "Inbox · Playtest invitations", 730, 210],
  notes: ["Obsidian", "Puzzle ideas · The lost key", 75, 55],
  game: ["Godot", "Mosslight · Greenhouse level", 1300, 490],
  shell: ["Terminal", "mosslight · npm test", 6250, 125],
  call: ["Zoom", "Level design review", 11500, 5400],
} as const;

type Slot = { start: number; minutes: number; window: keyof typeof windows; rate: number };

// Use UTC day numbers for calendar arithmetic, even over DST boundaries.
function makeDay(index: number) {
  const date = new Date(index * 86400000);
  const day = date.toISOString().slice(0, 10);
  const weekday = (date.getUTCDay() + 6) % 7;
  const month = months[date.getUTCMonth()];
  const slots: Slot[] = [];
  let seed = (index + 1) * 7103;
  function pick(count: number) {
    seed = (seed * 48271) % 2147483647;
    return seed % count;
  }

  const pace = (weekday === 4 ? 58 : 69) + pick(49);
  function block(hour: number, ...tasks: [keyof typeof windows, number][]) {
    const last = slots.at(-1);
    const planned = hour * 60 + pick(hour === 8 || hour === 19 ? 6 : 16);
    let start = last ? Math.max(planned, last.start + last.minutes + 1) : planned;
    for (const [window, length] of tasks) {
      const minutes = Math.min(22 * 60 - start, Math.round(length * (pace + pick(31) - 15) / 100));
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
const schedule = ([
  [485, 12, "mail"], [500, 19, "plans"], [523, 15, "issues"],
  [542, 73, "editor"], [616, 8, "shell"], [625, 28, "game"],
  [660, 14, "docs"], [678, 43, "design"], [723, 9, "chat"],
  [793, 24, "call"], [822, 46, "draw"], [872, 16, "issues"],
  [890, 32, "tests"], [926, 8, "shell"], [938, 29, "editor"],
  [973, 9, "game"], [982, 6, "chat"], [988, 14, "design"],
  [1002, 28, "editor"], [1030, 7, "shell"], [1037, 39, "game"],
  [1085, 12, "mail"], [1100, 19, "music"], [1178, 23, "chat"],
  [1205, 42, "render"], [1250, 30, "video"], [1290, 36, "game"],
  [1330, 16, "notes"], [1360, 38, "draw"], [1400, 39, "music"],
] satisfies [number, number, Slot["window"]][]).map(([start, minutes, window], i) => ({ start, minutes, window, rate: 70 + i * 37 % 85 }));
export function studioAt(date: Date) {
  const demoDate = localDay(date);
  const year = date.getFullYear();
  const first = Date.UTC(year, 0, 1) / 86400000;
  const index = Date.parse(demoDate) / 86400000;
  const earliest = Math.min(first, index - 60);
  const history = Array.from({ length: index - earliest }, (_, i) => makeDay(earliest + i));
  const launch = makeDay(index);
  const openingMinute = date.getHours() * 60 + date.getMinutes();
  // Join a session even if the visitor opens the demo during studio downtime.
  const plan = schedule.filter(slot => slot.start < openingMinute);
  const last = plan.at(-1);
  if (!last || last.start + last.minutes <= openingMinute) {
    const start = Math.max(0, openingMinute - 8, last ? last.start + last.minutes : 0);
    plan.push({ start, minutes: openingMinute - start + 5, window: "game", rate: 75 });
  }
  const rotation = ["chat", "design", "editor", "shell", "game", "notes"] as const;
  const active = plan.at(-1)!;
  let start = active.start + active.minutes;
  for (let i = 0; start < closingMinute; i++) {
    const minutes = 6 + i * 7 % 17;
    plan.push({ start, minutes, window: rotation[(i + Number(active.window === "chat")) % rotation.length], rate: 70 + i % 45 });
    start += minutes;
  }
  function frameAt(minute: number) {
    const now = Math.min(closingMinute, Math.max(0, Math.floor(minute)));
    const slots = plan.filter(slot => slot.start < now)
      .map(slot => ({ ...slot, minutes: Math.min(slot.minutes, now - slot.start) }));
    const latest = slots.at(-1);
    const next = plan.find(slot => slot.start >= now);
    return {
      now, end: timestamp(demoDate, now), history,
      time: `${pad(Math.floor(now / 60))}:${pad(now % 60)}`,
      app: windows[latest?.window ?? "game"][0],
      next: next ? Math.min(next.start + 1, closingMinute) : closingMinute,
      today: { ...launch, slots },
    };
  }
  return { demoDate, openingMinute, frameAt };
}
type Frame = ReturnType<ReturnType<typeof studioAt>["frameAt"]>;
const rangeDays = { today: 1, "7d": 7, "30d": 30 };

function eachHour(slot: Pick<Slot, "start" | "minutes">, visit: (hour: number, minutes: number) => void) {
  const stop = slot.start + slot.minutes;
  for (let h = Math.floor(slot.start / 60); h * 60 < stop; h++) {
    visit(h, Math.min(stop, (h + 1) * 60) - Math.max(slot.start, h * 60));
  }
}

function buckets(days: Day[], now: number) {
  if (days.length === 1) {
    return Array.from({ length: Math.max(1, Math.ceil(now / 60)) }, (_, h) =>
      ({ bucket: `${days[0].day}T${pad(h)}`, label: hourLabel(h) }));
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

function overview(range: EffectiveRange, days: Day[], rows: Session[], now: number, streakDays: number): OverviewData {
  const hourly = range.key === "today";
  const timeline = buckets(days, now).map(({ bucket, label }, i) => ({
    bucket, label: hourly ? `${pad(i)}:00` : label, minutes: 0,
    topApplications: hourly ? [] : topFive(rows.filter(row => row.index === i)),
  }));
  for (const row of rows) {
    eachHour(row, (h, minutes) => { timeline[hourly ? h : row.index].minutes += minutes; });
  }
  const hour = Math.floor(now / 60);
  timeline[timeline.length - 1].label = `${Number(days.at(-1)!.day.slice(-2))} ${days.at(-1)!.month} · ${hour % 12 || 12}:${pad(now % 60)} ${hour < 12 ? "am" : "pm"}`;
  const trackedMinutes = total(rows);
  return {
    range, trackedMinutes, applicationMinutes: trackedMinutes, applications: topFive(rows), timeline, streakDays,
    averageTrackedMinutes: round(trackedMinutes / (hourly ? timeline.length : activeDays(rows))),
    latestSampleAt: range.end,
  };
}

function activity(range: EffectiveRange, rows: Session[], search: string, args: Record<string, unknown>, now: number): ActivityData {
  const page = Math.max(1, Math.floor(Number(args.page)) || 1);
  const pageSize = Math.max(1, Math.floor(Number(args.pageSize)) || 15);
  const filtered = rows.filter(row => (!args.app || row.appClass === args.app) && matches(row, search)).reverse();
  const trackedMinutes = rows.reduce((sum, row) => row.day === range.end.slice(0, 10)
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
      windowStart: timestamp(range.end.slice(0, 10), now - 60), windowEnd: range.end,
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

function insights(range: EffectiveRange, days: Day[], rows: Session[], previous: Session[], threshold: number, now: number): InsightsData {
  const hourly = range.key === "today";
  const current = quality(rows, threshold);
  const prior = quality(previous, threshold);
  const focusQuality = current.focus;
  const rhythm: RhythmCell[] = Array.from({ length: hourly ? 24 : 168 }, (_, i) => {
    const dayIndex = Math.floor(i / 24);
    return { dayIndex, dayLabel: hourly ? "Today" : weekdays[dayIndex], hour: i % 24, trackedMinutes: 0, focusedMinutes: 0 };
  });
  const dailyTrend = buckets(days, now).map(point => ({ ...point, trackedMinutes: 0, focusedMinutes: 0 }));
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

function network(days: Day[], rangeLabel: string, now: number): NetworkData {
  const hourly = days.length === 1;
  const monthly = days.length > 30;
  const monthKeys = monthly ? [...new Set(days.map(day => day.day.slice(0, 7)))] : [];
  const points = monthly ? monthKeys.map(bucket => ({
    bucket, label: `${months[Number(bucket.slice(5)) - 1]} ${bucket.slice(0, 4)}`,
  }))
    : buckets(days, now).map(({ bucket, label }, i) => ({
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

  days.forEach(({ day, slots }, i) => {
    const bucket = monthly ? monthKeys.indexOf(day.slice(0, 7)) : i;
    for (const slot of slots) {
      const [name, , down, up] = windows[slot.window];
      eachHour(slot, (hour, minutes) => {
        const index = hourly ? hour : bucket;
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
    rangeLabel, observedSeconds, coveragePercent: !elapsed ? 0 : Math.round(observedSeconds * 1000 / elapsed) / 10,
    rxBytes: timeline.reduce((sum, point) => sum + point.rxBytes, 0),
    txBytes: timeline.reduce((sum, point) => sum + point.txBytes, 0),
    timeline: timeline.map(point => point.observedSeconds ? point : { ...point, rxBytes: null, txBytes: null }),
    applications: [...apps.values()].sort((a, b) => (b.rxBytes + b.txBytes) - (a.rxBytes + a.txBytes)),
    health: { state: "recording", detail: "Simulated activity", updatedAt: timestamp(days.at(-1)!.day, now) },
    archivedDays: 0, archivedActivityDays: 0,
  };
}

function wrapped(calendar: Day[], now: number): YearData {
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
  const { rxBytes: rx, txBytes: tx } = network(calendar, "All recorded history", now);
  return { year: Number(calendar[0].day.slice(0, 4)), days, apps, hours, detailDays: Object.keys(days).length, rx, tx };
}

export function demoReport(command: string, args: Record<string, unknown>, frame: Frame): unknown {
  const { now, end, today, history } = frame;
  const calendar = [...history, today];
  if (command === "get_wrapped") {
    // Keep a full story available even on January 1.
    const year = Number(today.day.slice(0, 4));
    if (today.day.slice(5) >= "12-30") return wrapped(calendar, now);
    const first = Date.UTC(year - 1, 0, 1) / 86400000;
    return wrapped(Array.from({length: Date.UTC(year, 0, 1) / 86400000 - first}, (_, i) => makeDay(first + i)), 1440);
  }
  if (command === "get_network" && args.range === "all") return network(calendar, "All recorded history", now);

  const key: RangeKey = args.range === "7d" || args.range === "30d" ? args.range : "today";
  const count = rangeDays[key];
  const days = calendar.slice(-count);
  const range = { key, start: timestamp(days[0].day, 0), end, label: count === 1 ? "Today" : `${count} days` };
  if (command === "get_network") return network(days, range.label, now);
  if (command === "get_network_summary") {
    const { rxBytes, txBytes } = network(days, range.label, now);
    return { rxBytes, txBytes, measured: true, setupRequired: false } satisfies NetworkSummaryData;
  }

  const rules = (args.mappingRules ?? []) as MappingRule[];
  const rows = sessions(days, rules);
  const search = String(args.search ?? "").trim().toLowerCase();
  switch (command) {
    case "get_overview": return overview(range, days, rows, now, calendar.reduce((n, day) => day.slots.length ? n + 1 : 0, 0));
    case "get_activity": return activity(range, rows, search, args, now);
    case "get_applications":
      return { range, items: applications(rows).filter(row => matches(row, search)) } satisfies ApplicationsData;
    case "get_insights":
      return insights(range, days, rows, sessions(calendar.slice(-2 * count, -count), rules),
        args.focusThresholdMinutes === null ? Infinity : Number(args.focusThresholdMinutes ?? 25), now);
    default: throw new Error(`Unknown demo report: ${command}`);
  }
}

// Generate the two devices from a single simulation frame. The desktop uses
// the same slots and byte counters as its standalone dashboard.
export function sampleDevice(frame: Frame, phone: boolean, request: {
  kind: string; from: string; through: string; zone: string; cursor: number;
}) {
  const labels: Record<string, string> = {};
  const intervals: (string | number)[][] = [];
  const days = [...frame.history, frame.today]
    .filter(d => d.day >= request.from && d.day <= request.through)
    .map(d => {
      const stop = d === frame.today ? frame.now : 1440;
      const seed = Number(d.day.slice(-2));
      const apps: Record<string, number> = {};
      const traffic: Record<string, [number, number]> = {};
      const hours = Array<number>(24).fill(0);
      let ms = 0, rx = 0, tx = 0, longest = 0, sessions = 0;
      function bytes(id: string, down: number, up: number) {
        const pair = traffic[id] ??= [0, 0];
        pair[0] += down; pair[1] += up;
        rx += down; tx += up;
      }
      function session(start: number, minutes: number, name: string) {
        const end = Math.min(stop, start + minutes);
        if (end <= start) return;
        const low = Date.parse(timestamp(d.day, start));
        const high = Date.parse(timestamp(d.day, end));
        if (high <= low) return;
        const elapsed = high - low;
        ms += elapsed;
        longest = Math.max(longest, elapsed);
        sessions++;
        labels[name] = name;
        apps[name] = (apps[name] ?? 0) + elapsed;
        for (let t = low; t < high; t += 60000) hours[new Date(t).getHours()] += 60000;
        intervals.push(request.kind === "timeline" ? [low, high, name] : [low, high]);
        if (phone) bytes(name, (end - start) * (name === "YouTube" ? 11400000 : 315000), (end - start) * 65000);
      }
      if (phone) {
        const names = ["Messages", "Maps", "YouTube", "Photos", "Reader", "Signal"];
        [4, 435, 480, 531, 622, 738, 827, 932, 1036, 1142, 1228, 1306, 1370].forEach((minute, i) => {
          const app = (i + seed) % names.length;
          session(minute + (seed + 3 * i) % 10, 3 + (seed * 3 + i * 7) % [14, 10, 32, 6, 23, 18][app], names[app]);
        });
      } else {
        for (const slot of d.slots) session(slot.start, slot.minutes, windows[slot.window][0]);
        for (const item of network([d], d.label, stop).applications) {
          bytes(item.appName, item.rxBytes, item.txBytes);
        }
      }
      return { date:d.day, ms, hours, apps, traffic, rx, tx, longest, switches:Math.max(0,sessions-1),
        detail:true, network:true, available:true, ...(phone ? { pickups:sessions, unlocks:sessions } : {}) };
    });
  const common = { v:1, zone:request.zone, now:Math.max(Date.now(), Date.parse(frame.end)), labels };
  if (request.kind === "timeline" || request.kind === "intervals") {
    const next = Math.min(intervals.length, request.cursor + 1024);
    return { ...common, detail:true, intervals:intervals.slice(request.cursor, next), next, more:next < intervals.length };
  }
  return { ...common, days, more:false };
}
