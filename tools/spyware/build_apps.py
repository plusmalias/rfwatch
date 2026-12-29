#!/usr/bin/env python3
"""Builds core/src/main/resources/spyware/apps/ from the hand-written lists in ./apps and public certificate lists.

Usage: python3 -I tools/spyware/build_apps.py <folder of cloned sources> <resolved microG pairs.tsv>
Sources, commits and licences are in spyware/apps/SOURCES.md. Nothing from the sources is run; they are read as text.
"""
import base64, hashlib, json, os, re, sys
from collections import Counter

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, '../../core/src/main/resources/spyware/apps')
SRC, PAIRS = sys.argv[1], sys.argv[2]
PKG = re.compile(r'^[A-Za-z][\w]*(\.[A-Za-z0-9_][\w]*)*$')
BANNED = re.compile(r'\b(clean|safe|safely|protected|infected|hacked|threat)\b|\u2014', re.I)

def rows(name):
    maker = ''
    for line in open(os.path.join(HERE, 'apps', name), encoding='utf-8'):
        line = line.rstrip('\n')
        if line.startswith('@maker '): maker = line[7:]
        elif line and line[0] != '#': yield maker, line.split('|')

# ---- What each app is ----
apps = {}
for f in ('android.txt', 'google.txt', 'samsung.txt', 'makers.txt', 'store.txt'):
    for maker, c in rows(f):
        assert len(c) == 3 and all(c), (f, c)
        p = c[0].replace('~', 'com.samsung.android.').replace('^', 'com.sec.android.')
        assert PKG.match(p), p
        assert not BANNED.search(c[2]), c
        if p in apps: print('given twice, keeping the first:', p); continue
        apps[p] = (c[1], c[2], maker)
families = [c for _, c in rows('families.txt')]
popular = [c for _, c in rows('popular.txt')]

# ---- Who signs what ----
AOSP_TEST_KEYS = {}   # published with Android's source, so anyone can sign with them
for f in sorted(os.listdir(os.path.join(SRC, 'aospkeys'))):
    m = re.search(r'BEGIN CERTIFICATE-----(.*?)-----END', open(os.path.join(SRC, 'aospkeys', f)).read(), re.S)
    if m: AOSP_TEST_KEYS[hashlib.sha256(base64.b64decode(m[1])).hexdigest().upper()] = f.split('.')[0]
assert len(AOSP_TEST_KEYS) >= 8

certs = {}   # package or pattern -> {certificate: set of sources}
def add(p, cert, source):
    cert = cert.upper().replace(':', '')
    assert re.fullmatch(r'[0-9A-F]{64}|[0-9A-F]{40}', cert), (p, cert)
    if cert not in AOSP_TEST_KEYS: certs.setdefault(p, {}).setdefault(cert, set()).add(source)
def text(*path): return open(os.path.join(SRC, *path), encoding='utf-8', errors='replace').read()

for f, s in (('bw_google.json', 'gpm'), ('bw_comm.json', 'bitwarden')):
    for a in json.loads(text(f))['apps']:
        for g in a['info']['signatures']:
            if g['build'] == 'release' and not a['info']['package_name'].endswith(('.debug', '.local')):
                add(a['info']['package_name'], g['cert_fingerprint_sha256'], s)
av = text('soupslurpr_AppVerifier/app/src/main/kotlin/dev/soupslurpr/appverifier/InternalVerificationInfoDatabase.kt')
seen_on_site = set()   # AppVerifier says where it saw each key; the maker's own website is as good as a second source
for block in re.split(r'InternalDatabaseVerificationInfo\(', av)[2:]:
    m = re.match(r'\s*"([^"]+)"', block)
    for c in re.findall(r'"((?:[0-9A-F]{2}:){31}[0-9A-F]{2})"', block) if m else (): add(m[1], c, 'appverifier')
    if m and 'Source.WEBSITE' in block: seen_on_site.add(m[1])
gos = text('gosfb/services/core/java/com/android/server/pm/ext/PackageExtInit.java')
names = dict(re.findall(r'String (\w+)_NAME = "([^"]+)"', text('gosfb/core/java/android/ext/PackageId.java')))
for key, body in re.findall(r'case (\w+)_NAME -> validate\((.*?)\);', gos, re.S):
    # 1975B2F1 is Google's own debug key, not used for released apps.
    for c in re.findall(r'"([0-9a-f]{64})"', body):
        if key in names and not c.startswith('1975b2f1'): add(names[key], c, 'grapheneos')
mg = text('sdk/KnownGooglePackages.kt')
for p, _, c in re.findall(r'PackageAndCertHash\("([^"]+)", ?(SHA1|SHA256), ?"([0-9a-f]+)"', mg): add(p, c, 'microg')
main = re.search(r'PRIVILEGED_CERT_HASHES = listOf\((.*?)\)', mg, re.S)[1] + re.search(r'APP_CERT_HASHES = listOf\((.*?)\)', mg, re.S)[1]
for c in re.findall(r'[0-9a-f]{64}', main):
    for p in ('com.google.*', 'com.android.chrome', 'com.android.vending'): add(p, c, 'microg')
for line in open(PAIRS):
    p, c = line.split()
    # For these two the source lists its own replacement parts, not Google's.
    if p not in ('com.google.android.gms', 'com.android.vending'): add(p, c, 'microg-pairs')
