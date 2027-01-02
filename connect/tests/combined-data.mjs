// Run from the repo root with node --test connect/tests/combined-data.mjs
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import test from 'node:test'
import {bytes} from '../web/report.js'

test('phone and combined Dataflow match Android units and precision', () => {
  // Format a sample day and each side separately. The total is calculated
  // from the byte counts, before rounding either device's reading.
  const phone = 418_000_000 + 42_000_000
  const desktop = 1_390_000_000 + 201_000_000
  assert.equal(bytes(phone), '460 MB')
  assert.equal(bytes(desktop), '1.6 GB')
  assert.equal(bytes(phone + desktop), '2.1 GB')
  for (const [value, expected] of [
    [0, '0 B'], [999, '999 B'], [1_000, '1.0 KB'], [1_450, '1.5 KB'],
    [1_000_000, '1.0 MB'], [42_000_000, '42.0 MB'], [100_000_000, '100 MB'],
    [1e12, '1.0 TB'], [1e15, '1.0 PB'],
  ]) assert.equal(bytes(value), expected)
})

const minute = 60_000
const date = '2024-02-29'
const midnight = Date.parse(date + 'T00:00Z')

// data.js captures the browser's zone when the module loads. Keep these
// tests sequential and give each zone a separate instance of the real module.
async function inZone(t, name = 'UTC', now = Date.parse('2025-01-15T12:00Z')) {
  const previous = process.env.TZ
  t.after(() => {
    if (previous == null) delete process.env.TZ
    else process.env.TZ = previous
  })
  process.env.TZ = name
  t.mock.timers.enable({apis: ['Date'], now})
  const api = await import('../web/data.js?tz=' + encodeURIComponent(name))
  assert.equal(api.zone, new Intl.DateTimeFormat('en', {timeZone: name}).resolvedOptions().timeZone)
  return api
}

const day = (date, ms, extra) => ({
  date, ms, detail: true, available: true, network: false, rx: 0, tx: 0, apps: {}, traffic: {}, ...extra
})
const single = (ms = minute, intervals = [[midnight, midnight + minute]], extra) =>
  ({days: [day(date, ms, extra)], intervals})

// Android sends a zone and labels on interval pages. Go omits both and
// also omits next on the last summary page. Both can reply with just a clock.
async function read(api, phone, desktop, {
  pageSize = 1024, pages = new Map(), id = 'phone', signal = new AbortController().signal, edit
} = {}) {
  const calls = []
  const from = phone.days[0].date
  const through = phone.days.at(-1).date
  const call = ({op, request, id: peer}, passedSignal) => {
    const {kind, cursor, tag, ...range} = JSON.parse(request)
    assert.equal(peer, id)
    assert.equal(passedSignal, signal)
    assert.deepEqual(range, {v: 1, from: kind === 'intervals' && !desktop.days[0].available ? date : from, through, zone: api.zone})
    const android = op === 'query'
    const source = android ? phone : desktop
    assert.ok(android || (op === 'localReport' && desktop))
    const detail = kind === 'intervals'
    if (!detail) assert.equal(kind, phone.days.length === 1 ? 'day' : 'summary')
    const rows = detail ? source.intervals : source.days
    const part = rows.slice(cursor, cursor + pageSize)
    const next = cursor + part.length
    const more = next < rows.length
    const body = {more}
    if (android || more || detail) body.next = next
    if (android || !detail) body.zone = api.zone
    if (detail) {
      body.detail = true
      body.intervals = part
      if (android) body.labels = {}
    } else {
      body.days = part
      body.labels = source.labels?.[cursor] ?? {}
    }
    const key = createHash('sha256').update(JSON.stringify(body)).digest('base64url')
    const reply = {v: 1, now: Date.now()}
    if (tag === key) reply.unchanged = true
    else Object.assign(reply, body, {tag: key})
    const query = {op, kind, cursor, tag}
    calls.push(query)
    edit?.(reply, query)
    return reply
  }
  const result = await api.fetchReport(call, id, phone.days.length, through, signal, pages, !!desktop)
  return {...result, calls}
}

test('today rolls over at local midnight on leap day', async t => {
  const start = Date.parse('2024-02-29T00:00:00+05:30')
  const api = await inZone(t, 'Asia/Kolkata', start - 1)
  assert.equal(api.today(), '2024-02-28')
  t.mock.timers.setTime(start)
  assert.equal(api.today(), date)
})

