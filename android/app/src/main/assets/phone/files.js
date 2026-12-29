/* Give Android's document picker control of the destination. A Blob export
   stays in this page, with at most one acknowledged 64 KiB block in flight. */
(() => {
  'use strict'
  const phone = window.phoneSettings
  const pending = new Map()
  let serial = 0
  let folder

  // Keep the dashboard's uploader and conflict handling. Android supplies only
  // selected documents, with relative names acknowledged before the change event.
  function assignFolder(node, panel) {
    if (panel.device) return panel.uploaderInstance.assignBrowse(node, true)
    if (!node || node.querySelector('[data-phone-folder]')) return
    panel.uploaderInstance.assignBrowse(node, false, false, {
      accept:'application/x-recasa-folder', 'data-phone-folder':'true'
    })
    const input = node.querySelector('[data-phone-folder]')
    input.addEventListener('click', () => {
      folder = {input, panel, target:panel.currentPath, paths:[], ready:false}
    })
    input.addEventListener('cancel', () => { if (folder?.input === input) folder = null })
    input.addEventListener('change', event => {
      const request = folder
      folder = null
      const files = Array.from(input.files)
      if (!files.length) return
      if (request?.input !== input || !request.ready || panel.currentPath !== request.target ||
          !panel.canChangeHere || files.length !== request.paths.length ||
          files.some((file,i)=>file.name !== request.paths[i].split('/').pop())) {
        event.stopImmediatePropagation()
        input.value = ''
        panel.$buefy.toast.open({ message:'Ordner konnte nicht sicher zugeordnet werden.', type:'is-warning', position:'is-bottom' })
        return
      }
      files.forEach((file,i)=>{ file.relativePath = request.paths[i] })
    }, true)
  }

  function directory({step, paths, start, last}) {
    const respond = step => phone.send({type:'directory',step})
    if (!folder || !folder.panel.canChangeHere || folder.panel.currentPath !== folder.target)
      return respond('cancel')
    if (step === 'ask') return respond('pick')
    if (step !== 'paths' || start !== folder.paths.length || !Array.isArray(paths))
      return respond('cancel')
    folder.paths.push(...paths)
    if (last) {
      folder.ready = true
      respond('ready')
    }
  }

  function saveFile(value, name) {
    if (!value) return false
    const url = new URL(value, location.href)
    const id = String(++serial)
    if (url.protocol === 'blob:' || url.protocol === 'data:') {
      // Read the reference before a caller revokes its object URL.
      const resource = fetch(url.href).then(result => result.blob()).catch(() => null)
      if (!phone.send({type:'blob', id, name:name || 'Export'})) return false
      pending.set(id, { resource, offset:0 })
      return true
    }
    if (!['http:', 'https:'].includes(url.protocol) || url.origin !== location.origin) return false
    return phone.send({type:'download', id, url:url.href, name:name || 'Download'})
  }

  async function transfer({id, action}) {
    const job = pending.get(id)
    if (!job) return
    if (action !== 'read') {
      pending.delete(id)
      return
    }
    try {
      const file = await job.resource
      if (pending.get(id) !== job) return
      if (!file) throw new Error()
      const part = new Uint8Array(await file.slice(job.offset, job.offset + 65536).arrayBuffer())
      let text = ''
      for (let n = 0; n < part.length; n += 4096) text += String.fromCharCode(...part.subarray(n, n + 4096))
      job.offset += part.length
      phone.send({type:'block', id, bytes:btoa(text), last:job.offset >= file.size, total:file.size})
    } catch { phone.send({type:'failed', id}) }
  }

  function intercept(link) {
    return link && link.hasAttribute('download') && link.href && saveFile(link.href, link.download)
  }
  // FileSaver also dispatches clicks on detached links, outside the document.
  const link = HTMLAnchorElement.prototype, click = link.click, dispatch = link.dispatchEvent
  link.click = function() { if (!intercept(this)) return click.call(this) }
  link.dispatchEvent = function(event) {
    if (event.type === 'click' && intercept(this)) return false
    return dispatch.call(this, event)
  }
  document.addEventListener('click', event => {
    if (!event.defaultPrevented && intercept(event.target.closest?.('a[download]'))) {
      event.preventDefault()
      event.stopImmediatePropagation()
    }
  }, true)
  Object.assign(phone, {saveFile, transfer, assignFolder, directory})
})()
