#!/usr/bin/env python3
"""v0.3.6: build fixtures/manifest.tsv (path, sha256, size, url) for the real-data unit tests.
Every URL is a public NOAA / Unidata archive object whose bytes were checked against the local copy (S3 ETag = MD5 for
single-part objects, otherwise size + a full download hash). Files with no permanent public source get url '-' and a note."""
import hashlib, os, re, sys, urllib.request, xml.etree.ElementTree as ET, functools
ROOT = sys.argv[1] if len(sys.argv) > 1 else '/workspace'
DIRS = ['l2/elreno', 'l2/moore', 'l2/l3cases', 'l2/today', 'l2/tokc', 'l2/v034', 'l2/v035', 'l2/v036', 'l2/v0362', 'l2/v037',
        'l3/c2024', 'l3/norman', 'l3/tvslive', 'l3/v034', 'l3/v036']
L2 = 'https://unidata-nexrad-level2.s3.amazonaws.com/'; L3 = 'https://unidata-nexrad-level3.s3.amazonaws.com/'
NS = '{http://s3.amazonaws.com/doc/2006-03-01/}'
UA = {'User-Agent': 'RedDirtRadar fixtures (trey1979@mail.grokbot.com)'}

@functools.lru_cache(None)
def listing(base, prefix):
    out = {}; tok = None
    while True:
        u = f'{base}?list-type=2&prefix={prefix}' + (f'&continuation-token={urllib.parse.quote(tok)}' if tok else '')
        x = ET.fromstring(urllib.request.urlopen(urllib.request.Request(u, headers=UA), timeout=60).read())
        for c in x.iter(NS + 'Contents'):
            out[c.find(NS + 'Key').text] = (c.find(NS + 'ETag').text.strip('"'), int(c.find(NS + 'Size').text))
        if x.findtext(NS + 'IsTruncated') != 'true': return out
        tok = x.findtext(NS + 'NextContinuationToken')
import urllib.parse

def digest(p):
    h = hashlib.sha256(); m = hashlib.md5()
    with open(p, 'rb') as f:
        for b in iter(lambda: f.read(1 << 20), b''): h.update(b); m.update(b)
    return h.hexdigest(), m.hexdigest()

def match(base, prefix, md5, size, want=None, sha=None):
    lst = listing(base, prefix)
    for k, (et, sz) in lst.items():
        if want and k != want: continue
        if sz == size and (et == md5 or '-' in et): return base + k, ('' if et == md5 else 'multipart: size match')
    # a file saved while it was still growing (tgftp / range downloads) is a byte prefix of the archive object
    if want and want in lst and lst[want][1] > size and sha:
        r = urllib.request.Request(base + want, headers={**UA, 'Range': f'bytes=0-{size - 1}'})
        if hashlib.sha256(urllib.request.urlopen(r, timeout=120).read()).hexdigest() == sha:
            return f'{base}{want}#bytes=0-{size - 1}', 'first bytes of the archive volume (saved while the scan was still growing)'
    return None, None

def digest(p):
    h = hashlib.sha256(); m = hashlib.md5()
    with open(p, 'rb') as f:
        for b in iter(lambda: f.read(1 << 20), b''): h.update(b); m.update(b)
    return h.hexdigest(), m.hexdigest()

L3CODE = {'58sti': 'NST', '141md': 'NMD', '61tvs': 'NTV'}
NOTE = {'.json': 'NWS api.weather.gov response saved on 2026-11-02 (the API keeps no archive)',
        'keys.txt': 'S3 listing written by the test author (re-creatable)', 'dir.list': 'tgftp directory listing at download time (not archived)',
        'overlay.txt': 'derived from the NWS OUN El Reno 2013 damage KMZ and OSM roads (ElRenoCaseTest header)'}

def url_for(rel, md5, size, sha=None):
    n = os.path.basename(rel)
    m = re.match(r'(K[A-Z]{3})(\d{4})(\d\d)(\d\d)_\d{6}_V0\d(\.gz)?$', n)
    if m: return match(L2, f'{m[2]}/{m[3]}/{m[4]}/{m[1]}/{n}', md5, size, f'{m[2]}/{m[3]}/{m[4]}/{m[1]}/{n}', sha)
    m = re.match(r'TOKC_(\d{4})(\d\d)(\d\d)_(\d{6})\.bz2$', n)
    if m:
        k = f'{m[1]}/{m[2]}/{m[3]}/TOKC/TOKC{m[1]}{m[2]}{m[3]}_{m[4]}_V08'
        u, note = match(L2, k, md5, size, k, sha)
        lst = listing(L2, k)
        if not u and k in lst and k + '_MDM' in lst and lst[k][1] + lst[k + '_MDM'][1] == size:
            # NWS tgftp serves the TDWR volume with its MDM (metadata) record appended; Unidata stores them as two objects
            b = b''.join(urllib.request.urlopen(urllib.request.Request(L2 + x, headers=UA), timeout=120).read() for x in (k, k + '_MDM'))
            if hashlib.sha256(b).hexdigest() == sha: return f'{L2}{k} + {L2}{k}_MDM', 'tgftp file = archive _V08 + _V08_MDM concatenated'
        return u, note
    m = re.match(r'([A-Z]{3})_(N[A-Z]{2})_(\d{4})_(\d\d)_(\d\d)_(\d\d)_(\d\d)_(\d\d)$', n)
    if m: return match(L3, n, md5, size, n)
    m = re.match(r'(58sti|141md|61tvs)_(k|t)([a-z]{3})_(\d\d)(\d\d)Z\.bin$', n)
    if m:   # tgftp Level III snapshot on 2026-11-02; the Unidata Level III bucket keeps the same product
        site = (m[3] if m[2] == 'k' else 'OKC' if m[3] == 'okc' else m[3]).upper()
        return match(L3, f'{site}_{L3CODE[m[1]]}_2026_11_02_{m[4]}_', md5, size)
    m = re.match(r'SI\.([kt])([a-z]{3})_sn\.\d+$', n)
    if m:
        site = m[2].upper(); best = (None, None)
        for d in ('2026_11_01', '2026_11_02'):
            for hh in range(24):
                u, note = match(L3, f'{site}_NTV_{d}_{hh:02d}_', md5, size)
                if u and not note: return u, ''
        return best
    if n == 'tokc.raw':
        k = '2026/11/02/TOKC/TOKC20261102_051547_V08'; return match(L2, k, md5, size, k, sha)
    if n.startswith('chunks_') or '/chunks_' in rel:
        return None, 'real-time chunk (bucket keeps ~2 days); the chunks concatenated are byte-identical to l2/v036/KTLX20261102_111314_V06'
    return None, None