test('touching, duplicate and nested ranges count once at an hour boundary', async t => {
  const api = await inZone(t)
  const hour = midnight + 60 * minute
  const spans = pairs => pairs.map(([a, b]) => [hour + a, hour + b])
  const phone = single(9, spans([[2, 3], [-4, 2], [-1, 0], [-6, -2], [2, 3]]))
  const desktop = single(10, spans([[-10, -6], [-5, -1], [1, 2], [3, 4]]))
  const {comparison, reason} = await read(api, phone, desktop, {pageSize: 2})
  assert.equal(reason, '')
  assert.deepEqual(comparison.total, {phone: 9, desktop: 10, either: 14, shared: 5})
  assert.deepEqual(comparison.points.slice(0, 2), [
    {start: midnight, end: hour, phone: 6, desktop: 8, either: 10, shared: 4},
    {start: hour, end: hour + 60 * minute, phone: 3, desktop: 2, either: 4, shared: 1}
  ])
})

// Use a minute-by-minute occupancy map as an independent oracle. No
// sorting, merging or subtraction of one device's total from the other.
function expected(start, lengths, seed) {
  const mask = new Uint8Array(lengths.reduce((n, length) => n + length, 0))
  function random(limit) {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0
    return Math.floor(seed / 2 ** 32 * limit)
  }
  function spans(bit) {
    return Array.from({length: Math.ceil(mask.length / 40)}, () => {
      const a = random(mask.length)
      const b = Math.min(mask.length, a + 1 + random(120))
      for (let i = a; i < b; i++) mask[i] |= bit
      return [start + a * minute, start + b * minute]
    })
  }
  const phone = spans(1)
  const desktop = spans(2)
  function count(values) {
    const result = {phone: 0, desktop: 0, either: 0, shared: 0}
    for (const value of values) {
      if (value & 1) result.phone += minute
      if (value & 2) result.desktop += minute
      if (value) result.either += minute
      if (value === 3) result.shared += minute
    }
    return result
  }
  let at = 0
  const points = lengths.map(length => {
    const first = at
    at += length
    return {start: start + first * minute, end: start + at * minute, ...count(mask.subarray(first, at))}
  })
  return {phone, desktop, points, total: count(mask)}
}

const hours = n => Array(n).fill(60)

test('daily limits follow the 23 or 25 elapsed hours between local midnights', async t => {
  const api = await inZone(t, 'America/New_York')
  const start = Date.parse('2024-11-03T04:00Z')
  const end = Date.parse('2024-11-04T05:00Z')
  const full = {days: [day('2024-11-03', end - start)], intervals: [[start, end]]}
  const report = await read(api, full, full)
  assert.equal(report.comparison.total.shared, 25 * 60 * minute)
  assert.equal(report.comparison.points.length, 25)
  const tooLong = {days: [day('2024-03-10', 23 * 60 * minute + 1)], intervals: []}
  await assert.rejects(read(api, tooLong, tooLong), /Invalid report/)
  const outside = {days: full.days, intervals: [[start, end + 1]]}
  await assert.rejects(read(api, full, outside), /Invalid report/)
})

// The start instants and actual elapsed lengths are fixed independently
// of local Date arithmetic. Chatham changes at 02:45 and 03:45.
for (const [zone, start, lengths] of [
  ['America/New_York', '2024-03-10T00:00-05:00', hours(23)],
  ['America/New_York', '2024-11-03T00:00-04:00', hours(25)],
  ['Australia/Lord_Howe', '2024-04-07T00:00+11:00', [60, 60, 30, ...hours(22)]],
  ['Australia/Lord_Howe', '2024-10-06T00:00+10:30', [60, 60, 30, ...hours(21)]],
  ['Pacific/Chatham', '2024-04-07T00:00+13:45', [60, 60, 60, 45, 15, ...hours(21)]],
  ['Pacific/Chatham', '2024-09-29T00:00+12:45', [60, 60, 45, 15, ...hours(20)]],
  ['America/Santiago', '2024-09-08T01:00-03:00', hours(23)],
  ['Asia/Kathmandu', '2024-02-29T00:00+05:45', hours(24)]
]) {
  test('hourly overlap in ' + zone + ' on ' + start.slice(0, 10), async t => {
    const api = await inZone(t, zone)
    for (let seed = 1; seed <= 16; seed++) {
      const {phone, desktop, points, total} = expected(Date.parse(start), lengths, seed)
      const source = (ms, intervals) => ({days: [day(start.slice(0, 10), ms)], intervals})
      const report = await read(api, source(total.phone, phone), source(total.desktop, desktop), {pageSize: 7})
      assert.equal(report.reason, '', 'seed ' + seed)
      assert.deepEqual(report.comparison, {hourly: true, points, total}, 'seed ' + seed)
    }
  })
}

