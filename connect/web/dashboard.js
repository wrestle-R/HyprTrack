import {el, renderPhone} from './report.js'
import {fetchReport, today, zone} from './data.js'
import {renderCombined} from './combined.js'

const $ = id => document.getElementById(id)
const modes = {off: 'Off', local: 'Local network only', tailscale: 'Tailscale', direct: 'Direct internet'}
const expired = 'Open Connect again from HyprTrack Settings to start a private session.'
let token, state, watch, selected, report, refreshTimer, codeTimer
// One selected report only. Destroy every page on leave, failure or disconnect.
let pages = new Map()
let combined = false
let interval = 15000
let busy = false
let editing
let followToday = true

async function post(path, key, body, signal) {
  const response = await fetch(path, {
    method: 'POST', credentials: 'omit', cache: 'no-store', redirect: 'error', signal,
    headers: {'Content-Type': 'application/json', Authorization: 'Bearer ' + key},
    body: JSON.stringify(body)
  })
  if (response.status === 401) throw new Error(expired)
  if (!response.ok) throw new Error('Connect is unavailable. Reopen it from Settings.')
  return response.json()
}

async function call(command, signal) {
  const result = await post('/api', token, command, signal)
  if (result.error) throw new Error(command.op === 'query' ? 'Phone unavailable.' : result.error)
  return result
}

function button(label, click, cls) {
  const element = el('button', label, cls)
  element.onclick = click
  return element
}

function hideCode() {
  clearInterval(codeTimer)
  $('pair').hidden = true
  $('code').removeAttribute('src')
  $('invite').textContent = 'Pair a phone'
}

