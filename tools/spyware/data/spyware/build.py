#!/usr/bin/env python3
"""Builds indicators.tsv, indicators_held.tsv, families.tsv and counts.json for government, hired and targeted Android spyware.

  python3 -I build.py

Reads text files only: the cloned repos in ../../downloads/spyware, report_hashes.tsv (hashes read out of reports by script),
handwritten_indicators.txt and handwritten_families.txt. Nothing from the repos is run. SOURCES.md explains each source id.
"""
import collections, csv, json, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
D = os.path.join(HERE, '..', '..', 'downloads', 'spyware') + os.sep
HEX = {'cert_sha1': 40, 'cert_sha256': 64, 'apk_sha256': 64, 'apk_sha1': 40, 'apk_md5': 32}
BYLEN = {64: 'apk_sha256', 40: 'apk_sha1', 32: 'apk_md5'}
PKG = re.compile(r'^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$')
HOST = re.compile(r'^(?=.{4,253}$)(?:[a-z0-9_](?:[a-z0-9_-]{0,61}[a-z0-9_])?\.)+(?:[a-z]{2,24}|xn--[a-z0-9-]{2,59})$')
CATS = 'stalkerware parental tracking remote_access mercenary state banker rat spyloan adware fraud trojan hacktool other'.split()
# Terms that do not fit a GPL-3.0 app: kept apart so the owner can decide, the same way the malware list does it.
HELD = {'zimperium', 'drweb', 'citizenlab'}  # citizenlab is CC BY-NC-SA: no commercial use, which the GPL does not allow us to add
# Keys anyone can sign with.
PUBLIC_KEYS = {'61ed377e85d386a8dfee6b864bd85b0bfaa5af81', '27196e386b875e76adf700e7ea84e4c6eee33dfa'}
# Honest or shared sites that turn up in the lists. The bare host is never a sign of spyware; a named sub-host of one can be.
HONEST = set('''google.com play.google.com drive.google.com docs.google.com goo.gl youtube.com facebook.com twitter.com whatsapp.com telegram.org api.telegram.org t.me
 dropbox.com www.dropbox.com bit.ly tinyurl.com is.gd ow.ly github.com raw.githubusercontent.com gitlab.com pastebin.com firebaseio.com appspot.com firebasestorage.app firebasedatabase.app
 azurewebsites.net ddns.net zapto.org ngrok.io 000webhostapp.com vercel.app netlify.app github.io herokuapp.com blogspot.com wordpress.com weebly.com atwebpages.com kesug.com nsupdate.info
 myftp.org hopto.org duckdns.org amazonaws.com cloudfront.net mediafire.com mega.nz apple.com microsoft.com 3.tcp.ngrok.io apkpure.com android.com ip-api.com androidd.com'''.split())
NOT_TIED = ('vultrusercontent.com', 'poneytelecom.eu')  # names a hosting firm gives to a rented machine: the next customer gets them too

# Package names no honest app would use. Everything else is weak: generic, copied from a real app, or posing as a part of Android.
STRONG_PKG = set('''org.util.carriersvc it.taog sys.base.service com.android.cored com.android.corew com.google.bat com.huaweisettingsapp.mkz com.linkedln.service
 com.oneplussync.bat cm.google.android.apps.assistant com.serv.services com.accesibilityservice com.adobe.flash.listen.beta com.adobe.flash.listen.jni com.adobe.flash.listen.dex
 remote.google.rt.googleservice org.thoughtcrime.securesmsplus org.telegram.FlyGram eu.siacs.bingechat eu.siacs.chatico com.android.henbox com.android.vivibox
 com.android.genbox com.android.cicibox com.android.webbox com.android.boxwe com.android.hantool'''.split())

fam, rows, left, dup = {}, {}, collections.Counter(), collections.Counter()

def lines(p):
    with open(D + p, encoding='utf-8-sig', errors='replace') as f:
        for l in f:
            l = l.strip()
            if l and not l.startswith('#'): yield l