for (const [zone, start, lengths] of [
  ['America/New_York', '2024-10-31T00:00-04:00', [24, 24, 24, 25, 24, 24, 24]],
  ['Asia/Kolkata', '2024-02-01T00:00+05:30', Array(30).fill(24)]
]) {
  test(lengths.length + ' local days across midnight in ' + zone, async t => {
    const api = await inZone(t, zone)
    const data = expected(Date.parse(start), lengths.map(n => 60 * n), 42)
    function source(key) {
      const days = data.points.map((p, i) => {
        const civil = new Date(Date.parse(start.slice(0, 10)) + i * 86400000)
        return day(civil.toISOString().slice(0, 10), p[key])
      })
      return {days, intervals: data[key]}
    }
    const phone = source('phone')
    const desktop = source('desktop')
    const report = await read(api, phone, desktop, {pageSize: 11})
    assert.deepEqual(report.comparison, {hourly: false, points: data.points, total: data.total})
    phone.days[0].ms++
    phone.days[1].ms--
    const mismatch = await read(api, phone, desktop)
    assert.ok(!mismatch.comparison)
    assert.match(mismatch.reason, /daily totals/)
  })
}

test('partial history keeps traffic and app labels separate across devices and pages', async t => {
  const api = await inZone(t)
  const reading = (date, ms, extra) => day(date, ms, {
    hours: [ms, ...Array(23).fill(0)], longest: ms, switches: 0, ...extra
  })
  const phone = {
    days: [
      reading('2024-02-28', minute, {apps: {reader: minute}, pickups: 2, unlocks: 1}),
      reading(date, 2 * minute, {apps: {maps: 2 * minute}, pickups: 1, unlocks: 0})
    ],
    intervals: [[midnight, midnight + 2 * minute]],
    labels: [{reader: 'Reader'}, {maps: 'Maps'}]
  }
  const desktop = {
    days: [
      reading('2024-02-28', 0, {available: false, detail: false, network: true, rx: 800, tx: 40,
        traffic: {sync: [800, 40]}}),
      reading(date, minute, {apps: {reader: minute}})
    ],
    intervals: [[midnight, midnight + minute]],
    labels: [{sync: 'Sync'}, {reader: 'Desktop reader'}]
  }
  const result = await read(api, phone, desktop, {pageSize: 1})
  assert.equal(result.reason, '')
  assert.equal(result.comparison.points.length, 1)
  assert.equal(result.comparison.hourly, false)
  assert.deepEqual(result.comparison.total, {phone: 2 * minute, desktop: minute, shared: minute, either: 2 * minute})
  assert.deepEqual(result.phone.days, phone.days)
  assert.deepEqual(result.desktop.days, desktop.days)
  assert.deepEqual([...result.phone.labels], [['reader', 'Reader'], ['maps', 'Maps']])
  assert.deepEqual([...result.desktop.labels], [['sync', 'Sync'], ['reader', 'Desktop reader']])
  assert.equal(result.calls.filter(c => c.kind === 'intervals').length, 2)
  const alone = await read(api, phone, null, {pageSize: 1})
  assert.deepEqual(alone.phone, result.phone)
  assert.deepEqual(alone.calls.map(c => c.op), ['query', 'query'])
})

test('recorded zero, archived totals and missing history stay distinct', async t => {
  const api = await inZone(t)
  const zero = await read(api, single(0, []), single())
  assert.deepEqual(zero.comparison.total, {phone: 0, desktop: minute, either: minute, shared: 0})
  for (const [ms, available, recorded] of [
    [0, true, true], [minute, true, true], [0, false, false],
    [0, undefined, false], [minute, undefined, true]
  ]) {
    const phone = single(ms, [], {detail: false})
    if (available === undefined) delete phone.days[0].available
    else phone.days[0].available = available
    const result = await read(api, phone, single())
    assert.equal(result.phone.days[0].available, recorded)
    assert.equal(result.phone.days[0].ms, ms)
    assert.match(result.reason, recorded ? /totals/ : /missing/)
    assert.ok(!result.comparison)
    assert.ok(result.calls.every(c => c.kind === 'day'))
  }
})

