const fs = require('node:fs')
const assert = require('node:assert/strict')
const {execFileSync} = require('node:child_process')
const {chromium} = require('playwright-core')

let stage = 'launch'
async function test() {
  const browser = await chromium.launch({executablePath: process.env.CONNECT_CHROMIUM || undefined})
  try {
    const page = await browser.newPage({viewport: {width: 1200, height: 860}})
    page.setDefaultTimeout(6000)
    let errors = 0
    page.on('pageerror', () => errors++)
    page.on('console', msg => {if (msg.type() === 'error') errors++})
    const launch = fs.readFileSync(0, 'utf8')
    const base = new URL(launch).origin
    const requests = []
    await page.route('**/*', route => {
      const url = new URL(route.request().url())
      if (url.origin !== base) return route.abort()
      requests.push(url.pathname)
      return route.continue()
    })
    const click = name => page.getByRole('button', {name, exact: true}).click()
    const capture = async name => {
      await page.evaluate(() => document.fonts.ready)
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
      if (process.env.CONNECT_SHOTS) await page.screenshot({fullPage: true, path: process.env.CONNECT_SHOTS + '/' + name + '.png'})
    }
    await page.goto(launch)
    stage = 'setup'
    await page.locator('#setup').waitFor()
    assert.equal(page.url(), base + '/')
    assert.equal(await page.locator('[value=off]').isChecked(), true)
    assert.equal(await page.locator('#login').isChecked(), false)
    await capture('setup')
    stage = 'login'
    await page.locator('#login').check()
    await page.waitForFunction(() => !document.querySelector('#login').disabled)
    assert.equal(await page.locator('#login').isChecked(), true)
    await page.locator('#login').uncheck()
    stage = 'pairing'
    await page.locator('[value=local]').check()
    await click('Pair a phone')
    const code = page.locator('#code')
    await code.waitFor()
    const png = Buffer.from((await code.getAttribute('src')).split(',')[1], 'base64')
    const qr = execFileSync('zbarimg', ['--quiet','--raw','--nodbus','-'], {input: png, stdio: ['pipe','pipe','ignore']})
    process.stdout.write(qr)
    await click('Confirm phone')
    stage = 'phone report'
    await click('View activity')
    await page.locator('.plot').waitFor()
    assert.equal(await page.locator('.plot svg').count(), 24)
    assert.equal(await page.locator('#report b').count(), 0)
    assert.ok((await page.locator('#report').textContent()).includes('<b>Phone only</b>'))
    await page.locator('#range').selectOption('7')
    await page.waitForFunction(() => document.querySelectorAll('.plot svg').length === 7)
    await capture('week')
    await page.locator('#range').selectOption('30')
    await page.waitForFunction(() => document.querySelectorAll('.plot svg').length === 30)
    await page.emulateMedia({colorScheme: 'dark'})
    await page.setViewportSize({width: 360, height: 740})
    await capture('month')
    stage = 'offline cleanup'
    process.stdout.write('offline\n')
    await page.locator('#availability').filter({hasText:'offline'}).waitFor()
    assert.equal(await page.locator('#report').textContent(), '')
    assert.equal(await page.evaluate(() => localStorage.length + sessionStorage.length), 0)
    process.stdout.write('online\n')
    await page.locator('.plot').waitFor()
    stage = 'device controls'
    await click('Back to devices')
    assert.equal(await page.locator('#report').textContent(), '')
    await click('Rename')
    const longName = 'Travel phone ' + 'x'.repeat(40)
    await page.locator('#name').fill(longName)
    await click('Save name')
    await page.getByText(longName, {exact:true}).waitFor()
    await capture('devices')
    await click('Disconnect')
    await click('Reconnect')
    await page.locator('#devices .online').waitFor()
    await click('Revoke')
    await click('Revoke access')
    await page.locator('#empty').waitFor()
    await page.locator('[value=off]').check()
    await page.getByText('Studio desktop · Off').waitFor()
    stage = 'session privacy'
    assert.equal(errors, 0)
    assert.ok(requests.includes('/api'))
    await page.reload()
    await page.locator('#message').filter({hasText: 'Open Connect again'}).waitFor()
    assert.equal(await page.locator('#setup').isVisible(), false)
  } finally {await browser.close()}
}
test().catch(error => {
  // Keep URLs, QR data and the Playwright call log out of diagnostics.
  console.error('Connect browser test failed during ' + stage + ' (' + error.name + ')')
  process.exitCode = 1
})
