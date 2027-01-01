const fs = require('node:fs')
const assert = require('node:assert/strict')
const {execFileSync} = require('node:child_process')
const {chromium} = require('playwright-core')

let stage = 'launch'
async function test() {
  const browser = await chromium.launch({executablePath: process.env.CONNECT_CHROMIUM || undefined})
  try {
    const page = await browser.newPage({timezoneId: 'Asia/Kolkata', viewport: {width: 1200, height: 860}})
    page.setDefaultTimeout(6000)
    let errors = 0
    page.on('pageerror', () => errors++)
    page.on('console', msg => {if (msg.type() === 'error') errors++})
    const launch = fs.readFileSync(0, 'utf8')
    const base = new URL(launch).origin
    const requests = []
    const reports = []
    let alter, invites = 0, cancellations = 0
    await page.route('**/*', async route => {
      const url = new URL(route.request().url())
      if (url.origin !== base) return route.abort()
      requests.push(url.pathname)
      if (url.pathname === '/api') {
        const {op, request} = route.request().postDataJSON()
        if (op === 'invite') invites++
        if (op === 'cancelPair') cancellations++
        if (op === 'query' || op === 'localReport') {
          const {kind, cursor, tag} = JSON.parse(request)
          reports.push({op, kind, cursor, tagged: !!tag})
          if (alter) return alter(route, op, kind)
        }
      }
      return route.continue()
    })
    const focused = () => page.evaluate(() => document.activeElement.textContent.trim())
    const inspectEnds = async (first, last) => {
      const current = page.locator('.bucket[aria-pressed=true]')
      await current.focus()
      for (const [key, label] of [['End', last], ['Home', first]]) {
        await page.keyboard.press(key)
        assert.match(await current.getAttribute('aria-label'), label)
        assert.ok(await current.evaluate(el => el === document.activeElement))
      }
    }
    const click = name => page.getByRole('button', {name, exact: true}).click()
    const capture = async name => {
      await page.evaluate(() => document.fonts.ready)
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
      assert.equal(await page.evaluate(() => [...document.querySelectorAll('.tick:not([hidden]), .metric small .marked, .app-row strong')]
        .every(el => el.clientHeight <= parseFloat(getComputedStyle(el).fontSize) * 1.5)), true)
      if (process.env.CONNECT_SHOTS) await page.screenshot({fullPage: true, path: process.env.CONNECT_SHOTS + '/' + name + '.png'})
    }
    await page.goto(launch)
    stage = 'setup'
    await page.locator('#setup').waitFor()
    assert.equal(page.url(), base + '/')
    assert.equal(await page.locator('[value=off]').isChecked(), true)
    assert.equal(await page.locator('#login').isChecked(), false)
    assert.deepEqual(await page.locator('#methods strong').allTextContents(),
      ['Off', 'Local network only', 'Embedded Tailscale', 'Direct internet'])
    await capture('setup')
    stage = 'login'
    await page.locator('#login').check()
    await page.waitForFunction(() => !document.querySelector('#login').disabled)
    assert.equal(await page.locator('#login').isChecked(), true)
    await page.locator('#login').uncheck()
    stage = 'pairing'
    await page.locator('[value=local]').check()
    stage = 'first invitation'
    const code = page.locator('#code')
    await click('Pair a phone')
    await code.waitFor()
    stage = 'cancel invitation'
    await click('Cancel pairing')
    await page.locator('#empty').waitFor()
    assert.equal(await code.getAttribute('src'), null)
    assert.equal(invites, 1, 'cancel must not generate another code')
    assert.equal(cancellations, 1, 'cancel must invalidate the displayed code')
    assert.ok(await page.locator('[value=local]').isChecked())
    const scan = async () => {
      await click('Pair a phone')
      await code.waitFor()
      const png = Buffer.from((await code.getAttribute('src')).split(',')[1], 'base64')
      const qr = execFileSync('zbarimg', ['--quiet','--raw','--nodbus','-'], {input: png, stdio: ['pipe','pipe','ignore']})
      process.stdout.write(qr)
      await page.getByRole('heading', {name:'Pair Pixel?'}).waitFor()
      assert.match(await page.locator('#pending').textContent(), /Confirm by/)
      assert.equal(await code.getAttribute('src'), null)
    }
    stage = 'reject pairing'
    await scan()
    await click('Reject')
    await page.locator('#empty').waitFor()
    stage = 'accept pairing'
    await scan()
    await click('Confirm phone')
    stage = 'phone report'
    await click('View activity')
    await page.locator('#date').fill('2025-01-15')
    await page.locator('.plot').waitFor()
    assert.equal(await page.locator('.plot svg').count(), 24)
    assert.deepEqual(await page.locator('.scale span').allTextContents(), ['60m', '30m', '0m'])
    assert.equal(await page.locator('#report b').count(), 0)
    assert.ok((await page.locator('#report').textContent()).includes('<b>Phone only</b>'))
    await inspectEnds(/00:00/, /23:00/)
    await page.locator('#range').selectOption('7')
    await page.waitForFunction(() => document.querySelectorAll('.plot svg').length === 7)
    await inspectEnds(/Thu 9 Jan/, /Wed 15 Jan/)
    await capture('week')
    await page.locator('#range').selectOption('30')
    await page.waitForFunction(() => document.querySelectorAll('.plot svg').length === 30)
    await page.emulateMedia({colorScheme: 'dark'})
    await page.setViewportSize({width: 360, height: 740})
    await inspectEnds(/Tue 17 Dec/, /Wed 15 Jan/)
    await capture('month')
    assert.ok(reports.every(r => r.op === 'query' && r.kind !== 'intervals'))

    stage = 'combined day'
    await page.setViewportSize({width: 1200, height: 860})
    await page.emulateMedia({colorScheme: 'light'})
    await page.locator('#range').selectOption('1')
    await page.locator('.plot').waitFor()
    await click('Combined')
    const totals = async expected => {
      await page.locator('.metric').first().waitFor()
      assert.deepEqual(await page.locator('.metric strong').allTextContents(), expected)
    }
    const day = ['8 h 40 min', '3 h 5 min', '6 h 30 min', '55 min']
    await totals(day)
    assert.equal(await page.locator('#combined').getAttribute('aria-pressed'), 'true')
    assert.equal(await page.locator('.bucket').count(), 24)
    assert.equal(await page.locator('.split').getAttribute('aria-label'), 'Phone only 2 h 10 min, Both 55 min, Desktop only 5 h 35 min')
    assert.equal(await page.locator('.network-total strong').textContent(), '847 MB')
    assert.match(await page.locator('.app-row').filter({hasText:'Editor'}).textContent(), /Desktop3 h 55 min/)
    assert.match(await page.locator('.app-row').filter({hasText:'Library'}).textContent(), /Phone1 h 55 min/)
    assert.equal(await page.locator('#report b').count(), 0)
    stage = 'selected hour'
    const current = page.locator('.bucket[aria-pressed=true]')
    const selected = page.locator('.comparison')
    await inspectEnds(/00:00/, /23:00/)
    await page.locator('.bucket').nth(16).click()
    assert.match(await current.getAttribute('aria-label'), /16:00 to 17:00/)
    assert.equal(await selected.locator('h3').textContent(), '16:00 to 17:00')
    assert.deepEqual(await selected.locator('strong').allTextContents(), ['40 min', '10 min', '15 min', '15 min'])
    assert.match(await page.locator('.metric').nth(1).textContent(), /2 h 10 min only/)
    assert.match(await page.locator('.bucket').nth(16).getAttribute('aria-label'), /40 minutes/)
    assert.equal(await page.locator('.metric time').first().getAttribute('aria-label'), '8 hours 40 minutes')
    const traffic = page.locator('.network tbody tr')
    assert.deepEqual(await traffic.nth(0).locator('td').allInnerTexts(), ['105 MB', '10.5 MB'])
    assert.deepEqual(await traffic.nth(1).locator('td').allInnerTexts(), ['650 MB', '81.8 MB'])
    await capture('combined')
    await page.keyboard.press('ArrowLeft')
    assert.match(await current.getAttribute('aria-label'), /15:00 to 16:00/)
    assert.deepEqual(await selected.locator('strong').allTextContents(), ['1 h', '0 min', '0 min', '1 h'])
    await page.locator('.bucket').nth(9).hover()
    assert.deepEqual(await selected.locator('strong').allTextContents(), ['1 h', '0 min', '20 min', '40 min'])
    stage = 'combined pagination'
    await page.locator('#range').selectOption('7')
    await totals(['59 h 30 min', '22 h 45 min', '43 h 10 min', '6 h 25 min'])
    for (const op of ['query', 'localReport']) {
      for (const kind of ['summary', 'intervals']) {
        assert.ok(reports.some(r => r.op === op && r.kind === kind && r.cursor > 0))
      }
    }
    await page.locator('.bucket').last().click()
    assert.deepEqual(await selected.locator('strong').allTextContents(), ['8 h 40 min', '2 h 10 min', '55 min', '5 h 35 min'])
    await capture('combined-week')
    await page.locator('#range').selectOption('30')
    await totals(['255 h', '97 h 30 min', '185 h', '27 h 30 min'])
    assert.equal(await page.locator('.bucket').count(), 30)
    await page.emulateMedia({colorScheme: 'dark'})
    await page.setViewportSize({width: 360, height: 740})
    await capture('combined-month')
    await page.setViewportSize({width: 320, height: 740})
    await inspectEnds(/Tue 17 Dec/, /Wed 15 Jan/)
    await capture('combined-month-320')
    await page.setViewportSize({width: 360, height: 740})
    await page.locator('#range').selectOption('1')
    await totals(day)
    await capture('combined-mobile')
    for (const width of [320, 680, 768, 1024]) {
      await page.setViewportSize({width, height: 740})
      await capture('combined-' + width)
    }
    await page.setViewportSize({width: 360, height: 740})
    stage = 'offline cleanup'
    process.stdout.write('offline\n')
    await page.locator('#availability').filter({hasText:'offline'}).waitFor()
    assert.equal(await page.locator('#combined').isDisabled(), true)
    assert.equal(await page.locator('#report').textContent(), '')
    assert.equal(await page.evaluate(() => localStorage.length + sessionStorage.length), 0)
    reports.length = 0
    process.stdout.write('online\n')
    await totals(day)
    assert.ok(reports.every(r => !r.tagged))
    // Inject bad responses only after exercising real, paired report pages.
    const changeReply = mutate => async (route, op, kind) => {
      const response = await route.fetch()
      const json = await response.json()
      mutate(json, op, kind)
      await route.fulfill({response, json})
    }
    const retry = async mutate => {
      alter = undefined
      await click('Phone')
      await page.locator('.plot').waitFor()
      assert.equal(await page.locator('.metric').count(), 0)
      reports.length = 0
      alter = mutate && changeReply(mutate)
      await click('Combined')
    }
    stage = 'missing history and network coverage'
    await retry((reply, op, kind) => {
      if (op === 'localReport' && kind === 'day') Object.assign(reply.days[0], {ms:0, detail:false, network:false, available:false})
    })
    await totals(['Unavailable', day[1], 'Unavailable', 'Unavailable'])
    assert.equal(await page.locator('.network-total strong').textContent(), '115 MB')
    assert.match(await page.locator('.network').textContent(), /Partial coverage/)
    assert.ok(!reports.some(r => r.kind === 'intervals'))
    await capture('combined-missing')
    stage = 'daily totals without detail'
    await retry((reply, op, kind) => {
      if (op === 'query' && kind === 'day') reply.days[0].detail = false
    })
    const unknown = ['Unavailable', day[1], day[2], 'Unavailable']
    await totals(unknown)
    assert.ok(!reports.some(r => r.kind === 'intervals'))
    stage = 'missing intervals'
    await retry((reply, op, kind) => {
      if (op === 'query' && kind === 'intervals') reply.detail = false
    })
    await totals(unknown)
    assert.equal(await page.locator('.bucket').count(), 0)
    stage = 'day and interval totals disagree'
    await retry((reply, op, kind) => {
      if (op === 'localReport' && kind === 'intervals') reply.intervals[0][1]--
    })
    await totals(unknown)
    assert.match(await page.locator('.explanation').textContent(), /daily totals/)
    stage = 'non-advancing cursor'
    await retry((reply, op, kind) => {
      if (op === 'localReport' && kind === 'intervals') Object.assign(reply, {more:true, next:0})
    })
    await page.locator('#availability').filter({hasText:'retry'}).waitFor()
    assert.equal(await page.locator('#report').textContent(), '')
    alter = undefined
    await click('Retry now')
    await totals(day)
    stage = 'overlapping samples on the same device'
    await retry((reply, op, kind) => {
      if (op === 'query' && kind === 'intervals') {
        reply.intervals.push(reply.intervals[0])
        reply.next++
      }
    })
    await totals(day)
    stage = 'hidden report cleanup'
    const hide = value => page.evaluate(hidden => {
      if (hidden) Object.defineProperty(document, 'hidden', {configurable:true, value:true})
      else delete document.hidden
      document.dispatchEvent(new Event('visibilitychange'))
    }, value)
    alter = undefined
    await hide(true)
    assert.equal(await page.locator('#report').textContent(), '')
    reports.length = 0
    await hide(false)
    await totals(day)
    assert.ok(reports.every(r => !r.tagged))
    stage = 'cancel a pending desktop request when hidden'
    await click('Phone')
    await page.locator('.plot').waitFor()
    let release
    const held = new Promise(resolve => { release = resolve })
    alter = async (route, op, kind) => {
      if (op === 'localReport' && kind === 'intervals') await held
      await route.continue()
    }
    const pending = page.waitForRequest(request => {
      if (new URL(request.url()).pathname !== '/api') return false
      const body = request.postDataJSON()
      return body.op === 'localReport' && JSON.parse(body.request).kind === 'intervals'
    })
    await click('Combined')
    const inFlight = await pending
    const cancelled = page.waitForEvent('requestfailed', request => request === inFlight)
    assert.equal(await page.locator('#report').getAttribute('aria-busy'), 'true')
    assert.ok((await page.locator('#report').boundingBox()).height > 460)
    assert.doesNotMatch(await page.locator('#report').textContent(), /Library|Editor|0 min/)
    await hide(true)
    release()
    await cancelled
    assert.equal(await page.locator('#report').textContent(), '')
    alter = undefined
    reports.length = 0
    await hide(false)
    await totals(day)
    assert.ok(reports.every(r => !r.tagged))
    stage = 'fresh clock on unchanged pages'
    reports.length = 0
    alter = changeReply((reply, op) => {
      if (op === 'query' && reply.unchanged) reply.now -= 60000
    })
    await page.locator('.explanation').filter({hasText:'clocks'}).waitFor({timeout:22000})
    await totals(unknown)
    assert.ok(reports.some(r => r.op === 'localReport' && r.tagged))
    assert.ok(reports.some(r => r.op === 'query' && r.tagged))
    assert.ok(!reports.some(r => r.kind === 'intervals'))
    stage = 'partial range and network coverage'
    alter = changeReply((reply, op, kind) => {
      if (op === 'query' && kind === 'summary' && reply.days[0].date === '2025-01-09') {
        Object.assign(reply.days[0], {available:false, network:false})
      }
    })
    reports.length = 0
    await page.locator('#range').selectOption('7')
    await totals(['Unavailable', '19 h 20 min', '43 h 10 min', 'Unavailable'])
    assert.match(await page.locator('.metric').nth(1).textContent(), /6 of 7 days/)
    assert.match(await page.locator('.network').textContent(), /6 of 7 days/)
    assert.ok(!reports.some(r => r.kind === 'intervals'))
    stage = 'partial phone coverage'
    await click('Phone')
    await page.locator('.plot').waitFor()
    await page.locator('.bucket').first().click()
    assert.match(await page.locator('.reading').textContent(), /Unavailable/)
    assert.match(await page.locator('#report').textContent(), /Screen time covers 6 of 7 days/)
    assert.match(await page.locator('#report').textContent(), /Network totals cover 6 of 7 days/)
    await click('Combined')
    await page.locator('.metric').first().waitFor()
    stage = 'equal range totals with mismatched days'
    await retry((reply, op, kind) => {
      if (op === 'query' && kind === 'summary') {
        reply.days[0].ms += 60000
        reply.days[1].ms -= 60000
      }
    })
    await totals(['Unavailable', '22 h 45 min', '43 h 10 min', 'Unavailable'])
    assert.match(await page.locator('.explanation').textContent(), /daily totals/)
    alter = undefined
    stage = 'device controls'
    await click('Back to devices')
    assert.equal(await page.locator('#report').textContent(), '')
    assert.equal(await focused(), 'View activity')
    await click('Rename')
    const longName = 'Travel phone ' + 'x'.repeat(40)
    await page.locator('#name').fill(longName)
    await click('Save name')
    await page.getByText(longName, {exact:true}).waitFor()
    assert.equal(await focused(), 'Rename')
    await capture('devices')
    await click('Disconnect')
    await page.getByText(/Android · Disconnected/).waitFor()
    assert.equal(await focused(), 'Reconnect')
    await click('Reconnect')
    await page.locator('#devices .online').waitFor()
    await click('Revoke')
    assert.equal(await focused(), 'Cancel')
    assert.ok((await page.locator('#question').textContent()).includes(longName))
    assert.match(await page.locator('#question').textContent(), /pair again/)
    await page.keyboard.press('Escape')
    await page.locator('dialog').waitFor({state:'hidden'})
    assert.equal(await focused(), 'Revoke')
    await click('Revoke')
    await click('Revoke access')
    await page.locator('#empty').waitFor()
    assert.ok(!(await page.locator('body').textContent()).includes(longName))
    assert.equal(await page.locator('#name').inputValue(), '')
    assert.equal(await focused(), 'No paired phones')
    await page.locator('[value=off]').check()
    await page.getByText('Studio desktop · Off').waitFor()
    stage = 'session privacy'
    assert.equal(errors, 0)
    assert.ok(requests.includes('/api'))
    await page.reload()
    await page.locator('#message').filter({hasText: 'Open Connect again'}).waitFor()
    assert.equal(await page.locator('#setup').isVisible(), false)
    stage = 'unavailable routes, multiple peers and revocation during a read'
    await require('./device-states.cjs')(browser, base)
  } finally {await browser.close()}
}
test().catch(error => {
  // Keep URLs, QR data and the Playwright call log out of diagnostics.
  console.error('Connect browser test failed during ' + stage + ' (' + error.name + ')')
  process.exitCode = 1
})
