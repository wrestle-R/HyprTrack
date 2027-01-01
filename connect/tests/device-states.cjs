// Exercise status changes that cannot be produced by the single loopback
// phone. Load the same bundled assets. No session, provider or QR is needed.
const assert = require('node:assert/strict')

module.exports = async function deviceStates(browser, base) {
  const page = await browser.newPage({viewport: {width: 320, height: 740}, colorScheme: 'dark'})
  page.setDefaultTimeout(4000)
  const phone = {id:'first', name:'Travel ' + 'Z'.repeat(54), route:'tailscale', online:true}
  const other = {id:'second', name:'Other phone', route:'local', online:true}
  const status = {revision:1, name:'Studio', mode:'off', direct:false, mesh:false, devices:[], pending:[]}
  const commands = []
  let poll, held
  const update = async changes => {
    Object.assign(status, changes)
    status.revision++
    const waiting = poll
    poll = undefined
    if (waiting) await waiting.fulfill({json:status})
  }
  await page.route('**/*', async route => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== base) return route.abort()
    if (request.method() === 'GET') return route.continue()
    if (url.pathname === '/session') return route.fulfill({json:{token:'synthetic'}})
    const command = request.postDataJSON()
    if (command.op === 'status') {
      if (command.revision !== status.revision) return route.fulfill({json:status})
      poll = route
      return
    }
    commands.push(command)
    if (command.op === 'query') {
      held = route
      return
    }
    if (command.op === 'invite') return route.fulfill({json:{expires:1, image:'/hyprtrack.svg'}})
    if (command.op === 'reject') await update({pending:[]})
    if (command.op === 'revoke') await update({devices:status.devices.filter(d => d.id !== command.id)})
    return route.fulfill({json:{}})
  })
  const button = name => page.getByRole('button', {name, exact:true})
  const first = page.getByRole('article', {name:phone.name})
  const second = page.getByRole('article', {name:other.name})
  try {
    await page.goto(base + '/#synthetic')
    await page.locator('#setup').waitFor()
    for (const method of ['direct', 'tailscale']) assert.ok(await page.locator('[value=' + method + ']').isDisabled())
    assert.ok(await button('Pair a phone').isDisabled())
    await update({mesh:true, mode:'tailscale', authURL:'https://login.tailscale.com/'})
    await page.getByRole('link', {name:'Sign in to Tailscale'}).waitFor()
    assert.ok(await button('Pair a phone').isDisabled())
    await update({authURL:''})
    await button('Pair a phone').click()
    await page.getByText(/code expired/).waitFor()
    assert.equal(await page.locator('#code').getAttribute('src'), null)
    await update({pending:[other]})
    await page.getByRole('heading', {name:/Pair Other phone/}).waitFor()
    await button('Reject').click()
    await page.locator('#empty').waitFor()
    assert.deepEqual(commands, [{op:'invite'}, {op:'reject', id:other.id}])

    await update({devices:[phone, other]})
    await first.waitFor()
    assert.match(await first.textContent(), /Online · Embedded Tailscale/)
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth), 320)
    await first.getByRole('button', {name:'Rename'}).click()
    await update({devices:[other, {...phone, latency:8}]})
    await first.getByText(/8 ms/).waitFor()
    await button('Cancel').click()
    assert.ok(await first.getByRole('button', {name:'Rename'}).evaluate(b => b === document.activeElement))
    await button('Revoke all').click()
    assert.ok((await page.locator('#question').textContent()).includes(other.name))
    await update({devices:[phone]})
    await page.getByRole('dialog').waitFor({state:'hidden'})
    assert.equal(await page.locator('#question').textContent(), '')
    await update({devices:[phone, other]})
    await second.getByRole('button', {name:'Revoke'}).click()
    await button('Revoke access').click()
    await second.waitFor({state:'detached'})
    assert.equal(commands.at(-1).id, other.id)
    assert.ok(await first.isVisible())
    assert.ok(!(await page.locator('body').textContent()).includes(other.name))

    const pending = page.waitForRequest(r => r.method() === 'POST' && r.postDataJSON().op === 'query')
    await button('View activity').click()
    const request = await pending
    const aborted = page.waitForEvent('requestfailed', r => r === request)
    await page.locator('#report[aria-busy=true]').waitFor()
    await update({devices:[]})
    await page.locator('#empty').waitFor()
    const {from, zone} = JSON.parse(request.postDataJSON().request)
    await held.fulfill({json:{v:1, zone, more:false, days:[{date:from, ms:60000, available:true,
      apps:{leak:60000}}], labels:{leak:'Stale result'}}})
    await aborted
    assert.ok(await page.locator('#controls').isHidden())
    assert.equal(await page.locator('#report').textContent(), '')
    assert.ok(!(await page.locator('body').textContent()).includes(phone.name))
    assert.ok(await page.getByRole('heading', {name:'No paired phones'}).evaluate(h => h === document.activeElement))
    assert.equal(await page.evaluate(() => localStorage.length + sessionStorage.length), 0)
  } finally {
    await page.close()
  }
}