for name, body in re.findall(r'package="([^"]+)">(.*?)</signature>', text('uamp.xml'), re.S):
    for c in re.findall(r'<key release="true">\s*([0-9A-Fa-f:]+)\s*</key>', body):
        if not c.lower().startswith('19:75:b2:f1'): add(name, c, 'uamp')
# Single values read from each maker's own published library; see SOURCES.md for the file.
for c in ('25a9b2d2745c098361edaa3b87936dc29a28e7f1', '80abdd17dcc4cb3a33815d354355bf87c9378624', '88df4d670ed5e01fc7b3eff13b63258628ff5a00',
          'd834ae340d1e854c5f4092722f9788216d9221e5', '1cbedd9e7345f64649bad2b493a20d9eea955352', '4b3d76a2de89033ea830f476a1f815692938e33b'):
    add('com.spotify.music', c, 'spotify')
add('com.venmo', base64.b64decode('x34mMawEUcCG8l95riWCOK+kAJYejVmdt44l6tzcyUc=').hex(), 'braintree')
add('com.microsoft.windowsintune.companyportal', base64.b64decode('1L4Z9FJCgn5c0VLhyAxC5O9LdlE=').hex(), 'microsoft')

fdroid = {f[:-4] for f in os.listdir(os.path.join(SRC, 'fdroiddata/metadata')) if f.endswith('.yml')}
for p in sorted(apps.keys() & fdroid):   # the developer's own key, for apps already described above
    m = re.search(r'^AllowedAPKSigningKeys:(.*?)(?=^\S)', text('fdroiddata/metadata', p + '.yml') + '\nX', re.M | re.S)
    for c in re.findall(r'[0-9a-fA-F]{64}', m[1]) if m else (): add(p, c, 'fdroid')

# Every key we know the maker to use is listed, from the maker (its website, or Google's passkey list, which makers apply to),
# or agreed by two sources, and nobody else re-signs the app. Only these can ever be called DIFFERENT.
FULL = '''com.whatsapp org.thoughtcrime.securesms org.telegram.messenger.web com.google.android.youtube com.google.android.apps.maps
com.google.android.inputmethod.latin com.android.chrome com.chrome.beta com.chrome.dev org.mozilla.firefox com.brave.browser com.microsoft.emmx
com.opera.browser com.vivaldi.browser com.duolingo 
ch.protonmail.android me.proton.android.drive proton.android.pass me.proton.android.calendar com.valvesoftware.android.steam.community'''.split()
for p in FULL:
    assert p in certs and p not in fdroid, p
    s = {s for v in certs[p].values() for s in v}
    if not ('gpm' in s or len(s) > 1 or p in seen_on_site): sys.exit(f'{p}: one source is not enough to call another certificate wrong')

honest = sorted(p for p in fdroid if p.startswith(('com.android.', 'com.google.', 'android.'))) + \
    ['com.android.bankabc', 'android.AbcApplication']   # Agricultural Bank of China; ABC News (Australia)

# ---- Look-alike letters: every character Unicode says can be mistaken for a plain letter or digit ----
looks = {}
for line in text('confusables.txt').lstrip('\ufeff').splitlines():
    m = re.match(r'([0-9A-F]+) ;\t([0-9A-F]+) ;', line)
    if m and int(m[1], 16) > 127 and int(m[2], 16) < 128 and chr(int(m[2], 16)).isalnum():
        looks.setdefault(chr(int(m[2], 16)), []).append(chr(int(m[1], 16)))

# ---- Write ----
os.makedirs(OUT, exist_ok=True)
def write(name, lines):
    with open(os.path.join(OUT, name), 'w', encoding='utf-8', newline='\n') as f: f.write('\n'.join(lines) + '\n')
write('apps.tsv', ['# package\tname\twhat it does\tmaker. Made by tools/spyware/build_apps.py'] +
      ['\t'.join((p,) + apps[p]) for p in sorted(apps)] + ['\t'.join((c[0], '', c[1], c[2])) for c in families])
write('good_certs.tsv', ['# package\tF = every current key is listed\tcertificates, SHA-256 or SHA-1\tsources. Made by tools/spyware/build_apps.py'] +
      ['\t'.join((p, 'F' if p in FULL else '', ','.join(sorted(certs[p])), ','.join(sorted({s for v in certs[p].values() for s in v})))) for p in sorted(certs)])
write('popular.tsv', ['# name\tpackages that may use it\tmaker'] + ['\t'.join(c) for c in popular])
write('honest_names.txt', ['# Real apps whose package name starts like a part of Android or Google'] + honest)
write('lookalikes.tsv', ['# plain letter\tcharacters that look like it (Unicode confusables.txt)'] + [k + '\t' + ''.join(looks[k]) for k in sorted(looks)])
write('test_keys.txt', ["# Android's public test keys (SHA-256). Anyone can sign with these, so they prove nothing."] + [f'{k}\t{v}' for k, v in sorted(AOSP_TEST_KEYS.items())])
n = Counter(s for v in certs.values() for s in {x for y in v.values() for x in y})
print(f'{len(apps)} apps, {len(families)} families, {len(certs)} signed records ({sum(map(len, certs.values()))} certificates), {len(FULL)} full, {len(honest)} honest names')
print('records per source:', dict(n)); print('by maker:', Counter(v[2] for v in apps.values()).most_common(8))
