"""Build the pinned dashboard as local APK assets. No changes on the server."""
from pathlib import Path
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / '_work'
UI = WORK / 'ui'
META = json.loads((ROOT / 'APP_PROJECT.json').read_text(encoding='utf-8'))
CONFIG = META['ui']
MOBILE = Path(__file__).parent
OUTPUT = UI / 'build/sysroot/var/lib/casaos/www'
PREVIEW = '--preview' in sys.argv
ENC = 'utf-8'
RECORDED = WORK / 'adapted-ui.json'


def run(*cmd, cwd=UI, env=None):
    subprocess.run(list(map(str, cmd)), check=True, cwd=cwd, env=env)


def checkout():
    WORK.mkdir(exist_ok=True)
    if not UI.exists():
        run('git', '-c', 'core.autocrlf=false', 'clone', '--depth', '1',
            '--single-branch', '--branch', CONFIG['tag'], CONFIG['upstream'], UI, cwd=WORK)
    head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=UI, text=True).strip()
    if head != CONFIG['commit']:
        raise RuntimeError('Unexpected ReCasaOS UI revision')
    pm = WORK / 'pm/node_modules/pnpm/bin/pnpm.cjs'
    if not pm.is_file():
        launcher = shutil.which('npm.cmd' if os.name == 'nt' else 'npm')
        if not launcher:
            raise RuntimeError('Install Node.js with npm and add it to PATH.')
        entry = Path(launcher).parent / 'node_modules/npm/bin/npm-cli.js'
        npm = ['node', entry] if entry.is_file() else [launcher]
        run(*npm, 'install', '--prefix', WORK / 'pm', '--ignore-scripts', '--no-audit',
            '--no-fund', '--no-package-lock', 'pnpm@' + CONFIG['pnpm'], cwd=WORK)
    run('node', pm, 'install', '--frozen-lockfile', '--ignore-scripts', '--reporter=append-only')
    # vue-office's postinstall selects the Vue-major-specific JS/CSS exports.
    # Use the pinned Vue 3 files directly without running dependency scripts.
    for package in ('docx', 'excel', 'pdf'):
        lib = UI / 'node_modules/@vue-office' / package / 'lib'
        for entry in ['index.js', 'index.css']:
            source = lib / 'v3' / entry
            if source.is_file():
                shutil.copyfile(source, lib / entry)


def adapt(file, *changes):
    # Always transform the recorded original. Reject changed splice points.
    original = subprocess.check_output(['git', 'show', 'HEAD:' + file], cwd=UI).decode(ENC)
    data = original
    for target, replacement, *count in changes:
        if data.count(target) != (count[0] if count else 1):
            raise ValueError(f'Unexpected marker {target!r} in {file}')
        data = data.replace(target, replacement)
    path = UI / file
    stamped = json.loads(RECORDED.read_text(encoding=ENC)) if RECORDED.is_file() else {}
    previous = hashlib.sha256(path.read_bytes()).hexdigest()
    if path.read_text(encoding=ENC) not in (original, data) and stamped.get(file) != previous:
        raise ValueError(f'Unrecorded changes in {path}')
    path.write_text(data, encoding=ENC, newline='\n')
    stamped[file] = hashlib.sha256(path.read_bytes()).hexdigest()
    RECORDED.write_text(json.dumps(stamped, indent=2), encoding=ENC)


def add_component(name):
    """Stage an app-owned component in the temporary, pinned Vue dependency."""
    rel = 'src/components/settings/' + name
    path = UI / rel
    source = (MOBILE / name).read_bytes()
    stamped = json.loads(RECORDED.read_text(encoding=ENC))
    if path.exists() and path.read_bytes() != source:
        if stamped.get(rel) != hashlib.sha256(path.read_bytes()).hexdigest():
            raise ValueError(f'Unrecorded changes in {path}')
    path.write_bytes(source)
    stamped[rel] = hashlib.sha256(source).hexdigest()
    RECORDED.write_text(json.dumps(stamped, indent=2), encoding=ENC)


