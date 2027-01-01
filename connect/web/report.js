export function duration(ms, spoken = false) {
  const minutes = Math.floor(ms / 60000)
  if (spoken) {
    if (!minutes) return ms > 0 ? 'less than a minute' : '0 minutes'
    const hours = Math.floor(minutes / 60)
    const rest = minutes % 60
    return [hours && hours + (hours === 1 ? ' hour' : ' hours'),
      rest && rest + (rest === 1 ? ' minute' : ' minutes')].filter(Boolean).join(' ')
  }
  if (!minutes) return ms > 0 ? '<1 min' : '0 min'
  if (minutes < 60) return minutes + ' min'
  return Math.floor(minutes / 60) + ' h' + (minutes % 60 ? ' ' + minutes % 60 + ' min' : '')
}

export function time(ms) {
  const node = el('time', duration(ms))
  node.dateTime = 'PT' + ms / 1000 + 'S'
  node.setAttribute('aria-label', duration(ms, true))
  return node
}

// Match formatBytes in Android's Design.kt for phone and combined reports.
// Scale the original byte count before rounding, including at unit boundaries.
const units = ['B', 'KB', 'MB', 'GB', 'TB', 'PB']
const fraction = new Intl.NumberFormat('en', { minimumFractionDigits: 1, maximumFractionDigits: 1 })

export function bytes(value) {
  let unit = 0
  while (value >= 1000 && unit < units.length - 1) {
    value /= 1000
    unit++
  }
  const amount = unit === 0 || value >= 100 ? Math.round(value) : fraction.format(value)
  return amount + ' ' + units[unit]
}

export function el(tag, text = '', cls = '') {
  const node = document.createElement(tag)
  if (text !== '') node.append(text)
  if (cls) node.className = cls
  return node
}

const date = new Intl.DateTimeFormat('en-GB', {weekday: 'short', month: 'short', day: 'numeric'})
const weekday = new Intl.DateTimeFormat('en-GB', {weekday: 'short'})
const padded = value => String(value).padStart(2, '0')

// Both reports use the same elapsed-time scale, tick spacing and one tab
// stop. Combined supplies its own stacked bars and interval breakdown.
export function histogram(points, hourly, selection, draw, inspect, phone = false) {
  const plot = el('div', '', 'histogram')
  const bars = el('div', '', phone ? 'buckets plot' : 'buckets')
  bars.setAttribute('role', 'group')
  bars.setAttribute('aria-label', hourly ? 'Select an hour' : 'Select a day')
  const peak = Math.max(...points.filter(p => !p.future).map(p => p.value ?? 0))
  const unit = hourly ? 3600000 : 7200000
  const scale = Math.max(1, Math.ceil(peak / unit)) * unit
  let selected
  function select(index) {
    const bar = bars.children[index]
    if (!bar || selected === bar || bar.disabled) return
    if (selected) {
      selected.setAttribute('aria-pressed', 'false')
      selected.tabIndex = -1
    }
    selected = bar
    selected.setAttribute('aria-pressed', 'true')
    selected.tabIndex = 0
    const week = points.length === 7
    Array.from(bars.children).forEach((item, i) => {
      const regular = week || i % (hourly ? 4 : 5) === 0
      item.lastChild.hidden = i !== index && (!regular || (!week && Math.abs(i - index) < 3))
    })
    inspect(points[index])
  }
  const last = points.findLastIndex(p => !p.future)
  points.forEach((p, i) => {
    const button = el('button', '', 'bucket')
    button.disabled = !!p.future
    button.dataset.start = p.start
    button.tabIndex = -1
    button.setAttribute('aria-pressed', 'false')
    button.setAttribute('aria-label', p.label + ', ' + (p.future ? 'later' : p.description))
    if (p.value == null) button.classList.add('missing')
    else button.append(draw(p, scale))
    const tick = hourly ? padded(p.hour) : points.length === 7 ? weekday.format(p.start) : String(new Date(p.start).getDate())
    button.append(el('span', tick, 'tick'))
    button.onpointermove = event => { if (event.pointerType === 'mouse') select(i) }
    button.onclick = button.onfocus = () => select(i)
    button.onkeydown = event => {
      const next = {ArrowLeft: i - 1, ArrowRight: i + 1, Home: 0, End: last}[event.key]
      if (next == null) return
      event.preventDefault()
      bars.children[next]?.focus()
    }
    bars.append(button)
  })
  const axis = el('div', '', 'scale')
  axis.setAttribute('aria-hidden', 'true')
  for (const ms of [scale, scale / 2, 0]) axis.append(el('span', hourly ? ms / 60000 + 'm' : ms / 3600000 + 'h'))
  plot.append(axis, bars)
  const initial = points.findIndex(p => !p.future && String(p.start) === selection)
  const best = points.findIndex(p => !p.future && p.value === peak)
  select(initial >= 0 ? initial : Math.max(0, best))
  return plot
}

function phoneBar(point, scale) {
  const svg = name => document.createElementNS('http://www.w3.org/2000/svg', name)
  const bar = svg('svg')
  const rect = svg('rect')
  bar.setAttribute('aria-hidden', 'true')
  const height = Math.max(point.value > 0 ? 1 : 0, point.value / scale * 100)
  rect.setAttribute('y', (100 - height) + '%')
  rect.setAttribute('width', '100%')
  rect.setAttribute('height', height + '%')
  rect.setAttribute('rx', 3)
  bar.append(rect)
  return bar
}

