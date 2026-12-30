// Production dashboard against an isolated loopback fixture. No account data,
// real login requests, remote writes or signed URLs leave this test process.
const { chromium } = require('playwright')
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { randomUUID } = require('node:crypto')
const origin = 'http://127.0.0.1:39147'
const compiled = path.resolve('_work/ui/build/sysroot/var/lib/casaos/www')
const extra = path.resolve('android/app/src/main/assets')
const output = path.resolve('_work/shots')
const initial = {
  devices:[{id:'phone',label:'Handyspeicher',removable:false}],
  wifi:'https://wifi.invalid/', mobile:'https://mobile.invalid/', paired:false, active:'wifi',
  mode:'auto', type:'profile', status:'online', size:'normal', shortcut:true, lock:false, fallback:false,
  version:'1.0.1-beta.2', update:{phase:'idle'}
}
fs.mkdirSync(output, {recursive:true})

async function run() {
  assert.equal(fs.readFileSync('_work/variant','utf8').trim(),'main')
  const browser = await chromium.launch({ channel:'chrome',headless:true })
  const errors = []
  const measured = []
  const firstFolder = '/DATA'
  const parent = 'Bilder #1 & Urlaub'
  const nested = 'Sommer'
  const fileName = 'Protokoll.txt'
  let logins = 0, authenticated = false, viewer = false, readings = 0
  const access = randomUUID()
  try {
    const session = await browser.newContext({ viewport:{width:384,height:777}, hasTouch:true,
      isMobile:true, locale:'de-DE', colorScheme:'dark', serviceWorkers:'block',
      userAgent:'Mozilla/5.0 (Linux; Android 15; Phone) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36'})
    session.setDefaultTimeout(30000)
    await session.route('**/*', async route=>{
      const request = route.request()
      const url = new URL(request.url())
      if (url.origin !== origin) return route.abort()
      const rel = decodeURIComponent(url.pathname).slice(1) || 'index.html'
      const base = rel.startsWith('phone/') ? extra : compiled
      const file = path.resolve(base, rel)
      if (request.method()==='GET' && file.startsWith(base+path.sep) && fs.existsSync(file) && fs.statSync(file).isFile())
        return route.fulfill({ path:file })
      if (viewer && rel === 'v1/users/current' && request.method()==='GET') {
        const current = await (await fetch(origin+'/v1/users/current')).json()
        current.data.role = 'user'
        return route.fulfill({json:current})
      }
      if (rel === 'v1/folder' && request.method()==='GET') {
        const folder = url.searchParams.get('path')
        if (!folder?.startsWith(firstFolder)) return route.continue()
        const entry = (name, size) => ({name, path:(folder==='/'?'':folder)+'/'+name, is_dir:size==null,
          size:size??0, date:'2026-12-29T12:00:00Z', extensions:null})
        const content = folder===firstFolder ? [entry(parent),entry(fileName,2147483648)]
          : folder.endsWith('/'+parent) ? [entry(nested),entry('Leer.txt',0)] : [entry('Ziel.txt',9)]
        return route.fulfill({json:{success:200,data:{content,total:content.length}}})
      }
      if (rel === 'v1/folder/size') {
        measured.push(url.searchParams.get('path'))
        return route.fulfill({json:{success:200,data:measured.length===1 ? null : '3221225472'}})
      }
      if (rel === 'v1/sys/weather') {
        return route.fulfill({json:{success:200,data:{
          enabled:true,place:{name:'Musterhausen',region:'Nordrhein-Westfalen',country:'Deutschland'},units:'metric',
          forecast:{current:{temperature:6,humidity:72,wind:19,code:3,day:true},
            days:Array.from({length:5},(_,i)=>({date:'2026-12-2'+(i+1),code:3,min:1,max:10,rain:100}))}
        }}})
      }
      if (rel === 'v1/sys/utilization') {
        const now = (await (await fetch(origin+'/v1/sys/utilization')).json())
        readings++
        now.data.net = [{name:'eth0',default:true,time:1000+readings*3,
          bytesRecv:readings*3*1048576,bytesSent:readings*1265}]
        return route.fulfill({json:now})
      }
      if (rel === 'v1/users/login' && request.method()==='POST') {
        logins++
        const user = (await (await fetch(origin+'/v1/users/current')).json()).data
        if (viewer) user.role = 'user'
        return route.fulfill({json:{success:200,data:{ user,
          token:{access_token:access, refresh_token:randomUUID(), expires_at:Math.floor(Date.now()/1000)+3600}
        }}})
      }
      if (request.headers().authorization===access) authenticated = true
      return route.continue()
    })
    const page = await session.newPage()
    page.on('pageerror', err => errors.push(err.name))
    const snapshot = name => page.screenshot({path:path.join(output,'product-'+name+'.png'),animations:'disabled'})
    const attach = () => page.evaluate(profile=>{
      const channel = new MessageChannel()
      window.dispatchEvent(new MessageEvent('message',{data:'recasa-android',ports:[channel.port1]}))
      const app = channel.port2
      app.onmessage = ({data})=>{
        const msg = JSON.parse(data)
        if(msg.type==='session')window.testSession=!!(msg.files && msg.token && msg.owner)
        if(msg.type==='sample')window.testSample=msg.values
        if(msg.type==='approve')app.postMessage(JSON.stringify({type:'approval',id:msg.id,allowed:false}))
        const phase = {checkUpdate:'available',downloadUpdate:'loading',cancelUpdate:'available',installUpdate:'ready'}[msg.type]
        if (phase) {
          window.testUpdateAction = msg
          window.updateState(phase)
          return
        }
        if (msg.type!=='settings') return
        profile = {...profile,...msg,type:'profile',saved:true}
        app.postMessage(JSON.stringify(profile))
      }
      app.postMessage(JSON.stringify(profile))
      window.setStatus = (status,extra={}) => app.postMessage(JSON.stringify({...profile,...extra,status,saved:false}))
      window.updateState = (phase,message='') => {
        profile.update={phase,version:'1.0.1-beta.10',percent:42,message}
        app.postMessage(JSON.stringify({...profile,saved:false}))
      }
    },initial)
    try {
      await page.goto(origin+'/', {waitUntil:'domcontentloaded'})
      await page.waitForSelector('.phone-login')
      assert.equal(logins,0)
      assert.equal(await page.evaluate(()=>localStorage.getItem('access_token')),null)
      await attach()
      for (const [width,height] of [[320,630],[384,777],[804,393]]) {
        await page.setViewportSize({width,height})
        await page.tap('.phone-login')
        await page.waitForSelector('#phone-settings[open] [data-phone-group=connection][data-ready]')
        assert.equal(await page.locator('#phone-settings .phone-lock').count(),0)
        await page.tap('.phone-close')
      }
      await page.setViewportSize({width:384,height:777})
      await page.evaluate(()=>setStatus('certificate',{reviewCertificate:true}))
      await page.waitForSelector('#phone-offline button:has-text("Zertifikat prüfen")')
      assert.equal(await page.locator('#login-page').count(),1)
      assert(await page.locator('#login-page').isHidden())
      assert.match(await page.evaluate(()=>phoneSettings.loginError({message:'Request aborted'})),/Zertifikat/)
      await page.tap('#phone-offline button:has-text("Verbindung")')
      await page.waitForSelector('#phone-settings[open] .phone-trust')
      await page.tap('.phone-close')
      assert(await page.locator('#phone-offline').isVisible())
      await page.evaluate(()=>setStatus('offline'))
      await page.waitForSelector('#phone-offline button:has-text("Erneut versuchen")')
      assert(await page.locator('#login-page').isVisible())
      assert.match(await page.evaluate(()=>phoneSettings.loginError({code:'ECONNABORTED'})),/unterbrochen/)
      assert.equal(await page.evaluate(()=>phoneSettings.loginError({response:{status:401}})),'')
      assert.equal(logins,0)
      await page.tap('#phone-offline button:has-text("Verbindung")')
      const wifi = page.locator('input[name=wifi]')
      await wifi.fill('https://host.test/not-a-server')
      await page.tap('.phone-save')
      assert(await page.locator('.phone-error').isVisible())
      await wifi.fill('nas.test:8443/#/')
      await page.tap('#phone-settings input[value=mobile]')
      await page.tap('.phone-save')
      await page.waitForSelector('#phone-settings[open]',{state:'hidden'})
      await page.evaluate(()=>setStatus('online'))
      await page.tap('.phone-login')
      assert.equal(await wifi.inputValue(),'https://nas.test:8443')
      await page.tap('.phone-close')
      console.log('Production login, offline recovery and URL validation passed')
      const login = page.locator('#login-page')
      await login.locator('input[type=text]').first().fill('local-check')
      await login.locator('input[type=password]').first().fill(randomUUID())
      await login.locator('input[type=password]').first().press('Enter')
      await page.waitForSelector('[data-phone-tab=appstore]')
      await page.waitForSelector('.phone-arrange')
      await page.locator('[id="app-Files"]').getByText('Dateien',{exact:true}).waitFor()
      await page.locator('[id="app-Statistics"]').getByText('Statistik',{exact:true}).waitFor()
      assert.equal(logins,1)
      assert(authenticated)
      const network = page.locator('.card-net, .tiles .tile').filter({hasText:/1\s*MB\/s/}).first()
      await network.waitFor({timeout:20000})
      assert(readings >= 2)
      const speed = await network.innerText()
      assert.match(speed,/1\s*MB\/s/)
      assert.match(speed,/421[.,]67\s*Bytes\/s/)
      assert(!speed.includes('66666'))
      await page.waitForFunction(()=>window.testSession && window.testSample)
      assert.equal(await page.evaluate(()=>phoneSettings.approve('shutdown')),false)
      for (const width of [320,384]) {
        await page.setViewportSize({width,height:777})
        await page.locator('.weather-now:visible').first().tap()
        const popup = page.locator('.weather-widget .dropdown-menu:visible').first()
        await popup.waitFor()
        await page.waitForTimeout(360)
        assert.equal(await popup.locator('[data-weather-day]').count(),5)
        const box = await popup.boundingBox()
        assert(box.x>=0 && box.x+box.width<=width+1 && box.y+box.height<=778,JSON.stringify(box))
        assert(await popup.evaluate(menu=>menu.scrollWidth<=menu.clientWidth+1))
        await snapshot('weather-'+width)
        await page.locator('.weather-now:visible').first().tap()
        await popup.waitFor({state:'hidden'})
      }
      console.log('Widget metrics, session, denied approval and weather bounds at 320/384 passed')
      console.log('Admin without live socket receives measured RX and TX rates')
      await snapshot('home')
      await page.tap('[data-phone-tab=appstore]')
      await page.waitForSelector('._store-app')
      await require('./controls.cjs')(page)
      await page.locator('._store-app').first().locator('figure').tap()
      await page.waitForSelector('.app-panel .loading-overlay',{state:'hidden'})
      await page.waitForTimeout(600)
      await page.locator('._featured .gap').first().tap()
      await page.waitForSelector('.app-detial .modal-card-head .button')
      await page.locator('.app-detial').getByText('Produktivität',{exact:true}).first().waitFor()
      await require('./controls.cjs')(page, true)
      await snapshot('details')
      assert(await page.evaluate(()=>window.phoneSettings.back()))
      await page.waitForSelector('.app-detial .modal-card-head .button',{state:'hidden'})
      await page.tap('.app-panel .phone-panel-actions > button')
      await page.waitForTimeout(600)
      assert(await page.locator('.phone-panel-close').isVisible())
      await page.tap('.phone-panel-close')
      await page.waitForSelector('.app-panel.modal',{state:'hidden'})
      await page.tap('[data-phone-tab=files]')
      await page.waitForSelector('.file-panel .modal-close-container div.close-button')
      assert.equal(await page.locator('.phone-volumes:visible').count(),0)
      assert.equal(await page.locator('.mounted-section [data-device=phone]').count(),1)
      assert.equal(await page.locator('.phone-volumes [data-device=phone]').innerText(),'Handyspeicher')
      await page.waitForTimeout(600)
      await snapshot('files')
      const card = name => page.locator('.grid-card').filter({hasText:name})
      const visit = async name => card(name).locator('.node-card').tap()
      const back = async () => assert(await page.evaluate(()=>phoneSettings.back()))
      const menu = page.locator('.context-menu .dropdown.is-active')
      const details = page.locator('.phone-details')
      await card(parent).waitFor()
      await card(fileName).locator('.node-card').click({button:'right'})
      await menu.getByText('Prüfsumme (SHA-256)').waitFor()
      await menu.getByText('Details',{exact:true}).tap()
      await details.getByText('2 GB',{exact:true}).waitFor()
      assert.deepEqual(measured,[])
      await back()
      await details.waitFor({state:'detached'})
      await page.setViewportSize({width:320,height:560})
      await card(parent).locator('.action-btn').tap()
      await menu.getByText('Zu Favoriten hinzufügen').waitFor()
      await menu.getByText('Als ZIP komprimieren').waitFor()
      await page.waitForTimeout(350)
      const rect = await menu.locator('.dropdown-content').boundingBox()
      assert(rect.x>=0 && rect.x+rect.width<=321 && rect.y>=0 && rect.y+rect.height<=561,JSON.stringify(rect))
      await snapshot('file-menu')
      await menu.getByText('Details',{exact:true}).tap()
      await details.getByText('Nicht verfügbar').waitFor()
      await details.getByText('Erneut versuchen').tap()
      await details.getByText('3 GB',{exact:true}).waitFor()
      assert.deepEqual(measured,Array(2).fill((firstFolder==='/'?'':firstFolder)+'/'+parent))
      assert.match(await details.innerText(),/3\.221\.225\.472 Bytes/)
      await snapshot('folder-details')
      const close = await details.locator('.close-button').boundingBox()
      const title = await details.locator('.title').boundingBox()
      assert(close.x>title.x && Math.abs(close.y-title.y)<35)
      await back()
      await details.waitFor({state:'detached'})
      await page.setViewportSize({width:384,height:777})
      await visit(parent)
      await visit(nested)
      await card('Ziel.txt').waitFor()
      await card('Ziel.txt').locator('.action-btn').tap()
      await menu.getByText('Details',{exact:true}).waitFor()
      await back()
      await menu.waitFor({state:'hidden'})
      assert(await card('Ziel.txt').isVisible())
      await page.evaluate(()=>phoneSettings.files.reload())
      await back()
      await card(nested).waitFor()
      await back()
      await card(parent).waitFor()
      await visit(parent)
      await card(nested).waitFor()
      await page.tap('.file-panel .modal-close-container div.close-button')
      await page.waitForSelector('.file-panel .modal-close-container div.close-button',{state:'hidden'})
      await page.tap('[data-phone-tab=files]')
      await card(parent).waitFor()
      console.log('German Files, file and folder sizes, retry, menu bounds and stepwise Back passed')
      assert(await page.evaluate(()=>window.phoneSettings.back()))
      await page.waitForSelector('.file-panel .modal-close-container div.close-button',{state:'hidden'})
      console.log('Isolated login flow, catalogue recovery, details, custom install form and files passed')
      await require('./settings.cjs')(page,snapshot)
      await page.tap('.phone-arrange')
      const row = page.locator('#phone-order li').first()
      const before = await row.locator('span').innerText()
      await row.locator('.down').tap()
      await page.tap('#phone-order footer button:last-child')
      await page.reload({waitUntil:'domcontentloaded'})
      await page.waitForSelector('.phone-arrange')
      await attach()
      await page.tap('.phone-arrange')
      assert.notEqual(await row.locator('span').innerText(),before)
      await page.tap('#phone-order footer button:first-child')
      await page.tap('#phone-order footer button:last-child')
      await page.evaluate(()=>{localStorage.setItem('theme','light')})
      await page.reload({waitUntil:'domcontentloaded'})
      await page.waitForSelector('[data-phone-tab=settings]')
      await attach()
      await page.tap('[data-phone-tab=settings]')
      await page.tap('[data-settings-tab=connection]')
      await page.waitForSelector('html[data-theme=light] #settings-connection [data-ready]')
      await snapshot('light')
      assert.equal(logins,1)
      console.log('Settings, stored tile order, light theme and saved session passed')
      viewer = true
      await page.evaluate(()=>{ localStorage.clear(); sessionStorage.clear() })
      await page.reload({waitUntil:'domcontentloaded'})
      await page.waitForSelector('#login-page')
      await attach()
      await login.locator('input[type=text]').first().fill('viewer')
      await login.locator('input[type=password]').first().fill(randomUUID())
      await login.locator('input[type=password]').first().press('Enter')
      await page.waitForSelector('.settings-drop .dropdown-trigger')
      await page.tap('.settings-drop .dropdown-trigger')
      await page.waitForSelector('[data-settings-tab=accounts]')
      await page.waitForTimeout(500)
      const categories = await page.locator('[data-settings-tab]').evaluateAll(tabs=>tabs.map(t=>t.dataset.settingsTab))
      assert.deepEqual(categories,['display','connection','accounts','updates'])
      assert.equal(await page.locator('[data-phone-tab=appstore], [data-phone-store]').count(),0)
      await page.tap('[data-settings-tab=updates]')
      await page.waitForSelector('#settings-updates .phone-update:visible')
      assert.equal(await page.locator('#settings-updates ._settings-card').count(),1)
      assert.equal(await page.locator('#settings-updates ._check-updates').count(),0)
      assert(await page.evaluate(()=>window.phoneSettings.back()))
      await page.tap('[data-settings-tab=accounts]')
      await page.waitForSelector('#settings-accounts .phone-lock:visible')
      assert.equal(await page.locator('#settings-accounts ._settings-card').count(),1)
      assert.equal(await page.locator('input[name=shortcut]').count(),0)
      await snapshot('viewer')
      assert.equal(logins,2)
      console.log('Read-only account has local security and connection controls without owner settings')
      assert.deepEqual(errors,[])
    } catch (error) {
      await snapshot('failure')
      console.error('Page errors', errors.join(', '), 'on', new URL(page.url()).hash.split('?')[0])
      throw error
    }
  } finally { await browser.close() }
}
run().catch(e=>{ console.error(e.message.slice(0,600)); process.exitCode = 1 })