def integrate_german():
    # Compile translations into Vue itself, before the first render on either
    # origin. Only the German catalogue changes. Never translate file names.
    def original(name):
        return subprocess.check_output(['git', 'show', 'HEAD:src/assets/lang/' + name + '.json'], cwd=UI).decode(ENC)

    en = json.loads(original('en_US'))
    source = original('de_DE')
    de = json.loads(source)
    lang = MOBILE
    translations = json.loads((lang / 'translations.de.json').read_text(encoding=ENC))
    for key, text in en.items():
        if not de.get(key) or de[key] == text:
            de[key] = translations.get(text, text)
    de.update(json.loads((MOBILE / 'de.json').read_text(encoding=ENC)))
    for key, text in en.items():
        if not de[key] or sorted(re.findall(r'\{[^{}]+\}', text)) != sorted(re.findall(r'\{[^{}]+\}', de[key])):
            raise ValueError(f'Check German placeholders: {key}')
    adapt('src/assets/lang/de_DE.json', (source, json.dumps(de, ensure_ascii=False, indent=2) + '\n'))
    print(f'German: {len(en)} original messages and {len(de)-len(en)} additions checked', flush=True)

    adapt('src/components/BrandBar.vue',
          ('>Made with ❤️ by ReCasaOS and YOU!<', ">{{ $t('Made with ❤️ by ReCasaOS and YOU!') }}<"),
          ('>Built on CasaOS by IceWhale<', ">{{ $t('Built on CasaOS by IceWhale') }}<"))
    adapt('src/components/account/AccountPanel.vue', ('\tPreview\n', "\t{{ $t('Preview') }}\n"))
    adapt('src/components/Apps/ComposeConfig.vue',
          ('placeholder="Select"', ''':placeholder="$t('Select')"'''),
          *[('\t' + value + '\n', "\t{{ $t('" + value + "') }}\n")
            for value in ('no', 'on-failure', 'always', 'unless-stopped')],
          ('There are no items', "{{ $t('There are no items') }}"))
    adapt('src/components/PublicShare/GuardJournal.vue',
          ('>IP Geolocation by DB-IP<', ">{{ $t('IP Geolocation by DB-IP') }}<"))
    adapt('src/components/filebrowser/uploader/components/unsupport.vue',
          *[(label, "{{ $t('" + label + "') }}") for label in (
              'Your browser, unfortunately, is not supported by Uploader.js. The library requires support for',
              'the HTML5 File API', 'along with', 'file slicing')])
    adapt('src/components/forms/CommandsInput.vue',
          ('placeholder="Commands"', ''':placeholder="$t('Commands')"'''))
    adapt('src/components/filebrowser/uploader/components/uploader.vue',
          *[('>' + label + '<', ">{{ $t('" + label + "') }}<")
            for label in ('Drop files here to upload or', 'select files', 'select folder')])
    adapt('src/components/filebrowser/sidebar/TreeList.vue',
          ("name: 'Root',", "name: this.$t('Root'),"),
          ("return homeFolders(this.filePanel.rootPath || '/DATA')", """return homeFolders(this.filePanel.rootPath || '/DATA').map((item, index) =>
                index ? { ...item, name: this.$t(item.name) } : item)"""))
    adapt('src/components/Apps/AppDetailInfo.vue',
          ('{{ appDetailData.category }}', '{{ $storeLabel(appDetailData.category) }}'))
    # Built-in tiles use localized title objects instead of $t. Do not change
    # their routing IDs or names chosen by the user or an external module.
    def title(label):
        english = "en_us: '" + label + "'"
        return english, english + ', de_de: ' + json.dumps(de[label], ensure_ascii=False)
    for folder, label in [('VirtualMachines', 'Virtual Machines'), ('Fleet', 'Fleet'),
                          ('Logs', 'Logs'), ('Security', 'Security'), ('AIAccess', 'AI access')]:
        adapt('src/components/' + folder + '/entry.js', title(label))
    return [title(label) for label in ('App Store', 'Files', 'Statistics')]