def table(p):
    with open(D + p, encoding='utf-8-sig', errors='replace', newline='') as f: yield from csv.DictReader(f)

def host(v):
    """A host name from a defanged address, or None for a bare IP or a shared site."""
    v = v.strip().strip("'\"` ").lower().replace('[.]', '.').replace('[:]', ':').replace('[://]', '://').replace('hxxp', 'http')
    v = re.sub(r'^[a-z]+:/+', '', v)
    v = re.split(r'[/:?#\s]', v)[0].strip('.')
    if re.fullmatch(r'[0-9.]+', v): left['bare IP address'] += 1; return None
    if not HOST.match(v) or v.endswith('.comv'): left['not a host name: ' + v[:50]] += 1; return None
    if v in HONEST or v.endswith(NOT_TIED): left['honest or shared site'] += 1; return None
    return v

def add(kind, value, family, source, seen='', strength='strong', note=''):
    if family not in fam: sys.exit('No family record: ' + family)
    if kind == 'domain':
        value = host(value)
        if value is None: return
        if value.startswith('www.'): value = value[4:]
    elif kind == 'pkg':
        if not PKG.match(value): left['not a package name: ' + value[:50]] += 1; return
    else:
        value = value.strip().lower()
        if not re.fullmatch('[0-9a-f]{%d}' % HEX[kind], value): sys.exit(f'Bad {kind}: {value} ({source})')
        if value in PUBLIC_KEYS: strength, note = 'weak', 'public signing key'
    if seen and not re.fullmatch(r'20\d\d(-(0[1-9]|1[0-2]))?', seen): sys.exit(f'Bad date {seen} ({source})')
    old = rows.get((kind, value))
    if old:
        dup[source if old[2] == source else f'{source} already in {old[2]}'] += 1
        if strength == 'weak': old[1] = 'weak'
        return
    rows[(kind, value)] = [family, strength, source, seen, re.sub(r'\s+', ' ', note)]

def pkg(v, family, source, seen='', note=''): add('pkg', v, family, source, seen, 'strong' if v in STRONG_PKG else 'weak', note)
def digest(v, family, source, seen='', strength='strong', note=''):
    v = v.strip()
    if len(v) not in BYLEN: left[f'hash with {len(v)} digits, a slip in the source ({source})'] += 1; return
    add(BYLEN[len(v)], v, family, source, seen, strength, note)

# ---------- families ----------
for n, l in enumerate(open(os.path.join(HERE, 'handwritten_families.txt'), encoding='utf-8'), 1):
    l = l.strip()
    if not l or l.startswith('#'): continue
    c = [x.strip() for x in l.split('|')]
    if len(c) != 8: sys.exit(f'Family line {n}: {len(c)} fields, not 8')
    if c[1] not in CATS: sys.exit(f'Family line {n}: category {c[1]}')
    if c[0] in fam: sys.exit(f'Family line {n}: twice')
    if not re.match(r'https?://', c[7]) or len(c[7].split()) > 2: sys.exit(f'Family line {n}: needs one or two links')
    bad = re.search(r'\b(clean|safe|protected|all clear|infected|hacked|threat)\b|\u2014|\t', ' '.join(c[3:6]), re.I)
    if bad: sys.exit(f'Family line {n}: word not used in the app: {bad[0]}')
    fam[c[0]] = c

# ---------- 1. reports read page by page (first, so the report that named a sample gets the credit) ----------
for l in open(os.path.join(HERE, 'handwritten_indicators.txt'), encoding='utf-8'):
    if l.startswith('#') or not l.strip(): continue
    c = [x.strip() for x in l.split('|')]
    add(c[0], c[1], c[2], c[4], c[5], c[3], c[6])
