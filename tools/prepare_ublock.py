"""Fetch the official Firefox uBlock Origin package, verify AMO's hash, and bundle unchanged extension code."""
import hashlib, io, json, pathlib, shutil, tempfile, urllib.request, zipfile
ROOT = pathlib.Path(__file__).resolve().parents[1]
DEST = ROOT / 'app/src/main/assets/ublock'
API = 'https://addons.mozilla.org/api/v5/addons/addon/ublock-origin/'
def fetch(url):
    if not url.startswith('https://'): raise ValueError('HTTPS required')
    with urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent':'Mika-build/0.1'}), timeout=60) as r:
        return r.read()
def main():
    info = json.loads(fetch(API)); version = info['current_version']; f = version['file']
    algorithm, expected = f['hash'].split(':',1)
    if algorithm != 'sha256': raise ValueError('Unexpected hash algorithm')
    data = fetch(f['url'])
    if hashlib.sha256(data).hexdigest() != expected: raise ValueError('XPI hash mismatch')
    DEST.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=DEST.parent) as temp:
        stage = pathlib.Path(temp)/'extension'; stage.mkdir()
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            for member in z.infolist():
                p = pathlib.PurePosixPath(member.filename)
                if p.is_absolute() or '..' in p.parts or '\\' in member.filename: raise ValueError('Unsafe archive path')
            z.extractall(stage)
        manifest = json.loads((stage/'manifest.json').read_text(encoding='utf-8'))
        gecko = manifest.get('browser_specific_settings', manifest.get('applications',{})).get('gecko',{})
        if gecko.get('id') != 'uBlock0@raymondhill.net': raise ValueError('Unexpected extension ID')
        if DEST.exists(): shutil.rmtree(DEST)
        shutil.move(str(stage), DEST)
    (DEST.parent/'ublock-build.json').write_text(json.dumps({'version':version['version'],'sha256':expected,'url':f['url'],'source':'https://github.com/gorhill/uBlock','license':'GPL-3.0'}, indent=2),encoding='utf-8')
    print('Bundled uBlock Origin', version['version'])
if __name__ == '__main__': main()
