<!-- Shared storage strip. The NAS receives no device directory entries. -->
<template>
  <div v-if="volumes.length" class="phone-places" aria-label="Speicherorte">
    <div class="phone-volumes">
      <button type="button" :aria-current="!$device ? 'location' : null" @click="nas">
        <b-icon icon="nas" /><span>NAS</span>
      </button>
      <button v-for="disk in volumes" :key="disk.id" type="button" :data-device="disk.id"
        :aria-current="panel.device?.id === disk.id ? 'location' : null" @click="open(disk.id)">
        <b-icon :icon="disk.removable ? 'sd' : 'cellphone'" /><span>{{ disk.label }}</span>
      </button>
    </div>
    <div v-if="panel.device?.count" class="phone-paste">
      <span>{{ panel.device.count }} {{ panel.device.count === 1 ? 'Element' : 'Elemente' }} {{ panel.device.moving ? 'verschieben' : 'kopieren' }}</span>
      <button type="button" class="phone-clear" aria-label="Auswahl aufheben" @click="panel.deviceCommand('clear')"><b-icon icon="close" /></button>
    </div>
    <div v-else-if="count" class="phone-paste">
      <span>{{ count }} {{ count === 1 ? 'Element' : 'Elemente' }} {{ moving ? 'verschieben' : 'kopieren' }}</span>
      <button v-if="panel.canChangeHere" type="button" class="button is-rounded is-primary is-small" @click="paste">Einfügen</button>
      <span v-else>Nur Lesen</span>
      <button type="button" class="phone-clear" aria-label="Auswahl aufheben" @click="clear"><b-icon icon="close" /></button>
    </div>
  </div>
</template>

<script>
import events from '@/events/events'
const phone = window.phoneSettings
export default {
  name:'PhoneLocations',
  inject:['filePanel'],
  data() { return {drives:[], count:0, moving:false} },
  computed: {
    panel() { return this.filePanel },
    volumes() { return this.$device ? this.panel.device.drives : this.drives },
    operation() { return this.$store.state.operateObject },
  },
  watch: {
    operation(next) { if (next && this.count) this.clear() },
  },
  mounted() {
    if (this.$device) return
    this.unsubscribe = phone.subscribe(state => { this.drives = state?.devices || [] })
    phone.locationUpdate = this.update
    this.request('state')
  },
  beforeUnmount() {
    this.unsubscribe?.()
    if (phone.locationUpdate === this.update) phone.locationUpdate = null
  },
  methods: {
    nas() {
      if (this.$device) return this.panel.deviceCommand('nas')
      if (this.panel.isMobile) this.$EventBus.$emit(events.SHOW_FILES_SIDEBAR)
      else if (this.panel.currentPath) this.panel.getFileList(this.panel.currentPath)
    },
    request(action, extra = {}) {
      return phone.send({type:'storage', action, ...extra})
    },
    update(event) {
      this.count = event.count
      this.moving = event.moving
      if (event.clear) this.$store.commit('SET_OPERATE_OBJECT', null)
      if (event.reload && this.panel.currentPath) this.panel.getFileList(this.panel.currentPath)
    },
    clear() { this.request('clear') },
    open(id) {
      if (this.$device) return this.panel.device.id === id ? this.panel.reload() : this.panel.deviceCommand('disk', {id})
      const plan = this.operation
      const paths = ['move','copy'].includes(plan?.type) ? plan.item.map(item=>item.from) : []
      this.request('open', {id, paths, lang:this.$i18n.locale, moving:plan?.type === 'move', owner:!!this.$store.getters.canWrite,
        light:document.documentElement.dataset.theme === 'light',
        token:paths.length ? this.$store.state.access_token : ''})
    },
    paste() {
      if (!this.panel.canChangeHere || !this.count) return
      this.request('paste', {path:this.panel.currentPath, token:this.$store.state.access_token,
        owner:!!this.$store.getters.canWrite})
    },
  },
}
</script>

<style>
.phone-dir { color:inherit; border:0; background:none; padding:0; cursor:pointer; display:flex; align-items:center; }
.phone-dir .icon { font-size:1.45rem; }
.file-panel .phone-places {
  flex:none; margin:0; padding:6px 12px 8px; border-bottom:1px solid var(--casa-divider-soft);
  background:var(--casa-surface-head); font-family:inherit;
}
.phone-volumes, .phone-paste { display:flex; align-items:center; gap:4px; }
.phone-volumes { border-radius:14px; padding:3px; background:var(--casa-surface); overflow-x:auto; }
.phone-volumes button, .phone-paste .phone-clear {
  display:flex; align-items:center; justify-content:center; min-height:38px; gap:5px;
  color:var(--casa-text-secondary); border:0; background:transparent; cursor:pointer;
  font:inherit; font-size:.8rem; font-weight:550; white-space:nowrap; padding:0 10px;
}
.phone-volumes button { flex:1 0 auto; border-radius:11px; }
.phone-volumes button[aria-current] { color:white; background:var(--casa-accent); }
.phone-volumes .icon, .phone-paste .phone-clear .icon { font-size:18px; width:18px; }
.phone-paste { padding-top:6px; font-size:.85rem; }
.phone-paste > span:first-child { flex:1; text-align:left; }
@media(max-width:370px) {
  .file-panel .phone-places { padding-inline:6px; }
  .phone-volumes button { padding:0 5px; font-size:.76rem; gap:3px; }
  .phone-volumes button:first-child .icon { display:none; }
}
@media (max-width: 768px) {
  .file-panel .uploader-example > .modal-card-head { height:auto; flex:none; gap:5px 1px; }
  .file-panel .uploader-example > .modal-card-head > .is-flex:not(#bread-container) {
    max-width:100%; min-width:0; flex-wrap:wrap; justify-content:flex-end; row-gap:6px;
  }
}
</style>