# Listed on the page but not apps: two certificates in the BadBazaar list (one of them iOS) and a builder's helper file.
NOT_APK = {'87a3d3f9bb6c78a5e71cfdf9975ca6a083dd5ebc', '55191348eb763dc853a719c0f3defdbe354127db', '39efa0d20b740cd45feaac4d25981d72d3e2fa7b'}
for l in open(os.path.join(HERE, 'report_hashes.tsv'), encoding='utf-8'):
    if l.startswith('#') or not l.strip(): continue
    k, v, f, s, seen = l.rstrip('\n').split('\t')
    if v in NOT_APK: left['in a report, but not an app file'] += 1; continue
    add(k, v, f, s, seen)

# ---------- 2. MVT indicators (MIT) ----------
M = 'mvt-project_mvt-indicators/'
for d, f, seen in (('2022-06-23_rcs_lab', 'Hermit', '2022-06'), ('2023-07-25_wyrmspy_dragonegg', 'WyrmSpy and DragonEgg', '2023-07'), ('2024-12-25_eaglemsgspy', 'EagleMsgSpy', '2024-12'),
                   ('2026-04-09_sio_spyrtacus', 'Spyrtacus', '2026-04'), ('2026-04-23_ips_morpheus', 'Morpheus', '2026-04'), ('2026-05-26_btmob', 'BTMOB', '2026-05'),
                   ('2026-12-03_robco_ultramob', 'UltraMob', '2026-12'), ('ResidentBat', 'ResidentBat', '2025'), ('cellebrite', 'Cellebrite phone extraction app', '2025'), ('intellexa_predator', 'Predator', '')):
    for file, kind in (('domains.txt', 'domain'), ('package_names.txt', 'pkg'), ('sha256.txt', 'apk_sha256'), ('package_cert_hashes.txt', None)):
        if not os.path.exists(D + M + d + '/' + file): continue
        for v in lines(M + d + '/' + file):
            if v == 'com.mkv.MobAssistance': left['iPhone app id (UltraMob)'] += 1
            elif kind == 'pkg': pkg(v, f, 'mvt', seen)
            elif kind: add(kind, v, f, 'mvt', seen)
            elif len(v) == 64: add('cert_sha256', v, f, 'mvt', seen)
            else: left['certificate published only as MD5, which the app cannot match (UltraMob)'] += 1

# ---------- 3. Amnesty International (CC BY) ----------
A = 'AmnestyTech_investigations/'
N = A + '2024-12-16_serbia_novispy/'
for v in lines(N + 'package_names.txt'): pkg(v, 'NoviSpy', 'amnesty', '2024-12')
for v in lines(N + 'package_cert_hashes.txt'): add('cert_sha256', v, 'NoviSpy', 'amnesty', '2024-12')
for v in lines(N + 'sha256.txt'): add('apk_sha256', v, 'NoviSpy', 'amnesty', '2024-12')
for r in table(A + '2020-09-25_finfisher/sha256.csv'):
    if 'Android' in r['Description']: add('apk_sha256', r['sha256'], 'FinSpy', 'amnesty', '2019')
    else: left['Amnesty FinFisher file for another system'] += 1
for r in table(A + '2018-08-01_nso/indicators.csv'): add('domain', r['domain_name'], 'Pegasus', 'amnesty', '2018-08')
for p, f, seen in (('2019-10-10_nso_morocco', 'Pegasus', '2019-10'), ('2021-07-18_nso', 'Pegasus', '2021-07'), ('2021-12-16_cytrox', 'Predator', '2021-12'),
                   ('2023-03-29_android_campaign', 'Variston Android spyware', '2023-03'), ('2024-05-02_wintego_helios', 'Wintego Helios', '2024-05')):
    for v in lines(A + p + '/domains.txt'): add('domain', v, f, 'amnesty', seen)
for v in lines(A + '2021-10-07_donot/domains.txt'):
    if re.match(r'(apk|and)\w*\.', v): add('domain', v, 'DoNot Team Android spyware', 'amnesty', '2021-10')
    else: left['Amnesty Togo address not marked Android'] += 1