test('loss of interval detail on a later page suppresses the whole comparison', async t => {
  const api = await inZone(t)
  const desktop = single(2, [[midnight, midnight + 1], [midnight + 2, midnight + 3]])
  const result = await read(api, single(), desktop, {pageSize: 1, edit(reply, {op, cursor}) {
    if (op === 'localReport' && cursor === 1) reply.detail = false
  }})
  assert.ok(!result.comparison)
  assert.match(result.reason, /totals/)
  assert.equal(result.desktop.days[0].ms, 2)
})

test('clock bounds include transport time and reject a backwards local clock', async t => {
  const api = await inZone(t)
  for (const [elapsed, peerOffset, valid] of [
    [0, -2000, true], [0, -2001, false], [5000, 7000, true], [5000, 7001, false],
    [5001, 1000, false], [-1, 0, false], [0, null, false]
  ]) {
    const result = await read(api, single(), single(), {edit(reply, {op, kind}) {
      if (op !== 'query' || kind !== 'day') return
      const sent = Date.now()
      t.mock.timers.setTime(sent + elapsed)
      reply.now = peerOffset === null ? null : sent + peerOffset
    }})
    assert.equal(!!result.comparison, valid, JSON.stringify({elapsed, peerOffset}))
    if (!valid) {
      assert.match(result.reason, /clock/)
      assert.ok(result.calls.every(c => c.kind === 'day'))
      assert.equal(result.phone.days[0].ms, minute)
    }
  }
})

test('unchanged replies recheck both clocks and refresh at the next hour', async t => {
  const api = await inZone(t, 'UTC', midnight + 60 * minute - 2)
  const refresh = (pages, edit) => read(api, single(), single(), {pages, edit})
  const first = await refresh()
  assert.equal(first.changed, true)
  t.mock.timers.setTime(Date.now() + 1)
  const same = await refresh(first.next)
  assert.equal(same.changed, false)
  assert.equal(same.calls.length, 4)
  assert.ok(same.calls.every(c => c.tag))
  assert.deepEqual(same.comparison, first.comparison)
  t.mock.timers.setTime(Date.now() + 1)
  const hour = await refresh(same.next)
  assert.equal(hour.changed, true)
  assert.deepEqual(hour.comparison, first.comparison)
  for (const [device, page] of [['query', 'day'], ['localReport', 'intervals']]) {
    const bad = await refresh(hour.next, (reply, {op, kind}) => {
      if (op === device && kind === page) reply.now -= minute
    })
    assert.ok(!bad.comparison)
    assert.match(bad.reason, /clock/)
    assert.equal(bad.changed, true)
    if (page === 'day') assert.ok(bad.calls.every(c => c.kind === 'day'))
    const restored = await refresh(bad.next)
    assert.deepEqual(restored.comparison, first.comparison)
    assert.equal(restored.changed, true)
  }
  const switched = await read(api, single(), single(), {id: 'another-phone', pages: first.next})
  assert.ok(switched.calls.every(c => !c.tag))
})

test('a change after 1024 intervals updates overlap even when both daily totals match the cache', async t => {
  const api = await inZone(t)
  const spans = Array.from({length: 1025}, (_, i) => [midnight + 2000 * i, midnight + 2000 * i + 1000])
  const phone = single(1025000, spans)
  const desktop = single(1000, [spans.at(-1)])
  const first = await read(api, phone, desktop)
  assert.equal(first.comparison.total.shared, 1000)
  phone.intervals[1024] = spans.at(-1).map(ms => ms + 1000)
  const changed = await read(api, phone, desktop, {pages: first.next})
  assert.ok(changed.calls.every(c => c.tag))
  assert.equal(changed.changed, true)
  assert.deepEqual(changed.comparison.total, {phone: 1025000, desktop: 1000, either: 1026000, shared: 0})
  const again = await read(api, phone, desktop, {pages: changed.next})
  assert.equal(again.changed, false)
  assert.deepEqual(again.comparison, changed.comparison)
})

test('rejects malformed or out-of-window pages before showing a comparison', async t => {
  const api = await inZone(t, 'UTC', midnight + 2 * minute)
  for (const [page, patch] of [
    ['day', {unchanged: true}], ['day', {zone: 'Europe/London'}],
    ['day', {days: []}], ['day', {days: [day('2024-03-01', minute)]}],
    ['day', {days: [day(date, 86400001)]}], ['day', {days: [day(date, 0.5)]}],
    ['day', {days: [day(date, minute, {network: true, tx: -1})]}],
    ['intervals', {more: true, next: 0}], ['intervals', {more: true, next: 0, intervals: []}],
    ['intervals', {next: 1025, intervals: Array(1025).fill([midnight, midnight + 1])}],
    ...[[midnight - 1, midnight], [midnight, Date.now() + 1],
      [midnight, midnight], [midnight + 2, midnight], [midnight, midnight + 0.5],
      [midnight, midnight + 1, 'app']].map(pair => ['intervals', {intervals: [pair]}])
  ]) {
    await assert.rejects(read(api, single(), single(), {edit(reply, {op, kind}) {
      if (op === 'query' && kind === page) Object.assign(reply, patch)
    }}), /Invalid report/, JSON.stringify(patch).slice(0, 100))
  }
})

