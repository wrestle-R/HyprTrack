import {el, bytes, duration, histogram, time} from './report.js'
import {today} from './data.js'

const devices = ['Phone', 'Desktop']
const parts = ['Phone only', 'Both', 'Desktop only']
const colors = ['mobile', 'shared', 'local']
const split = p => [p.phone - p.shared, p.shared, p.desktop - p.shared]
const sum = (rows, key) => rows.reduce((n, row) => n + row[key], 0)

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
    node.append(el('span', label), el('strong', value == null ? 'Unavailable' : time(value)))
    totals.append(node)
    return node
  }
  const total = comparison?.total
  const partial = comparison && !comparison.hourly && comparison.points.length < sources[0].days.length
  const coverage = partial ? comparison.points.length + (comparison.points.length === 1 ? ' shared day' : ' shared days') : ''
  const current = sources[0].days.at(-1).date === today()
  const main = total && metric(current ? 'Time on either device so far' : 'Time on either device', total?.either)
  if (total) main.append(el('small', coverage || 'Shared time counts once.'))
  for (const [i, source] of sources.entries()) {
    const recorded = source.days.filter(d => d.available)
    const value = recorded.length ? sum(recorded, 'ms') : null
    const item = metric(devices[i] + ' total', value)
    if (total && !partial) {
      const alone = el('small')
      const exclusive = el('span', time(value - total.shared))
      exclusive.append(' only')
      alone.append(marked(exclusive, colors[i * 2]))
      item.append(alone)
    }
    if (partial || (recorded.length && recorded.length !== source.days.length)) {
      item.append(el('small', recorded.length + ' of ' + source.days.length + ' days'))
    }
  }
  const overlap = total && metric('Overlap', total?.shared)
  if (total) {
    const both = el('small')
    both.append(marked(coverage || 'Both active', 'shared'))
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

function activity({points, hourly}, selection) {
  const section = el('div', '', 'activity')
  const chart = el('div', '', 'distribution')
  const heading = el('div', '', 'row')
  const legend = el('div', '', 'legend')
  parts.forEach((part, i) => legend.append(marked(part, colors[i])))
  heading.append(el('h3', hourly ? 'Activity by hour' : 'Activity by day'), legend)
  const readout = el('div', '', 'comparison')
  function label(p) {
    if (!hourly) return date.format(p.start)
    const offset = new Date(p.start).getTimezoneOffset()
    // Show the exclusive end in the bucket's own offset. A jump at the
    // boundary must not suggest a two-hour bar or two identical start times.
    if (offset !== new Date(p.end).getTimezoneOffset() || offset !== new Date(p.start - 1).getTimezoneOffset()) {
      return withOffset.format(p.start) + ' to ' + wallClock.format(p.end - offset * 60000)
    }
    return clock.format(p.start) + ' to ' + clock.format(p.end)
  }
  const now = Date.now()
  const buckets = points.map(p => ({
    ...p, value: p.either, hour: new Date(p.start).getHours(), label: label(p), future: p.start > now,
    description: duration(p.either, true) + ' total, ' + split(p).map((v, j) => parts[j] + ' ' + duration(v, true)).join(', ')
  }))
  function inspect(p) {
    readout.replaceChildren(el('h3', p.label), el('strong', time(p.either), 'selected-time'))
    for (const [i, value] of split(p).entries()) {
      const row = el('div', '', 'row')
      row.append(marked(parts[i], colors[i]), el('strong', time(value)))
      readout.append(row)
    }
  }
  chart.append(heading, histogram(buckets, hourly, selection, stack, inspect))
  section.append(chart, readout)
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
    for (const [id, ms] of totals) {
      const name = labels.get(id) || id
      entries.push({name: name === 'com.t3tools.T3Code' ? 'T3 Code' : name, i, ms})
    }
  }
  if (!entries.length) block.append(el('p', 'No app breakdown available.'))
  const more = el('details')
  const summary = el('summary', 'More apps')
  more.append(summary)
  more.ontoggle = () => { summary.textContent = more.open ? 'Fewer apps' : 'More apps' }
  entries.sort((a, b) => b.ms - a.ms).forEach(({name, i, ms}, rank) => {
    const row = el('div', '', 'app-row')
    row.append(el('bdi', name), marked(devices[i], colors[i * 2]), el('strong', time(ms)))
    const meter = svg('svg', {'aria-hidden':'true', class:'rank-line', height:3, width:'100%'})
    meter.append(svg('rect', {width: (100 * ms / entries[0].ms) + '%', height:3, rx:1.5, class:colors[i * 2]}))
    row.append(meter)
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
  const header = table.createTHead().insertRow()
  for (const label of ['Device', 'Received', 'Sent']) {
    const cell = el('th', label)
    cell.scope = 'col'
    header.append(cell)
  }
  const body = table.createTBody()
  for (const [i, rows] of recorded.entries()) {
    const row = body.insertRow()
    const name = el('th')
    name.scope = 'row'
    name.append(marked(devices[i], colors[i * 2]))
    if (count > 1) name.append(el('small', rows.length + ' of ' + count + ' days'))
    row.append(name)
    if (!rows.length) {
      const missing = row.insertCell()
      missing.colSpan = 2
      missing.textContent = 'Unavailable'
    } else {
      for (const key of ['rx', 'tx']) {
        const cell = row.insertCell()
        const label = el('span', key === 'rx' ? 'Received' : 'Sent')
        label.setAttribute('aria-hidden', 'true')
        cell.append(label, bytes(sum(rows, key)))
      }
    }
  }
  block.append(table)
  if (partial) block.append(el('p', 'Only days with network readings count toward this total.', 'caption'))
  return block
}

function dial(total) {
  const ring = svg('svg', {class:'device-ring',viewBox:'0 0 120 120','aria-hidden':'true'})
  const circle = {cx:60,cy:60,r:51,fill:'none','stroke-width':11,pathLength:100}
  ring.append(svg('circle', {...circle, stroke:'var(--muted)'}))
  let start = 0
  split(total).forEach((amount, i) => {
    if (!amount) return
    const percent = 100 * amount / total.either
    const gap = percent === 100 ? 0 : Math.min(1.1, percent * .25)
    ring.append(svg('circle', {...circle,transform:'rotate(-90 60 60)',class:colors[i],
      stroke:'var(--color)', 'stroke-dasharray':(percent-gap)+' 100', 'stroke-dashoffset':-start}))
    start += percent
  })
  ring.append(svg('path',{d:'M34 43h40v27H34z M46 78h17 M54 70v8 M83 53h6a3 3 0 0 1 3 3v21a3 3 0 0 1-3 3H78a3 3 0 0 1-3-3v-7 M82 75h3',stroke:'currentColor','stroke-linejoin':'round','stroke-linecap':'round',fill:'none','stroke-width':3}))
  return ring
}

export function renderCombined({phone, desktop, comparison, reason}, selection, integrated = false) {
  const sources = [phone, desktop]
  const fragment = document.createDocumentFragment()
  const summary = overview(sources, comparison, reason)
  if (integrated && comparison) {
    summary.querySelector('.metric').prepend(dial(comparison.total))
    summary.querySelector('.metric span').textContent = 'Combined screen time'
    if (comparison.hourly || comparison.points.length === phone.days.length) {
      summary.querySelector('.metric small').textContent = 'Overlap counts once'
    }
  }
  fragment.append(summary)
  if (comparison) fragment.append(activity(comparison, selection))
  const breakdown = el('div', '', 'breakdown')
  breakdown.append(leaders(sources), network(sources))
  fragment.append(breakdown)
  return fragment
}