# ---------- 4. held: Citizen Lab (after Amnesty, which lists most of the same addresses) ----------
for d, seen in (('201608_NSO_Group', '2016-08'), ('201706_RecklessExploit', '2017-06'), ('201706_RecklessRedux', '2017-06'), ('201810_TheKingdomCameToCanada', '2018-10')):
    for r in table('citizenlab_malware-indicators/' + d + '/iocs.csv'):
        if r['type'] == 'domain': add('domain', r['value'], 'Pegasus', 'citizenlab', seen)
add('apk_md5', '8ebeb3f91cda8e985a9c61beb8cdde9d', 'DroidJack', 'citizenlab', '2016-08')

# ---------- 5. ESET (BSD-2) ----------
def eset(d): return open(D + 'eset_malware-ioc/' + d + '/README.adoc', encoding='utf-8').read().replace('[.]', '.')
E_SHA = re.compile(r'^\|? ?`?([0-9A-Fa-f]{40})`?\b', re.M)
DEX = {'E71F1484B1E3ACB4C8E8525BA1F5F8822AB7238B', '16C8725362D1EBC8443C97C5AB79A1B6428FF87D', '8B103D0AA37E5297143E21949471FD4F6B2ECBAA'}  # two dex files, one Windows DLL
TOSPY = {'03FE2FCF66F86A75242F6112155134E66BC586CB', 'B22D58561BB64748F0D2E57B06282D6DAF33CC68', 'BDC16A05BF6B771E6EDB79634483C59FE041D59B',
         'DB9FE6CC777C68215BB0361139119DAFEE3B3194', 'DE148DDFBF879AB2C12537ECCCDD0541A38A8231', 'CE378AE427E4BD70EAAED204C51811CD74F9A294'}
TOSPY_HOSTS = {'noblico.net', 'ai-messenger.co', 'spiralkey.co', 'store.latestversion.ai', 'store.appupdate.ai', 'totokupdate.ai'}
for d, f, seen in (('aridspy', 'AridSpy', '2024-06'), ('vajraspy', 'VajraSpy', '2024-02'), ('gref', 'BadBazaar', '2023-08'), ('gravityrat', 'GravityRAT', '2023-06'), ('kamran', 'Kamran', '2023-11'),
                   ('ghostchat', 'GhostChat', '2026-01'), ('prospytospy', 'ProSpy', '2025-10'), ('virtual_invaders', 'XploitSPY', '2024-04'), ('evilvideo', 'SpyNote', '2024-07')):
    t = eset(d)
    for v in E_SHA.findall(t):
        if v.upper() in DEX: left['ESET file that is not an app'] += 1
        else: add('apk_sha1', v, 'ToSpy' if v.upper() in TOSPY else f, 'eset', seen)
    for v in re.findall(r'`((?:org|eu|com)\.[A-Za-z0-9_.]+)`', t):
        if v in STRONG_PKG or d == 'kamran': add('pkg', v, f, 'eset', seen)
    net = t.split('etwork', 1)
    if len(net) == 2:
        for v in sorted(set(re.findall(r'(?<![/\w.-])((?:[a-z0-9_-]+\.)+(?:com|net|org|info|io|co|ai|uk|ws|app|website))(?![\w.-])', net[1]))):
            if 'welivesecurity' not in v: add('domain', v, 'ToSpy' if v in TOSPY_HOSTS else f, 'eset', seen)
for v in re.findall(r'^\|`([0-9A-F]{40})` \|\w+\.apk ', eset('scarcruft'), re.M): add('apk_sha1', v, 'BirdCall', 'eset', '2026-05')

# ---------- 6. Volexity (BSD-2) ----------
for r in table('volexity_threat-intel/2023/2023-09-22 EvilBamboo/indicators/iocs.csv'):
    v, k, t = r['value'].strip(), r['entity_type'], r['description'].strip()
    if k == 'file' and t in ('BADBAZAAR', 'BADSIGNAL', 'BADSOLAR'): digest(v, 'BadBazaar', 'volexity', '2023-09', note=t.replace('BAD', 'Bad').capitalize() if t != 'BADBAZAAR' else '')
    elif k == 'hostname' and re.search(r'BAD(BAZAAR|SIGNAL|SOLAR)', t): add('domain', v, 'BadBazaar', 'volexity', '2023-09')
    else: left['Volexity row not tied to one Android tool'] += 1

