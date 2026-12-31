import {el, bytes, duration} from './report.js'
import {today} from './data.js'

const devices = ['Phone', 'Desktop']
const parts = ['Phone only', 'Both', 'Desktop only']
const colors = ['mobile', 'shared', 'local']
const split = p => [p.phone - p.shared, p.shared, p.desktop - p.shared]
const sum = (rows, key) => rows.reduce((n, row) => n + row[key], 0)
const time = ms => ms == null ? 'Unavailable' : duration(ms)

function svg(tag, attrs) {
  const node = document.createElementNS('http://www.w3.org/2000/svg', tag)
  for (const [name, value] of Object.entries(attrs)) node.setAttribute(name, value)
  return node
}

function marked(label, color) {
  return el('span', label, 'marked ' + color)
}

function stack(point, scale, horizontal = false) {
  const chart = svg('svg', {'aria-hidden': 'true'})
  if (horizontal) {
    const pattern = svg('pattern', {id: 'overlap', patternUnits: 'userSpaceOnUse', width: 6, height: 6})
    pattern.append(svg('rect', {width: 6, height: 6, class: 'shared'}),
      svg('path', {d: 'M-1 1 1 -1M0 6 6 0M5 7 7 5', stroke: 'white', opacity: .45, 'stroke-width': 1.5}))
    const defs = svg('defs', {})
    defs.append(pattern)
    chart.append(defs)
  }
  let offset = 0
  split(point).forEach((value, i) => {
    if (!value) return
    const length = value / scale * 100
    const rect = svg('rect', horizontal ?
      {x: offset + '%', width: length + '%', height: '100%'} :
      {y: (100 - offset - length) + '%', height: length + '%', width: '100%'})
    if (i === 1) rect.setAttribute('fill', 'url(#overlap)')
    else rect.setAttribute('class', colors[i])
    chart.append(rect)
    offset += length
  })
  return chart
}

function overview(sources, comparison, reason) {
  const block = el('div', '', 'overview')
  const totals = el('div', '', 'overview-totals')
  const metric = (label, value) => {
    const node = el('div', '', 'metric')
    node.append(el('span', label), el('strong', time(value)))
    totals.append(node)
    return node
  }
  const total = comparison?.total
  const current = sources[0].days.at(-1).date === today()
  const main = metric(current ? 'Time on either device so far' : 'Time on either device', total?.either)
  if (total) main.append(el('small', 'Shared time counts once.'))
  for (const [i, source] of sources.entries()) {
    const recorded = source.days.filter(d => d.available)
    const value = recorded.length ? sum(recorded, 'ms') : null
    const item = metric(devices[i] + ' total', value)
    if (total) {
      const alone = el('small')
      const exclusive = duration(value - total.shared).replace(' h', 'h').replace(' min', 'm')
      alone.append(marked(exclusive + ' only', colors[i * 2]))
      item.append(alone)
    }
    if (recorded.length && recorded.length !== source.days.length) {
      item.append(el('small', recorded.length + ' of ' + source.days.length + ' days'))
    }
  }
  const overlap = metric('Overlap', total?.shared)
  if (total) {
    const both = el('small')
    both.append(marked('Both active', 'shared'))
    overlap.append(both)
  }
  block.append(totals)
  if (total) {
    const bar = stack(total, total.either || 1, true)
    bar.setAttribute('class', 'split')
    bar.removeAttribute('aria-hidden')
    bar.setAttribute('role', 'img')
    const label = split(total).map((v, i) => parts[i] + ' ' + duration(v)).join(', ')
    bar.setAttribute('aria-label', label)
    const title = svg('title', {})
    title.textContent = label
    bar.append(title)
    block.append(bar)
  } else block.append(el('p', reason, 'explanation'))
  return block
}

const clockOptions = {hour: '2-digit', minute: '2-digit', hourCycle: 'h23'}
const clock = new Intl.DateTimeFormat('en-GB', clockOptions)
const withOffset = new Intl.DateTimeFormat('en-GB', {...clockOptions, timeZoneName: 'shortOffset'})
const wallClock = new Intl.DateTimeFormat('en-GB', {...clockOptions, timeZone: 'UTC'})
const date = new Intl.DateTimeFormat('en-GB', {weekday: 'short', month: 'short', day: 'numeric'})
const weekday = new Intl.DateTimeFormat('en-GB', {weekday: 'short'})