test('aborting a refresh during desktop pagination leaves the last good report intact', async t => {
  const api = await inZone(t)
  const first = await read(api, single(), single())
  const pages = first.next
  const before = structuredClone(pages)
  const controller = new AbortController()
  const desktop = single(2, [[midnight, midnight + 1], [midnight + 3, midnight + 4]])
  await assert.rejects(read(api, single(), desktop, {
    pages, signal: controller.signal, pageSize: 1,
    edit(reply, {op, cursor}) {
      if (op === 'localReport' && cursor === 1) controller.abort()
    }
  }), {name: 'AbortError'})
  assert.deepEqual(pages, before)
})

test('a phone-only refresh exposes the next hour even if usage has not changed', async t => {
  const api = await inZone(t, 'UTC', midnight + 60 * minute - 2)
  const first = await read(api, single(), null)
  const same = await read(api, single(), null, {pages: first.next})
  assert.equal(same.changed, false)
  t.mock.timers.setTime(midnight + 60 * minute)
  const next = await read(api, single(), null, {pages: same.next})
  assert.ok(next.calls.every(c => c.tag))
  assert.equal(next.changed, true)
})

test('missing usage must stay unavailable in the phone-only view', async t => {
  const api = await inZone(t)
  const phone = single(0, [], {detail:false})
  delete phone.days[0].available
  const result = await read(api, phone, null)
  assert.equal(result.phone.days[0].available, false)
})

test('a live checkpoint between summary and interval reads gets one bounded retry', async t => {
  const api = await inZone(t, 'UTC', midnight + 5 * minute)
  const desktop = single(minute, [[midnight, midnight + 2 * minute]])
  const result = await read(api, single(), desktop, {edit: (_, q) => {
    if (q.op === 'localReport' && q.kind === 'intervals') desktop.days[0] = day(date, 2 * minute)
  }})
  assert.equal(result.comparison.total.either, 2 * minute)
  assert.equal(result.calls.length, 8)
  assert.equal(result.changed, true)
  assert.ok(result.calls.slice(4).every(q => q.tag))
  const bad = await read(api, single(), single(2 * minute))
  assert.equal(bad.calls.length, 8)
  assert.match(bad.reason, /daily totals/)
  assert.ok(!bad.comparison)
})

test('a live range rechecks only today locally and still rejects a mismatch yesterday', async t => {
  const api = await inZone(t, 'UTC', midnight + 5 * minute)
  const yesterday = '2024-02-28'
  for (const badHistory of [false, true]) {
    const calls = []
    const report = await api.fetchReport(async ({op, request}) => {
      const {kind, from, through} = JSON.parse(request)
      calls.push([op, kind, from])
      assert.equal(through, date)
      const current = from === date
      if (current) assert.equal(op, 'localReport')
      const reply = {v: 1, now: Date.now(), zone: 'UTC', more: false}
      if (kind === 'intervals') {
        const start = current ? midnight : midnight - minute
        const end = midnight + (op === 'query' ? minute : 2 * minute)
        return {...reply, intervals: [[start, end]], detail: true, next: 1}
      }
      if (current) return {...reply, days: [day(date, 2 * minute)], labels: {editor: 'Editor'}}
      return {...reply, days: [day(yesterday, badHistory ? 0 : minute), day(date, minute)]}
    }, 'phone', 2, date, new AbortController().signal, new Map(), true)
    if (badHistory) {
      assert.equal(report.comparison, undefined)
      assert.match(report.reason, /daily totals/)
    } else {
      assert.equal(report.comparison.total.either, 3 * minute)
      assert.equal(report.desktop.days[1].ms, 2 * minute)
      assert.equal(report.desktop.labels.get('editor'), 'Editor')
      assert.equal(calls.length, 6)
      assert.deepEqual(calls.slice(4), [['localReport', 'day', date], ['localReport', 'intervals', date]])
    }
  }
})