# ---------- 7. Meta (MIT) ----------
F = 'facebook_threat-research/indicators/csv/'
def meta(file, rules, seen):
    for r in table(F + file):
        t = r['comment'] or ''
        for rx, f in rules:
            if re.search(rx, t):
                if r['indicator_type'] == 'domain_name': add('domain', r['indicator_value'], f, 'meta', seen)
                elif r['indicator_type'] in ('md5', 'sha1', 'sha256'): digest(r['indicator_value'], f, 'meta', seen)
                break
        else: left['Meta row not marked Android'] += 1
meta('2021_03_taking_action_against_hackers_in_china.csv', ((r'Plugin ?Phantom', 'PluginPhantom'), (r'Action ?Spy', 'ActionSpy')), '2021-03')
meta('2021_04_taking_action_against_hackers_in_palestine.csv', ((r'PSS Android', 'PSS Android spyware'), (r'Arid Viper: Android', 'Arid Viper spyware'), (r'^SpyNote', 'SpyNote')), '2021-04')
meta('2021_11_action_against_hackers_in_pakistan_and_syria.csv', ((r'PJobRAT', 'PJobRAT'), (r'Mayhem', 'Mayhem'), (r'SpyMax|SpyNote', 'SpyNote'), (r'APT-C-27: (Fake|Troj|Used by SEA|Distribution of Silver)', 'Goldmouse Android spyware'),
     (r'APT-C-37: Fake', 'APT-C-37 Android spyware')), '2021-11')
meta('2021_12_taking_action_against_surveillance_for_hire.csv', ((r'Cytrox', 'Predator'),), '2021-12')
meta('2022_08_metas_adversarial_threat_report_q2.csv', ((r'Dracarys', 'Dracarys'),), '2022-08')
add('apk_sha256', '35552112fcf0190c882e35de55f4b9c11e30e8144c39571c620da75fe5c70135', 'Bahamut spyware', 'meta', '2023-05')

# ---------- 8. Cisco Talos (CC0) ----------
for v in lines('Cisco-Talos_IOCs/2023/10/arid-viper-mobile-spyware.txt'):
    if re.fullmatch(r'[0-9a-fA-F]{64}', v): add('apk_sha256', v, 'Arid Viper spyware', 'talos', '2023-10')
    else: add('domain', v, 'Arid Viper spyware', 'talos', '2023-10')
part = ''
for v in lines('Cisco-Talos_IOCs/2024/06/cosmic-leopard.txt'):
    if re.fullmatch(r'[0-9a-fA-F]{64}', v):
        if part == 'GravityRAT Android': add('apk_sha256', v, 'GravityRAT', 'talos', '2024-06')
        else: left['Talos Cosmic Leopard file for another system'] += 1
    elif re.fullmatch(r'[A-Za-z ]+', v): part = v

# ---------- 9. Sophos, Unit 42 ----------
for r in csv.reader(open(D + 'sophoslabs_IoCs/Android-pakchat.csv', encoding='utf-8-sig')):
    if r[0] == 'sha256' and '.dex' not in r[2]:
        add('apk_sha256', r[1], 'PakChat', 'sophos', '2021-01', note='' if 'test app' not in r[2] else 'test build')
        for p in re.findall(r'\((com\.[\w.]+)\)', r[2]): pkg(p, 'PakChat', 'sophos', '2021-01', 'the real app uses this name')
    elif r[0] == 'domain': add('domain', r[1], 'PakChat', 'sophos', '2021-01')
for r in table('pan-unit42_iocs/henbox/henbox_samples.csv'):
    d = re.match(r'(\d\d)/(\d\d)/(\d{4})', r['first_seen'] or '')
    seen = f'{d[3]}-{d[2]}' if d else ''
    add('apk_sha256', r['sha256'], 'HenBox', 'unit42', seen)
    if r['apk_package_name']: pkg(r['apk_package_name'].strip(), 'HenBox', 'unit42', seen)

