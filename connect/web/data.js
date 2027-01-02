// Only the currently visible selection owns these pages. The caller commits
// the next set atomically after both devices have finished and are still live.
export const zone = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'
const dayKey = date => date.toISOString().slice(0, 10)
export const today = () => new Intl.DateTimeFormat('sv-SE', {
  timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit'
}).format(new Date())

function requireValid(condition) {
  if (!condition) throw new Error('Invalid report')
}

function dayBounds(date) {
  const [year, month, n] = date.split('-').map(Number)
  return {start: +new Date(year, month - 1, n), end: +new Date(year, month - 1, n + 1)}
}

const missing = 'Screen time history is missing. Choose dates when both devices recorded activity.'
const incomplete = 'Only device totals are available. Choose a day with activity detail on both devices.'
const skew = 'Couldn’t verify the clocks. Check the time on both devices and their connection.'
const mismatch = 'Activity intervals don’t match the daily totals. Connect will check again automatically.'

export async function fetchReport(call, id, count, through, signal, pages, combined, retry = true) {
  const first = new Date(through + 'T00:00:00Z')
  first.setUTCDate(first.getUTCDate() - count + 1)
  const from = dayKey(first)
  const next = new Map()
  let changed = false
  let reliable = true
  let hasDetail = true
  const firstDate = from, lastDate = through
  async function page(op, kind, cursor, from = firstDate, through = lastDate) {
    signal.throwIfAborted()
    const key = JSON.stringify([id, op, kind, from, through, zone, cursor])
    const cached = pages.get(key)
    const request = JSON.stringify({v: 1, kind, from, through, zone, cursor, tag: cached?.tag || ''})
    const sent = Date.now()
    const reply = await call({op, id, request}, signal)
    const received = Date.now()
    signal.throwIfAborted()
    if (reply.v !== 1) throw new Error('version')
    // A short conditional response has its own fresh clock. Use that clock
    // even if none of the activity changed since the previous refresh.
    if (!Number.isSafeInteger(reply.now) || received < sent || received - sent > 5000 ||
        reply.now < sent - 2000 || reply.now > received + 2000) reliable = false
    const result = reply.unchanged === true ? cached : reply
    requireValid(result && typeof result.more === 'boolean' && (result.zone == null || result.zone === zone))
    if (result !== cached) changed = true
    if (typeof result.tag === 'string' && result.tag && result.tag.length <= 43) next.set(key, result)
    return result === cached ? {...result, now:reply.now} : result
  }

  async function summary(op, start = firstDate, size = count) {
    const date = new Date(start)
    const days = []
    const labels = new Map()
    while (days.length < size) {
      const result = await page(op, size === 1 ? 'day' : 'summary', days.length, start, through)
      requireValid(result.zone === zone && Array.isArray(result.days) && result.days.length &&
        days.length + result.days.length <= size)
      for (const day of result.days) {
        requireValid(day.date === dayKey(date) && Number.isSafeInteger(day.ms) && day.ms >= 0)
        if (combined) {
          const {start, end} = dayBounds(day.date)
          requireValid(day.ms <= end - start)
          requireValid(typeof day.detail === 'boolean' && typeof day.network === 'boolean' &&
            (day.available == null || typeof day.available === 'boolean'))
        }
        if (day.network) requireValid([day.rx, day.tx].every(n => Number.isSafeInteger(n) && n >= 0))
        const available = day.available ?? (day.detail === true || day.ms > 0)
        days.push({...day, available})
        date.setUTCDate(date.getUTCDate() + 1)
      }
      for (const [key, value] of Object.entries(result.labels || {})) labels.set(key, value)
      requireValid(result.more === (days.length < size) && (!result.more || result.next === days.length))
    }
    return {days, labels}
  }

  async function intervals(op, from, through) {
    const low = dayBounds(from).start
    const high = dayBounds(through).end
    const spans = []
    for (let n = 0; n < 128; n++) {
      const result = await page(op, 'intervals', spans.length, from, through)
      if (result.detail !== true) hasDetail = false
      if (!reliable || !hasDetail) return null
      const part = result.intervals
      requireValid(Array.isArray(part) && part.length <= 1024 && spans.length + part.length <= 100000)
      requireValid(result.next === spans.length + part.length && (!result.more || part.length > 0))
      for (const pair of part) {
        requireValid(Array.isArray(pair) && pair.length === 2 && pair.every(Number.isSafeInteger) &&
          pair[0] >= low && pair[0] < pair[1] && pair[1] <= high && pair[1] <= result.now)
        spans.push(pair)
      }
      if (!result.more) return spans
    }
    return null
  }

  const [phone, desktop] = await Promise.all([summary('query'), combined && summary('localReport')])
  let reason = ''
  let comparison
  if (combined) {
    // Only ask for intervals on consecutive dates recorded by both devices.
    // Keep all device readings for device totals, apps and data usage.
    const shared = phone.days.map((d, i) => d.available && d.detail &&
      desktop.days[i].available && desktop.days[i].detail)
    const points = []
    const total = {phone: 0, desktop: 0, either: 0, shared: 0}
    if (!reliable) reason = skew
    for (let i = 0; i < count && !reason;) {
      if (!shared[i]) { i++; continue }
      const start = i
      while (shared[i]) i++
      const dates = phone.days.slice(start, i)
      const read = op => intervals(op, dates[0].date, dates.at(-1).date)
      const [mobile, local] = await Promise.all([read('query'), read('localReport')])
      if (!reliable) reason = skew
      else if (!mobile || !local) reason = incomplete
      else {
        let result = compare(dates, desktop.days.slice(start, i), mobile, local, count === 1)
        // A large range may span several recorder checkpoints. Read today's
        // local summary and intervals together, without waiting for the phone.
        if (!result && count > 1 && i === count && through === today()) {
          const [current, spans] = await Promise.all([
            summary('localReport', through, 1), intervals('localReport', through, through)
          ])
          if (!reliable) { reason = skew; break }
          const day = current.days[0]
          if (spans && day.available && day.detail) {
            const cutoff = dayBounds(through).start
            const prior = local.filter(([a]) => a < cutoff).map(([a, b]) => [a, Math.min(b, cutoff)])
            result = compare(dates, [...desktop.days.slice(start, -1), day], mobile, prior.concat(spans), false)
            if (result) {
              desktop.days[i - 1] = day
              for (const [id, label] of current.labels) desktop.labels.set(id, label)
              changed = true
            }
          }
        }
        if (!result) reason = mismatch
        else {
          points.push(...result.points)
          for (const key of Object.keys(total)) total[key] += result.total[key]
        }
      }
    }
    if (!reason && points.length) comparison = {points, total, hourly: count === 1}
    else if (!reason) reason = phone.days.concat(desktop.days).some(d => !d.available) ? missing : incomplete
    // Today's recorder can checkpoint between the summary and intervals.
    // Revalidate once with the just-read pages. Never combine two revisions.
    if (retry && reason === mismatch && through === today()) {
      const fresh = await fetchReport(call, id, count, through, signal, next, combined, false)
      return {...fresh, changed: true}
    }
    // A new current hour also changes which bars can be selected, even
    // when neither device reported any new activity.
    const now = Date.now()
    const current = comparison?.points.find(p => p.start > now)?.start
    if (reason !== pages.get('reason') || current !== pages.get('upcoming')) changed = true
    next.set('reason', reason)
    next.set('upcoming', current)
  } else if (count === 1) {
    // A cached phone day still needs to enable the next selectable hour.
    const hour = through === today() ? new Date().getHours() : 24
    if (hour !== pages.get('hour')) changed = true
    next.set('hour', hour)
  }
  signal.throwIfAborted()
  return {phone, desktop, comparison, reason, changed, next}
}

