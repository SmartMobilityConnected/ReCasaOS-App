/* Local phone order. The server continues to own groups, rights and favorites. */
(() => {
  'use strict'
  const phone = window.phoneSettings
  const labels = { system: 'System', favorites: 'Favoriten', apps: 'Apps' }
  let grid, editor, source, edits, section, reset, owner
  const keyOf = vm => 'recasa.order.' + (vm.$store.state.user?.id ?? vm.$store.state.user?.username ?? 'current')
  function read(vm) {
    try {
      const parsed = JSON.parse(localStorage.getItem(keyOf(vm)))
      return Object.fromEntries(Object.keys(labels).filter(k => Array.isArray(parsed?.[k]))
        .map(k => [k, parsed[k].filter(value => typeof value === 'string')]))
    } catch { return {} }
  }

  function sorted(items, order) {
    if (!order?.length) return items
    const positions = new Map(order.map((name, i) => [name, i]))
    const at = item => positions.get(item.name ?? item.key) ?? positions.size
    return [...items].sort((a, b) => at(a) - at(b))
  }

  function button(text, cls, action) {
    const b = document.createElement('button')
    b.type = 'button'
    b.textContent = text
    b.className = cls
    b.onclick = action
    return b
  }

  function close() { editor?.close() }

  function commit() {
    if (owner !== grid || !grid) { close(); return }
    const result = reset ? {} : { ...grid.phoneOrder }
    let switchSort = false
    for (const id of Object.keys(edits)) {
      if (!edits[id].length) continue
      const next = edits[id].map(item => item.key)
      const before = sorted(source[id], reset ? [] : grid.phoneOrder[id])
      if (before.every((item,i) => item.key === next[i])) continue
      // An absent app (hidden by the user or currently unavailable) keeps a place.
      const absent = (result[id] || []).filter(key => !next.includes(key))
      result[id] = [...next, ...absent]
      switchSort ||= id === 'apps'
    }
    try {
      localStorage.setItem(keyOf(grid), JSON.stringify(result))
    } catch {
      editor.querySelector('p').textContent = 'Die Anordnung konnte nicht gespeichert werden.'
      return
    }
    grid.phoneOrder = result
    if (switchSort && grid.sortedView) grid.sort = 'custom'
    close()
  }

  function render(focus = -1, control = 'grip') {
    const tabs = editor.querySelector('nav')
    tabs.replaceChildren()
    for (const id of Object.keys(labels)) {
      if (!edits[id].length) continue
      const tab = button(labels[id], 'order-tab', () => {
        section = id
        editor.querySelector('ol').scrollTop = 0
        render()
      })
      tab.setAttribute('aria-pressed', id === section)
      tabs.append(tab)
    }
    const list = editor.querySelector('ol')
    list.replaceChildren()
    const rows = edits[section]
    editor.querySelector('p').textContent = grid.sortedView && section === 'apps'
      ? 'Beim Verschieben wird die eigene Sortierung aktiv. Gruppen bleiben zusammen.'
      : 'Ziehe am Griff oder tippe auf die Pfeile. Die Reihenfolge gilt nur auf diesem Gerät.'
    const move = (from, to, target) => {
      if (to < 0 || to === from || to >= rows.length) return
      rows.splice(to, 0, ...rows.splice(from, 1))
      render(to, target)
    }
    rows.forEach((item, index) => {
      const li = document.createElement('li')
      const grip = button('', 'grip mdi mdi-drag', null)
      grip.setAttribute('aria-label', item.label + ' verschieben')
      grip.onkeydown = e => {
        if (e.key !== 'ArrowUp' && e.key !== 'ArrowDown') return
        e.preventDefault()
        move(index, index + (e.key === 'ArrowUp' ? -1 : 1), 'grip')
      }
      let active = null
      grip.onpointerdown = e => {
        if (!e.isPrimary || e.button !== 0) return
        active = e.pointerId
        grip.setPointerCapture(active)
        li.classList.add('dragging')
      }
      grip.onpointermove = e => {
        if (active !== e.pointerId) return
        const rect = list.getBoundingClientRect()
        if (e.clientY < rect.top + 26) list.scrollTop -= 12
        if (e.clientY > rect.bottom - 26) list.scrollTop += 12
        const target = document.elementFromPoint(rect.x + rect.width / 2, e.clientY)?.closest('li')
        if (target?.parentNode !== list || target === li) return
        const before = li.getBoundingClientRect().top > target.getBoundingClientRect().top
        list.insertBefore(li, before ? target : target.nextSibling)
        grip.setPointerCapture(active)
      }
      grip.onpointerup = e => {
        if (active !== e.pointerId) return
        active = null
        li.classList.remove('dragging')
        move(index, Array.from(list.children).indexOf(li), 'grip')
      }
      grip.onpointercancel = () => { active = null; render() }
      const title = document.createElement('span')
      title.textContent = item.label
      const up = button('', 'up mdi mdi-chevron-up', () => move(index, index - 1, 'up'))
      up.setAttribute('aria-label', item.label + ' nach oben')
      up.disabled = index === 0
      const down = button('', 'down mdi mdi-chevron-down', () => move(index, index + 1, 'down'))
      down.setAttribute('aria-label', item.label + ' nach unten')
      down.disabled = index === rows.length - 1
      li.append(grip, title, up, down)
      list.append(li)
    })
    if (focus >= 0) {
      const li = list.children[focus]
      const b = li.querySelector('.' + control)
      ;(b.disabled ? li.querySelector('.grip') : b).focus({preventScroll:true})
      li.scrollIntoView({block:'nearest'})
    }
  }

  function arrange() {
    if (!grid || editor?.open) return
    owner = grid
    source = grid.phoneLists()
    if (!editor) {
      editor = document.createElement('dialog')
      editor.id = 'phone-order'
      editor.setAttribute('aria-labelledby', 'order-title')
      editor.innerHTML = '<header><h2 id="order-title">Kacheln anordnen</h2><button class="mdi mdi-close" type="button" aria-label="Schließen" autofocus></button></header>' +
        '<nav aria-label="Bereich"></nav><p></p><ol></ol><footer><button type="button">Zurücksetzen</button><button type="button">Speichern</button></footer>'
      editor.querySelector('header button').onclick = close
      editor.querySelector('footer button').onclick = () => {
        reset = true
        for (const id in source) edits[id] = [...source[id]]
        render()
      }
      editor.querySelector('footer button:last-child').onclick = commit
      document.body.append(editor)
    }
    reset = false
    edits = Object.fromEntries(Object.entries(source).map(([id,items]) => [id, [...sorted(items,grid.phoneOrder[id])]]))
    section = Object.keys(labels).find(id => edits[id].length)
    if (!section) return
    render()
    editor.showModal()
  }

  Object.assign(phone, {
    sorted, arrange, hasGrid: () => !!grid,
    bindGrid(vm) { grid = vm; vm.phoneOrder = read(vm); phone.changed() },
    unbindGrid(vm) { if (grid === vm) { close(); grid = null; phone.changed() } },
  })
})()
