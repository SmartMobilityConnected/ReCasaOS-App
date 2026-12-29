<!-- Shared storage strip. The NAS receives no device directory entries. -->
<template>
  <div v-if="sidebar && volumes.length" aria-label="Speicherorte">
    <div class="phone-volumes">
      <button v-if="$device" type="button" :aria-current="!$device ? 'location' : null" @click="nas">
        <b-icon icon="nas" /><span>NAS</span>
      </button>
      <button v-for="disk in volumes" :key="disk.id" type="button" :data-device="disk.id"
        :aria-current="panel.device?.id === disk.id ? 'location' : null" @click="open(disk.id)">
        <b-icon :icon="disk.removable ? 'sd' : 'cellphone'" /><span>{{ disk.label }}</span>
      </button>
    </div>
    <template v-if="$device">
      <button class="phone-dir" @click="panel.isSideBarOpen=false;panel.getFileList('/')"><b-icon icon="home-outline" /> {{ panel.device.root }}</button>
      <button class="phone-dir" @click="panel.isSideBarOpen=false;panel.reload()"><b-icon icon="refresh" /> {{ $t('Refresh') }}</button>
      <button class="phone-dir" @click="panel.isSideBarOpen=false;panel.deviceCommand('access')"><b-icon icon="folder-key-outline" /> Speicherzugriff</button>
      <button class="phone-dir" v-for="star in $store.state.shortcutData" :key="star.path" @click="panel.isSideBarOpen=false;panel.openStar(star)"><b-icon icon="star" /> {{ star.name }}</button>
    </template>
    <button class="phone-dir" @click="manager"><b-icon icon="swap-vertical" /> Übertragungen</button>
  </div>
  <div v-else-if="!sidebar && (panel.device?.count || count)" class="phone-places">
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
  props:{sidebar:Boolean},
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
    if(this.sidebar) return
    phone.locationUpdate = this.update
    this.request('state')
  },
  beforeUnmount() {
    this.unsubscribe?.()
    if (phone.locationUpdate === this.update) phone.locationUpdate = null
  },
  methods: {
    manager() {
      if(this.panel.isMobile) this.panel.isSideBarOpen=false
      if(this.$device) this.panel.deviceCommand('manager')
      else phone.send({type:'manager'})
    },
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
      if(this.panel.isMobile) this.panel.isSideBarOpen=false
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
.phone-volumes { flex-direction:column; align-items:stretch; }
.phone-volumes button, .mounted-section .phone-dir, .phone-paste .phone-clear {
  display:flex; align-items:center; gap:12px; min-height:46px; background:transparent;
  border:0; color:inherit; border-radius:6px; font:inherit; padding:6px 12px; cursor:pointer;
}
.mounted-section .phone-dir { width:100%; overflow-wrap:anywhere; }
.phone-volumes button[aria-current] { background:color-mix(in srgb,var(--casa-accent) 25%,transparent); }
.phone-volumes .icon, .mounted-section .phone-dir .icon { color:var(--casa-accent); font-size:21px; }
.phone-paste { font-size:.85rem; }
.phone-paste > span:first-child { flex:1; text-align:left; }
@media (max-width: 768px) {
  .file-panel .uploader-example > .modal-card-head { height:auto; flex:none; gap:5px 1px; }
  .file-panel .uploader-example > .modal-card-head > .is-flex:not(#bread-container) {
    max-width:100%; min-width:0; flex-wrap:wrap; justify-content:flex-end; row-gap:6px;
  }
}
</style>
