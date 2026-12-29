// Local preview backend only. No dashboard tokens, user files or live operations.
import http from 'node:http'
import { readFileSync, existsSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { answer, newDemoState } from '../../_work/ui/mock/demo/backend.js'
import { storage } from './storage.mjs'

const path = name => fileURLToPath(new URL('../../_work/' + name, import.meta.url))
const state = newDemoState()
const apps = existsSync(path('store/metadata.json')) ?
  JSON.parse(readFileSync(path('store/metadata.json'), 'utf8')) : {}
state.grid.custom.set('system', {
  lang: 'de_de', search_switch: false, recommend_switch: false, shortcuts_switch: true,
  widgets_switch: true, existing_apps_switch: true, dashboard_beta: true, dashboard_compact_tiles: false,
  discord_invite_closed: true
})

function example(name) {
  const app = apps[name]
  if (!app) return
  const lines = {
    blinko: 'Mit KI Ideen festhalten und Notizen organisieren.',
    '2fauth': 'Zwei-Faktor-Authentifizierung selbst verwalten.',
    actualbudget: 'Die eigenen Finanzen im Blick behalten.',
    'adguard-home': 'Werbung und Tracker im Heimnetz blockieren.'
  }
  return {
    main: name, title: { en_us: app.title }, icon: app.icon, category: app.category,
    tagline: { en_us: lines[name] || app.title }, thumbnail: app.thumbnail, screenshot_link: [],
    developer: app.title, architectures: ['amd64','arm64'], port_map: '8080', scheme: 'http', index: '/'
  }
}

function handle(request) {
  const found = answer(request, state)
  const data = found.body?.data
  if (request.path === '/v1/sys/version' && data) {
    data.current_version = data.version.version = '0.5.357'
  }
  if (request.path === '/v2/app_management/web/appgrid' && Array.isArray(data)) {
    for (const app of data) if (apps[app.name]) app.icon = apps[app.name].icon
  }
  if (request.path === '/v2/app_management/apps' && data?.list) {
    const names = request.query.recommend === 'true' ? ['blinko'] : Object.keys(apps).sort()
    if (apps.blinko) data.list = Object.fromEntries(names.map(name => [name,example(name)]))
  }
  if (request.path === '/v2/app_management/apps/blinko' && apps.blinko) {
    return { status: 200, body: { success: 200, data: example('blinko') } }
  }
  if (request.path === '/v2/app_management/apps/blinko/compose' && apps.blinko) {
    return { status: 200, body: { success: 200, data: { store_info: example('blinko'), compose: { name: 'blinko', services: { blinko: { image: 'example/blinko' } } } } } }
  }
  return found
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://127.0.0.1:39147')
    if (/^fixture-[a-f0-9-]{36}$/.test(req.headers.authorization || '') && !req.headers.origin)
      return storage(req,res)
    if (url.pathname === '/ready') return res.end('ready')
    if (/^\/preview\/[a-z\d-]+\.(svg|png)$/.test(url.pathname)) {
      res.setHeader('Content-Type',url.pathname.endsWith('.png') ? 'image/png' : 'image/svg+xml')
      return res.end(readFileSync(path('store/' + url.pathname.split('/').pop())))
    }
    const chunks = []
    for await (const chunk of req) chunks.push(chunk)
    let body = Buffer.concat(chunks).toString('utf8')
    try { body = JSON.parse(body) } catch { }
    const result = handle({ method: req.method, path: url.pathname, query: Object.fromEntries(url.searchParams), body })
    res.statusCode = result.status
    res.setHeader('Content-Type', result.type || 'application/json; charset=utf-8')
    if (result.picture || result.asset) {
      const file = result.asset || '/img/wallpaper/' + result.picture
      if (!file.includes('..') && file.startsWith('/')) return res.end(readFileSync(path('ui/public' + file)))
    }
    res.end(result.type ? result.body : JSON.stringify(result.body))
  } catch {
    res.statusCode = 404
    res.end('{}')
  }
})
server.listen(39147, '127.0.0.1', () => console.log('ReCasaOS preview ready'))
