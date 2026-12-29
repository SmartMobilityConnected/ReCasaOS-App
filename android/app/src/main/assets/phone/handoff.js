/* This file and page are served only from the APK. The destination is chosen
   by Android. No URL parameter or script embedded by the server participates. */
(() => {
  'use strict'
  const session = ['access_token','refresh_token','expires_at','user','session_gen']
  const ui = ['lang','theme','wallpaper','casaos-app-sort','login-style']
  const read = (storage, keys) => Object.fromEntries(keys.map(k => [k, storage.getItem(k)]))
  const clear = storage => session.forEach(k => storage.removeItem(k))
  const allowed = key => ui.includes(key) || key.startsWith('recasa.order.')
  function write(storage, group, accept) {
    for (const [k,v] of Object.entries(group)) {
      if (!accept(k)) continue
      if (typeof v === 'string') storage.setItem(k, v)
      else if (v === null) storage.removeItem(k)
    }
  }
  window.addEventListener('message', function receive(event) {
    if (event.source || event.data !== 'recasa-handoff' || event.ports.length !== 1) return
    window.removeEventListener('message', receive)
    const port = event.ports[0]
    port.onmessage = ({data}) => {
      try {
        if (data === 'take') {
          const scoped = Object.keys(localStorage).filter(k => k.startsWith('recasa.order.'))
          const payload = JSON.stringify({
            kept: read(localStorage,session), tab: read(sessionStorage,session),
            display: read(localStorage,[...ui,...scoped])
          })
          clear(localStorage)
          clear(sessionStorage)
          port.postMessage(payload)
        } else {
          const {kept,tab,display} = JSON.parse(data)
          clear(localStorage)
          clear(sessionStorage)
          write(localStorage, kept, k => session.includes(k))
          write(sessionStorage, tab, k => session.includes(k))
          for (const k of Object.keys(localStorage).filter(k => k.startsWith('recasa.order.'))) localStorage.removeItem(k)
          write(localStorage, display, allowed)
          port.postMessage('done')
        }
      } catch { port.postMessage('error') }
    }
    port.start()
  })
})()