def integrate_settings():
    add_component('PhonePreferences.vue')
    adapt('src/components/settings/categories.js',
          ("{ id: 'storage',", """{ id: 'connection', name: 'Verbindung', hint: 'WLAN, mobile Daten, Tailscale', icon: 'wifi' },
    { id: 'storage',"""),
          ("icon: 'account-multiple-outline', owner: true", "icon: 'account-multiple-outline'"),
          ("icon: 'update', owner: true", "icon: 'update'"),
          (".filter(c => canWrite || !c.owner)", """.filter(c => canWrite || !c.owner).map(c =>
        c.id === 'updates' ? { ...c, hint: canWrite ? 'Android-App, System, Module' : 'Android-App' } :
        !canWrite && c.id === 'accounts' ? { ...c, hint:'Kennwort und Biometrie' } : c)"""))
    adapt('src/components/settings/search.js',
          ('export const SETTINGS_ROWS = [', """export const SETTINGS_ROWS = [
    { id:'phoneUpdate', category:'updates', label:'ReCasaOS für Android', keywords:'app aktualisierungen aktualisieren github update installieren beta herunterladen version' },
    { id:'phoneTiles', category:'display', label:'Kachelgröße', keywords:'kacheln größe groesse klein standard groß startseite app dashboard' },
    { id:'phoneOrder', category:'display', label:'Kacheln anordnen', keywords:'navigation widget android fußleiste anordnung reihenfolge verschieben sortieren startseite favoriten app' },
    { id:'phoneShortcut', category:'display', label:'App-Store in der Fußleiste', keywords:'store appstore app store tab leiste menü unten' },
    { id:'phoneConnection', category:'connection', label:'Verbindung', keywords:'server profil übertragungen nas netz netzwahl wlan wifi wi-fi mobil mobile daten mobilfunk serveradresse adresse tailscale vpn automatisch ausweichadresse heimnetz unterwegs' },
    { id:'phoneLock', category:'accounts', label:'Kennwortsperre', keywords:'dateizugriff android kritisch löschen biometrie app sperre passwort kennwort biometrie biometrisch sicherheit fingerprint fingerabdruck gesicht sperrfrist sofort entsperren' },
    { id:'phoneNow', category:'accounts', label:'Jetzt sperren', keywords:'app sperre sofort' },"""))
    # Insert in the real categories. The original owner-only blocks stay intact
    # inside their canWrite guard, even when a read-only account uses a local lock.
    filename = 'src/components/TopBar.vue'
    original = subprocess.check_output(['git', 'show', 'HEAD:' + filename], cwd=UI).decode(ENC)
    cards = '<div class="_settings-cards">'
    def category(key):
        start = original.rindex('<section ', 0, original.index('id="settings-' + key + '"'))
        return original[start:original.index('</section>', start) + len('</section>')]

    display = category('display')
    accounts = category('accounts')
    storage = category('storage')
    updates = category('updates')
    mobile_updates = updates.replace('v-if="$store.getters.canWrite" ', '', 1).replace(
        '''{{ $t("The version of the system, when it updates, and its modules.") }}''',
        '''{{ canWrite ? 'Android-App, NAS und Module getrennt aktualisieren.' : 'Die App auf diesem Gerät aktualisieren.' }}''')
    intro, rows = mobile_updates.split(cards)
    server, tail = rows.rsplit('</div>', 1)
    mobile_updates = intro + cards + '''
        <PhonePreferences kind="updates" :matches="settingsSearching ? settingsMatches : null" />
        <template v-if="$store.getters.canWrite">''' + server + '</template></div>' + tail
    local_lock = accounts.replace('v-if="$store.getters.canWrite" ', '', 1).replace(
        """{{ $t("Who signs in to the box, and from where.") }}""",
        """{{ canWrite ? $t("Who signs in to the box, and from where.") : 'Die App auf diesem Gerät schützen.' }}""")
    before, after = local_lock.split(cards)
    contents, end = after.rsplit('</div>', 1)
    local_lock = before + cards + '''
        <PhonePreferences kind="lock" :matches="settingsSearching ? settingsMatches : null" />
        <template v-if="$store.getters.canWrite">''' + contents + '</template></div>' + end
    network = '''
        <section v-show="settingsSearching || currentSettingsCategory === 'connection'" id="settings-connection"
            aria-labelledby="settings-tab-connection" class="_settings-category" data-settings-category="connection" role="tabpanel">
            <button class="_settings-back" type="button" @click="settingsIn = false">
                <b-icon custom-size="mdi-18px" icon="chevron-left" /> {{ $t("Settings") }}
            </button>
            <h3 class="_settings-category-title">Verbindung</h3>
            <p class="_settings-category-desc">Die Adressen gelten nur auf diesem Gerät. Für Tailscale muss das VPN verbunden sein.</p>
            <div class="_settings-cards">
                <PhonePreferences ref="phoneNetwork" kind="connection" :matches="settingsSearching ? settingsMatches : null" />
            </div>
        </section>'''
    adapt(filename,
        ("import AccountPanel from", "import PhonePreferences from './settings/PhonePreferences.vue'\nimport AccountPanel from"),
        ('\n\tcomponents: {', '\n\tcomponents: {\n        PhonePreferences,'),
        (display, display.replace(cards, cards + '''
            <PhonePreferences kind="display" :matches="settingsSearching ? settingsMatches : null" />''', 1)),
        (storage, network + '\n' + storage),
        (accounts, local_lock),
        (updates, mobile_updates),
        ('\n\tmounted() {', '''\n\tmounted() {
        window.phoneSettings.menu = this'''),
        ('\n\tbeforeUnmount() {', '''\n\tbeforeUnmount() {
        if (window.phoneSettings.menu === this) window.phoneSettings.menu = null'''),
        ('onOpen(isOpen) {', '''onOpen(isOpen) {
            if (!isOpen) this.$refs.phoneNetwork?.reset()'''),
        ("this.settingsQuery = back?.query ?? ''", """this.settingsQuery = back?.query ?? ''
                if (window.phoneSettings.toConnection) {
                    window.phoneSettings.toConnection = false
                    this.openSettingsCategory('connection')
                }"""))