// Count the union of half-open intervals in each bucket. The same operation
// handles duplicate events on one device and concurrent use across devices.
function measure(points, spans, key) {
  let i = 0
  let until = -Infinity
  for (const [start, end] of spans.sort((a, b) => a[0] - b[0])) {
    let t = Math.max(start, until)
    if (end <= t) continue
    while (t < end) {
      while (points[i].end <= t) i++
      const stop = Math.min(points[i].end, end)
      points[i][key] += stop - t
      t = stop
    }
    until = end
  }
}

// The next wall hour can be interrupted by a clock change, e.g. at
// 02:45 on the Chatham Islands. Split at the exact offset change first.
function nextHour(start, end) {
  const local = new Date(start)
  const offset = local.getTimezoneOffset()
  let high = Math.min(end, start + (60 - local.getMinutes()) * 60000 - local.getSeconds() * 1000 - local.getMilliseconds())
  if (new Date(high - 1).getTimezoneOffset() === offset) return high
  let low = start
  while (high - low > 1) {
    const mid = low + Math.floor((high - low) / 2)
    if (new Date(mid).getTimezoneOffset() === offset) low = mid
    else high = mid
  }
  return high
}

function compare(phone, desktop, mobile, local, hourly) {
  const points = []
  for (const day of phone) {
    const {start, end} = dayBounds(day.date)
    for (let t = start; t < end;) {
      // Step in real elapsed time. A local day can skip or repeat an hour.
      const next = hourly ? nextHour(t, end) : end
      points.push({start: t, end: next, phone: 0, desktop: 0, either: 0})
      t = next
    }
  }
  if (!points.length) return null
  measure(points, mobile, 'phone')
  measure(points, local, 'desktop')
  measure(points, mobile.concat(local), 'either')
  const total = {phone: 0, desktop: 0, either: 0, shared: 0}
  for (const p of points) {
    p.shared = p.phone + p.desktop - p.either
    for (const key of Object.keys(total)) total[key] += p[key]
  }
  // Equal range totals can hide a gap on one date and an overcount on another.
  if ((hourly ? [total] : points).some((p, i) => p.phone !== phone[i].ms || p.desktop !== desktop[i].ms)) return null
  return {points, total, hourly}
}