# ---------- 10. held: Doctor Web, Zimperium ----------
t = open(D + 'DoctorWebLtd_malware-iocs/Android.Backdoor.916.origin/README.adoc', encoding='utf-8').read().replace('[.]', '.')
for h, p, _, c in re.findall(r'^\| ([0-9a-f]{40}) \| ([\w.]+)\s*\|([^|]*)\|\s*([0-9a-f]{40})', t, re.M):
    add('apk_sha1', h, 'Android.Backdoor.916', 'drweb', '2025-08'); pkg(p, 'Android.Backdoor.916', 'drweb', '2025-08')
    add('cert_sha1', c, 'Android.Backdoor.916', 'drweb', '2025-08')
for v in re.findall(r'^((?:[a-z0-9-]+\.)+[a-z]{2,12})$', t, re.M): add('domain', v, 'Android.Backdoor.916', 'drweb', '2025-08')
add('apk_sha1', 'ce71efb93cf4d79bf431d8edfbae7b8b7b55fe44', 'Android.Spy.1292', 'drweb', '2025-04')
add('domain', 'detect-infohelp.com', 'Android.Spy.1292', 'drweb', '2025-04')
for d, f, seen in (('2025-01-DoNot', 'DoNot Team Android spyware', '2025-01'), ('2025-10-ClayRat', 'ClayRat', '2025-10'), ('2025-12-ClayRatv3', 'ClayRat', '2025-12')):
    for file in ('apks.csv', 'droppers.csv', 'domains.csv', 'c2.csv'):
        p = 'Zimperium_IOC/' + d + '/' + file
        if not os.path.exists(D + p): continue
        for v in lines(p):
            v = v.strip(',"')
            if file in ('apks.csv', 'droppers.csv'):
                if re.fullmatch('[0-9a-fA-F]{64}', v): add('apk_sha256', v, f, 'zimperium', seen)
                else: left['Zimperium header or other text'] += 1
            else: add('domain', v, f, 'zimperium', seen)

# ---------- 11. RedDrip7 (GPL-3.0). Last, so a named report keeps the credit. Its folders are groups, so some rows are tools the group only used. ----------
R = {'APT15': 'APT15 Android spyware', 'PKPLUG': 'HenBox', 'APT-Q-63': 'Arid Viper spyware', 'Donot': 'DoNot Team Android spyware', 'C-Major': 'Transparent Tribe Android spyware', 'OceanLotus': 'OceanLotus Android spyware',
     'Confucius': 'Confucius Android spyware', 'BladeEagle': 'BladeHawk Android spyware', 'APT-Q-64': 'Goldmouse Android spyware', 'ZooPark': 'ZooPark', 'Domestic Kitten': 'FurBall', 'APT-Q-67': 'APT-C-37 Android spyware',
     'Urpage': 'Urpage Android spyware', 'APT-Q-60': 'Molerats Android spyware', 'BITTER': 'BITTER Android spyware', 'Guardzoo': 'GuardZoo', 'Gamaredon Group': 'BoneSpy and PlainGnome', 'MuddyWater': 'MuddyWater Android spyware',
     'OilAlpha': 'OilAlpha Android spyware', 'SnowLeopard': 'SnowLeopard Android spyware', 'APT37': 'APT37 Android spyware', 'Kimsuky': 'Kimsuky Android spyware', 'eXotic Visit': 'XploitSPY', 'Dark Caracal': 'Pallas',
     'HackingTeam': 'Skygofree', 'Kasablanka': 'Kasablanka Android spyware', 'KONNI': 'Konni Android spyware', 'Lazarus Group': 'Lazarus Android spyware', 'APT-Q-62': 'Sphinx Android spyware', 'Cosmic Leopard': 'GravityRAT',
     'ModifiedElephant': 'ModifiedElephant Android malware', 'Earth Minotaur': 'MOONSHINE', 'Poisoned News': 'dmsSpy'}
