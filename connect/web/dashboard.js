import {el, renderPhone} from './report.js'
import {fetchReport, today, zone} from './data.js'
import {renderCombined} from './combined.js'

const $ = id => document.getElementById(id)
const modes = {off: 'Off', local: 'Local network only', tailscale: 'Embedded Tailscale', direct: 'Direct internet'}
const expired = 'Open Connect again on this computer to start a private session.'
let token, state, watch, selected, report, refreshTimer, codeTimer
// One selected report only. Destroy every page on leave, failure or disconnect.
let pages = new Map()
let combined = false
let interval = 15000
let busy = false
let editing, restoreControl, codeDeadline
let followToday = true

async function post(path, key, body, signal) {
  const response = await fetch(path, {
    method: 'POST', credentials: 'omit', cache: 'no-store', redirect: 'error', signal,
    headers: {'Content-Type': 'application/json', Authorization: 'Bearer ' + key},
    body: JSON.stringify(body)
  })
  if (response.status === 401) throw new Error(expired)
  if (!response.ok) throw new Error('Connect is unavailable. Reopen the desktop companion.')
  return response.json()
}

async function call(command, signal) {
  const result = await post('/api', token, command, signal)
  if (result.error) throw new Error(command.op === 'query' ? 'Phone unavailable.' : result.error)
  return result
}

function button(label, click, cls, name = '') {
  const element = el('button', label, cls)
  element.name = name
  element.onclick = click
  return element
}

function hideCode() {
  clearInterval(codeTimer)
  codeDeadline = undefined
  $('pair').hidden = true
  $('code').removeAttribute('src')
  $('expiry').textContent = ''
  $('invite').textContent = 'Pair a phone'
}

function showCode({image, expires}) {
  hideCode()
  $('empty').hidden = true
  $('pair').hidden = false
  codeDeadline = new Date(expires * 1000)
  $('code').src = image
  $('pairMode').textContent = modes[state.mode]
  $('invite').textContent = 'New code'
  function countdown() {
    const seconds = Math.ceil(expires - Date.now() / 1000)
    if (seconds <= 0) {
      const focused = $('pair').contains(document.activeElement)
      hideCode()
      if (focused) $('invite').focus()
      $('feedback').textContent = 'This code expired. Choose Pair a phone for a new one.'
      $('empty').hidden = Boolean(state?.devices.length)
      return
    }
    $('expiry').textContent = 'Expires in ' + Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0')
  }
  codeTimer = setInterval(countdown, 1000)
  countdown()
}

function clearReport(message = '') {
  pages.clear()
  interval = 15000
  clearTimeout(refreshTimer)
  refreshTimer = undefined
  report?.abort()
  report = undefined
  $('report').removeAttribute('aria-busy')
  $('report').replaceChildren()
  $('retry').hidden = true
  $('availability').className = ''
  $('availability').textContent = message
}

function leavePhone() {
  const id = selected
  selected = undefined
  clearReport()
  $('phone').textContent = ''
  $('view').hidden = true
  $('setup').hidden = false
  focusDevice(id)
}

function setView(both) {
  combined = both
  $('combined').setAttribute('aria-pressed', String(both))
  $('phoneOnly').setAttribute('aria-pressed', String(!both))
  const device = state.devices.find(d => d.id === selected)
  $('phone').textContent = both ? device.name + ' + ' + state.name : device.name
}

function openPhone(device) {
  hideCode()
  selected = device.id
  $('setup').hidden = true
  $('view').hidden = false
  $('range').value = '1'
  $('controls').hidden = $('controls').disabled = false
  setView(false)
  $('phone').focus()
  followToday = true
  refresh(true)
}

