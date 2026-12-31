// Nothing in this module survives a change of phone, tab visibility or route.
const zone = Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'
const dayKey = date => date.toISOString().slice(0, 10)
export const today = () => new Intl.DateTimeFormat('sv-SE', {
  timeZone: zone, year: 'numeric', month: '2-digit', day: '2-digit'
}).format(new Date())

function duration(ms) {
  const minutes = Math.floor(ms / 60000)
  if (!minutes) return ms > 0 ? '<1 min' : '0 min'
  return minutes < 60 ? minutes + ' min' : Math.floor(minutes / 60) + ' h ' + minutes % 60 + ' min'
}

function bytes(value) {
  const unit = Math.min(4, Math.floor(Math.log(Math.max(1, value)) / Math.log(1024)))
  return (value / 1024 ** unit).toFixed(unit ? 1 : 0) + ' ' + ['B', 'KiB', 'MiB', 'GiB', 'TiB'][unit]
}

export function el(tag, text = '', cls = '') {
  const node = document.createElement(tag)
  node.textContent = text
  if (cls) node.className = cls
  return node
}

function chart(days) {
  const hourly = days.length === 1
  const section = el('div', '', 'chart')
  section.append(el('h3', hourly ? 'Hourly screen time' : 'Daily screen time'))
  if (hourly && (!days[0].detail || days[0].hours?.length !== 24)) {
    section.append(el('p', 'Hourly detail is unavailable for this day.'))
    return section
  }
  const points = hourly ? days[0].hours : days.map(d => d.ms)
  const maximum = Math.max(1, ...points)
  const peak = points.indexOf(maximum)
  const readout = el('span', '', 'reading')
  const heading = el('div', '', 'row')
  heading.append(section.firstChild, readout)
  section.append(heading)
  const plot = el('div', '', 'plot')
  const axis = el('div', '', 'axis')
  const svg = name => document.createElementNS('http://www.w3.org/2000/svg', name)
  points.forEach((value, i) => {
    const bar = svg('svg')
    const title = svg('title')
    const rect = svg('rect')
    const label = hourly ? String(i).padStart(2, '0') + ':00' : days[i].date
    title.textContent = label + ' · ' + duration(value)
    if (i === peak) readout.textContent = 'Peak · ' + title.textContent
    const inspect = () => { readout.textContent = title.textContent }
    bar.addEventListener('pointerenter', inspect)
    bar.addEventListener('click', inspect)
    bar.addEventListener('focus', inspect)
    bar.setAttribute('tabindex', '0')
    bar.setAttribute('role', 'img')
    bar.setAttribute('aria-label', title.textContent)
    const height = Math.max(value > 0 ? 1 : 0, value / maximum * 100)
    rect.setAttribute('y', (100 - height) + '%')
    rect.setAttribute('width', '100%')
    rect.setAttribute('height', height + '%')
    rect.setAttribute('rx', 3)
    bar.append(title, rect)
    plot.append(bar)
    if (!i || i === points.length - 1) axis.append(el('span', label))
  })
  section.append(plot, axis)
  return section
}

function ranking(title, days, labels, key) {
  const entries = new Map()
  for (const day of days) {
    if (key === 'traffic' && !day.network) continue
    for (const [id, amount] of Object.entries(day[key] || {})) {
      const value = key === 'apps' ? amount : amount[0] + amount[1]
      if (Number.isFinite(value) && value > 0) entries.set(id, (entries.get(id) || 0) + value)
    }
  }
  const section = el('div')
  section.append(el('h3', title))
  for (const [id, value] of [...entries].sort((a, b) => b[1] - a[1])) {
    const row = el('div', '', 'row')
    const name = id === '#other' ? 'Other apps' : labels.get(id) || id
    row.append(el('span', name), el('strong', key === 'apps' ? duration(value) : bytes(value)))
    section.append(row)
  }
  if (!entries.size) section.append(el('p', 'No app breakdown available.'))
  return section
}

function render(days, labels) {
  const fragment = document.createDocumentFragment()
  const totals = el('div', '', 'totals')
  const sum = key => days.reduce((n, d) => n + (d[key] || 0), 0)
  function metric(label, value) {
    const p = el('p', label)
    p.append(el('strong', value))
    totals.append(p)
  }
  const recorded = days.filter(d => d.available !== false)
  metric('Screen time', recorded.length ? duration(sum('ms')) : 'Unavailable')
  if (recorded.length && recorded.length < days.length) {
    fragment.append(el('p', 'Screen time covers ' + recorded.length + ' of ' + days.length + ' days.', 'note'))
  }
  for (const [key, label] of [['pickups', 'Pickups'], ['unlocks', 'Unlocks']]) {
    if (days.some(d => d[key] != null)) metric(label, days.every(d => d[key] != null) ? sum(key) : 'Partial')
  }
  const coverage = days.filter(d => d.network)
  const networkSum = key => coverage.reduce((n, d) => n + d[key], 0)
  metric('Data transferred', coverage.length ? bytes(networkSum('rx') + networkSum('tx')) : 'Unavailable')
  if (coverage.length) {
    totals.lastChild.append(el('small', bytes(networkSum('rx')) + ' in · ' + bytes(networkSum('tx')) + ' out'))
  }
  fragment.append(totals, chart(days))
  if (coverage.length && coverage.length < days.length) {
    fragment.append(el('p', 'Network totals cover ' + coverage.length + ' of ' + days.length + ' days.'))
  }
  const rankings = el('div', '', 'rankings')
  rankings.append(ranking('Screen time by app', days, labels, 'apps'), ranking('Data by app', days, labels, 'traffic'))
  fragment.append(rankings)
  if (days.length > 1) fragment.append(el('p', 'The phone groups apps outside each day’s top results under Other apps.', 'note'))
  return fragment
}

export async function fetchReport(call, id, count, through, signal, pages) {
  const start = new Date(through + 'T00:00:00Z')
  start.setUTCDate(start.getUTCDate() - count + 1)
  const from = dayKey(start)
  const days = []
  const labels = new Map()
  let cursor = 0
  let changed = false
  const next = new Map()
  do {
    const key = [id, from, through, cursor].join('/')
    const cached = pages.get(key)
    const request = JSON.stringify({v: 1, kind: count === 1 ? 'day' : 'summary', from, through, zone, cursor, tag: cached?.tag || ''})
    const reply = await call({op: 'query', id, request}, signal)
    if (signal.aborted || reply.v !== 1) throw new Error('version')
    const result = reply.unchanged === true ? cached : reply
    if (!result) throw new Error()
    if (result !== cached) changed = true
    if (result.tag) next.set(key, result)
    if (result.v !== 1) throw new Error('version')
    if (!Array.isArray(result.days) || !result.days.length || days.length + result.days.length > count) throw new Error()
    for (const day of result.days) {
      if (day.date !== dayKey(start) || !Number.isFinite(day.ms) || day.ms < 0) throw new Error()
      days.push(day)
      start.setUTCDate(start.getUTCDate() + 1)
    }
    for (const [key, value] of Object.entries(result.labels || {})) labels.set(key, value)
    if (!result.more) break
    if (result.next !== days.length || days.length >= count) throw new Error()
    cursor = result.next
  } while (!signal.aborted)
  if (signal.aborted || days.length !== count) throw new Error()
  pages.clear()
  for (const [key, value] of next) pages.set(key, value)
  return {content: render(days, labels), changed}
}
