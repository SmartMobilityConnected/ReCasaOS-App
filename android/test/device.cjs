// Run the exact offline panel with an in-memory Android port and fictitious files.
const {chromium}=require('playwright')
const assert=require('node:assert/strict')
const fs=require('node:fs')
const path=require('node:path')
const origin='https://android-files.invalid'
const site=path.resolve('_work/ui/build/sysroot/var/lib/casaos/www')
const extra=path.resolve('android/app/src/main/assets')
async function run(){
 const browser=await chromium.launch({channel:'chrome',headless:true})
 const errors=[], leaks=[]
 const page=await browser.newPage({viewport:{width:384,height:777},isMobile:true,hasTouch:true,locale:'de-DE',colorScheme:'dark',serviceWorkers:'block'})
 page.setDefaultTimeout(15000)
 page.on('pageerror',e=>{errors.push(e.message);console.error(e.stack?.slice(0,600))})
 page.on('console',m=>{if(m.type()==='error')console.log(m.text().slice(0,260))})
 await page.route('**/*',async r=>{
    const url=new URL(r.request().url())
    const file=decodeURIComponent(url.pathname.slice(1))||'index.html'
    const base=file.startsWith('phone/')?extra:site
    const abs=path.resolve(base,file)
    if(url.origin!==origin||/^v[123]\//.test(file)) leaks.push(url.pathname)
    if(url.origin!==origin||!abs.startsWith(base+path.sep)||!fs.existsSync(abs))return r.abort()
    const headers=file==='index.html'?{'Content-Security-Policy':"default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; connect-src 'none'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'"}:{}
    return r.fulfill({path:abs,headers})
 })
 const attach=(lang='de_de')=>page.evaluate(lang=>{
    const pair=new MessageChannel(),port=pair.port2
    window.commands=[]
    const send=data=>port.postMessage(JSON.stringify(data))
    window.backInStorage=()=>send({type:'back'})
    window.replySize=(req,bytes)=>send({type:'folderSize',revision:req.revision,id:req.id,bytes})
    const drives=[{id:'phone',label:'Handyspeicher'},{id:'sd',label:'SD-Karte',removable:true}]
    let id='phone',rev=0,folder='/'
    const show=()=>{
       const names=folder==='/'?['.hidden','Downloads','Documents','Media','Gallery','Pictures','Music','Projects','Plan.txt','Foto.jpg']:['Notes.txt']
       const items=names.map((name,i)=>({name,is_dir:!name.includes('.')||name.startsWith('.'),path:(folder==='/'?'':folder)+'/'+name,modified:1798128000000-i*86400000,size:500-i*40}))
       send({type:'listing',drives,id,path:folder,driveKey:id,ready:true,revision:++rev,root:drives.find(d=>d.id===id).label,items,free:32700000000,total:128000000000})
    }
    port.onmessage=({data})=>{
       const req=JSON.parse(data)
       window.commands.push(req)
       if(req.action==='init')send({type:'init',lang,light:false})
       if(req.action==='ready'||req.action==='reload')show()
       if(req.action==='disk'){id=req.id;folder='/';show()}
       if(req.action==='open'){folder=req.path;show()}
       if(req.action==='up'){folder='/';show()}
    }
    window.postMessage('local-volumes',location.origin,[pair.port1])
 },lang)
 const snap=name=>page.screenshot({path:'_work/shots/b4-'+name+'.png'})
 try{
   await page.goto(origin)
   assert([origin+'/',origin+'/#/'].includes(page.url()), 'URL must match the Android port allowlist')
   await attach()
   await page.waitForSelector('.grid-card')
   await page.waitForTimeout(500)
   const tiles=page.locator('.grid-card')
   const titles=()=>page.locator('.grid-card .title').allTextContents()
   const buttons=page.locator('.view-btns p[role=button]')
   assert.equal(await tiles.count(),9)
   assert.equal(await buttons.count(),3)
   for (const css of ['.view-btns .casa-eye-outline','.modal-close-container .casa-close-outline']) {
     assert(await page.locator(css).first().evaluate(icon=>getComputedStyle(icon,'::before').content.length>2))
   }
   assert.equal((await titles())[0],'Documents')
   await snap('phone')
   const details=page.locator('.phone-details')
   const menu=page.locator('.context-menu .dropdown.is-active')
   const size=details.locator('[role=status]')
   const back=async()=>{
     await page.evaluate(()=>backInStorage())
     await details.waitFor({state:'detached'})
   }
   const properties=async row=>{
     await row.locator('.action-btn').tap()
     await menu.getByText('Details',{exact:true}).tap()
     await details.waitFor()
   }
   assert(await page.evaluate(()=>!commands.some(c=>c.action==='folderSize')))
   await tiles.first().locator('.node-card').click({button:'right'})
   await menu.getByText('Zu Favoriten hinzufügen',{exact:true}).waitFor()
   await menu.getByText('Details',{exact:true}).tap()
   await size.getByText('Wird berechnet …').waitFor()
   await page.waitForFunction(()=>commands.some(c=>c.action==='folderSize'&&c.path==='/Documents'))
   await back()
   await page.waitForFunction(()=>commands.some(c=>c.action==='cancelSize'))
   await properties(tiles.filter({hasText:'Downloads'}))
   await page.waitForFunction(()=>commands.some(c=>c.action==='folderSize'&&c.path==='/Downloads'))
   await page.evaluate(()=>{
     const [first,second]=commands.filter(c=>c.action==='folderSize')
     replySize(first,800)
     replySize(second,1572864)
   })
   await size.getByText('1,5 MB',{exact:true}).waitFor()
   assert.match(await size.innerText(),/1\.572\.864 Bytes/)
   await snap('folder-details')
   await back()
   await properties(tiles.filter({hasText:'Plan.txt'}))
   await size.getByText('180 Bytes',{exact:true}).waitFor()
   assert.equal(await page.evaluate(()=>commands.filter(c=>c.action==='folderSize').length),2)
   await back()
   assert(await page.evaluate(()=>!commands.some(c=>['view','up','open'].includes(c.action))))
   await buttons.nth(0).tap()
   assert.equal(await tiles.count(),10)
   await buttons.nth(0).tap()
   assert.equal(await tiles.count(),9)
   await buttons.nth(1).tap()
   await page.locator('.view-btns .dropdown-item').first().tap()
   assert.equal((await titles())[0],'Projects')
   for(const index of [1,2,3]){
     await buttons.nth(1).tap()
     await page.locator('.view-btns .dropdown-item').nth(index).tap()
     await page.waitForTimeout(200)
     const list=await titles()
     assert.equal(list.at(-1),index===1?'Foto.jpg':'Plan.txt')
   }
   await buttons.nth(2).tap()
   await page.waitForSelector('.node-list .tbody .tr')
   await page.waitForTimeout(650)
   await snap('list')
   assert.equal(await page.locator('.phone-volumes:visible').count(),0)
   await page.locator('[aria-label="Dateimenü"]').tap()
   await page.locator('.phone-volumes [data-device=sd]').tap()
   await page.waitForSelector('[data-device=sd][aria-current]')
   await properties(page.locator('.tbody .tr').filter({hasText:'Documents'}))
   await page.waitForFunction(()=>commands.filter(c=>c.action==='folderSize').length===3)
   await page.evaluate(()=>replySize(commands.filter(c=>c.action==='folderSize').at(-1),0))
   await size.getByText('0 Bytes',{exact:true}).waitFor()
   await back()
   await page.locator('.tbody .tr').filter({hasText:'Documents'}).tap()
   await page.waitForSelector('.tbody .tr:has-text("Notes.txt")')
   await back()
   await page.waitForSelector('.tbody .tr:has-text("Documents")')
   await page.locator('.tbody .tr').filter({hasText:'Documents'}).tap()
   await page.waitForSelector('.tbody .tr:has-text("Notes.txt")')
   await page.locator('.tool-bar .b-checkbox').tap()
   await page.waitForSelector('.toolbar-item')
   await page.locator('.toolbar-item').nth(1).tap()
   await page.waitForFunction(()=>commands.some(c=>c.action==='copy'&&c.paths[0]==='/Documents/Notes.txt'))
   await page.locator('[aria-label="Dateimenü"]').tap()
   await page.locator('[data-device=phone]').tap()
   await page.waitForSelector('[data-device=phone][aria-current]')
   await buttons.nth(2).tap()
   await page.waitForSelector('.grid-card')
   await page.locator('.grid-card').first().locator('.action-button,.action-btn,.mdi-dots-horizontal,.mdi-dots').first().tap({timeout:3000})
   await page.waitForSelector('.context-menu .dropdown.is-active .dropdown-item')
   await page.waitForTimeout(650)
   await snap('menu')
   await page.mouse.click(15,100)
   for(const width of [320,360,384,420,804]){
     await page.setViewportSize({width,height:777})
     await page.waitForTimeout(220)
     assert(await buttons.evaluateAll(els=>els.every(e=>{const r=e.getBoundingClientRect();return r.left>=0&&r.right<=innerWidth})))
   }
   await page.setViewportSize({width:384,height:777})
   await page.reload()
   await attach('en_us')
   await page.waitForSelector('.grid-card')
   assert.equal(await tiles.count(),9)
   await tiles.first().locator('.action-btn').tap()
   await menu.getByText('Add to Starred',{exact:true}).waitFor()
   assert.deepEqual(errors,[])
   assert.deepEqual(leaks,[])
   console.log('Offline original FilePanel passed. Dotfiles, sort, both views, devices, open, selection, clipboard, menu, persistence and isolation.')
 }catch(e){await snap('failure');console.log(await page.evaluate(()=>[document.body.innerText.slice(0,260),window.commands?.slice(-3),document.querySelector('.grid-card .outer-wrapper')?.innerHTML.slice(-400)]));throw e}
 finally{await browser.close()}
}
run().catch(e=>{console.error(e.stack.slice(0,600));process.exitCode=1})
