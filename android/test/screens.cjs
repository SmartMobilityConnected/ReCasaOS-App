/* Narrow-screen regression test of the packaged UI against the local in-memory fixture.
   Run from the project root after preparing the preview and starting preview.mjs. */
const {chromium} = require('playwright')
const fs = require('node:fs')
const path = require('node:path')
const assert = require('node:assert/strict')
const www = path.resolve('_work/ui/build/sysroot/var/lib/casaos/www')
const extra = path.resolve('android/app/src/main/assets')
const origin = 'http://127.0.0.1:39147'
const home = {mode:'auto', active:'wifi', status:'online', wifi:'https://wifi.invalid/', mobile:'https://mobile.invalid/', size:'normal', shortcut:true}
const output = path.resolve('_work/shots')
home.devices = [{id:'phone',label:'Handyspeicher',removable:false},{id:'sd-test',label:'SD-Karte',removable:true}]
fs.mkdirSync(output, {recursive:true})

async function run(){
 const browser = await chromium.launch({ channel: 'chrome', headless:true, args: ['--disable-background-networking'] })
 try {
  const page = await browser.newPage({viewport:{width:393, height:804}, deviceScaleFactor:2,
      isMobile:true, hasTouch:true, locale:'de-DE', colorScheme:'dark',
      userAgent:'Mozilla/5.0 (Linux; Android 15; Phone) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36'})
  page.setDefaultTimeout(45000)
  await page.addInitScript(() => {
    localStorage.setItem('appTitleSystem', 'hide')
    localStorage.setItem('appTitleFavorites', 'hide')
    localStorage.setItem('wallpaper', '/img/wallpaper/wallpaper02.jpg')
  })
  page.on('pageerror', e=>console.log('Page error', e.message.substring(0,170)))
  await page.route('**/*', route=>{
    const url = new URL(route.request().url())
    if (url.origin !== origin) return route.abort()
    const rel = decodeURIComponent(url.pathname).slice(1) || 'index.html'
    const dir = rel.startsWith('phone/') ? extra : www
    const file = path.resolve(dir,rel)
    if (file.startsWith(dir+path.sep) && fs.existsSync(file) && fs.statSync(file).isFile()) return route.fulfill({ path:file })
    return route.continue()
  })
  await page.goto(origin+'/', {waitUntil:'domcontentloaded',timeout:85000})
  const snap = async name=>page.screenshot({path:path.join(output,name+'.png'),animations:'disabled'})
  try{
    await page.waitForSelector('[data-phone-tab=settings]')
    await page.waitForSelector('[data-phone-store]',{state:'attached'})
    await page.evaluate(profile=>{
      const channel = new MessageChannel()
      window.dispatchEvent(new MessageEvent('message',{data:'recasa-android',ports:[channel.port1]}))
      channel.port2.onmessage=event=>{
        const request=JSON.parse(event.data)
        if(request.type==='settings'){
          Object.assign(profile,request,{type:'profile'})
          channel.port2.postMessage(JSON.stringify({...profile,type:'profile',saved:true}))
        }
      }
      channel.port2.postMessage(JSON.stringify(profile))
      window.previewChannel = channel.port2
    },home)
    await page.waitForTimeout(1400)
    await snap('home')
    await require('./settings.cjs')(page,snap)
    await page.tap('[data-phone-tab=files]')
    await page.waitForSelector('.phone-volumes [data-device=sd-test]')
    await page.waitForTimeout(500)
    await snap('devices')
    for (const [width,height] of [[320,630],[393,804],[804,393]]) {
      await page.setViewportSize({width,height})
      await page.waitForTimeout(450)
      const box = page.locator('.phone-volumes')
      assert(await box.evaluate(node=>node.scrollWidth<=node.clientWidth+1),'device strip must fit '+width)
      for (const el of await box.locator('button').all()) {
        assert(await el.evaluate(node=>{
          const r = node.getBoundingClientRect()
          return node.contains(document.elementFromPoint(r.x+r.width/2,r.y+r.height/2))
        }),'storage button not reachable '+width)
      }
    }
    await page.setViewportSize({width:393,height:804})
    await page.waitForTimeout(600)
    await page.evaluate(()=>window.phoneSettings.back())
    await page.waitForSelector('.phone-volumes',{state:'hidden'})
    console.log('Device storage controls passed')
    await page.tap('[data-phone-tab=settings]')
    await page.tap('[data-settings-tab=display]')
    await page.tap('#settings-display .phone-order-action')
    await page.waitForSelector('#phone-order[open]')
    await snap('order')
    const first = page.locator('#phone-order li').first()
    const title = await first.locator('span').innerText()
    await first.locator('.down').tap()
    assert.notEqual(await first.locator('span').innerText(),title)
    const card = page.locator('.home-section .app-list').first().locator('[id^="app-"]').first()
    const old = await card.getAttribute('id')
    await page.tap('#phone-order footer button:last-child')
    assert.notEqual(await card.getAttribute('id'),old)
    if(await page.locator('._settings-close').isVisible()) await page.tap('._settings-close')
    await page.tap('.phone-arrange')
    await page.tap('#phone-order footer button:first-child')
    await page.tap('#phone-order footer button:last-child')
    assert.equal(await card.getAttribute('id'),old)
    console.log('Reordering and reset ok')
    await page.evaluate(()=>document.querySelector('[data-phone-store]').click())
    await page.waitForSelector('._store-app')
    await page.waitForTimeout(1000)
    await snap('store')
    await require('./controls.cjs')(page)
    await page.evaluate(()=>window.phoneSettings.back())
    await page.waitForSelector('.app-panel.modal',{state:'hidden'})
    console.log('Navigation ok')
  }catch(error){
    await snap('failure')
    console.log('Screen state',await page.evaluate(()=>[location.hash,document.body.innerText.slice(0,120),document.querySelectorAll('script').length]))
    throw error
  }
 }finally{ await browser.close() }
}
run().catch(e=>{ console.error(e.message.slice(0,600));process.exitCode=1 })
