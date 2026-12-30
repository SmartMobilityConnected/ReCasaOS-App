/* Android-specific controls. Kept in the APK and loaded before Vue mounts. */
(() => {
  'use strict'
  const html = document.documentElement
  const $ = (selector, root = document) => root.querySelector(selector)
  const $$ = (selector, root = document) => Array.from(root.querySelectorAll(selector))
  const visible = element => !!element && element.getClientRects().length > 0 &&
    getComputedStyle(element).visibility !== 'hidden'
  const first = (selector, root) => $$(selector, root).find(visible)
  let port, profile, pending, notice
  const subscribers = new Set()
  function changed() {
    for (const listener of subscribers) listener(profile)
  }

  // Keep the source of truth in the Android process. Only the options that
  // changed are merged, so a layout toggle never applies an unfinished address.
  function save(changes) {
    if (!port || !profile || pending) return Promise.reject(new Error())
    const {mode, wifi, mobile, size, shortcut, fallback} = profile
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        pending = null
        reject(new Error())
      }, 8000)
      pending = ok => {
        clearTimeout(timer)
        pending = null
        if (ok) resolve()
        else reject(new Error())
      }
      send({mode, wifi, mobile, size, shortcut, fallback:!!fallback, ...changes, type:'settings'})
    })
  }

  if (!localStorage.getItem('lang')) localStorage.setItem('lang', 'de_de')
  // The phone has a visible arrangement control instead of desktop drag hints.
  for (const key of ['appTitleSystem', 'appTitleFavorites', 'appTitle1']) {
    if (!localStorage.getItem(key)) localStorage.setItem(key, 'hide')
  }

  function send(message) {
    if (!port) return false
    port.postMessage(JSON.stringify(message))
    return true
  }

  window.addEventListener('message', event => {
    if (event.source || event.data !== 'recasa-android' || !event.ports?.length || port) return
    port = event.ports[0]
    port.onmessage = event => {
      const response = JSON.parse(event.data)
      if (response.type === 'approval') {
        approvals.get(response.id)?.(response.allowed === true)
        return
      }
      if (response.type === 'storage') { window.phoneSettings.locationUpdate?.(response); return }
      if (response.type === 'closeFiles') { document.querySelector('.file-panel div.close-button')?.click(); return }
      if (response.type === 'directory') { window.phoneSettings.directory?.(response); return }
      if (response.type === 'transfer') { window.phoneSettings.transfer?.(response); return }
      if (response.type === 'openSettings') { window.phoneSettings.open(); return }
      if (response.error) {
        pending?.(false)
        return
      }
      if (response.type && response.type !== 'profile') return
      profile = response
      session()
      html.dataset.tileSize = profile.size
      html.dataset.storeShortcut = profile.shortcut ? 'on' : 'off'
      changed()
      if (response.saved) pending?.(true)
      updateStatus()
    }
    port.start()
  })

  function updateStatus() {
    const bad = ['offline','certificate','deferred'].includes(profile.status)
    const tls = profile.status === 'certificate', deferred = profile.status === 'deferred'
    const review = tls && !!profile.reviewCertificate
    html.toggleAttribute('data-phone-cert-blocked', tls)
    const key = [profile.status,review,profile.active].join('.')
    if (notice && notice.dataset.state !== key) { notice.remove(); notice = null }
    if (!bad) { notice?.remove(); notice = null; return }
    if (notice || !document.body) return
    notice = document.createElement('aside')
    notice.id = 'phone-offline'
    notice.dataset.state = key
    notice.setAttribute('role','status')
    notice.innerHTML = '<div><strong></strong><button class="mdi mdi-close" aria-label="Ausblenden"></button></div><p></p><div><button>Verbindung</button><button>Erneut versuchen</button></div>'
    $('strong', notice).textContent = deferred ? 'Verbindungswechsel pausiert' : tls ? 'Zertifikat nicht bestätigt' : 'NAS nicht erreichbar'
    $('p', notice).textContent = deferred ? 'Die aktuelle Ansicht bleibt geöffnet, bis du wechseln möchtest.' :
      review ? (profile.certificateSaved ? 'Das NAS-Zertifikat stimmt nicht mehr mit deiner Freigabe überein. Prüfe die Verbindung.' :
        'Prüfe den Fingerabdruck deines NAS, bevor du dich anmeldest.') :
      tls ? 'Prüfe die Serveradresse und das HTTPS-Zertifikat.' :
      profile.active === 'mobile' ? 'Prüfe die mobile Adresse und ob dein VPN verbunden ist.' :
        'Prüfe dein WLAN oder wähle die mobile Adresse.'
    const [hide, settings, retry] = $$('button', notice)
    if (deferred) retry.textContent = 'Wechseln'
    if (tls) hide.hidden = true
    if (review) retry.textContent = 'Zertifikat prüfen'
    hide.onclick = () => notice.remove()
    settings.onclick = () => window.phoneSettings.open()
    retry.onclick = () => send({type: review ? 'reviewCertificate' : 'retry'})
    document.body.append(notice)
  }

  // Delegate to the actual controls so the dashboard's discard checks still run.
  function back(child = false) {
    const order = $('#phone-order[open]')
    if (order) { order.close(); return true }
    const recovery = $('#phone-settings[open]')
    if (recovery) { recovery.close(); return true }
    if (notice?.isConnected && profile?.status !== 'certificate') { notice.remove(); return true }
    const frame = first('.app-iframe-close')
    if (frame) { frame.click(); return true }
    const modal = $$('.modal.is-active, .modal[role="dialog"], .dialog.modal').filter(visible).pop()
    const activeMenu = first('.app-menu-veil, .dropdown.is-active .dropdown-trigger', modal || document)
    if (activeMenu && !activeMenu.closest('.dropdown')?.querySelector('._settings-panel')) {
      activeMenu.click()
      return true
    }
    const detail = first('.app-sidebar .app-detial .modal-card-head .button', modal || document)
    if (detail) { detail.click(); return true }
    const files = window.phoneSettings.files
    if (files?.$el && visible(files.$el) && (!modal || modal.contains(files.$el))
        && window.phoneSettings.backInFiles(files)) return true
    if (modal) {
      const close = first('.phone-panel-close, .modal-card-head span.icon.close-button, .modal-card-head button.close-button:not(.ml-2,.docs-button), .modal-card-head button.delete, button.modal-close, .modal-close-container div.close-button', modal)
      if (close) close.click()
      else {
        // Never guess a confirm button by its appearance.
        document.dispatchEvent(new KeyboardEvent('keyup', { key: 'Escape', bubbles: true }))
      }
      return true
    }
    if (first('._settings-panel.is-searching') && window.phoneSettings.menu) {
      window.phoneSettings.menu.settingsQuery = ''
      return true
    }
    const settings = first('._settings-panel.is-in ._settings-back') || first('._settings-close')
    if (settings) { settings.click(); return true }
    const menu = first('.dropdown.is-active .dropdown-trigger')
    if (menu) { menu.click(); return true }
    const store = $('.app-store-tab .phone-panel-close')
    if (store) { store.click(); return true }
    if (child) return false
    if (location.hash && !/^#\/(login|welcome)?(\?|$)/.test(location.hash)) {
      location.hash = '#/'
      return true
    }
    if (first('.beta-tabbar [data-phone-tab="apps"].is-current')) {
      $('.beta-tabbar button').click()
      return true
    }
    return false
  }

  function appUrl(value) {
    if (!profile?.paired || !value) return value
    try {
      const url = new URL(value,location.href)
      const hosts = [new URL(profile.wifi).hostname, new URL(profile.mobile).hostname]
      if (hosts.includes(url.hostname) && hosts.includes(location.hostname) && ['http:','https:'].includes(url.protocol)) {
        url.hostname = location.hostname
        return url.href
      }
    } catch { }
    return value
  }

  const nativeOpen = window.open.bind(window)
  window.open = (value, target, features) => {
    if (!value) return nativeOpen(value, target, features)
    return nativeOpen(target === '_self' ? value : appUrl(value), target, features)
  }

  const approvals = new Map()
  let sequence = 0, store, sample, sent = 0
  function session() {
    if (!store || !profile) return
    const token = store.state.access_token || ''
    send({type:'session',token,files:!!store.getters.canReadModule?.('files'),owner:!!store.getters.canWrite})
    if (sample && token) send({type:'sample',values:sample})
  }
  window.phoneSettings = {
    bindStore(source) {
      store = source
      source.watch(s => [s.access_token,source.getters.canReadModule?.('files'),source.getters.canWrite],session,{immediate:true,deep:true})
    },
    metrics(values) {
      sample = values
      if (store?.state.access_token && Date.now()-sent>1500) {
        sent=Date.now()
        send({type:'sample',values})
      }
    },
    preview(path) {
      return /\.(jpe?g|png|gif|webp|bmp|heic|mp4|m4v|webm|mkv|mov|mp3|aac|ogg|flac|wav|m4a|opus|pdf)$/i.test(path)
        && send({type:'preview',path,token:store?.state.access_token})
    },
    approve(action) {
      const id=++sequence
      return new Promise(resolve=>{
        const timer=setTimeout(()=>done(false),60000)
        function done(allowed){ clearTimeout(timer); approvals.delete(id); resolve(allowed) }
        approvals.set(id,done)
        if (!send({type:'approve',action,id})) done(false)
      })
    },
    back, send, appUrl,
    loginError(err) {
      if (err?.response) return ''
      if (profile?.status === 'certificate') return 'Prüfe zuerst das Zertifikat deines NAS unter Verbindung.'
      if (err?.code === 'ECONNABORTED' || err?.message === 'Request aborted' || err?.code === 'ERR_NETWORK')
        return 'Die Verbindung zum NAS wurde unterbrochen. Prüfe die Adresse und versuche es erneut.'
      return ''
    },
    uploading() { return Boolean(this.files?.uploaderInstance?.isUploading?.()) },
    closeWindow() {
      if (this.uploading()) return 'upload'
      const store = $('.app-store-tab .phone-panel-close')
      if (store) { store.click(); return 'handled' }
      return 'close'
    },
    busy(explicit = false) {
      if (this.uploading() || first('.app-iframe-overlay,.modal.is-active,.terminal,textarea:focus,#phone-order[open]')) return true
      if (!explicit && (first('dialog[open],._settings-panel.is-in') || this.menu?.$refs.phoneNetwork?.dirty)) return true
      return $$('input[type="password"],input:focus').some(e =>
        !e.closest('.phone-prefs,._settings-search') && visible(e) && e.value.length)
    },
    save, changed,
    subscribe(listener) {
      subscribers.add(listener)
      listener(profile)
      return () => subscribers.delete(listener)
    },
    open() {
      if (notice?.isConnected && profile?.status !== 'certificate') notice.remove()
      const menu = this.menu
      if (!menu?.$refs.settingsDrop) { this.recover?.(); return }
      if (menu.$refs.settingsDrop.isActive) {
        menu.openSettingsCategory('connection')
        return
      }
      this.toConnection = true
      menu.toggleSettings()
    },
  }
})()

function forecastPosition() {
  const button=document.querySelector('[data-weather] .weather-now')
  if (button) document.documentElement.style.setProperty('--forecast-top',Math.max(4,button.getBoundingClientRect().bottom+6)+'px')
}
document.addEventListener('click',forecastPosition,true)
window.addEventListener('resize',forecastPosition)
document.addEventListener('scroll',forecastPosition,true)