async function refresh(reset = false) {
  if (document.hidden || !selected || $('controls').disabled) return
  const current = today()
  if (reset || (followToday && $('date').value !== current)) {
    clearReport()
  }
  if (report) return
  const count = Number($('range').value)
  $('date').min = '1970-01-' + String(count).padStart(2, '0')
  $('date').max = current
  if (followToday) $('date').value = current
  if (!$('date').value || !$('date').checkValidity()) {
    clearReport('Choose a date up to today.')
    return
  }
  const target = $('report')
  if (!target.hasChildNodes()) {
    $('retry').hidden = true
    $('availability').textContent = combined ? 'Reading both devices…' : 'Reading the phone…'
    target.setAttribute('aria-busy', 'true')
    target.replaceChildren(loadingReport(combined))
  }
  const controller = new AbortController()
  report = controller
  try {
    const result = await fetchReport(call, selected, count, $('date').value,
      controller.signal, pages, combined)
    if (controller.signal.aborted || document.hidden) return
    const {phone, changed, next} = result
    pages = next
    if (changed || target.hasAttribute('aria-busy')) {
      const selectedBar = target.querySelector('.bucket[aria-pressed="true"]')
      const focused = document.activeElement?.matches('.bucket:focus')
      const expanded = target.querySelector('details[open]')
      target.replaceChildren(combined ? renderCombined(result, selectedBar?.dataset.start) :
        renderPhone(phone.days, phone.labels, selectedBar?.dataset.start))
      const more = target.querySelector('details')
      if (expanded && more) more.open = true
      if (focused) target.querySelector('.bucket[aria-pressed="true"]')?.focus({preventScroll: true})
    }
    target.removeAttribute('aria-busy')
    interval = changed ? 15000 : Math.min(120000, interval * 2)
    $('availability').className = 'online'
    $('availability').textContent = (combined ? 'Both online' : 'Live from Android') + ' · ' + zone +
      ' · Updated ' + new Date().toLocaleTimeString([], {hour:'2-digit', minute:'2-digit', hourCycle:'h23'})
  } catch (error) {
    if (controller.signal.aborted) return
    if (error.message === expired) return stop(expired)
    controller.abort()
    pages.clear()
    interval = Math.min(120000, interval * 2)
    const focused = target.contains(document.activeElement)
    target.removeAttribute('aria-busy')
    target.replaceChildren()
    $('retry').hidden = false
    if (focused) $('retry').focus()
    $('availability').className = ''
    $('availability').textContent = error.message === 'version' ? 'Update HyprTrack on both devices to read this report.' :
      combined ? 'Couldn’t read both reports. Check that both devices are online. Connect will retry automatically.' :
      'The phone is unavailable. Open HyprTrack on the phone. Connect will retry automatically.'
  } finally {
    if (report === controller) {
      report = undefined
      refreshTimer = setTimeout(refresh, interval)
    }
  }
}

