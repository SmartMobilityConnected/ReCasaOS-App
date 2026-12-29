// Hit-test the actual topmost control after transitions, including rotated phones.
const assert = require('node:assert/strict')
const viewports = [[320,630],[360,720],[393,804],[640,320],[804,393],[915,412],[1024,600]]

module.exports = async function checkStoreControls(page, details = false) {
  const prior = page.viewportSize()
  const selector = details ? '.app-panel .app-detial > .modal-card-head' : '.app-panel .modal-card-head.has-tile'
  await page.waitForSelector(selector,{state:'visible'})
  await page.waitForTimeout(1000)
  for (const [width,height] of viewports) {
    await page.setViewportSize({width,height})
    await page.waitForFunction(selector=>{
      const head = document.querySelector(selector)
      if (!head) return false
      const box = head.getBoundingClientRect()
      return box.y >= -0.1 && box.bottom <= innerHeight && head.closest('.modal').getAnimations({subtree:true})
        .every(a=>a.playState!=='running'||a.effect.getTiming().iterations===Infinity || !a.effect.target.contains(head))
    },selector,{timeout:10000})
    await page.waitForTimeout(300)
    const result = await page.evaluate(({selector,details})=>{
      const head = document.querySelector(selector)
      const actions = [...head.querySelectorAll(details ? '.button.is-ghost' : 'button,.close-button')]
        .filter(n=>n.getClientRects().length)
      return actions.map(n=>{
        const {x,y,width,height} = n.getBoundingClientRect()
        const hit = document.elementFromPoint(x+width/2,y+height/2)
        return {action:n.getAttribute('aria-label')||n.className,x,y,width,height,
          top:n.contains(hit),blockedBy:n.contains(hit) ? undefined : hit?.className}
      })
    },{selector,details})
    const info = width+'x'+height+' '+JSON.stringify(result)
    assert(result.length >= (details ? 1 : 4), info)
    assert(result.every(({x,y,width:w,height:h,top})=>
      x>=-0.1 && x+w<=width+.1 && y>=-0.1 && y+h<=height+.1 && h >= (details ? 44 : 39) && top),info)
  }
  await page.setViewportSize(prior)
  console.log((details ? 'Store details' : 'Store actions')+' hit tests passed at '+viewports.map(v=>v[0]).join(', ')+' px')
}