function chart(days, selection) {
  const hourly = days.length === 1
  const section = el('div', '', 'chart distribution')
  const heading = el('div', '', 'row')
  heading.append(el('h3', hourly ? 'Hourly screen time' : 'Daily screen time'))
  section.append(heading)
  const day = days[0]
  if (hourly && (day.available === false || !day.detail || day.hours?.length !== 24 ||
    !day.hours.every(ms => Number.isSafeInteger(ms) && ms >= 0))) {
    section.append(el('p', 'Hourly detail is unavailable for this day.'))
    return section
  }
  const readout = el('span', '', 'reading')
  heading.append(readout)
  const now = new Date()
  const today = new Date(day.date + 'T00:00').toDateString() === now.toDateString()
  const points = (hourly ? day.hours : days).map((item, i) => {
    const value = hourly ? item : item.available === false ? null : item.ms
    const start = hourly ? day.date + '/' + i : +new Date(item.date + 'T00:00')
    const label = hourly ? padded(i) + ':00 to ' + padded((i + 1) % 24) + ':00' : date.format(start)
    return {start, hour: i, value, label, future: hourly && today && i > now.getHours(),
      description: value == null ? 'Unavailable' : duration(value, true)}
  })
  function inspect(point) {
    readout.replaceChildren(point.label + ' · ', point.value == null ? 'Unavailable' : time(point.value))
  }
  section.append(histogram(points, hourly, selection, phoneBar, inspect, true))
  return section
}

function ranking(title, days, labels, key) {
  const entries = new Map()
  for (const day of days) {
    if (key === 'traffic' ? !day.network : day.available === false) continue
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
    row.append(el('span', name), el('strong', key === 'apps' ? time(value) : bytes(value)))
    section.append(row)
  }
  if (!entries.size) section.append(el('p', 'No app breakdown available.'))
  return section
}

// Match the real sections and breakpoints. No data from a previous
// selection survives even the first frame of a new request.
export function loadingReport(both) {
  const skeleton = el('div', '', 'placeholder')
  skeleton.setAttribute('aria-hidden', 'true')
  const summary = el('div', '', both ? 'overview-totals' : 'totals')
  for (let i = 0; i < 4; i++) summary.append(el('div', '', 'placeholder-stat'))
  if (both) {
    const overview = el('div', '', 'overview')
    overview.append(summary, el('div', '', 'split'))
    skeleton.append(overview)
  } else skeleton.append(summary)
  const chart = el('div', '', both ? 'activity' : 'chart')
  chart.append(el('div', '', 'placeholder-plot'))
  if (both) chart.append(el('div', '', 'comparison'))
  const lists = el('div', '', both ? 'breakdown' : 'rankings')
  for (let i = 0; i < 2; i++) {
    const list = el('div', '', 'placeholder-list')
    for (let j = 0; j < 4; j++) list.append(el('div'))
    lists.append(list)
  }
  skeleton.append(chart, lists)
  return skeleton
}

export function renderPhone(days, labels, selection) {
  const fragment = document.createDocumentFragment()
  const totals = el('div', '', 'totals')
  const recorded = days.filter(d => d.available !== false)
  const sum = key => recorded.reduce((n, d) => n + d[key], 0)
  function metric(label, value) {
    const p = el('p', label)
    p.append(el('strong', value))
    totals.append(p)
  }
  metric('Screen time', recorded.length ? time(sum('ms')) : 'Unavailable')
  if (recorded.length && recorded.length < days.length) {
    fragment.append(el('p', 'Screen time covers ' + recorded.length + ' of ' + days.length + ' days.', 'note'))
  }
  for (const [key, label] of [['pickups', 'Pickups'], ['unlocks', 'Unlocks']]) {
    if (!days.some(d => d[key] != null)) continue
    const complete = recorded.length === days.length && days.every(d => d[key] != null)
    metric(label, !recorded.length ? 'Unavailable' : complete ? sum(key) : 'Partial')
  }
  const coverage = days.filter(d => d.network)
  const networkSum = key => coverage.reduce((n, d) => n + d[key], 0)
  metric('Data transferred', coverage.length ? bytes(networkSum('rx') + networkSum('tx')) : 'Unavailable')
  if (coverage.length) {
    totals.lastChild.append(el('small', bytes(networkSum('rx')) + ' received · ' + bytes(networkSum('tx')) + ' sent'))
  }
  fragment.append(totals, chart(days, selection))
  if (coverage.length && coverage.length < days.length) {
    fragment.append(el('p', 'Network totals cover ' + coverage.length + ' of ' + days.length + ' days.'))
  }
  const rankings = el('div', '', 'rankings')
  rankings.append(ranking('Screen time by app', days, labels, 'apps'), ranking('Data by app', days, labels, 'traffic'))
  fragment.append(rankings)
  if (days.length > 1) fragment.append(el('p', 'The phone groups apps outside each day’s top results under Other apps.', 'note'))
  return fragment
}
