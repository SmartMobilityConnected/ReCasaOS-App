<script>
// Render the original FilePanel, including its toolbar, breadcrumb, selection,
// sort, grid and list. Only its data source and filesystem actions are local.
import FilePanel from '@/components/filebrowser/FilePanel.vue'

const names = items => (Array.isArray(items) ? items : [items]).map(item => item.path)

export default {
  ...FilePanel,
  name: 'PhoneBrowser',
  data() {
    return {
      ...FilePanel.data.call(this),
      currentPath: '/', rootPath: '/', device:{drives:[],root:'',revision:0},
      sizeSerial: 0, sizeRequest: null,
      uploaderInstance:{
        assignBrowse(node, folder) {
          if (!node || node.dataset.picker) return
          node.dataset.picker = 'true'
          node.addEventListener('click', () => this.pick(folder))
        },
        pick:folder => this.deviceCommand(folder ? 'importTree' : 'importFiles'),
      },
    }
  },
  computed: {
    ...FilePanel.computed,
    isAccount() { return true },
    containerClass() { return 'file-panel full-screen device-files' },
    canChangeHere() { return !!this.device.ready && !this.device.readOnly },
  },
  watch: {},
  created() {
    this.$store.commit('SET_CURRENT_PATH', '/')
    this.$store.commit('SET_IS_VIEW_GRID', localStorage.getItem('device-grid') !== 'false')
  },
  mounted() {
    this.isSideBarOpen = !this.isMobile
    window.phoneDisk.onmessage = ({data}) => this.receiveDevice(JSON.parse(data))
    this.deviceCommand('ready')
  },
  unmounted() { window.phoneDisk.close() },
  methods: {
    ...FilePanel.methods,
    deviceCommand(action, extra={}) {
      window.phoneDisk.postMessage(JSON.stringify({action,revision:this.device.revision,...extra}))
    },
    measureFolder(path, signal) {
      return new Promise(resolve => {
        const id = ++this.sizeSerial
        const cancel = () => {
          this.deviceCommand('cancelSize', {id})
          finish(null)
        }
        const finish = bytes => {
          signal.removeEventListener('abort', cancel)
          this.sizeRequest = null
          resolve(bytes)
        }
        signal.addEventListener('abort', cancel)
        this.sizeRequest = {id, finish}
        this.deviceCommand('folderSize', {path, id})
      })
    },
    receiveDevice(data) {
      if (data.type === 'back') {
        const details = document.querySelector('.phone-details .close-button')
        const menu = document.querySelector('.dropdown.is-active .dropdown-trigger')
        if (details) details.click()
        else if (menu) menu.click()
        else window.phoneSettings.backInFiles(this)
        return
      }
      if (data.type === 'folderSize') {
        if (data.revision === this.device.revision && this.sizeRequest?.id === data.id)
          this.sizeRequest.finish(data.bytes)
        return
      }
      if (data.type !== 'listing') return
      if (data.revision !== this.device.revision) {
        this.sizeRequest?.finish(null)
        document.querySelector('.phone-details .close-button')?.click()
      }
      const changed = this.currentPath !== data.path || this.device.id !== data.id
      this.clearSelection()
      this.device = data
      this.currentPath = data.path
      this.$store.commit('SET_CURRENT_PATH',data.path)
      this.hasPasteData = data.count > 0
      this.isLoading = !!data.loading
      this.errorMsg = data.error || ''
      this.isEmpty = !data.error
      this.space = data.total > 0 ? {
        text:this.$t('{free} free of {total}', {free:this.renderSize(data.free),total:this.renderSize(data.total)}),
        title:this.$t('{used} used', {used:this.renderSize(data.total-data.free)}),
      } : null
      if (changed) {
        this.$nextTick(() => document.getElementById('select-container')?.scrollTo(0,0))
        try { this.$store.commit('SET_SHORTCUT_DATA', JSON.parse(localStorage.getItem('stars:'+data.driveKey) || '[]')) }
        catch { this.$store.commit('SET_SHORTCUT_DATA',[]) }
      }
      this.allListData = (data.items || []).map(item => ({
        ...item, isSelected:false, extensions:null, date:new Date(item.modified || 0).toISOString(),
      }))
      this.updateVisibleList()
      this.handelListChange(this.listData)
    },
    changeView() {
      FilePanel.methods.changeView.call(this)
      localStorage.setItem('device-grid',String(this.isViewGird))
    },
    stars(items) {
      this.$store.commit('SET_SHORTCUT_DATA',items)
      localStorage.setItem('stars:'+this.device.driveKey, JSON.stringify(items))
    },
    openStar(star) {
      if (star.type === 'folder') this.getFileList(star.path)
      else this.deviceCommand('view',{path:star.path})
    },
    getFileList(path) { this.deviceCommand('open',{path}) },
    reload() { this.deviceCommand('reload') },
    showNewFileModal() { this.deviceCommand('newFile') },
    showNewFolderModal() { this.deviceCommand('folder') },
    showRenameModal(item) { this.deviceCommand('rename',{path:item.path}) },
    showChecksumModal(item) { this.deviceCommand('checksum',{path:item.path}) },
    showDetailModal(item) { this.deviceCommand('view',{path:item.path}) },
    confirmDelete(items) { this.deviceCommand('remove',{paths:names(items)}) },
    operate(type,items) { this.deviceCommand(type,{paths:names(items)}) },
    paste() { this.deviceCommand('paste') },
    downloadFile(items) { this.deviceCommand('export',{paths:names(items)}) },
  },
}
</script>