function activity({points, hourly}, selection) {
  const section = el('div', '', 'activity')
  const chart = el('div', '', 'distribution')
  const heading = el('div', '', 'row')
  const legend = el('div', '', 'legend')
  parts.forEach((part, i) => legend.append(marked(part, colors[i])))
  heading.append(el('h3', hourly ? 'Activity by hour' : 'Activity by day'), legend)
  const plot = el('div', '', 'histogram')
  const readout = el('div', '', 'comparison')
  const bars = el('div', '', 'buckets')
  bars.setAttribute('role', 'group')
  bars.setAttribute('aria-label', hourly ? 'Select an hour' : 'Select a day')
  const peak = Math.max(...points.map(p => p.either))
  const unit = hourly ? 3600000 : 7200000
  const scale = Math.max(1, Math.ceil(peak / unit)) * unit
  const labels = points.map(p => {
    if (!hourly) return date.format(p.start)
    const offset = new Date(p.start).getTimezoneOffset()
    // Show the exclusive end in the bucket's own offset. A jump at the
    // boundary must not suggest a two-hour bar or two identical start times.
    if (offset !== new Date(p.end).getTimezoneOffset() || offset !== new Date(p.start - 1).getTimezoneOffset()) {
      return withOffset.format(p.start) + ' to ' + wallClock.format(p.end - offset * 60000)
    }
    return clock.format(p.start) + ' to ' + clock.format(p.end)
  })
  const initial = points.findIndex(p => String(p.start) === selection)
  let selected
  function select(index) {
    const bar = bars.children[index]
    if (selected === bar || bar.disabled) return
    if (selected) {
      selected.setAttribute('aria-pressed', 'false')
      selected.tabIndex = -1
    }
    selected = bar
    selected.setAttribute('aria-pressed', 'true')
    selected.tabIndex = 0
    // Always label the selected bar, leaving space around the new tick.
    const week = points.length === 7
    Array.from(bars.children).forEach((item, i) => {
      const regular = week || i % (hourly ? 4 : 5) === 0
      item.lastChild.hidden = i !== index && (!regular || (!week && Math.abs(i - index) < 2))
    })
    const p = points[index]
    readout.replaceChildren(el('h3', labels[index]), el('strong', duration(p.either), 'selected-time'))
    for (const [i, value] of split(p).entries()) {
      const row = el('div', '', 'row')
      row.append(marked(parts[i], colors[i]), el('strong', duration(value)))
      readout.append(row)
    }
  }
  points.forEach((p, i) => {
    const button = el('button', '', 'bucket')
    button.disabled = p.start > Date.now()
    button.dataset.start = p.start
    button.tabIndex = -1
    button.setAttribute('aria-pressed', 'false')
    button.setAttribute('aria-label', labels[i] + (button.disabled ? ', later' :
      ', ' + duration(p.either) + ' total, ' + split(p).map((v, j) => parts[j] + ' ' + duration(v)).join(', ')))
    button.append(stack(p, scale))
    const tick = hourly ? clock.format(p.start).slice(0, 2) :
      points.length === 7 ? weekday.format(p.start) : String(new Date(p.start).getDate())
    button.append(el('span', tick, 'tick'))
    button.onpointerenter = event => { if (event.pointerType === 'mouse') select(i) }
    button.onclick = button.onfocus = () => select(i)
    button.onkeydown = event => {
      const step = {ArrowLeft: -1, ArrowRight: 1}[event.key]
      if (step) {
        event.preventDefault()
        bars.children[i + step]?.focus()
      }
    }
    bars.append(button)
  })
  const axis = el('div', '', 'scale')
  for (const ms of [scale, scale / 2, 0]) axis.append(el('span', hourly ? ms / 60000 + 'm' : ms / 3600000 + 'h'))
  plot.append(axis, bars)
  chart.append(heading, plot)
  section.append(chart, readout)
  select(initial < 0 ? points.findIndex(p => p.either === peak) : initial)
  return section
}

function leaders(sources) {
  const block = el('div', '', 'leaders')
  block.append(el('h3', 'Most used apps'))
  const entries = []
  for (const [i, {days, labels}] of sources.entries()) {
    const totals = new Map()
    for (const day of days) {
      if (!day.available) continue
      for (const [id, ms] of Object.entries(day.apps || {})) {
        if (id !== '#other' && Number.isSafeInteger(ms) && ms > 0 && ms <= day.ms) {
          totals.set(id, (totals.get(id) || 0) + ms)
        }
      }
    }
    for (const [id, ms] of totals) entries.push({name: labels.get(id) || id, i, ms})
  }
  if (!entries.length) block.append(el('p', 'No app breakdown available.'))
  const more = el('details')
  const summary = el('summary', 'More apps')
  more.append(summary)
  more.ontoggle = () => { summary.textContent = more.open ? 'Fewer apps' : 'More apps' }
  entries.sort((a, b) => b.ms - a.ms).forEach(({name, i, ms}, rank) => {
    const row = el('div', '', 'app-row')
    row.append(el('bdi', name), marked(devices[i], colors[i * 2]), el('strong', duration(ms)))
    const list = rank < 5 ? block : more
    list.append(row)
  })
  if (entries.length > 5) block.append(more)
  if (sources[0].days.length > 1) block.append(el('p', 'Includes each device’s daily top apps.', 'caption'))
  return block
}

function network(sources) {
  const block = el('div', '', 'network')
  block.append(el('h3', 'Data transferred'))
  const recorded = sources.map(s => s.days.filter(d => d.network))
  const days = recorded.flat()
  const count = sources[0].days.length
  const partial = days.length < count * 2
  const total = el('div', '', 'network-total')
  total.append(el('strong', days.length ? bytes(sum(days, 'rx') + sum(days, 'tx')) : 'Unavailable'))
  if (days.length) total.append(el('span', partial ? 'Partial coverage' : 'Across both devices'))
  block.append(total)
  const table = el('table')
  const header = table.insertRow()
  for (const label of ['Device', 'Received', 'Sent']) header.append(el('th', label))
  for (const [i, rows] of recorded.entries()) {
    const row = table.insertRow()
    const name = el('th')
    name.append(marked(devices[i], colors[i * 2]))
    if (count > 1) name.append(el('small', rows.length + ' of ' + count + ' days'))
    row.append(name)
    if (!rows.length) {
      const missing = row.insertCell()
      missing.colSpan = 2
      missing.textContent = 'Unavailable'
    } else {
      for (const key of ['rx', 'tx']) row.insertCell().textContent = bytes(sum(rows, key))
    }
  }
  block.append(table)
  if (partial) block.append(el('p', 'Only days with network readings count toward this total.', 'caption'))
  return block
}

export function renderCombined({phone, desktop, comparison, reason}, selection) {
  const sources = [phone, desktop]
  const fragment = document.createDocumentFragment()
  fragment.append(overview(sources, comparison, reason))
  if (comparison) fragment.append(activity(comparison, selection))
  const breakdown = el('div', '', 'breakdown')
  breakdown.append(leaders(sources), network(sources))
  fragment.append(breakdown)
  return fragment
}