# Small files with no permanent public source are kept in the repo (app/src/test/fixtures-vendored/<path>)
VENDORED = ('l2/elreno/overlay.txt', 'l3/tvslive/', 'l3/v034/61tvs_', 'l3/v034/alerts_ok.json', 'l3/v034/warnings_ok_1325ct.json',
            'l3/v036/')   # v0.3.6: NWS alerts + zone geometry saved 4:00 PM CT Nov 2 (F9 / watch render)
NOT_USED = ('l2/elreno/page.html', 'l2/elreno/times.jpg', 'l2/elreno/path.kmz', 'l2/elreno/roads.json', 'l2/elreno/urls', 'l2/elreno/kmz/',
            'l2/tokc/tokc.raw', 'l2/tokc/series/dir.list', 'l3/c2024/keys.txt', 'l3/norman/keys.txt')
rows = []
for d in DIRS:
    for dp, _, fs in os.walk(os.path.join(ROOT, d)):
        for f in sorted(fs):
            p = os.path.join(dp, f); rel = os.path.relpath(p, ROOT); size = os.path.getsize(p)
            if rel.startswith(NOT_USED): continue
            sha, md5 = digest(p)
            try: url, note = url_for(rel, md5, size, sha)
            except Exception as e: url, note = None, f'lookup failed: {e}'
            if not url and rel.startswith(VENDORED):
                url = 'vendored'; note = (note or next((v for k, v in NOTE.items() if f.endswith(k)), 'tgftp Level III snapshot (not in the Level III archive)')) + '; kept in app/src/test/fixtures-vendored'
                vd = os.path.join(os.path.dirname(os.path.abspath(__file__)), '../../app/src/test/fixtures-vendored', rel)
                os.makedirs(os.path.dirname(vd), exist_ok=True); open(vd, 'wb').write(open(p, 'rb').read())
            if not url and not note:
                note = next((v for k, v in NOTE.items() if f.endswith(k)), 'no permanent public source found')
            rows.append((rel, sha, size, url or '-', note or ''))
            print(rel, (url or '-')[:90], note or '', file=sys.stderr)
# real-time chunks: the volume's chunks concatenated are byte-identical to the archive file, so each chunk is a byte
# range of the archive object (checked here against the local copies)
for d, vol in (('l2/v036/chunks_KTLX_40', 'l2/v036/KTLX20261102_111314_V06'), ('l2/v036/chunks_KTLX_41', 'l2/v036/KTLX20261102_111645_V06'),
               ('l2/v036/chunks_KTLX_42', 'l2/v036/KTLX20261102_112017_V06')):
    whole = open(os.path.join(ROOT, vol), 'rb').read(); off = 0
    url = next(r[3] for r in rows if r[0] == vol)
    for i, r in sorted(((i, r) for i, r in enumerate(rows) if r[0].startswith(d + '/')), key=lambda x: int(x[1][0].rsplit('-', 2)[1])):
        part = whole[off:off + r[2]]
        assert hashlib.sha256(part).hexdigest() == r[1], r[0]
        rows[i] = (r[0], r[1], r[2], f'{url}#bytes={off}-{off + r[2] - 1}', 'real-time chunk (chunk bucket keeps ~2 days) = byte range of the archive volume')
        off += r[2]
    assert off == len(whole)
rows.sort()
out = sys.argv[2] if len(sys.argv) > 2 else 'fixtures-manifest.tsv'
with open(out, 'w') as o:
    o.write('# Red Dirt Radar test fixtures: path (relative to fixtures dir)\tsha256\tsize\turl ("-" = no permanent public source)\tnote\n')
    for r in rows: o.write('\t'.join(map(str, r)) + '\n')
print(f'{len(rows)} files, {sum(r[3] != "-" for r in rows)} with a public URL', file=sys.stderr)