// Match the real sections and breakpoints. No data from a previous
// selection survives even the first frame of a new request.
function loadingReport(both) {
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

function focusDevice(id, action = 'view') {
  const index = state.devices.findIndex(device => device.id === id)
  const row = $('devices').children[index] || $('devices').firstElementChild
  if (!row) {
    $($('empty').hidden ? 'paired' : 'emptyTitle').focus()
    return
  }
  const target = row.querySelector('button[name="' + action + '"]:enabled') || row.querySelector('button:enabled')
  target.focus()
}

function closeDialog() {
  if (!editing) return
  const {op, id} = editing
  editing = undefined
  $('dialog').close()
  $('name').value = $('question').textContent = ''
  if (id === '*' && !$('bulk').hidden) $('revokeAll').focus()
  else focusDevice(id, op)
}

function ask(op, device) {
  editing = {op, id: device.id}
  const rename = op === 'rename'
  $('dialogTitle').textContent = rename ? 'Rename phone' : device.id === '*' ? 'Revoke all devices?' : 'Revoke access?'
  const names = device.id === '*' ? new Intl.ListFormat('en').format(state.devices.map(d => d.name)) : device.name
  $('question').textContent = rename ? 'Choose a name for this phone on this computer.' :
    names + ' will need to scan a new code to pair again.'
  $('name').hidden = !rename
  $('name').required = rename
  $('name').value = rename ? device.name : ''
  $('confirm').textContent = rename ? 'Save name' : 'Revoke access'
  $('confirm').className = rename ? 'primary' : 'danger'
  $('dialog').showModal()
  if (rename) $('name').select()
  else $('cancel').focus()
}

function phoneRow(device) {
  const row = el('article', '', 'device')
  row.setAttribute('aria-label', device.name)
  row.append(el('h3', device.name))
  const connected = device.online && !device.paused && state.mode !== 'off'
  const status = connected ? 'Online · ' + (modes[device.route] || device.route) +
    (device.latency ? ' · ' + device.latency + ' ms' : '') :
    state.mode === 'off' ? 'Sharing off' : device.paused ? 'Disconnected · Reconnect without pairing again.' : 'Offline · Open HyprTrack on the phone to reconnect.'
  row.append(el('p', 'Android · ' + status, connected ? 'online' : ''))
  if (!connected && device.lastConnected > 0) {
    row.append(el('p', 'Last connected ' + new Date(device.lastConnected).toLocaleString(), 'note'))
  }
  const actions = el('div', '', 'actions')
  const view = button('View activity', () => openPhone(device), 'primary', 'view')
  view.disabled = !connected
  const pause = button(device.paused ? 'Reconnect' : 'Disconnect',
    () => change({op: device.paused ? 'reconnect' : 'disconnect', id: device.id}), '', 'pause')
  pause.disabled = state.mode === 'off'
  const manage = el('div', '', 'actions manage')
  manage.append(pause, button('Rename', () => ask('rename', device), '', 'rename'))
  actions.append(view, manage, button('Revoke', () => ask('revoke', device), 'danger', 'revoke'))
  row.append(actions)
  return row
}

function render(next) {
  const previous = state
  state = next
  const modeChanged = previous?.mode !== next.mode
  const deadline = modeChanged ? undefined : codeDeadline
  if (modeChanged || next.pending.length || next.authURL) hideCode()
  $('machine').textContent = next.name + ' · ' + modes[next.mode]
  $('methods').disabled = busy
  $('methods').querySelectorAll('input').forEach(input => {
    input.checked = input.value === next.mode
    input.disabled = (input.value === 'direct' && !next.direct) || (input.value === 'tailscale' && !next.mesh)
  })
  $('directNote').hidden = next.direct
  $('meshNote').hidden = next.mesh
  $('login').checked = next.login
  $('login').disabled = next.loginError || busy
  $('loginNote').textContent = next.loginError ? 'Check your system startup settings.' : 'Only runs when a connection mode is on.'
  $('auth').hidden = true
  $('auth').removeAttribute('href')
  if (next.mode === 'tailscale' && next.authURL) {
    const url = new URL(next.authURL)
    if (url.origin === 'https://login.tailscale.com' && !url.username && !url.password) {
      $('auth').href = url.href
      $('auth').hidden = false
    }
  }
  const unavailable = (next.mode === 'direct' && !next.direct) || (next.mode === 'tailscale' && !next.mesh)
  $('invite').disabled = busy || unavailable || next.mode === 'off' || !!next.authURL || !!next.pending.length
  $('hint').textContent = next.mode === 'off' ? 'Choose the same connection on both devices to enable pairing.' :
    unavailable ? 'Choose a connection available on both devices.' :
    next.authURL ? 'Sign in to Tailscale on this computer before pairing.' :
    'Choose Pair a phone to show a one-time code.'
  $('sharing').textContent = next.mode === 'off' ? 'Sharing is off. Your pairings stay saved.' :
    'Paired phones can read reports while this computer is awake, even when locked. Choose Off to stop sharing with all phones.'
  $('empty').hidden = !!(next.devices.length || next.pending.length || !$('pair').hidden)
  if (JSON.stringify(previous?.pending) !== JSON.stringify(next.pending)) {
    const wasPending = $('pending').contains(document.activeElement)
    $('pending').replaceChildren()
    for (const peer of next.pending) {
      const actions = el('div', '', 'actions')
      actions.append(button('Confirm phone', () => change({op: 'accept', id: peer.id}), 'primary'),
        button('Reject', () => change({op: 'reject', id: peer.id})))
      const title = el('h3', 'Pair ' + peer.name + '?')
      title.tabIndex = -1
      const prompt = deadline ? 'Confirm by ' + deadline.toLocaleTimeString() + ' if the phone name matches.' :
        'Confirm only if this is the phone you just scanned with.'
      $('pending').append(title, el('p', prompt + ' Reject any other phone.'),
        el('p', modes[next.mode] + ' · Device ID ' + peer.id.slice(0, 12), 'identifier'), actions)
      if (!selected && !$('dialog').open) title.focus()
    }
    if (wasPending && !next.pending.length) $('invite').focus()
  }
  const bulkFocused = $('bulk').contains(document.activeElement)
  $('bulk').hidden = next.devices.length < 2
  $('pauseAll').disabled = next.mode === 'off' || next.devices.every(d => d.paused)
  if (modeChanged || JSON.stringify(previous?.devices) !== JSON.stringify(next.devices)) {
    const focused = document.activeElement
    const row = focused.closest('.device')
    const index = Array.from($('devices').children).indexOf(row)
    const peer = previous?.devices[index]
    $('devices').replaceChildren(...next.devices.map(phoneRow))
    if (peer) focusDevice(peer.id, focused.name)
    if (bulkFocused && ($('bulk').hidden || focused.disabled)) focusDevice('*')
    if (editing) {
      // Never apply a bulk decision to a different set of phones.
      const valid = editing.id === '*' ?
        previous.devices.length === next.devices.length && previous.devices.every((d, i) => d.id === next.devices[i].id) :
        next.devices.some(d => d.id === editing.id)
      if (!valid) closeDialog()
    }
    if (previous?.devices.some(old => !next.devices.some(d => d.id === old.id))) {
      $('feedback').textContent = 'Access revoked. Pair again to reconnect.'
    } else if (previous && next.devices.length > previous.devices.length) {
      $('feedback').textContent = ''
    }
  }
  const active = next.devices.find(d => d.id === selected)
  if (selected && !active) leavePhone()
  if (selected) {
    const prior = previous?.devices.find(d => d.id === selected)
    const reconnected = prior?.lastConnected !== active.lastConnected || prior?.route !== active.route
    const offline = !active.online || active.paused || next.mode === 'off'
    if (offline && $('view').contains(document.activeElement)) $('back').focus()
    $('controls').hidden = $('controls').disabled = offline
    if (offline) {
      $('phone').textContent = next.mode === 'off' ? 'Sharing off' : active.paused ? 'Disconnected' : 'Phone offline'
      clearReport(next.mode === 'off' ? 'Choose a connection to share reports.' : active.paused ?
        'Reconnect this phone to view activity.' : 'Phone offline. Activity will return when it reconnects.')
    } else {
      setView(combined)
      if (modeChanged || reconnected || (!report && !refreshTimer && !$('report').hasChildNodes())) refresh(true)
    }
  }
  $('setup').hidden = !!selected
  if (restoreControl) {
    if (document.activeElement === document.body) restoreControl.focus({preventScroll: true})
    restoreControl = undefined
  }
}

function stop(message) {
  watch?.abort()
  clearReport()
  hideCode()
  closeDialog()
  state = selected = token = restoreControl = undefined
  $('setup').hidden = $('view').hidden = true
  for (const id of ['machine', 'devices', 'pending', 'phone', 'feedback']) $(id).replaceChildren()
  $('auth').removeAttribute('href')
  $('message').textContent = message
}

async function monitor() {
  watch?.abort()
  if (document.hidden || !token) return
  const controller = new AbortController()
  watch = controller
  let revision = 0
  while (!controller.signal.aborted) {
    try {
      const next = await call({op: 'status', revision}, controller.signal)
      if (controller.signal.aborted || document.hidden) return
      revision = next.revision
      render(next)
    } catch (error) {
      if (!controller.signal.aborted) stop(error instanceof TypeError ? expired : error.message)
      return
    }
  }
}

async function change(command) {
  if (busy) return
  const opener = document.activeElement
  busy = true
  $('methods').disabled = $('invite').disabled = $('login').disabled = true
  $('message').textContent = $('feedback').textContent = ''
  if (command.op === 'mode' || command.op === 'invite') hideCode()
  try {
    const result = await call(command)
    if (!token || document.hidden) return
    if (command.op === 'cancelPair') {
      hideCode()
      $('feedback').textContent = 'Pairing canceled. The old code no longer works.'
    }
    if (command.op === 'reject') $('feedback').textContent = 'Phone rejected. Pair again with a new code.'
    if (command.op === 'invite' && !state.pending.length) showCode(result)
    if (['disconnect', 'revoke'].includes(command.op) && command.id === '*') hideCode()
  } catch (error) {
    if (error.message === expired) return stop(expired)
    $('message').textContent = error.message === 'waiting for a network or authorization' ?
      'Connect is waiting for a network or sign-in. Check Wi-Fi and any firewall prompts, then try again.' :
      error.message === 'invalid device name' ? 'Choose a shorter name without control characters.' : error.message
  } finally {
    busy = false
    if (command.op === 'cancelPair' || command.op === 'reject') restoreControl = $('invite')
    else if (['mode', 'invite', 'login'].includes(command.op)) restoreControl = opener
    monitor()
  }
}

$('methods').onchange = event => change({op: 'mode', mode: event.target.value})
$('login').onchange = event => change({op: 'login', enabled: event.target.checked})
$('invite').onclick = () => change({op: 'invite'})
$('cancelPair').onclick = () => change({op: 'cancelPair'})
$('pauseAll').onclick = () => change({op: 'disconnect', id: '*'})
$('revokeAll').onclick = () => ask('revoke', {id: '*'})
$('cancel').onclick = closeDialog
$('dialog').oncancel = event => {
  event.preventDefault()
  closeDialog()
}
$('edit').onsubmit = event => {
  event.preventDefault()
  if (editing.op === 'rename') editing.name = $('name').value.trim()
  const command = editing
  closeDialog()
  change(command)
}
$('back').onclick = leavePhone
$('retry').onclick = () => {
  $('phone').focus()
  refresh(true)
}
$('phoneOnly').onclick = () => { if (combined) { setView(false); refresh(true) } }
$('combined').onclick = () => { if (!combined) { setView(true); refresh(true) } }
$('date').onchange = () => {followToday = false; refresh(true)}
$('today').onclick = () => {followToday = true; refresh(true)}
$('range').onchange = () => refresh(true)
document.addEventListener('visibilitychange', () => {
  if (document.hidden) {
    watch?.abort()
    $('controls').disabled = $('controls').hidden = true
    $('phone').textContent = ''
    clearReport()
    hideCode()
  } else monitor()
})
window.addEventListener('pagehide', () => stop(expired))

async function start() {
  const code = location.hash.slice(1)
  history.replaceState(null, '', '/')
  if (!code) return stop(expired)
  try {
    token = (await post('/session', code, {})).token
    $('message').textContent = ''
    monitor()
  } catch {
    stop(expired)
  }
}
start()
