<template>
  <div class="_settings-card phone-prefs" :data-phone-group="kind" :data-ready="state ? 'yes' : null">
    <p v-if="!login" class="_settings-group">
      {{ kind === 'display' ? 'Startseite auf diesem Gerät' : kind === 'lock' ? 'App-Sicherheit' : kind === 'updates' ? 'Android-App' : 'Zugang zum NAS' }}
    </p>
    <div v-if="kind === 'display'" class="_settings-section">
      <div class="_row phone-row" :class="{ 'is-out': out('phoneTiles') }">
        <div class="phone-line"><b-icon icon="view-grid-outline" /><span>Kachelgröße</span></div>
        <div class="phone-choice" role="radiogroup" aria-label="Kachelgröße">
          <label v-for="(label, value) in sizes" :key="value">
            <input type="radio" name="size" :value="value" :checked="state?.size === value"
              :disabled="!state || saving" @change="changeLayout({size:value})"><span>{{ label }}</span>
          </label>
        </div>
      </div>
      <button v-if="grid" type="button" class="_row phone-row phone-line phone-order-action"
        :class="{ 'is-out': out('phoneOrder') }" @click="arrange">
        <b-icon icon="order-bool-ascending-variant" /><span>Kacheln anordnen</span><b-icon icon="chevron-right" />
      </button>
      <label v-if="$store.getters.canWrite" class="_row phone-row phone-line"
        :class="{ 'is-out': out('phoneShortcut') }">
        <b-icon icon="storefront-outline" /><span>App-Store in der Fußleiste</span>
        <input type="checkbox" role="switch" name="shortcut" :checked="state?.shortcut"
          :disabled="!state || saving" @change="toggleTab('appstore')">
      </label>
      <div class="_row phone-row" :class="{'is-out':out('phoneOrder')}">
        <div class="phone-line"><b-icon icon="dock-bottom" /><span>Navigation anpassen</span></div>
        <div v-for="(key,index) in navList" :key="key" class="phone-line phone-nav">
          <label><input type="checkbox" :checked="nav.includes(key)" :disabled="saving || key==='settings'"
            @change="toggleTab(key)"> {{ navNames[key] }}</label>
          <button type="button" aria-label="Nach links" :disabled="saving || !index || !nav.includes(key)" @click="shift(index,-1)">←</button>
          <button type="button" aria-label="Nach rechts" :disabled="saving || index>=nav.length-1" @click="shift(index,1)">→</button>
        </div>
        <button type="button" class="button is-small is-rounded" @click="changeLayout({tabs:Object.keys(navNames),shortcut:true})">Zurücksetzen</button>
      </div>
      <button class="_row phone-row phone-line" :class="{'is-out':out('phoneOrder')}" @click="command('widgets')">
        <b-icon icon="widgets-outline"/><span>Android-Widgets<small>System und Netzwerk auf dem Startbildschirm</small></span><b-icon icon="chevron-right"/>
      </button>
    </div>
    <div v-else-if="kind === 'updates'" class="_settings-section">
      <div class="_row phone-row phone-update" :class="{ 'is-out': out('phoneUpdate') }">
        <div class="phone-line">
          <b-icon icon="cellphone-arrow-down" />
          <span>ReCasaOS für Android<small>Installiert · {{ state?.version || '–' }}</small></span>
        </div>
        <p :class="update.phase === 'error' ? 'phone-error' : 'phone-hint'" role="status" aria-live="polite">{{ updateText }}</p>
        <progress v-if="update.phase === 'loading'" :value="update.percent >= 0 ? update.percent : undefined"
          max="100" aria-label="Download der Android-App" />
        <div class="phone-update-actions">
          <button type="button" class="button is-rounded is-primary" data-app-update
            :disabled="!state || ['checking','verifying'].includes(update.phase)" @click="updateAction">
            {{ updateLabel }}
          </button>
          <button v-if="['available','ready'].includes(update.phase)" type="button"
            class="button is-rounded" @click="command('checkUpdate')">Erneut prüfen</button>
        </div>
      </div>
    </div>
    <div v-else-if="kind === 'lock'" class="_settings-section">
      <button type="button" class="_row phone-row phone-line" :class="{'is-out':out('phoneLock')}" @click="command('guard')">
        <b-icon icon="fingerprint"/><span>Kritische Aktionen<small>Biometrie · {{ state?.guard ? 'Aktiv' : 'Aus' }}</small></span><b-icon icon="chevron-right"/>
      </button>
      <button type="button" class="_row phone-row phone-line" :class="{'is-out':out('phoneLock')}" @click="command('documents')">
        <b-icon icon="folder-outline"/><span>Android-Dateizugriff<small>{{ state?.documents ? 'Aktiv' : 'Aus' }} · Dateien in anderen Apps öffnen und speichern</small></span><b-icon icon="chevron-right"/>
      </button>
      <button type="button" class="_row phone-row phone-line phone-lock"
        :class="{ 'is-out': out('phoneLock') }" :disabled="!state" @click="command('lockSettings')">
        <b-icon icon="lock-outline" />
        <span>Kennwortsperre<small>{{ lockText }}</small></span><b-icon icon="chevron-right" />
      </button>
      <button type="button" class="_row phone-row phone-line phone-lock-now"
        :class="{ 'is-out': !state?.lock || out('phoneNow') }" :hidden="!state?.lock" @click="command('lockNow')">
        <b-icon icon="lock-clock" /><span>Jetzt sperren</span><b-icon icon="chevron-right" />
      </button>
    </div>
    <div v-else class="_settings-section">
      <button type="button" class="_row phone-row phone-line" :class="{'is-out':out('phoneConnection')}" @click="command('servers')">
        <b-icon icon="server"/><span>NAS verwalten<small>{{ state?.serverName || 'Server hinzufügen oder wechseln' }}</small></span><b-icon icon="chevron-right"/>
      </button>
      <button v-if="!login" type="button" class="_row phone-row phone-line" :class="{'is-out':out('phoneConnection')}" @click="command('manager')">
        <b-icon icon="swap-vertical"/><span>Übertragungen</span><b-icon icon="chevron-right"/>
      </button>
      <form class="phone-connect" :class="{ 'is-out': out('phoneConnection') }" novalidate @submit.prevent="save">
        <div class="phone-row">
          <div class="phone-line">
            <b-icon icon="swap-horizontal" /><span>Netzwahl</span>
            <small class="phone-active" :data-state="status" role="status">{{ statusText }}</small>
          </div>
          <div class="phone-choice phone-network" role="radiogroup" aria-label="Verbindungsmodus">
            <label v-for="(label, value) in modes" :key="value">
              <input v-model="mode" :disabled="!state || saving" type="radio" name="mode" :value="value"><span>{{ label }}</span>
            </label>
          </div>
          <p class="phone-hint">{{ hint }}</p>
          <label class="phone-field"><span class="phone-line"><b-icon icon="wifi" /><span>WLAN</span></span>
            <input ref="wifi" v-model="wifi" aria-label="WLAN-Adresse" name="wifi" inputmode="url"
              autocomplete="off" spellcheck="false" autocapitalize="off" :disabled="!state || saving">
          </label>
          <label class="phone-field"><span class="phone-line"><b-icon icon="signal-cellular-3" /><span>Mobile Daten</span></span>
            <input ref="mobile" v-model="mobile" aria-label="Adresse für mobile Daten" name="mobile" inputmode="url"
              autocomplete="off" spellcheck="false" autocapitalize="off" :disabled="!state || saving">
          </label>
          <p v-if="insecure" class="phone-hint phone-warning">Bei HTTP wird die Verbindung unverschlüsselt übertragen.</p>
          <button v-if="state?.certificateSaved || state?.reviewCertificate" type="button"
            class="phone-line phone-row phone-trust" :disabled="saving || dirty" @click="command('reviewCertificate')">
            <b-icon icon="shield-check-outline" />
            <span>{{ state.certificateSaved ? 'Gespeichertes Zertifikat' : 'Zertifikat prüfen' }}
              <small>Aktive HTTPS-Adresse · SHA-256</small></span><b-icon icon="chevron-right" />
          </button>
          <label v-if="mode === 'auto'" class="phone-line phone-fallback">
            <b-icon icon="wifi-alert" /><span>Bei WLAN-Problemen mobile Adresse nutzen</span>
            <input v-model="fallback" type="checkbox" role="switch" name="fallback" :disabled="!state || saving">
          </label>
        </div>
        <p v-if="error" class="phone-error" role="alert">{{ error }}</p>
        <div class="phone-footer">
          <button type="button" class="button is-rounded phone-cancel" :disabled="saving" @click="cancel">
            {{ login ? 'Abbrechen' : 'Verwerfen' }}
          </button>
          <button type="submit" class="button is-rounded is-primary phone-save" :disabled="!state || saving">
            {{ saving ? 'Speichere …' : saved ? 'Gespeichert' : 'Speichern' }}
          </button>
        </div>
      </form>
    </div>
    <p v-if="kind !== 'connection' && error" class="phone-error" role="alert">{{ error }}</p>
  </div>