RX = re.compile(r'^\|\[([0-9a-fA-F]{32})\]\([^)]*\)\|([^|]*)\|([^|]*)\|([^|]*)\|([^|]*)\|')
B = D + 'RedDrip7_APT_Digital_Weapon' + os.sep
for d in sorted(os.listdir(B)):
    p = os.path.join(B, d, d + '_hash.md')
    if not os.path.exists(p): continue
    for l in open(p, encoding='utf-8', errors='replace'):
        m = RX.match(l)
        if not m or m[2].strip().lower() != 'android': continue
        if d not in R: left['RedDrip7 folder with one or two Android rows or not spyware: ' + d] += 1; continue
        name = m[5].strip()
        if name.lower().endswith(('.zip', '.rar', '.dex', '.jar')): left['RedDrip7 archive or part'] += 1; continue
        odd = re.search(r'apkpure|org\.adaway|psyberia|sameapk\.com', name, re.I)
        seen = m[4][:7] if re.match(r'20\d\d-\d\d', m[4]) else ''
        add('apk_md5', m[1], R[d], 'reddrip7', seen, 'weak' if odd else 'strong', 'file name suggests a copy of a real app' if odd else '')

# ---------- write ----------
def write(name, keep, head):
    ks = sorted((k for k in rows if keep(rows[k])), key=lambda k: (list(HEX).index(k[0]) if k[0] in HEX else -1 if k[0] == 'pkg' else 9, rows[k][0].lower(), k[1]))
    with open(os.path.join(HERE, name), 'w', encoding='utf-8', newline='\n') as f:
        f.write('# kind\tvalue\tfamily\tcategory\tstrength\tsource\tseen\tnote\n' + head)
        for k in ks:
            fm, st, s, seen, note = rows[k]
            f.write('\t'.join((k[0], k[1], fm, fam[fm][1], st, s, seen, note)) + '\n')
    return ks
main = write('indicators.tsv', lambda r: r[2] not in HELD, '# Built by build.py. A domain here means that exact host or anything under it.\n')
held = write('indicators_held.tsv', lambda r: r[2] in HELD, '# Built by build.py. Sources whose terms do not fit: not for the app unless the owner says so. See SOURCES.md.\n')
with open(os.path.join(HERE, 'families.tsv'), 'w', encoding='utf-8', newline='\n') as f:
    f.write('# family\tcategory\taliases\tdoes\thides\tsold_as\tseen\trefs\n# Lists are split by "; ". refs are split by a space. hides also says how it gets on the phone; sold_as also says who used it on whom.\n')
    for c in fam.values(): f.write('\t'.join([c[0], c[1], '; '.join(x.strip() for x in c[2].split(';') if x.strip()), '; '.join(x.strip() for x in c[3].split(';') if x.strip())] + c[4:]) + '\n')

def tally(ks, i): return {s: dict(collections.Counter(k[0] for k in ks if rows[k][i] == s)) for s in sorted({rows[k][i] for k in ks})}
out = {'shipped': {'rows': len(main), 'by_kind': dict(collections.Counter(k[0] for k in main)), 'strong_pkg': sum(1 for k in main if k[0] == 'pkg' and rows[k][1] == 'strong'), 'by_source': tally(main, 2), 'by_family': tally(main, 0)},
       'held': {'rows': len(held), 'by_kind': dict(collections.Counter(k[0] for k in held)), 'by_source': tally(held, 2)}, 'family_records': len(fam),
       'families_with_no_rows': sorted(f for f in fam if not any(r[0] == f for r in rows.values())), 'left_out': dict(left.most_common()), 'duplicates': dict(dup.most_common())}
json.dump(out, open(os.path.join(HERE, 'counts.json'), 'w', encoding='utf-8'), indent=1, ensure_ascii=False)
print(json.dumps({k: v for k, v in out.items() if k != 'by_family'}, indent=1, ensure_ascii=False)[:9000])
