"""Download the public catalogue images used in the approved fixture, never APK assets."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import json
from urllib.request import urlopen


CATALOGUE = [
    ('blinko', 'Blinko', 'Productivity'),
    ('2fauth', '2FAuth', 'Productivity'),
    ('actualbudget', 'Actual Budget', 'Finance'),
    ('adguard-home', 'AdGuard Home', 'Networking'),
    ('jellyfin', 'Jellyfin', 'Media'),
    ('immich', 'Immich', 'Media'),
    ('nextcloud', 'Nextcloud', 'Productivity'),
    ('plex', 'Plex', 'Media'),
    ('myspeed', 'MySpeed', 'Networking'),
    ('syncthing', 'Syncthing', 'Cloud'),
    ('vaultwarden', 'Vaultwarden', 'Utilities'),
]
DEST = Path(__file__).resolve().parents[2] / '_work' / 'store'
CDN = 'https://cdn.jsdelivr.net/gh/IceWhaleTech/CasaOS-AppStore@main/Apps/'


def load(item):
    key, title, category = item
    app = dict(title=title, category=category)
    for name in ['icon.svg'] + (['thumbnail.png'] if key == 'blinko' else []):
        target = DEST / f'{key}-{name}'
        if not target.is_file():
            with urlopen(CDN + title.replace(' ', '') + '/' + name, timeout=30) as reply:
                target.write_bytes(reply.read())
        app[name.split('.')[0]] = '/preview/' + target.name
    return key, app


if __name__ == '__main__':
    DEST.mkdir(parents=True, exist_ok=True)
    with ThreadPoolExecutor(4) as pool:
        catalogue = dict(pool.map(load, CATALOGUE))
    (DEST / 'metadata.json').write_text(json.dumps(catalogue), encoding='utf-8')