function showCode(invite) {
  hideCode()
  $('empty').hidden = true
  $('pair').hidden = false
  $('code').src = invite.image
  $('invite').textContent = 'New code'
  function countdown() {
    const seconds = Math.ceil(invite.expires - Date.now() / 1000)
    if (seconds <= 0) {
      hideCode()
      $('message').textContent = 'This code expired. Choose Pair a phone for a new one.'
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
  $('report').replaceChildren()
  $('availability').className = ''
  $('availability').textContent = message
}

function leavePhone() {
  selected = undefined
  clearReport()
  $('phone').textContent = ''
  $('view').hidden = true
  $('setup').hidden = false
}

function setView(both) {
  combined = both
  $('combined').setAttribute('aria-pressed', String(both))
  $('phoneOnly').setAttribute('aria-pressed', String(!both))
  const device = state.devices.find(d => d.id === selected)
  $('phone').textContent = both ? device.name + ' + ' + state.name : device.name
}

function openPhone(device) {
  selected = device.id
  $('setup').hidden = true
  $('view').hidden = false
  $('range').value = '1'
  $('controls').disabled = false
  setView(false)
  $('phone').focus()
  followToday = true
  refresh(true)
}

async function refresh(reset = false) {
  if (document.hidden || !selected || $('controls').disabled) return
  const current = today()
  if (reset || (followToday && $('date').value !== current)) {
    clearReport(combined ? 'Reading both devices…' : 'Reading the phone…')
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
  const controller = new AbortController()
  report = controller
  try {
    const result = await fetchReport(call, selected, count, $('date').value,
      controller.signal, pages, combined)
    if (controller.signal.aborted || document.hidden) return
    const {phone, changed, next} = result
    pages = next
    const target = $('report')
    if (changed || !target.hasChildNodes()) {
      const selectedBar = target.querySelector('.bucket[aria-pressed="true"]')
      const focused = selectedBar && document.activeElement === selectedBar
      const expanded = target.querySelector('details[open]')
      target.replaceChildren(combined ? renderCombined(result, selectedBar?.dataset.start) :
        renderPhone(phone.days, phone.labels))
      const more = target.querySelector('details')
      if (expanded && more) more.open = true
      if (focused) target.querySelector('.bucket[aria-pressed="true"]')?.focus({preventScroll: true})
    }
    interval = changed ? 15000 : Math.min(120000, interval * 2)
    $('availability').className = 'online'
    $('availability').textContent = (combined ? 'Both online' : 'Live from Android') + ' · ' + zone +
      ' · Updated ' + new Date().toLocaleTimeString([], {hour:'2-digit', minute:'2-digit', hourCycle:'h23'})
  } catch (error) {
    if (controller.signal.aborted) return
    controller.abort()
    pages.clear()
    interval = Math.min(120000, interval * 2)
    $('report').replaceChildren()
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

function ask(op, device) {
  editing = {op, id: device.id}
  const rename = op === 'rename'
  $('dialogTitle').textContent = rename ? 'Rename phone' : device.id === '*' ? 'Revoke all devices?' : 'Revoke access?'
  $('question').textContent = rename ? 'Choose a name for this phone on this computer.' :
    device.name + ' will need to scan a new code to pair again.'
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
  row.append(el('h3', device.name))
  const connected = device.online && !device.paused && state.mode !== 'off'
  const status = connected ? 'Online · ' + (modes[device.route] || device.route) +
    (device.latency ? ' · ' + device.latency + ' ms' : '') :
    device.paused ? 'Disconnected' : state.mode === 'off' ? 'Sharing off' : 'Offline · Open HyprTrack on the phone to reconnect.'
  row.append(el('p', 'Android · ' + status, connected ? 'online' : ''))
  if (!connected && device.lastConnected > 0) {
    row.append(el('p', 'Last connected ' + new Date(device.lastConnected).toLocaleString(), 'note'))
  }
  const actions = el('div', '', 'actions')
  const view = button('View activity', () => openPhone(device), 'primary')
  view.disabled = !connected
  const pause = button(device.paused ? 'Reconnect' : 'Disconnect',
    () => change({op: device.paused ? 'reconnect' : 'disconnect', id: device.id}))
  actions.append(view, pause, button('Rename', () => ask('rename', device)),
    button('Revoke', () => ask('revoke', device), 'danger'))
  row.append(actions)
  return row
}

function render(next) {
  const previous = state
  state = next
  const modeChanged = previous?.mode !== next.mode
  if (modeChanged || next.pending.length) hideCode()
  $('machine').textContent = next.name + ' · ' + modes[next.mode]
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
  $('invite').disabled = busy || next.mode === 'off' || !!next.authURL || !!next.pending.length
  $('hint').textContent = next.mode === 'off' ? 'Choose a connection mode, then pair your phone.' :
    next.authURL ? 'Sign in to Tailscale on this computer before pairing.' :
    'Choose Pair a phone to show a one-time QR code.'
  $('empty').hidden = !!(next.devices.length || next.pending.length || !$('pair').hidden)
  if (JSON.stringify(previous?.pending) !== JSON.stringify(next.pending)) {
    $('pending').replaceChildren()
    for (const peer of next.pending) {
      const actions = el('div', '', 'actions')
      actions.append(button('Confirm phone', () => change({op: 'accept', id: peer.id}), 'primary'),
        button('Reject', () => change({op: 'reject', id: peer.id})))
      $('pending').append(el('h3', 'Pair ' + peer.name + '?'),
        el('p', 'Only approve if you just scanned the code. Device ID ' + peer.id.slice(0, 12)), actions)
    }
  }
  if (modeChanged || JSON.stringify(previous?.devices) !== JSON.stringify(next.devices)) {
    $('devices').replaceChildren(...next.devices.map(phoneRow))
  }
  $('bulk').hidden = next.devices.length < 2
  $('pauseAll').disabled = next.devices.every(d => d.paused)
  const active = next.devices.find(d => d.id === selected)
  if (selected && !active) leavePhone()
  if (selected) {
    const prior = previous?.devices.find(d => d.id === selected)
    const reconnected = prior?.lastConnected !== active.lastConnected || prior?.route !== active.route
    setView(combined)
    $('controls').disabled = !active.online || active.paused || next.mode === 'off'
    if ($('controls').disabled) clearReport('Phone offline. Activity will return when it reconnects.')
    else if (modeChanged || reconnected || (!report && !refreshTimer && !$('report').hasChildNodes())) refresh(true)
  }
  $('setup').hidden = !!selected
}

function stop(message) {
  watch?.abort()
  clearReport()
  hideCode()
  $('dialog').close()
  state = selected = token = undefined
  $('setup').hidden = $('view').hidden = true
  for (const id of ['machine', 'devices', 'pending', 'phone', 'question']) $(id).replaceChildren()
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
  busy = true
  $('methods').disabled = $('invite').disabled = $('login').disabled = true
  $('message').textContent = ''
  if (command.op === 'mode') hideCode()
  try {
    const result = await call(command)
    if (command.op === 'invite' && !document.hidden) showCode(result)
  } catch (error) {
    $('message').textContent = error.message === 'waiting for a network or authorization' ?
      'Connect is waiting for a network or sign-in. Check Wi-Fi and any firewall prompts, then try again.' :
      error.message === 'invalid device name' ? 'Choose a shorter name without control characters.' : error.message
  } finally {
    busy = false
    $('methods').disabled = false
    monitor()
  }
}

$('methods').onchange = event => change({op: 'mode', mode: event.target.value})
$('login').onchange = event => change({op: 'login', enabled: event.target.checked})
$('invite').onclick = () => change({op: 'invite'})
$('pauseAll').onclick = () => change({op: 'disconnect', id: '*'})
$('revokeAll').onclick = () => ask('revoke', {id: '*', name: 'All phones'})
$('cancel').onclick = () => $('dialog').close()
$('edit').onsubmit = event => {
  event.preventDefault()
  if (editing.op === 'rename') editing.name = $('name').value.trim()
  $('dialog').close()
  change(editing)
}
$('back').onclick = leavePhone
$('phoneOnly').onclick = () => { if (combined) { setView(false); refresh(true) } }
$('combined').onclick = () => { if (!combined) { setView(true); refresh(true) } }
$('date').onchange = () => {followToday = false; refresh(true)}
$('today').onclick = () => {followToday = true; refresh(true)}
$('range').onchange = () => refresh(true)
document.addEventListener('visibilitychange', () => {
  if (document.hidden) {
    watch?.abort()
    $('controls').disabled = true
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