</template>

<script>
const phone = window.phoneSettings
const strip = s => s.replace(/\/$/, '')
export default {
  name: 'PhonePreferences',
  props: {
    kind: { type:String, required:true },
    login: Boolean,
    matches: Set,
  },
  emits: ['close'],
  data() {
    return {
      state: null, error: '', saving: false, saved: false, grid: false,
      wifi: '', mobile: '', mode: 'auto', fallback: false,
      navNames:{home:'Start',apps:'Apps',files:'Dateien',appstore:'App-Store',settings:'Einstellungen'},
      sizes: {small:'Klein',normal:'Standard',large:'Groß'},
      modes: {auto:'Automatisch',wifi:'WLAN',mobile:'Mobil'},
    }
  },
  computed: {
    nav() { return (this.state?.tabs || Object.keys(this.navNames)).filter(k=> k!=='appstore'||this.state?.shortcut) },
    navList() { return [...this.nav,...Object.keys(this.navNames).filter(k=>!this.nav.includes(k))] },
    update() { return this.state?.update || {} },
    updateText() {
      const { phase, version, percent, message, personal } = this.update
      const source = personal ? 'dem NAS' : 'GitHub'
      switch (phase) {
        case 'checking': return 'Suche auf GitHub …'
        case 'current': return 'Deine App ist auf dem neuesten Stand.'
        case 'available': return 'Version ' + version + ' ist verfügbar. Download von ' + source + '.'
        case 'loading': return 'Lade ' + version + ' von ' + source + (percent >= 0 ? ' · ' + percent + ' %' : ' …')
        case 'verifying': return 'Prüfe die App und ihre Signatur …'
        case 'ready': return message || 'Version ' + version + ' ist geprüft. Android fragt vor der Installation nach.'
        case 'error': return message || 'Die Suche ist fehlgeschlagen. Versuche es erneut.'
        default: return 'Auf GitHub nach neuen Versionen einschließlich Betas suchen.'
      }
    },
    updateLabel() {
      return ({checking:'Suche läuft …',available:'Update herunterladen',loading:'Abbrechen',
        verifying:'Prüfung läuft …',ready:'Jetzt installieren'})[this.update.phase] || 'Auf GitHub prüfen'
    },
    status() { return this.state?.status || 'checking' },
    statusText() {
      if (this.status === 'checking') return 'Verbinde …'
      if (this.status === 'deferred') return 'Pausiert'
      if (this.status === 'certificate') return 'Zertifikat prüfen'
      if (this.status === 'offline') return 'Offline'
      return this.state?.active === 'mobile' ? 'Mobil aktiv' : 'WLAN aktiv'
    },
    hint() {
      if (this.mode === 'wifi') return 'Die App verwendet immer die WLAN-Adresse.'
      if (this.mode === 'mobile') return 'Die mobile Adresse gilt auch im WLAN, etwa für Tailscale.'
      return 'Die App wechselt mit deinem Netz automatisch die Adresse.'
    },
    insecure() { return [this.wifi,this.mobile].some(value=>/^http:\/\//i.test(value.trim())) },
    lockText() {
      if (!this.state?.lock) return 'Aus · Biometrie optional'
      const delay = this.state.lockMinutes || 0
      return (this.state.biometric ? 'Kennwort und Biometrie' : 'Kennwort aktiv') +
        (delay ? ' · nach '+delay+' Min.' : ' · sofort')
    },
    dirty() {
      if (!this.state || this.kind !== 'connection') return false
      return this.wifi !== strip(this.state.wifi) || this.mobile !== strip(this.state.mobile) ||
        this.mode !== this.state.mode || this.fallback !== !!this.state.fallback
    },
  },
  watch: {
    dirty(value) { if (value) this.saved = false },
  },
  mounted() {
    this.unsubscribe = phone.subscribe(state => {
      const keep = this.dirty && !this.saving
      this.state = state
      this.grid = !!phone.hasGrid?.()
      if (state && !keep && !this.saving) this.reset()
    })
  },
  beforeUnmount() { this.unsubscribe?.() },
  methods: {
    shift(i,d) {
      const tabs=[...this.nav]
      tabs.splice(i+d,0,...tabs.splice(i,1))
      this.changeLayout({tabs})
    },
    toggleTab(key) {
      const tabs=this.nav.includes(key)?this.nav.filter(k=>k!==key):[...this.nav,key]
      this.changeLayout({tabs,shortcut:tabs.includes('appstore')})
    },
    out(id) { return this.matches && !this.matches.has(id) },
    arrange() { phone.arrange() },
    command(type) { phone.send({type}) },
    updateAction() {
      const type = ({available:'downloadUpdate',loading:'cancelUpdate',ready:'installUpdate'})[this.update.phase] || 'checkUpdate'
      if (type === 'downloadUpdate' && this.update.personal)
        phone.send({type, token:this.$store.state.access_token})
      else this.command(type)
    },
    reset() {
      if (!this.state) return
      this.mode = this.state.mode
      this.wifi = strip(this.state.wifi)
      this.mobile = strip(this.state.mobile)
      this.fallback = !!this.state.fallback
      this.error = ''
      this.saved = false
    },
    cancel() {
      this.reset()
      if (this.login) this.$emit('close')
    },
    async changeLayout(options) {
      this.saving = true
      this.error = ''
      try { await phone.save(options) }
      catch { this.error = 'Die Änderung konnte nicht gespeichert werden.' }
      finally { this.saving = false }
    },
    async save() {
      if (!this.state || this.saving) return
      const changes = {mode:this.mode, fallback:this.fallback}
      for (const key of ['wifi','mobile']) {
        const value = this[key].trim()
        try {
          const url = new URL(value.includes('://') ? value : 'https://' + value)
          if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password ||
              url.search || (url.hash && !url.hash.startsWith('#/')) || url.port === '0' ||
              !['/', '/index.html'].includes(url.pathname) || !url.hostname || !value || value.includes('\\')) throw new Error()
          changes[key] = url.origin
        } catch {
          this.error = 'Gib eine Serveradresse ohne Pfad und Zugangsdaten ein.'
          this.$refs[key].focus()
          return
        }
      }
      this.saving = true
      this.error = ''
      try {
        await phone.save(changes)
        this.reset()
        this.saved = true
        if (this.login) this.$emit('close')
      } catch {
        this.error = 'Bitte prüfe die beiden Serveradressen.'
      } finally { this.saving = false }
    },
  },
}
</script>

<style>
.phone-prefs, #phone-settings {
  --p-accent: var(--casa-accent, #2979ff);
  --p-muted: var(--casa-text-secondary,#adb0b9);
  --p-ink: var(--casa-text,#f4f4f6);
  --p-surface: var(--casa-surface,#1f2023);
  --p-card: var(--casa-surface-head,#292a2f);
  --p-divider: var(--casa-divider,#3b3d43);
  --p-input: rgba(0,0,0,.24);
  --p-segment: rgba(0,0,0,.25);
  color:var(--p-ink); min-width:0; text-align:left; white-space:normal;
}
html[data-theme="light"] .phone-prefs, html[data-theme="light"] #phone-settings {
  --p-input:#fff; --p-card:#f5f6f8; --p-segment:#e5e8ec;
}
.phone-prefs .phone-row, .phone-prefs .phone-footer {
  display:block; width:100%; padding:.75rem; margin:0; font:inherit; font-size:.875rem;
  color:var(--p-ink); background:transparent; line-height:1.35; text-align:left; white-space:normal;
}
.phone-prefs [hidden] { display:none !important; }
.phone-prefs button.phone-row { cursor:pointer; border:0; }
.phone-prefs button.phone-row + .phone-row { border-top: 1px solid var(--casa-divider-soft); }
.phone-prefs .phone-line, .phone-prefs .phone-footer {
  display:flex; align-items:center; gap:.625rem; min-height:28px;
}
.phone-prefs .phone-line > span:not(.icon) { flex:1; min-width:0; overflow-wrap:anywhere; }
.phone-prefs .phone-line > .icon:first-child {
  color:var(--p-accent); font-size:1.125rem; background:var(--casa-hover-tint);
  width:28px; height:28px; flex:none; border-radius:8px;
}
.phone-prefs .phone-line .icon:last-child { color:var(--p-muted); font-size:1.25rem; }
.phone-prefs small, .phone-prefs .phone-hint, .phone-prefs .phone-error {
  display:block; font-size:.795rem; color:var(--p-muted); line-height:1.38;
}
.phone-prefs .phone-hint { margin:.625rem 0 0; }
.phone-prefs .phone-update { display:block; min-width:0; }
.phone-update .phone-error { margin:.625rem 0 0; }
.phone-update progress { display:block; width:100%; height:.45rem; accent-color:var(--p-accent); margin-top:.75rem; }
.phone-update-actions { display:flex; flex-wrap:wrap; gap:.625rem; margin-top:.825rem; }
.phone-update-actions .button { min-height:42px; height:auto; white-space:normal; font-size:.84rem; max-width:100%; }
.phone-prefs .phone-error { color:var(--casa-danger,#e36668); margin:.4rem .8rem; }
.phone-prefs .phone-warning { color:var(--casa-warning,#d79514); }
.phone-prefs .phone-active { display:inline-flex; align-items:center; gap:5px; }
.phone-active::before { content:''; width:7px; height:7px; background:#35c78a; border-radius:50%; }
.phone-active:is([data-state="offline"],[data-state="certificate"],[data-state="deferred"])::before { background:#e47068; }
.phone-active[data-state="checking"]::before { background:var(--p-muted); }
.phone-prefs .phone-choice {
  display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); gap:3px; margin-top:.625rem;
  background:var(--p-segment); border-radius:13px; padding:3px;
}
.phone-prefs .phone-network { grid-template-columns:1.45fr 1fr 1fr; }
.phone-prefs .phone-choice label { position:relative; min-width:0; }
.phone-prefs .phone-choice input { width:100%; height:100%; position:absolute; inset:0; opacity:0; margin:0; cursor:pointer; }
.phone-prefs .phone-choice span {
  display:flex; justify-content:center; align-items:center; font-size:clamp(.746rem,3.55vw,.84rem);
  font-weight:550; color:var(--p-muted); border-radius:10px; min-height:38px; text-align:center;
}
.phone-prefs .phone-choice input:checked + span { background:var(--p-accent); color:#fff; }
.phone-prefs .phone-choice input:focus-visible + span { outline:2px solid var(--p-ink); }
.phone-prefs .phone-field { display:block; margin-top:1rem; }
.phone-prefs .phone-field input {
  display:block; width:100%; border:1px solid var(--p-divider); background:var(--p-input);
  border-radius:11px; height:44px; padding:0 .7rem; margin-top:.375rem;
  font-family:inherit; color:var(--p-ink); font-size:.925rem;
}
.phone-prefs .phone-field input:focus { outline:2px solid var(--p-accent); outline-offset:-2px; }
.phone-prefs .phone-fallback { border-top:1px solid var(--p-divider); margin-top:1rem; padding-top:.85rem; }
.phone-prefs .phone-trust { margin-top:.7rem; padding-inline:0; }
.phone-prefs input[role="switch"] {
  appearance:none; display:flex; align-items:center; flex:none; width:42px; height:24px;
  border:0; border-radius:18px; margin:0; padding:3px; background:#80858c; cursor:pointer;
}
.phone-prefs input[role="switch"]::before {
  content:''; width:18px; height:18px; background:#fff; border-radius:50%; transition:transform .18s ease;
}
.phone-prefs input[role="switch"]:checked { background:var(--p-accent); }
.phone-prefs input[role="switch"]:checked::before { transform:translateX(18px); }
.phone-prefs .phone-footer { border-top:1px solid var(--p-divider); justify-content:flex-end; padding:.75rem; }
.phone-prefs .phone-footer button { height:40px; font-size:.85rem; min-width:0; padding:0 .9rem; }
.phone-prefs .phone-footer .phone-cancel { background:var(--p-card); color:var(--p-ink); border-color:var(--p-divider); }
#phone-settings {
  border:0; margin:auto; padding:0; background:var(--p-surface); border-radius:18px; max-height:100%;
  width:min(440px,calc(100vw - 24px)); max-width:100%;
}
#phone-settings::backdrop { background:rgba(0,0,0,.65); }
#phone-settings header {
  display:flex; align-items:center; justify-content:space-between; gap:.65rem; position:sticky; top:0; z-index:1;
  background:var(--p-card); padding:.45rem .65rem .45rem 1rem; border-bottom:1px solid var(--p-divider);
}
#phone-settings h2 { font-size:1.125rem; font-weight:650; color:var(--p-ink); }
#phone-settings header button {
  width:44px; height:44px; display:grid; place-items:center; background:none; padding:0;
  color:var(--p-muted); font-size:24px;
}
#phone-settings ._settings-section { background:var(--p-surface); border:0; border-radius:0; }
#phone-settings .phone-row { padding:1rem; }
@media (max-height:490px) {
  #phone-settings header { padding-block:0; }
}
</style>