def build():
    (WORK / 'variant').unlink(missing_ok=True)
    checkout()
    titles = integrate_german()
    adapt('src/components/Apps/AppPanel.vue',
        (':label="currentCate.name"', ':label="$storeLabel(currentCate.name)"'),
        (':label="currentAuthor.name"', ':label="$storeLabel(currentAuthor.name)"'),
        ('{{ menu.name }}', '{{ $storeLabel(menu.name) }}', 2),
        ('{{ item.category }}', '{{ $storeLabel(item.category) }}', 2),
        ('<div :class="{ \'is-flex-wrap-wrap\': podmanHere }"',
         '''<!-- Android: the close action has its own target even with long labels. -->
                <button class="phone-panel-close" :aria-label="$t('Close')" type="button" @click="requestClose">
                    <b-icon icon="close-outline" pack="casa" />
                </button>
                <div :class="{ 'phone-panel-actions': true, 'is-flex-wrap-wrap': podmanHere }"'''),
        ('let { min_memory, compose } = await this.$openAPI.appManagement.appStore.composeApp(id).then((res) => {',
         'const details = await this.$openAPI.appManagement.appStore.composeApp(id).then((res) => {'),
        ("if (min_memory.includes('GB')) {", """if (!details) {
                this.isLoading = false
                this.$buefy.toast.open({ message: 'App-Details konnten nicht geladen werden. Versuche es erneut.', type: 'is-warning', position: 'is-bottom' })
                return
            }
            let { min_memory, compose } = details
            if (min_memory.includes('GB')) {"""),
        ("\t\t\t})\n\n\t\t\tif (!details)", "\t\t\t}).catch(() => null)\n\n\t\t\tif (!details)"))
    integrate_settings()
    adapt('src/views/Login.vue',
          ('this.message = this.$t(err.response?.data?.message || err.message)',
           '''this.message = window.phoneSettings.loginError(err) || this.$t(err.response?.data?.message || err.message)'''))
    adapt('src/components/Apps/AppSection.vue',
        *titles,
        ('\n\t\t<!-- System row', '''
        <button v-if="$store.getters.canWrite" type="button" hidden data-phone-store @click="showInstall()"></button>
        <!-- System row'''),
        ('\n\t\t\tappList: [],', '\n\t\t\tphoneOrder: {},\n\t\t\tappList: [],'),
        ('\n\tbeforeUnmount() {', '''\n\tbeforeUnmount() {
        window.phoneSettings.unbindGrid(this)'''),
        ('\n\tmounted() {', '''\n\tmounted() {
        window.phoneSettings.bindGrid(this)'''),
        ('\n\tmethods: {', '''\n\tmethods: {
        phoneLists() {
            const row = list => list.filter(app => !app.vmTile)
                .map(app => ({ key: app.name, label: ice_i18n(app.title) || app.name }))
            const all = this.systemFirst ? this.appList.filter(app => !isSystemApp(app)) : this.appList
            const system = this.systemFirst ? this.appList.filter(isSystemApp) : []
            const free = shownApps(all, this.showHidden).filter(app => !this.groupsRead || !this.groupIdOf(app))
            const pinned = this.favorites.map(name => all.find(app => app.name === name)).filter(Boolean)
            return { system: row(system), favorites: this.compact ? row(shownApps(pinned, this.showHidden)) : [], apps: row(free) }
        },'''),
        ('let apps = shownApps(all, this.showHidden)', '''let apps = shownApps(all, this.showHidden)
                if (!this.sortedView) apps = window.phoneSettings.sorted(apps, this.phoneOrder.apps)'''),
        ('withVmTiles(this.appList.filter(isSystemApp), this.vms)',
         'withVmTiles(window.phoneSettings.sorted(this.appList.filter(isSystemApp), this.phoneOrder.system), this.vms)'),
        ('return shownApps(this.favorites.map(name => this.appList.find(app => app.name === name && !isSystemApp(app))).filter(Boolean), this.showHidden)',
         'return window.phoneSettings.sorted(shownApps(this.favorites.map(name => this.appList.find(app => app.name === name && !isSystemApp(app))).filter(Boolean), this.showHidden), this.phoneOrder.favorites)'),
        ('title="System">\n\t\t\t\t</app-section-title-tip>', '''title="System">
                </app-section-title-tip>
                <button class="phone-arrange" type="button" aria-label="Kacheln anordnen" @click="openPhoneOrder">
                    <b-icon icon="order-bool-ascending-variant" size="is-20" />
                </button>'''),
        ('\n\t\twidgetsForApp(item) {', '''\n\t\topenPhoneOrder() { window.phoneSettings.arrange() },
        widgetsForApp(item) {'''))
    adapt('src/components/dashboard/BetaTabBar.vue',
        ("return { current: 'home' }", "return { current: 'home', order:null }"),
        ('\tcomputed: {', '''    mounted() { this.stopOrder = window.phoneSettings.subscribe(p => { this.order = p?.tabs }) },
    beforeUnmount() { this.stopOrder?.() },
    computed: {'''),
        ("return [", "const items = ["),
        ("|| this.$store.getters.canReadModule('files'))", """|| this.$store.getters.canReadModule('files'))
            if (!this.order) return items
            const ordered = this.order.map(k => items.find(i=>i.key===k)).filter(Boolean)
            return ordered.length ? ordered : items"""),
        (':key="tab.key"', ':key="tab.key" :data-phone-tab="tab.key"'),
        ("label: this.$t('Home')", "label: 'Start'"),
        ("{ key: 'settings', label:", """{ key: 'appstore', label: this.$t('App Store'), icon: ['M4 4h16l2 6c0 3-4 4-5 1-1 3-4 3-5 0-1 3-4 3-5 0-1 3-5 2-5-1zM4 13v7h16v-7M10 20v-5h4v5'], go: () => document.querySelector('[data-phone-store]')?.click() },
                { key: 'settings', label:"""),
        (".filter(tab => tab.key !== 'files'", ".filter(tab => tab.key !== 'appstore' || this.$store.getters.canWrite).filter(tab => tab.key !== 'files'"))
    # Only before sign-in or if the menu cannot be mounted, use the same
    # network form in a compact recovery dialog without dashboard controls.
    adapt('src/App.vue',
        ("const customIconConfig =", "export const customIconConfig ="),
        ("import BrandBar from", "import PhonePreferences from './components/settings/PhonePreferences.vue'\nimport BrandBar from"),
        ('\n\tcomponents: {', '\n\tcomponents: {\n        PhonePreferences,'),
        ('<!-- Router View End -->', '''<!-- Router View End -->
        <button v-if="['/login','/welcome'].includes($route.path)" type="button" class="phone-login" @click="openPhone">
            <b-icon icon="cellphone-cog" /> Verbindung
        </button>
        <dialog v-if="phoneRecovery" id="phone-settings" ref="recovery" aria-labelledby="phone-title" @close="phoneRecovery = false">
            <header><h2 id="phone-title">Verbindung</h2>
            <button type="button" class="phone-close" aria-label="Schließen" autofocus @click="$refs.recovery.close()">
                <i class="mdi mdi-close"></i>
            </button></header>
            <PhonePreferences kind="connection" login @close="$refs.recovery.close()" />
        </dialog>'''),
        ('\n\tdata() {\n\t\treturn {', '\n\tdata() {\n\t\treturn {\n            phoneRecovery: false,'),
        ('\n\tmounted() {', '\n\tmounted() {\n        window.phoneSettings.recover = this.openPhone'),
        ('\n\tmethods: {','''\n\tmethods: {
        openPhone() {
            this.phoneRecovery = true
            this.$nextTick(() => this.$refs.recovery?.showModal())
        },'''),
        ('this.appIframe = appData', '''const url = window.phoneSettings.appUrl(appData.url)
            if (location.protocol === 'https:' && url.startsWith('http:')) {
                window.open(url, '_blank', 'noreferrer')
                return
            }
            this.appIframe = { ...appData, url }'''))
    # A self-signed NAS can serve the HTTPS API even when its socket never
    # supplies a second counter. Reuse Home's visibility-aware polling chain.
    adapt('src/views/Home.vue',
        ('this.isFileActive = true', '''if (!this.isFileActive) this.$refs.filePanel?.phoneHistory.splice(0)
            this.isFileActive = true'''),
        ("this.canWrite || !this.canReadModule('system') || this.isDesktop",
         "!this.canReadModule('system') || this.isDesktop"),
        ("this.utilizationPoller = createPoller({ run: () => this.getHardwareInfo(), intervalMs: UTILIZATION_POLL_MS })",
         """window.phoneSettings.lastNetPush = 0
            this.utilizationPoller = createPoller({
                run: () => Date.now() - window.phoneSettings.lastNetPush > 5500 ? this.getHardwareInfo() : undefined,
                intervalMs: this.canWrite ? 3000 : UTILIZATION_POLL_MS,
            })"""))
    adapt('src/components/dashboard/HealthStrip.vue',
        ("this.renderSize(this.speed.down)", "this.renderSize(Number(this.speed.down.toFixed(2)))"),
        ("this.renderSize(this.speed.up)", "this.renderSize(Number(this.speed.up.toFixed(2)))"),
        ('this.rateWindow = createRates()', '''this.rateWindow = createRates()
            this.$watch(() => [this.cpu.percent,this.mem.usedPercent,this.disk.used,this.disk.size,this.cpu.temperature,this.speed?.down,this.speed?.up],
              values => window.phoneSettings.metrics(values), {immediate:true})'''),
        ("this.follow(JSON.parse(data.sys_net))", """const sample = typeof data.sys_net === 'string' ? JSON.parse(data.sys_net) : data.sys_net
            if (sample?.length) {
                this.follow(sample)
                if (this.speed) window.phoneSettings.lastNetPush = Date.now()
            }"""),
        ("this.follow(info.net || [])", "if (info.net?.length) this.follow(info.net)"),
        ("this.rates = this.rateWindow(sample)", """// Ignore a delayed REST response racing a newer live sample.
            const current = this.net.find(row => row?.name === this.followed)
            const next = sample.find(row => row?.name === this.followed)
            if (next && current && Number(current.time) > 0) {
                const lag = Number(current.time) - Number(next.time)
                if (lag >= 0 && lag < 60) return
            }
            this.rates = this.rateWindow(sample)"""))
    adapt('src/service/sys.js',
        ('power(data) {', '''async power(data) {
        if (!await window.phoneSettings.approve(data === 'off' || data === 'shutdown' ? 'shutdown' : 'restart')) throw new Error('Abgebrochen')'''))
    adapt('src/service/file.js',
        ('deleteTrash(items) {', '''async deleteTrash(items) {
            if (!await window.phoneSettings.approve('delete')) throw new Error('Abgebrochen')'''),
        ('emptyTrash() {', '''async emptyTrash() {
            if (!await window.phoneSettings.approve('delete')) throw new Error('Abgebrochen')'''))
    adapt('src/service/folder.js',
        ('getFolderSize(path) {', '''getFolderSize(path, signal) {
        if (signal) return instance.get('/v1/folder/size', { params: { path }, signal, timeout: 0, quiet: true })'''))
    add_component('PhoneBrowser.vue')
    add_component('PhoneDetails.vue')
    adapt('src/main.js',
        ("app.mount('#app')", "window.phoneSettings.bindStore(store)\n    app.mount('#app')"),
        ("import App from '@/App.vue'", "import App, {customIconConfig} from '@/App.vue'"),
        ("const app = createApp(App)", """const onDevice = location.origin === 'https://android-files.invalid'
const app = createApp(onDevice ? defineAsyncComponent(() => import('@/components/settings/PhoneBrowser.vue')) : App)
app.config.globalProperties.$device = onDevice
app.config.globalProperties.$storeLabel = label => i18n.global.locale === 'de_de'
    ? i18n.global.getLocaleMessage('de_de')['Store: ' + label] || label : label"""),
        ("import { createApp }", "import { createApp, defineAsyncComponent }"),
        ("if (import.meta.env.VUE_APP_DEMO === '1') {", """if (onDevice) {
    // No router, API client, socket or server credentials in the local Files panel.
    app.config.globalProperties.$api = {}
    app.config.globalProperties.$openAPI = {}
    app.config.globalProperties.$buefy.config.setOptions(customIconConfig)
    window.addEventListener('message', function connect(e) {
        if (e.data !== 'local-volumes' || !e.ports[0]) return
        window.removeEventListener('message', connect)
        const channel = e.ports[0]
        channel.onmessage = event => {
            const config = JSON.parse(event.data)
            if (config.type !== 'init') return
            document.documentElement.dataset.theme = config.light ? 'light' : 'dark'
            if (config.lang && Object.hasOwn(i18n.global.messages, config.lang)) {
                i18n.global.locale = config.lang
                localStorage.setItem('lang', config.lang)
            }
            window.phoneDisk = channel
            app.use(store)
            app.use(i18n)
            app.mount('#app')
        }
        channel.postMessage('{"action":"init"}')
    })
} else if (import.meta.env.VUE_APP_DEMO === '1') {"""))
    adapt('src/mixins/IconContainerMixin.js',
        ('return this.getFileExt(this.item) ===', 'return !this.$device && this.getFileExt(this.item) ==='),
        ('if (this.hasThumb(this.item))', 'if ((!this.$device || this.item.preview) && this.hasThumb(this.item))'),
        ('const imgUrl = this.getThumbUrl(this.item)', 'const imgUrl = this.$device ? this.item.preview : this.getThumbUrl(this.item)'))
    adapt('src/components/filebrowser/components/FileBreadcrumb.vue',
        ("name: item == '' ? 'Root' : item", "name: item == '' ? (this.filePanel.device?.root || this.$t('Root')) : item"),
        ("'$store.state.currentPath': {", """'filePanel.device.root'() {
            this.pathCollection = this.buildPathArray(this.$store.state.currentPath)
        },
        '$store.state.currentPath': {"""))
    adapt('src/components/filebrowser/components/ListView.vue',
        ('{{ renderSize(item.size) }}', "{{ item.size == null ? '—' : renderSize(item.size) }}"),
        ('<folder-size v-else', '<folder-size v-else-if="!$device"'))
    for component, trigger in [('GlobalActionButton', 'upfolder-btn'), ('EmptyHolder', 'eUpFolderBtn'),
                               ('ContextMenu', 'upfolderBtn')]:
        extra = []
        if component == 'ContextMenu':
            extra = [
                ('<b-dropdown-item v-if="showSingleEdit" key="file-context2"', '''<b-dropdown-item v-if="showSingleEdit" key="file-details" aria-role="menuitem"
                            @click="$refs.dropDown.toggle(); filePanel.showProperties(item)">
                            {{ $t('Details') }}
                        </b-dropdown-item>
                        <b-dropdown-item v-if="showSingleEdit" key="file-context2"'''),
                ("event.target.getAttribute('class').includes('dropdown-menu')", "event.target.classList.contains('dropdown-menu')"),
                ('this.$refs.dropDown.isActive = true', '''this.$refs.dropDown.isActive = true
                    this.$nextTick(() => window.phoneSettings.fitFileMenu(this))'''),
                ('this.downloadFile(downItem)', 'this.filePanel.device ? this.filePanel.downloadFile(downItem) : this.downloadFile(downItem)'),
                ('showSingleEdit && isWallpaperType', 'showSingleEdit && !filePanel.device && isWallpaperType'),
                ('this.$store.dispatch(\'SET_SHORTCUT_DATA\', next)', """if (this.filePanel.device) this.filePanel.stars(next)
            else this.$store.dispatch('SET_SHORTCUT_DATA', next)"""),
                ('<template v-if="hasPasteData">', '''<b-dropdown-item v-if="filePanel.device && filePanel.hasPasteData" @click="paste()">{{ $t('Paste') }}</b-dropdown-item>
                        <template v-if="!filePanel.device && hasPasteData">'''),
                ('this.filePanel.uploaderInstance.opts.query.path =', 'if (this.filePanel.device) return\n            this.filePanel.uploaderInstance.opts.query.path ='),
            ]
        adapt('src/components/filebrowser/components/' + component + '.vue', *extra,
              (f"this.filePanel.uploaderInstance.assignBrowse(document.getElementById('{trigger}'), true)",
               f"window.phoneSettings.assignFolder(document.getElementById('{trigger}'), this.filePanel)"))
    add_component('PhoneLocations.vue')
    adapt('src/components/filebrowser/FilePanel.vue',
        ("import ChecksumModal from", "import PhoneDetails from '../settings/PhoneDetails.vue'\nimport ChecksumModal from"),
        ('showChecksumModal(item) {', '''async measureFolder(path, signal) {
            const { data } = await this.$api.folder.getFolderSize(path, signal)
            return data?.success == 200 ? data.data : null
        },
        showProperties(item) {
            this.showFileInfo(PhoneDetails, { item, measure: this.measureFolder })
        },
        showChecksumModal(item) {
            this.showFileInfo(ChecksumModal, { item })
        },
        showFileInfo(component, props) {'''),
        ('component: ChecksumModal,', 'component,'),
        ('props: { item },', 'props,'),
        ("currentPath: '',", "currentPath: '', phoneHistory: [], folderRead: 0,"),
        ('getFileList(path) {', '''getFileList(path) {
            const read = window.phoneSettings.enterFiles(this, 'file', path)'''),
        ('.getList(path)\n\t\t\t\t.then((res) => {', '''.getList(path)
                .then((res) => {
                    if (read !== this.folderRead || this.isUnmounted) return'''),
        ('.catch((error) => {\n\t\t\t\t\tthis.isLoading = false', '''.catch((error) => {
                    if (read !== this.folderRead || this.isUnmounted) return
                    this.isLoading = false'''),
        *[(f"this.pageType = '{page}'", f"window.phoneSettings.enterFiles(this, '{page}')\n            this.pageType = '{page}'")
          for page in ('share', 'drop', 'trash')],
        ('<tree-list :auto-load=', '<tree-list v-if="!$device" :auto-load='),
        ('<div v-if="!isAccount" class="mounted-section">','<div class="mounted-section">'),
        ('<mount-action-button>', '<mount-action-button v-if="!isAccount && !$device">'),
        ('<mount-list :auto-load=', '<mount-list v-if="!isAccount && !$device" :auto-load='),
        ('</mount-list>', '</mount-list><PhoneLocations sidebar />'),
        ('showDetailModal(item) {', '''showDetailModal(item) {
            if (window.phoneSettings.preview(item.path)) return'''),

        ('''class="close-button" @click="$emit('close')"''', '''class="close-button" @click="$device ? deviceCommand('close') : $emit('close')"'''),
        ('<uploader ref="uploader"', '''<component :is="$device ? 'div' : 'uploader'" ref="uploader"'''),
        ('</uploader>', '</component>'),
        ('<uploader-unsupport>', '<uploader-unsupport v-if="!$device">'),
        ('<operation-status-bar>', '<operation-status-bar v-if="!$device">'),
        ('<div v-show="showUploadList"', '<div v-if="!$device" v-show="showUploadList"'),
        ('<sidebar-menu-button>', '''<button v-if="$device" class="phone-dir mr-3" aria-label="Dateimenü" @click="isSideBarOpen = true"><b-icon icon="menu" /></button>
                <sidebar-menu-button v-else>'''),
        ('<NewTabButton :params=', '''<button v-if="$device" class="phone-dir mr-2" aria-label="In Android öffnen" @click="deviceCommand('directory')">
                        <b-icon icon="open-in-new" />
                    </button>
                    <NewTabButton v-else :params='''),
        ('<empty-holder v-if="isEmpty"', '''<div v-if="$device && device.access" class="has-text-centered">
                        <p class="mb-3">Wähle einen Ordner für {{ device.root }}.</p>
                        <b-button rounded type="is-primary" @click="deviceCommand('choose')">Ordner auswählen</b-button>
                        <b-button v-if="device.full" class="mt-2" rounded @click="deviceCommand('full')">Gesamten Speicher freigeben</b-button>
                    </div>
                    <empty-holder v-else-if="isEmpty"'''),
        ("import UploaderList from", "import PhoneLocations from '../settings/PhoneLocations.vue'\nimport UploaderList from"),
        ('\n\tcomponents: {', '\n\tcomponents: {\n        PhoneLocations,'),
        ('<!-- Header End -->', '<!-- Header End -->\n                            <PhoneLocations />'),
        ('\n\tmounted() {', '''\n\tmounted() {
        window.phoneSettings.files = this'''),
        ('\n\tunmounted() {', '''\n\tunmounted() {
        if (window.phoneSettings.files === this) window.phoneSettings.files = null'''))
    adapt('src/mixins/mixin.js',
        ("deleteItem(items, permanent = false) {", """async deleteItem(items, permanent = false) {
            if (!await window.phoneSettings.approve('delete')) return"""),
        ("operate(type, items) {", """operate(type, items) {
            if (this.$device && this.filePanel) {
                this.$refs.dropDown?.toggle()
                this.filePanel.operate(type, items)
                return
            }"""),
        ('const url = this.getFileUrl(items)', '''const url = this.getFileUrl(items)
            const name = Array.isArray(items) ? 'Dateien.zip' : items.is_dir ? items.name + '.zip' : items.name
            if (window.phoneSettings.saveFile(url, name)) return'''))
    adapt('src/components/logsAndTerminal/TerminalPanel.vue',
        ("window.open(`/v2/casaos/health/logs?${qs.stringify(parameters)}`, '_self')",
         """const url = `/v2/casaos/health/logs?${qs.stringify(parameters)}`
            if (!window.phoneSettings.saveFile(url, 'ReCasaOS-Protokolle.zip')) window.open(url, '_self')"""))
    # The self-contained Android dashboard targets the system WebView. Drop only
    # the extra IE-style nomodule bundle, keep all route chunks and styles.
    adapt('vite.config.js', ('mode === \'demo\' ? demoWorker() : legacy()', 'mode === \'demo\' ? demoWorker() : null'),
          ("target: 'es2020',", "target: 'chrome100',"))
    env = os.environ.copy()
    env.update(VUE_APP_DEMO='0', VUE_APP_MOCK='1' if PREVIEW else '0',
               NODE_OPTIONS='--max-old-space-size=4096', RAYON_NUM_THREADS='3')
    run('node', 'node_modules/vite/bin/vite.js', 'build', '--mode', 'production', '--logLevel', 'warn', env=env)
    html = OUTPUT / 'index.html'
    links = '<link href="/phone/mobile.css" rel="stylesheet">' + ''.join(
        f'<script src="/phone/{name}.js"></script>' for name in ['mobile', 'order', 'files'])
    html.write_text(html.read_text(encoding=ENC).replace('</head>', links + '</head>'), encoding=ENC)
    notices = OUTPUT / 'legal'
    notices.mkdir(exist_ok=True)
    for name in ['NOTICE', 'LICENSE']:
        shutil.copyfile(UI / name, notices / (name + '.txt'))
    (notices / 'Android.txt').write_text(
        'ReCasaOS for Android. Modified for Android navigation, touch controls, '
        'connection settings and German localization. Base ' + CONFIG['commit'], encoding=ENC)
    (WORK / 'variant').write_text('preview' if PREVIEW else 'main', encoding=ENC)
    print('ReCasaOS', CONFIG['tag'], 'assets ready', flush=True)


if __name__ == '__main__':
    build()
