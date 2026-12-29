#!/usr/bin/env python3
"""Rebuilds indicators.tsv from the local clones. Run: python3 -I build.py  (reads files only, no network)."""
import csv, json, re, collections, subprocess, os, sys, datetime
try:
    import yaml
except ImportError:
    sys.exit("needs PyYAML")
B = '/home/user/plusmalias/swarm/downloads/stalkerware/'
OUT = '/home/user/plusmalias/swarm/data/stalkerware/'
# Rows copied from pages that were read through Firecrawl or WebFetch, before the lead ruled those routes out
# (see SOURCES.md, column "how read"). Set to False to build without them.
INCLUDE_OFF_ROUTE = True

rows = {}          # (kind,value) -> [family, category, strength, source, seen, note]
skipped = collections.Counter()
HEXLEN = {'cert_sha1': 40, 'cert_sha256': 64, 'apk_sha256': 64, 'apk_sha1': 40, 'apk_md5': 32}
PKG = re.compile(r'^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$')
DOM = re.compile(r'^(?=.{4,253}$)([a-z0-9_]([a-z0-9_-]*[a-z0-9])?\.)+[a-z][a-z0-9-]*[a-z0-9]$')

def add(kind, value, fam, cat, strength, src, seen='', note=''):
    value = str(value).strip()
    if kind == 'domain':
        value = re.sub(r'^[a-z]+://', '', value.lower()).split('/')[0].split(':')[0].strip('.')
        if not DOM.match(value): skipped['bad domain'] += 1; return
    elif kind == 'pkg':
        if not PKG.match(value): skipped['bad package name: ' + value[:40]] += 1; return
    else:
        value = value.lower()
        if len(value) != HEXLEN[kind] or re.search('[^0-9a-f]', value): skipped['bad ' + kind] += 1; return
    k = (kind, value)
    if k in rows: skipped['duplicate ' + kind + ' in ' + src] += 1; return
    rows[k] = [fam, cat, strength, src, seen, re.sub(r'\s+', ' ', note)]

# ---------- first month each value appears in Echap's git history ----------
def first_seen():
    log = subprocess.run(['git', '-C', B + 'echap', 'log', '--reverse', '-p', '-U0', '--no-color', '--format=@@D %ad', '--date=format:%Y-%m',
                          '--', '*.yaml', '*.csv', '*.txt', '*.md'], capture_output=True, text=True, errors='ignore').stdout
    d, seen = '', {}
    for line in log.splitlines():
        if line.startswith('@@D '): d = line[4:]
        elif line.startswith('+') and not line.startswith('+++'):
            for t in re.findall(r'[A-Za-z0-9_.-]{4,}', line): seen.setdefault(t.lower().strip('.-'), d)
    return seen
SEEN = first_seen()
def seen(v): return SEEN.get(str(v).lower(), '')

# ---------- our corrections to Echap's labels ----------
# Openly sold or open-source apps. Honest, but abused. Never call them spyware.
FAMCAT = {
 'WiseMo': ('remote_access', 'commercial remote-support tool'), 'Life360': ('tracking', 'open family-location app'),
 'ZoeMob': ('tracking', 'family locator'), 'GeoZilla': ('tracking', 'family locator'), 'FlareFamilyLocator': ('tracking', 'family locator'),
 'SeekDroid': ('tracking', 'find-my-phone app'), 'Traccar': ('tracking', 'open-source GPS client, on F-Droid and Google Play'),
 'WheresMyDroid': ('tracking', 'find-my-phone app on Google Play'), 'AndroidLost': ('tracking', 'find-my-phone app'),
 'FindMyPhone': ('tracking', 'find-my-phone app'), 'OneLocator': ('tracking', 'phone tracker on Google Play'),
 'CouplerTracker': ('tracking', 'both partners install it and see each other'), 'AntiFurtoDroid': ('tracking', 'anti-theft app'),
 'SMSForward': ('other', 'SMS forwarder'), 'SpyDroid': ('other', 'open-source phone-as-camera app, on F-Droid'),
 'SecretCamRecorder': ('other', 'hidden video recorder'), 'SmartKeylogger': ('other', 'keylogger sold openly'), 'FlashKeylogger': ('other', 'keylogger sold openly'),
 'bark': ('parental', 'openly sold parental app'), 'FindMyKids': ('parental', 'openly sold parental app'),
}
WATCH_DEFAULT = ('parental', 'openly sold parental or accountability app')
RATS = {'Ahmyth', 'AndroRat', 'SpyNote', 'eagleSPY', 'XploitSPY', 'xHunter', 'AndroidSpyApp'}
# Real store or generic names inside families we otherwise trust: weak on their own.
WEAK = {}
def w(note, names):
    for n in names.split(): WEAK[n] = note
w('TrackView as sold openly in app stores (family locator, home camera)', 'app.cybrook.trackview net.cybrook.trackview com.trackview net.homesafe app.trackview app.trackview.pro net.trackview net.trackview.pro app.lifecircle')
w('store app from the EasyLogger maker', 'app.childsafetytracker app.seniorsafety')
w('mSpy maker\'s Google Play app, sold as a family locator', 'com.mspy.lite')
w('WebWatcher maker\'s store app', 'com.at.wwka com.awarenesstech.wwpapp com.screentime')
w('a yoga app\'s name used as cover; an honest app may carry it', 'yogaworkouts.dailyyoga.yogafitness')
w('chat-recovery app name, may be an honest app', 'com.dev4playapps.whatsdeleted')
w('test build name of an open-source installer', 'io.github.vvb2060.packageinstaller.test')
w('looks like a student or sample project name', 'com.example.openanotherapp com.example.reverseshell2 com.example.ghazi.sms com.example.lovespy.app edu.virginia.cs.cs4720.ispy com.rana_aditya.child in.spyapp.patanjali.android com.hyadesinc.curiosus com.my.spy.app')
w('very generic name, could belong to an honest app', 'com.smart com.smartback com.greatdata com.protect com.fone com.guest com.s2m com.soh com.gh.ob com.mobile.gps com.mobile.loc com.mobiletracker com.app.audiorec com.app.recorder com.app.videorec com.apps.anti_theft com.app.remote_control com.app.keylogger com.services.phone com.remote.app com.connection.manager com.system.task com.system.settings com.map.system com.sa.app com.amon com.android.system com.service.mug com.prophoto.editor com.mobileservice.sync core.framework system.framework com.atracker.app com.backup.tt com.system.user com.play.services com.parentcontrol.production com.phonetrackerofficial com.phonetrackerofficial1 com.wlset.info com.mobileservices2.synchronization service.download.app com.protect.download com.gss.whereismyphone')
OVERRIDE = {n: 'tracking' for n in 'app.cybrook.trackview net.cybrook.trackview com.trackview net.homesafe app.trackview app.trackview.pro net.trackview net.trackview.pro app.lifecircle app.childsafetytracker app.seniorsafety com.phonetrackerofficial com.phonetrackerofficial1 com.gss.whereismyphone'.split()}
OVERRIDE.update({n: 'parental' for n in 'com.mspy.lite com.at.wwka com.awarenesstech.wwpapp com.screentime'.split()})
VIEWER = {'com.xnspy.dashboard', 'com.awarenesstech.wwpapp', 'com.ati.webwatcherconsole', 'com.mmguardian.parentapp', 'com.wondershare.famisafe',
          'com.contentwatch.ghoti.cp2.parent', 'app.kids360.parent', 'com.clevguard.kidsguardpro.parent', 'io.familytime.dashboard', 'com.aura.parents',
          'com.sand.airdroidkidp', 'com.deku.watcher', 'com.canopy.vpn.filter.parent', 'com.discovenger.app'}
VNOTE = 'viewer app: found on the phone of the person doing the watching'
PUBLIC_CERT = {'61ed377e85d386a8dfee6b864bd85b0bfaa5af81': 'Android public test key: anyone can sign with it',
               '09dceb70d91de79335b6c143d05f9a6b6de9e59c': 'seen on two unrelated products (EasyPhoneTrack, Cerberus): probably a repackager'}
IOS = {'com.qustodio.par.qustodio-family-parental-control-app', 'com.qustodio.mdm.app.family.pro', 'com.wheremychildren.ios', 'com.life360.safetymap'}

ioc = yaml.safe_load(open(B + 'echap/ioc.yaml')); watch = yaml.safe_load(open(B + 'echap/watchware.yaml'))
alias2fam = {}
def classify(name, typ):
    if name in FAMCAT: return FAMCAT[name][0], 'weak', FAMCAT[name][1]
    if typ == 'watchware': return WATCH_DEFAULT[0], 'weak', WATCH_DEFAULT[1]
    if name in RATS: return 'rat', 'strong', ''
    if name == 'Metasploit': return 'rat', 'strong', 'penetration-test payload'
    return 'stalkerware', 'strong', ''
famtype = {}
for x in watch + ioc:
    famtype.setdefault(x['name'], x['type'])
    if x in watch: famtype[x['name']] = 'watchware'
for x in ioc + watch:
    for n in [x['name']] + x.get('names', []): alias2fam.setdefault(n.lower(), x['name'])
alias2fam.update({'viptelefonprogrami': 'KidsShield', 'celltracker': 'MobileTrackerFree', 'trackmyphone': 'XNSpy'})
GENERIC_HOST = re.compile(r'(^|\.)(google\.com|googleapis\.com|play\.google\.com|github\.com|wondershare\.(com|cc|cn)|300624\.com|kaspersky\.com|microsoft\.com|(elb|execute-api\.[a-z0-9-]+)\.amazonaws\.com|cloudfront\.net)$')
DROP_DOM = {'github.com', 'google.com', 'play.google.com'}

# ---------- 1. Echap ----------
for x in watch + ioc:                       # watch first, so honest labels win over the ioc.yaml copies
    fam = x['name']; cat, st, note = classify(fam, famtype[fam])
    for p in x.get('packages', []):
        c, s, n = cat, st, note
        if p in IOS: skipped['iOS bundle id'] += 1; continue
        if p in WEAK: s, n = 'weak', WEAK[p]; c = OVERRIDE.get(p, c)
        if p in VIEWER: n = (n + '; ' if n else '') + VNOTE
        if p == 'org.traccar.client.hidden': n = 'Traccar build without an app icon'
        add('pkg', p, fam, c, s, 'echap', seen(p), n)
    for c1 in x.get('certificates', []):
        s, n = st, note
        if s == 'weak': n = 'maker also signs honest apps with it'
        if fam == 'TrackView': s, n = 'weak', 'also signs the TrackView store app'
        if str(c1).lower() in PUBLIC_CERT: s, n = 'weak', PUBLIC_CERT[str(c1).lower()]
        add('cert_sha1', c1, fam, cat, s, 'echap', seen(c1), n)
smap = {}
for r in csv.DictReader(open(B + 'echap/samples.csv')):
    fam = alias2fam.get(r['App'].lower(), r['App']); cat, st, note = classify(fam, famtype.get(fam, 'stalkerware'))
    p, c1 = r['Package Name'].strip(), r['Certificate'].strip()
    smap[r['SHA256'].lower()] = fam
    n = ' '.join(t for t in (p, 'v' + r['Version'] if r['Version'] else '') if t)
    if p in OVERRIDE: cat = OVERRIDE[p]
    add('apk_sha256', r['SHA256'], fam, cat, 'strong', 'echap', seen(r['SHA256']), n)
    if p and p not in IOS:
        s, nn = st, note
        if p in WEAK: s, nn = 'weak', WEAK[p]
        if ('pkg', p) not in rows: add('pkg', p, fam, cat, s, 'echap', seen(p), nn or 'from a sample')
    if c1 and ('cert_sha1', c1.lower()) not in rows:
        s, nn = st, ''
        if s == 'weak' or fam == 'TrackView': s, nn = 'weak', 'maker also signs honest apps with it'
        if c1.lower() in PUBLIC_CERT: s, nn = 'weak', PUBLIC_CERT[c1.lower()]
        add('cert_sha1', c1, fam, cat, s, 'echap', seen(c1), nn or 'from a sample')

# ---------- 2. domains (reference data) ----------
dom = {}
def d(v, fam, cat, src, sn='', honest=False):
    v = re.sub(r'^[a-z]+://', '', str(v).lower().replace('[', '').replace(']', '')).split('/')[0].split(':')[0].strip('.')
    v = re.sub(r'^www\.', '', v)
    if v in DROP_DOM: skipped['shared site, not an indicator: ' + v] += 1; return
    if DOM.match(v): dom.setdefault(v, (fam, cat, src, sn, honest))
for x in watch + ioc:
    fam = x['name']; cat, st, _ = classify(fam, famtype[fam]); h = st == 'weak'
    for v in x.get('websites', []) or []: d(v, fam, cat, 'echap', seen(v), h)
    for v in ((x.get('c2') or {}).get('domains') or []): d(v, fam, cat, 'echap', seen(v), h)
    for v in x.get('distribution', []) or []: d(v, fam, cat, 'echap', seen(v), h)
def fam_of_domain(v):
    parts = v.split('.')
    for i in range(len(parts) - 1):
        if '.'.join(parts[i:]) in dom: return dom['.'.join(parts[i:])]
for line in open(B + 'silascutler_stalkerware-urls/stalkerware_subdomains.txt'):
    v = line.strip().lower(); f = fam_of_domain(v)
    if v and f: d(v, f[0], f[1], 'silas', '2022-05', f[4])
    elif v: skipped['silas domain with no known family'] += 1
for line in open(B + 'shreshta-labs_stalkerware-iocs/stalkerware'):
    v = line.strip().lower(); f = fam_of_domain(v)
    if v and f: d(v, f[0], f[1], 'shreshta', '2024-03', f[4])
    elif v: skipped['shreshta domain with no known family'] += 1
for r in csv.DictReader(open(B + 'ch33r10_Stalkerware/IOCs/Stalkerware IOCs September 2020 - IOCs.csv')):
    if r['TYPE'] == 'domain':
        f = fam_of_domain(r['INDICATOR'].lower())
        if f: d(r['INDICATOR'], f[0], f[1], 'ch33r10', '2020-09', f[4])
        else: skipped['ch33r10 domain with no known family: ' + r['INDICATOR']] += 1
collapsed = 0
for v in sorted(dom, key=lambda z: z.count('.')):
    fam, cat, src, sn, h = dom[v]; parts = v.split('.')
    if any('.'.join(parts[i:]) in dom for i in range(1, len(parts) - 1)): collapsed += 1; continue
    g = GENERIC_HOST.search(v)
    add('domain', v, fam, cat, 'weak' if h or g else 'strong', src, sn, 'reference only; matches its subdomains too')
skipped['subdomain already covered by its parent'] = collapsed

# ---------- 3. diskurse/android-stalkerware (2019) ----------
sec, tri = None, collections.defaultdict(dict)
for line in open(B + 'diskurse_android-stalkerware/stalkerware-apk-checksums'):
    line = line.rstrip('\n')
    if line in ('md5', 'sha1', 'sha256'): sec = line; continue
    p = line.split('  ./', 1)
    if len(p) == 2 and sec: tri[p[1]][sec] = p[0].lower()
NAMED = {'Cerberus_disguised.apk': 'Cerberus', 'googlekeyboard.apk': 'BlurSpy', 'maxxspyapp.apk': 'HelloSpy', 'MobiiSpy.apk': 'HelloSpy', 'Mspy_v6.2_apkpure.com.apk': 'mSpy',
  'ReptilicusRelease-119.apk': 'Reptilicus', 'talklog.apk': 'TalkLog', 'TheTruthSpy.apk': 'TheTruthSpy', '_wtspy.apk': 'WtSpy',
  'EaseMon iSpy Tracker_v0.1.1#2056-0100_apkpure.com.apk': 'iKeyMonitor'}
known_sha1 = set()
for f, h in tri.items():
    known_sha1.add(h.get('sha1')); known_sha1.add(h.get('md5'))
    if h.get('sha256') in smap: continue
    if f in NAMED: add('apk_sha256', h['sha256'], NAMED[f], 'stalkerware', 'strong', 'diskurse', '2019', 'file ' + f)
    elif 'fmeeserv' in f: add('apk_sha256', h['sha256'], 'FollowMee', 'tracking', 'strong', 'diskurse', '2019', 'file ' + f + ': GPS tracker sold for families and staff')
    elif f.startswith('MMGuardian'): add('apk_sha256', h['sha256'], 'MMGuardian', 'parental', 'strong', 'diskurse', '2019', 'file ' + f)
    elif f.startswith('com.trackview'): add('apk_sha256', h['sha256'], 'TrackView', 'tracking', 'strong', 'diskurse', '2018', 'store version')
    else: skipped['diskurse file of unclear family, left out: ' + f] += 1
for r in csv.DictReader(open(B + 'diskurse_android-stalkerware/docs/latest-appids-july-19.csv')):
    a = r['appid'].strip()
    if 'fftsspy' in a or 'trackerspy' in a: fam, cat = 'Phone and GPS tracker apps', 'tracking'
    else: fam, cat = 'Phone and GPS tracker apps', 'tracking'
    if r['sha256']: add('apk_sha256', r['sha256'], fam, cat, 'strong', 'diskurse', '2019-07', f"{a} {r['appname']}")
    add('pkg', a, fam, cat, 'weak', 'diskurse', '2019-07', r['appname'])
DISG = {}
for r in csv.DictReader(open(B + 'diskurse_android-stalkerware/testing/08-26-19-av-tests.csv')):
    v = list(r.values()); fam = alias2fam.get(re.sub(r'\(.*', '', r['Name']).lower(), r['Name'])
    if r['App']: DISG.setdefault(fam, set()).add(r['App'])
    add('pkg', r['AppID'], fam, 'stalkerware', 'strong', 'diskurse', '2019-08', 'installs as "%s"' % r['App'])
    add('apk_sha256', v[-1], fam, 'stalkerware', 'strong', 'diskurse', '2019-08', r['AppID'])

# ---------- 4. ch33r10 (2020): same files listed by md5, sha1 and sha256, only sha256 is kept ----------
CH = {'TheTruthMonitor.apk': 'TheTruthSpy', 'TheTruthSpy.apk': 'TheTruthSpy', 'AndroidMonitor_1.0.12.apk': 'AndroidMonitor', 'SpyMob_01234_107.apk': 'Trackplus',
  'MSpyAndroidApp-v5.6.0-555.apk': 'mSpy', 'RemoteCellTracker_2.apk': 'TrackMyPhones', 'talklog.apk': 'TalkLog', 'Cerberus_disguised.apk': 'Cerberus', 'reptilicus.apk': 'Reptilicus'}
for r in csv.DictReader(open(B + 'ch33r10_Stalkerware/IOCs/Stalkerware IOCs September 2020 - IOCs.csv')):
    if r['TYPE'] in ('md5', 'sha1'): known_sha1.add(r['INDICATOR'].lower())
    if r['TYPE'] == 'sha256':
        if r['DESCRIPTION'] in CH: add('apk_sha256', r['INDICATOR'], CH[r['DESCRIPTION']], 'stalkerware', 'strong', 'ch33r10', '2020-09', 'file ' + r['DESCRIPTION'])
        else: skipped['ch33r10 file of unclear family, left out: ' + r['DESCRIPTION']] += 1

# ---------- 5. ISDi clinic list ----------
NEG = re.compile(r"santa|prank|fake|joke|simulat|game|race\b|quiz|golf|boat|fish|hunt|marine|nautical|lake|river|hik|trail|ski |skiboard|skateboard|trek|bike|cycl|enduro|lap timer|sport|run(ning)?\b|walk|step count|pedomet|calor|fitness|workout|weight|period|ovulation|pregnan|fertil|growth|behaviou?r|nannynotes|feeding|vaccin|chore|reward|homework|educat|school|bus\b|transit|metro|railway|train(s|ing)?\b|flight|plane|aircraft|taxi|cab |truck|fleet|vehicle|\bcars?\b|parking|\bpets?\b|dog|cat\b|cow|horse|package|parcel|courier|shipment|deliver|expense|mileage|logbook|wallpaper|compass|altimeter|speedo|weather|earthquake|satellite|street view|earth|navigat|route|traffic|ruler|area measur|air condition|\bac remote|tv remote|remote for|appliance|printer|language|tour|bible|quran|prayer|pushkaralu|recipe|radio|music|song|podcast|coloring|puzzle|learn|movie|wear os|watch locator|band\b|money|loan|bank|budget|habit|mood|glucose|medic|sleep|crypto|stock|star |iss |moon|sun |crm|salesforce|act!|sales calls|battery|data usage|sms,data|wi-?fi monitor|cell tower|configurator|control gps103|gps103|tk1\d\d|tutorial|clap|whistle|shout|voice to find|alarm|iphone|idevice|apple devices|fitbit|pebble|how to|imei checker|leaf spy|gsm spy|location cheater|true caller|caller id|time tracker|ways - |location tracking block|key tracker", re.I)
def has(p, t): return re.search(p, t, re.I)
def isdi_cat(t):
    if has(r"anti.?spy|spyware|antivirus|privacy monitor", t): return None
    if has(r"calls? record|callrecord|record(er|ing)? (phone )?calls?|phone (call )?record|auto(matic)? (call )?record.*call|conversation record", t): return ('other', 'Call recorder apps')
    if has(r"(hidden|secret|spy|background|invisible|stealth|screen ?off|silent).{0,18}(cam|video|record|photo)|(cam|video|record\w*).{0,14}(hidden|secret|spy|background)", t): return ('other', 'Hidden camera and secret recorder apps')
    if has(r"key ?logger|keystroke", t): return ('other', 'Keylogger apps')
    if has(r"(sms|text|message|call|whats).{0,16}(forward|redirect|divert)|forward.{0,14}(sms|text|message|call)|(sms|call|text|message).{0,12}(track|spy|monitor)|(track|spy|monitor).{0,14}(sms|calls?\b|text|message|whats)|view (sms|calls)|remote sms", t): return ('other', 'SMS and call forwarding or tracking apps')
    if has(r"parental|parent(s|ing)? (app|control|monitor)|screen ?time|kids? (place|mode|safe|control|monitor|lock|shield|zone|guard)|child (lock|safe|control|monitor|protect)|safe kids|family (safety|shield|link|protect)|kids? .*(gps|locat|track|monitor)|(gps|locat|track|monitor|find).*(kids?|child|children|teen|son|daughter)\b|(child|children).*(gps|locat|track|monitor)|teen.*(monitor|safe|control)", t): return ('parental', 'Parental control and child tracking apps')
    if has(r"(family|friends?|people|couple|spouse|wife|husband|girl ?friend|boyfriend|employee|staff|partner|lover|buddy|someone|person).{0,24}(locat|track|find|gps|monitor|spy)|(locat|track|find|gps|monitor|follow|spy).{0,24}(family|friends?|people|couple|spouse|wife|husband|girl ?friend|boyfriend|employee|staff|partner|someone|person)", t): return ('tracking', 'Family, friend and employee location apps')
    if has(r"(phone|mobile|cell|device|number|imei|sim)\w*.{0,14}(track|locat|spy|monitor)|(track|locat|spy).{0,14}(phone|mobile|cell|device|number)|gps.{0,10}track|track.{0,10}gps|location (track|shar|history|report|monitor)|(share|live|real.?time).{0,12}location|live gps|geo ?track", t): return ('tracking', 'Phone and GPS tracker apps')
    if has(r"(find|locate|lost|stolen).{0,20}(phone|device|mobile|android|cell)|anti.?theft|thief|theft|where('?s)? (is )?my (phone|droid)", t): return ('tracking', 'Find-my-phone and anti-theft apps')
    if has(r"\bspy\b|spying|cheat(ing|er)", t): return ('other', 'Other apps sold for spying')
    if has(r"teamviewer|anydesk|airdroid|airmirror|remote (desktop|support|control (your )?(phone|android|device|mobile))|screen shar|control (phone|android|mobile) remote|vnc", t): return ('remote_access', 'Remote control and screen sharing apps')
    return None
ISDI_SPY = {'com.android.preference.voice': 'UPreferences', 'com.gpssettings.src.v65': 'MobileSpy', 'com.sec.android.internet.service.ik': 'iKeyMonitor', 'sys.framework': 'mSpy'}
for r in csv.DictReader(open(B + 'stopipv_isdi/src/isdi/data/app-flags.csv')):
    a, t = r['appId'], r['title']
    if r['store'] == 'appstore': skipped['ISDi iPhone app'] += 1; continue
    if r['flag'] in ('spyware', 'stalkerware'):
        if ('pkg', a) in rows: continue
        if a in ('com.iclaude.scheduledrecorder',): add('pkg', a, 'Hidden camera and secret recorder apps', 'other', 'weak', 'isdi', '', t); continue
        fam = 'iKeyMonitor' if a.endswith('service.ik') else ('MobileSpy' if 'gpssettings' in a else 'Unnamed spyware from the ISDi list')
        add('pkg', a, fam, 'stalkerware', 'strong', 'isdi', '', 'installs as "%s"' % t); continue
    if r['flag'] != 'dual-use': continue
    c = isdi_cat(t)
    if not c or NEG.search(t): skipped['ISDi dual-use app, not clearly tracking/recording/remote: left out'] += 1; continue
    add('pkg', a, c[1], c[0], 'weak', 'isdi', '', t[:80] + ('; ' + VNOTE if a in VIEWER else ''))

# ---------- 6. Google Play listings returned by web search on 2026-12-28 ----------
PLAY = '''remote_access
com.teamviewer.quicksupport.market|TeamViewer QuickSupport
com.teamviewer.host.market|TeamViewer Host
com.teamviewer.teamviewer.market.mobile|TeamViewer Remote Control
com.teamviewer.quicksupport.addon.universal|TeamViewer Universal Add-On
com.anydesk.anydeskandroid|AnyDesk Remote Desktop
com.remotepc.host|RemotePC Host
com.zuler.deskin|DeskIn Remote Desktop
com.sand.airmirror|AirMirror: Remote control
com.sand.airdroid|AirDroid: File & Remote Access
com.sand.airsos|AirDroid Remote Support
com.splashtop.sos|Splashtop SOS
com.splashtop.streamer.csrs|Splashtop Streamer
com.splashtop.remote.business|Splashtop Business
com.hbasakcioglu.remotephone|RemotePhones - Remote Control
com.hoptodesk.app|HopToDesk
com.feaxr.netdesk|Remote App for RustDesk
com.realvnc.viewer.android|RealVNC Viewer
com.carriez.flutter_hbb|RustDesk Remote Desktop
com.zoho.assist.agent|Customer App - Zoho Assist
com.zoho.assist|Zoho Assist - Remote Desktop
com.zoho.remoteplugin.universal|Zoho Assist Add-On: Universal
com.screenconnect.androidclient|ScreenConnect
com.logmein.rescuemobile|LogMeIn Rescue Customer
com.logmein.g2aexpert|GoToAssist (Remote Support)
com.goto.resolve.expert|LogMeIn Resolve Agent
com.apowersoft.mirror|ApowerMirror
com.apowersoft.letsview|LetsView
com.awesun.remote|AweSun Remote Desktop
com.awesun.control|AweSun Remote Desktop
com.awesun.client.service|AweSun Host
com.entersoftware.iperiusremotedesktop|Iperius Remote Desktop
com.remoteutilities.mviewer|Remote Utilities Viewer
net.dwservice.client|DWService
com.promobitech.mobilock.pro|Scalefusion Kiosk & MDM Agent (work phone management)
io.shoonya.shoonyadpc|Esper Device Management (work phone management)
com.hexnode.mdm.work|Hexnode For Work (work phone management)
com.hexnode.mdm.lg|Hexnode MDM LG Service (work phone management)
com.hexnode.hexnoderemote|Hexnode MDM Remote View (work phone management)
com.apptec360.android.mdm|MDM & Kiosk Mode by AppTec360 (work phone management)
com.limaxlock.mobilinear|Limax MDM (work phone management)
parental
com.google.android.apps.kids.familylink|Google Family Link
com.google.android.apps.kids.familylinkhelper|Family Link parental controls (child's phone)
io.familytime.dashboard|Parental Control FamilyTime
io.familytime.parentalcontrol|FamilyTime Jr. (child's phone)
com.deku.watcher|Watcher - Parental Control
io.watcher.kids|Watcher Kids (child's phone)
app.parenting360.cpc|Parenting360
com.sand.airdroidkidp|AirDroid Parental Control
ua.com.tim_berners.parental_control|Parental Control - Kroha
com.canopy.vpn.filter.parent|Canopy - Parental Control App
com.symantec.familysafety|Norton Family Parental Control
mobicip.com.safeBrowserff|Parental Control App: Mobicip
com.contentwatch.ghoti.cp2.parent|Net Nanny Parental Control App
com.aura.parents|Aura Parents: Kid Safety
org.findmykids.child|Pingo (child's phone, Find My Kids)
app.kids360.parent|Kids360: Parental Control App
app.kids360.kid|Alli360 by Kids360 (child's phone)
kz.sirius.kidssecurity|Parental Control App Blocker (Kid Security)
kz.sirius.siriuschat|Tigrow! by Kid Security (child's phone)
com.marvapps.kidmonitor|Kid Monitor: Parental Control
com.clevguard.kidsguardpro.parent|KidsGuard Pro-Phone Monitoring
com.infoweise.parentalcontrol.secureteen|SecureTeen Parental Control
com.child360.child|Child360: Child App
com.kdmonitor.kidsmonitor|KD Monitor
com.wavemarket.waplauncher|AT&T Secure Family Parent
tracking
com.isharing.isharing|iSharing: GPS Location Tracker
com.familylocator.familytracker.gps.locationtracker.forandroid|Family Locator - Phone Tracker
com.ilocatemobile.navigation|Track Any Phone
com.mixerbox.tomodoko|MixerBox BFF: Location Tracker
in.appstar.findfriends|Find My Friends
com.findmyphone.gps.familytracker.app|Family Locator - Find my Friends
phonetracker.locationtracker.gpstracker.familylocator|Find My Friends: Phone Tracker
org.mobilegpstracker.client|Track My Phone
com.life.gps.location.tracker.findloc|GPS Track Location Phone Find
org.ubitech.sales|Field Employee tracking App
com.teamtracker.team_location_tracker|Team Tracker
location.tracker|Location Tracking by Number
com.geotrackpro.gpsphonelocationtracker|Phone Tracker & GPS Location
com.codefit.trackerapp|GPS Phone Location Tracker
com.smartetracker|SmarteTracker: Employee Tracker
com.geniai.family.friends.tracker.location|Live Tracking: Location Finder
com.familylocator.life360.locationtracker.findmykids|Link360: Phone Tracker
com.findmyphone.findmydevice|Find My Lost Phone & Security
com.aappstech.flpmaps|Find My Phone: Find Lost Phone
finder.lost.phone.rapid.online|Find My Phone: Lost Phone
com.salville.inc.trackyourphone|Find my android: track it
com.starm.couple.tracker|Couple Tracker - Find Phone
com.couplegps.app|Couple GPS
cn.fitnessforever.together|Together - Couple App & Location
om.roitman.wactivity|Online Tracker LastSeen by Num
com.clevguard.lastseen.tracker|WspSeen: Last Seen & Online
com.tracker.waseen|WaSeen - Wp Activity Tracker
wa.waon.onlinetracker|Waon Online Tracker Last Seen
io.wadaa.app|Wadaa: WA Online, Seen Tracker
onwa.lastseen.chat.tracker|Last Seen Online Chat Tracker
com.luckydog.walasts|WaTracker - Last Seen Tracker
com.richane.family_log_online_last_seen|Family Log 2021: Online Last Seen
com.familytrackernewnew.watkit|Online Tracker for Whatsapp
app.cybrook.viewer|TrackView Viewer
other
com.frzinapps.smsforward|SMS Forwarder
enstone.smsfw.app|Auto forward SMS to PC / Phone
com.gearandroid.phoneleashfree|PhoneLeash: SMS Auto Forwarder
com.themeink.smsforwarder|SMS Forwarder & Web Sync
com.smsforward365|SMS Forwarder
com.joara.messagetransfer|Gratis SMS Auto Forwarder
com.pt.auto.background.video.recorder.hidden.camera|Auto Background Video Recorder
com.backgroundvideo.recorder|Background Video Recorder
offscreen.video.background.camera|OffScreen Video Recorder
chaskaforyou.apps.closedcamera|Closed Camera - Video Recorder
com.monofire.spycamera|Spy: Background Video Recorder
com.bvrbackground.recorderoffscreenrecorder|Hidden Camera Recorder
com.camera.secretvideorecorder.backgroundvideorecorder|Video Recorder (background)
com.weixikeji.secretshoot.googleV2|Background Camera: Recorder
com.ivuu|AlfredCamera Home Security
'''
GROUP = {'remote_access': 'Remote control and screen sharing apps', 'parental': 'Parental control and child tracking apps'}
cat = None
for line in PLAY.splitlines():
    if '|' not in line: cat = line.strip() or cat; continue
    a, t = line.split('|'); fam = GROUP.get(cat)
    if 'work phone management' in t: fam = 'Work phone management apps'
    if cat == 'tracking':
        fam = ('Online-status watchers for chat apps' if has(r'last ?seen|online|waseen|watracker', t) else
               'Family, friend and employee location apps' if has(r'family|friend|couple|employee|team|bff|isharing|link360', t) else
               'Find-my-phone and anti-theft apps' if has(r'find', t) else 'Phone and GPS tracker apps')
        if a == 'app.cybrook.viewer': fam = 'TrackView'
    if cat == 'other': fam = 'SMS and call forwarding or tracking apps' if 'sms' in t.lower() else 'Hidden camera and secret recorder apps'
    if ('pkg', a) in rows and rows[('pkg', a)][3] == 'isdi': del rows[('pkg', a)]     # the fresher listing wins
    add('pkg', a, fam, cat, 'weak', 'play', '2026-12', t + ('; ' + VNOTE if a in VIEWER or a == 'app.cybrook.viewer' else ''))

# ---------- 7. reports read before the route rule changed ----------
if INCLUDE_OFF_ROUTE:
    ESET = {'Copy9': 'TheTruthSpy', 'Appspy': 'TheTruthSpy', 'GuestSpy': 'TheTruthSpy'}
    txt = open(B + 'eset2021.txt', errors='ignore').read(); txt = txt[txt.rfind('IOCS'):]
    lines = txt.splitlines()
    NAMES = {'41826f781fb1f4660d4cabc142285dc6c906c10c': 'TheTruthSpy', 'db023f956897cd56ed7d0a225a4a1b9905bd5e71': 'mSpy',
             '40cad1abfda54b5746b76433fb3df1e8b9001a99': None}      # printed for two different products: owner unclear
    ROWFAM = {'aispyer': 'AiSpyer', 'alltracker': 'AllTracker', 'appmia': 'AppMia', 'a-spy': 'AndroidSpy', 'blurspy': 'BlurSpy', 'catwatchful': 'CatWatchful', 'cerberus': 'Cerberus',
      'clevguard': 'ClevGuard', 'cocospy': 'Cocospy', 'copy9': 'TheTruthSpy', 'couple tracker': 'CouplerTracker', 'ddi utilities': 'HighsterMobile', 'easy logger': 'EasyLogger', 'evaspy': 'EvaSpy',
      'flexispy': 'FlexiSpy', 'fone tracker': 'TheTruthSpy', 'fonemonitor': 'Cocospy', 'highster': 'HighsterMobile', 'i-monitor': 'Imonitor (imonitorke.com)', 'inttel track gps': 'Intertel', 'ispyoo': 'TheTruthSpy',
      'meuspy': 'MeuSpy', 'minspy': 'Cocospy', 'mobistealth': 'MobiStealth', 'mxspy': 'TheTruthSpy', 'neatspy': 'Cocospy', 'netspy': 'NetSpy', 'ownspy': 'OwnSpy', 'phonesheriff': 'PhoneSheriff',
      'phonespying': 'TheTruthSpy', 'reptilicus': 'Reptilicus', 'shadow spy': 'ShadowSpy', 'spyhuman': 'SpyHuman', 'spyic': 'Cocospy', 'spyier': 'Cocospy', 'spyine': 'Cocospy', 'spylive 360': 'SpyLive360',
      'spytoapp': 'SpyToApp', 'spytrac': 'KidsShield', 'spyzee': 'TheTruthSpy', 'spyzie': 'Cocospy', 'talklog': 'TalkLog', 'teensafe': 'Cocospy', 'thetruthspy': 'TheTruthSpy', 'tispy': 'KidsShield',
      'unisafe': 'Unisafe', 'viptrack': 'VIPTrack', 'wtspy': 'WtSpy', 'xnore': 'Xnore', 'trackview': 'TrackView', 'lost android': 'AndroidLost', 'spy to mobile': 'Trackplus', 'remote desktop': 'MobiStealth'}
    DET = {'FreeAndSpy': None, 'TheftSpy': 'AntiFurtoDroid', 'MobileTracker.D': None, 'IkeyMonitor': 'iKeyMonitor', 'SpyPhone.Q': 'EasyPhoneTrack', 'Hoverwatch': 'Hoverwatch', 'Mobtool': 'MobileTool',
           'CallTrack': 'CallSMSTracker', 'SpydioTrack': 'TrackMyPhones', 'Trackme': 'TrackMyPhones', 'Neospy': 'NeoSpy', 'SecretCam': 'SecretCamRecorder', 'TrackPlus.AJ': 'Trackplus', 'TrackPlus.AP': 'SpyphoneMobileTracker'}
    BYHASH = {'d775a31b9b8c6def265d9c9b61c308c773ca04b3': 'AndroidMonitor', '9a4432965755f38aaaa532b97a29f9c9bbede6d1': 'FreeAndroidSpy', 'ad63ff027d525b5b75ef7a47ccdd13a11c1ead7a': 'MobileTrackerFree',
              '301c9c847fbc083097a01c82a601b0016ef68215': 'AppMia', 'd7bb84b4ae62bfbfa9a92ecb49025ca0d8b6bc4d': 'Metasploit', '0646351a5cc54696eea67b012cd103c2f1f85296': 'Snoopza',
              '8b5876f71a26a2f5d25e87f9554f5dd638b320db': 'MonitorUltra', 'f3d27aa5db723fb9c3be6bb4d3a2236b124f6510': 'EasyPhoneTrack', '1e4abfb04e87f87bceda0cc7540b1c00402a081d': 'iKeyMonitor'}
    esetn = collections.Counter()
    for i, l in enumerate(lines):
        m = re.search(r'\b([0-9A-Fa-f]{40})\b', l)
        if not m: continue
        h = m.group(1).lower(); esetn['rows'] += 1
        if h in known_sha1: esetn['same file already listed by SHA-256'] += 1; continue
        if h in NAMES: fam = NAMES[h]
        else:
            nm = l[:22].strip().split('  ')[0].lower()
            fam = BYHASH.get(h) or ROWFAM.get(nm)
            if not fam:
                near = ' '.join(lines[max(0, i - 1):i + 2]); near = l + ' ' + near
                fam = next((v for k2, v in DET.items() if v and k2 in l), None) or next((v for k2, v in DET.items() if v and k2 in near), None)
        if not fam: esetn['owner unclear, left out: ' + h] += 1; continue
        c, s, _ = classify(fam, famtype.get(fam, 'stalkerware'))
        if fam == 'TrackView': c = 'tracking'
        add('apk_sha1', h, fam, c, 'strong', 'eset2021', '2021-05', 'may be a file already listed by SHA-256')
    skipped.update({'ESET ' + k: v for k, v in esetn.items()})
    for v in ('9864db6b5800d9e03b747c46fdef988e035cadde83077a41c5610d5d89f753a0', '1b1d9b260deec0c612ec67579fd36fec7722b2b8446ab32284a08f44f4ea64da',
              'f4e9733d93ce35ecd3c83f18addf77f8ff49444d09847eaeef9c8e87837d0165', '17817d9e29920493bb20ed626c3026e3c29eb6f1d56ef9462c306066ce2ad171',
              'f0d01b28ddfdbefe0697994a6b30f2b8a4e39ef1ad6c9427b921b2ccd945a8c5'):
        add('apk_sha256', v, 'KidsProtect', 'stalkerware', 'strong', 'certo2026', '2026-04', 'installs as "WiFi Service"')
    add('pkg', 'com.example.parentguard', 'KidsProtect', 'stalkerware', 'weak', 'certo2026', '2026-04', 'placeholder name that student projects also use')
    U = 'copied from the report, two separate reads agree'
    PETS = '''mSpy|core.update.framework|4e675734487baaa93533f5c187c376d37ce28eb3|6.3.2
MobileTrackerFree|mobile.monitor.child2021|e18637c9576a295b02ab3dc8282eb4ca242942dd|153
ClevGuard|com.kids.pro|e8234174971f4c50964f8b12987f1fa6ce47699a|4.0.7
Hoverwatch|com.android.core.mntw|33c12f3fbe2b510ceb3111f8198f974040ab05ba|7.2.338
FlexiSpy|com.fp.backup|07786dc314f8cab968d0c5a310a71601543bea0e|4.16.1
Cocospy|com.sc.spyic.v3|37ea4d27e3ac25c48b72d99c1503e56853ce7260|16.3 (Spyic)
SpyHuman|m.mobile.control|f567eff3134b04c0efbc14fa6bc4916bb851ae0c|311
TheTruthSpy|com.systemservice|d421e9a94c742f80e9ff573b73576eaf1bb8dc25|9.41
iKeyMonitor|com.sec.android.internet.im.service.im20190419|2f6f807f2ac1b5a423e006a667db15c3f7229c6d|9.8
Cerberus|com.lsdroid.cerberus|40345be0287e47224d951cd3644ac0bd7f49e150|3.6.9
Spy24|net.spy24.wifi|324fb89cec42ab67be6b644b62522c89711b53b0|1.0
EasyPhoneTrack|com.monspap.alarm|7936fa6cf35cf74b5e156d63849188c28de86d0b|16.6 (Spapp)
MeuSpy|br.com.sistema.aplicativo|2eb5bc667a499e44d3c77c9f16c23d278e56e9f7|5.20
HighsterMobile|org.secure.smsgps|c0d6b1a18a8cc49f7f804451ee992fe0670072ec|3.26'''
    for l in PETS.splitlines():
        f, p, h, v = l.split('|')
        add('pkg', p, f, 'stalkerware', 'strong', 'pets2023', '2023', '')
        add('apk_sha1', h, f, 'stalkerware', 'strong', 'pets2023', '2023', f'{p} v{v}. {U}')
    for f, p in (('Snoopza', 'com.android.core.mngu'), ('Cocospy', 'com.dy.spyzie.v4'), ('Cocospy', 'com.minspy.v3')): add('pkg', p, f, 'stalkerware', 'strong', 'pets2023', '2023')
    KASP = {'MobileTool': '7229d6c4ddb571fb59c1402636c962c2', 'TheTruthSpy': '8ac6209894fff56cf2a83f56408e177d a20911f85741ed0f96cb4b075b7a32c1', 'TalkLog': '5b20dace9cc15afc9a79332e4377adc2',
            'EasyPhoneTrack': 'bf090ca25d27d2e11dfe64cf0f7b645a', 'Reptilicus': '9be7585e88c3697d1689fdd1456c2a52', 'MobileTrackerFree': '847c5f78de89ed4850e705a97a323a1a', 'Hoverwatch': '9559138aee33650d10f0810fdeb44b3e',
            'MobileSpy': '62bc31db17343049ba70d0f8c9be0ba8', 'FlexiSpy': '8514c499f825ca5682a548081c2e6c61', 'mSpy': 'dee7466c8b58b2687bb003226ac96e6b', 'FreeAndroidSpy': '1cb261cd82677124e6adac17a59707aa'}
    for f, hs in KASP.items():
        for h in hs.split():
            if h not in known_sha1: add('apk_md5', h, f, 'stalkerware', 'strong', 'kaspersky2019', '2019', U)
    add('apk_md5', 'ecac763feff38144e2834c43de813216', 'KidsShield', 'stalkerware', 'strong', 'kaspersky2020', '2020-03', 'MonitorMinor. ' + U)
    ZS = [('AndroidMonitor', '97c6c8b961d57d4ebad47f5c63ec6446', 'com.ibm.fb'), ('AllTracker', '3b388138584ad3168e745097d5aa4206', 'city.russ.alltrackercorp'), ('EasyPhoneTrack', '001209b1e2760f88f2bb4b68f159a473', 'com.spappm_mondow.alarm'),
          ('HelloSpy', '8dab7a558f91e72e3edae8e20ee55c86', 'com.wifiset.service'), ('MobiStealth', '33dcfd84589c6ccf00fa5a302cefd0fe', 'lookOut.Secure'), ('HighsterMobile', '66dbd2d7614555440b657ae24527034a', 'com.autoforward.monitor')]
    for f, h, p in ZS:
        add('pkg', p, f, 'stalkerware', 'strong', 'zscaler', '2020')
        if h not in known_sha1: add('apk_md5', h, f, 'stalkerware', 'strong', 'zscaler', '2020', p + '. ' + U)
    # Two Cerberus rows from hexproof.dev were read through a mirror of a refused host: left out, see dropped.tsv.
    skipped['zscaler hashes the page does not tie to an app, left out'] = 10

# ---------- 8. published teardowns and an academic sample list, fetched as text from GitHub (2026-12) ----------
TEARDOWN = {'com.android.core.mntan': 'Hoverwatch', 'com.android.core.mntau': 'Hoverwatch', 'com.android.core.mngam': 'Snoopza', 'com.android.internet.a20251031': 'iKeyMonitor',
            'phone.monitor2026': 'MobileTrackerFree', 'mobile.parental2025': 'MobileTrackerFree', 'phone.child2024': 'MobileTrackerFree', 'phone.child2020': 'MobileTrackerFree',
            'com.protect2025': 'MobileTrackerFree', 'com.mtf.protect': 'MobileTrackerFree'}
for p, f in TEARDOWN.items():
    yr = re.search(r'20(2\d)', p)
    add('pkg', p, f, 'stalkerware', 'strong', 'sebdraven', '20' + yr.group(1) if yr else '2026-04', 'named in a 2026 teardown of the current version')
add('domain', 'snsync.com', 'Snoopza', 'stalkerware', 'strong', 'sebdraven', '2026-04', 'reference only; matches its subdomains too')
FUR = '/home/user/plusmalias/swarm/downloads/scoring/txt/furasque505.csv'
for r in csv.DictReader(open(FUR)):
    p = r['package_name']; k = ('pkg', p)
    if p == 'com.cocospy.spacex': add('pkg', p, 'Cocospy', 'stalkerware', 'strong', 'furasque', '2026', 'from a sample'); k = ('pkg', p)
    if k not in rows: skipped['Furasque sample with no known family: ' + p] += 1; continue
    f, c, s0 = rows[k][:3]
    if c != 'stalkerware' or s0 != 'strong' or f in ('Cerberus', 'TrackView'): skipped['Furasque sample of an openly sold app or generic name, not needed'] += 1; continue
    m = re.match(r'(20\d\d-\d\d)', r['first_submission_date'] or '')
    v = r['version'].split('.')[0]
    add('apk_sha256', r['sha256'], f, c, 'strong', 'furasque', m.group(1) if m else '', p + (' v' + v if v and v != 'nan' else ''))

# ---------- 9. corrections: one category per family, honest apps never called spyware ----------
RENAME = {'bark': 'Bark', 'Boomrang': 'Boomerang Parental Control', 'KasperskySafeKids': 'Kaspersky Safe Kids', 'MicrosoftFamilySafe': 'Microsoft Family Safety', 'Netnanny': 'Net Nanny',
          'KidsLox': 'Kidslox', 'Trulpe': 'Truple', 'ScreenTime': 'ScreenTime Labs', 'FindMyKids': 'Find My Kids', 'Kiddoware': 'Kids Place (Kiddoware)', 'MobileFence': 'Mobile Fence',
          'KidsControl': 'KidsControl GPS', 'FamilyOrbit': 'Family Orbit', 'FlareFamilyLocator': 'Flare Family Locator', 'WheresMyDroid': "Where's My Droid", 'AndroidLost': 'Android Lost',
          'CouplerTracker': 'Couple Tracker', 'AntiFurtoDroid': 'AntiFurto Droid', 'SMSForward': 'SMS forward (Enix)', 'SpyDroid': 'Spydroid', 'SecretCamRecorder': 'Secret Camcorder',
          'OneLocator': 'One Locator', 'FindMyPhone': 'Find My Phone (Mango)', 'SpyphoneMobileTracker': 'Phone Tracker (Spy Phone Labs)', 'EasyPhoneTrack': 'Spapp Monitoring', 'SpyPhoneApp': 'Spapp Monitoring',
          'KidsShield': 'TiSpy (KidsShield)', 'Trackplus': 'Spy2Mobile', 'Msafely': 'SpyX', 'Spyier': 'Cocospy', 'PhoneSheriff': 'PhoneSheriff (Retina-X)', 'Imonitor (imonitorke.com)': 'iMonitorSpy',
          'MobileTrackerFree': 'Mobile Tracker Free', 'EasyLogger': 'Easy Logger', 'HighsterMobile': 'Highster Mobile', 'AndroidSpy': 'A-Spy (Andro Spy)', 'MobileSpy': 'MobileSpy.at', 'AndroidMonitor': 'Android Monitor', 'Stalkerware': 'Stalkerware.app',
          'TheWiSpy': 'TheWiSpy', 'SpyMasterPro': 'Spymaster Pro', 'TrackMyPhones': 'Track My Phones', 'MobiStealth': 'Mobistealth', 'CatWatchful': 'Catwatchful', 'FlexiSpy': 'FlexiSPY', 'XNSpy': 'XNSPY',
          'SpyHuman': 'SpyHuman', 'ClevGuard': 'KidsGuard (ClevGuard)', 'FreeAndroidSpy': 'FreeAndroidSpy', 'SpyEra': 'Spyera', 'RealtimeSpy': 'Realtime-Spy (Spytech)', 'WebWatcher': 'WebWatcher',
          'EspiaoAndroid': 'Espião Android', 'BrunoEspiao': 'Bruno Espião', 'jjspy': 'jjSpy', 'juju': 'Juju', 'Ahmyth': 'AhMyth', 'AndroRat': 'AndroRAT', 'eagleSPY': 'EagleSpy', 'CallSMSTracker': 'SMS Tracker (Gizmoquip)',
          'GPSTrackerLoki': 'GPS Tracker Loki', 'AllTracker': 'AllTracker', 'SpyTec': 'Spytec GPS trackers', 'Fenced': 'Fenced.ai', 'SpyLive360': 'SpyLive360', 'AiSpyer': 'AiSpyer', 'WiseMo': 'WiseMo Host'}
# package -> family it really belongs to, category, strength (None = keep), note (None = keep)
MOVE = {}
CERB = 'Cerberus Anti-theft'   # not the banking trojan of the same name
def mv(fam, cat, st, note, names):
    for n in names.split(): MOVE[n] = (fam, cat, st, note)
mv(CERB, 'tracking', 'weak', "openly sold anti-theft app; this name was offered on Google Play", 'com.lsdroid.cerberus com.lsdroid.cerberus.client com.lsdroid.cerberus.enterprise com.lsdroid.cerberus.kids com.lsdroid.cerberus.persona com.lsdroid.cerberus.persona2 com.lsdroid.lsp com.ssurebrec')
mv(CERB + ' (hidden editions)', 'stalkerware', 'strong', None, 'com.lsdroid.cerberuss com.surebrec')
mv('TrackView', 'tracking', 'weak', None, 'app.cybrook.trackview net.cybrook.trackview com.trackview net.homesafe app.trackview app.trackview.pro net.trackview net.trackview.pro app.lifecircle app.cybrook.viewer us.trackview cybrook.trackview')
mv('Spyhide', 'stalkerware', 'strong', None, 'com.googlesettings.setting googlesettings.setting com.wifiset.service com.wifisettings.service')
mv('KidLogger', 'parental', 'weak', 'openly sold parental app that does not hide its name', 'net.kidlogger.kidlogger net.teslineservice.kidl5')
mv('mLite', 'parental', 'weak', "mSpy maker's family app from the app stores", 'com.mspy.lite')
mv('Child and Senior Safety trackers', 'tracking', 'weak', 'store app from the Easy Logger maker', 'app.childsafetytracker app.seniorsafety')
mv('Find-my-phone and anti-theft apps', 'tracking', 'weak', 'Where is my phone', 'com.gss.whereismyphone')
mv('WebWatcher viewer', 'parental', 'weak', VNOTE, 'com.at.wwka com.awarenesstech.wwpapp com.ati.webwatcherconsole com.atinc.slcompanion com.ww.companion com.atiw.wc com.screentime')
mv('XNSPY viewer', 'parental', 'weak', VNOTE, 'com.xnspy.dashboard')
mv('Life360', 'tracking', 'weak', None, 'com.life360.android.safetymapd'); mv('ZoeMob', 'tracking', 'weak', None, 'com.zoemob.gpstracking')
mv('Find My Kids', 'parental', 'weak', 'openly sold parental app', 'org.findmykids.app org.findmykids.child')
FAMNEW = {'Flash': 0}
HONEST_GROUPS = {'Call recorder apps', 'Hidden camera and secret recorder apps', 'Keylogger apps', 'SMS and call forwarding or tracking apps', 'Other apps sold for spying',
                 'SMS forward (Enix)', 'Spydroid', 'Secret Camcorder', 'Phone Tracker (Spy Phone Labs)', 'Spytec GPS trackers'}
FAMFIX = {g: 'tracking' for g in HONEST_GROUPS}
FAMFIX.update({'SmartKeylogger': 'stalkerware', 'FlashKeylogger': 'stalkerware', 'Discovenger': 'parental', 'Work phone management apps': 'remote_access'})
# Names a phone maker, a company or a beginner could plausibly use. Never enough alone; the maker's certificate and file hashes still are.
w2 = {}
def ww(note, names):
    for n in names.split(): w2[n] = note
ww("ordinary words inside Android's, Google's or Samsung's own name range: a phone's built-in part may carry it", """com.android.services com.android.system.app com.android.settings.app com.android.system.maps com.android.phone.dialer
 com.google.android.network com.google.android.safe com.android.wifi.tracker com.android.system.devicelogs com.android.keyboardhelper com.android.preference.voice com.sec.provider.mobile.android com.sec.android.as
 com.android.core.monitor com.android.core.monitor.debug com.telephony.android""")
ww('ordinary words another developer could pick', """com.kids.pro com.aiyi.admin com.wb.production com.ws.sc com.ws.scli com.semantic.childcontrol iqual.calculadora.pro br.com.cloud.backup br.com.cloud.aplicativo
 br.com.sistema.aplicativo com.mtf.d com.protect2025 com.smart.guardoffline com.sl360 com.mobile.asgard com.mobile.loki com.tracker.sms.mobile com.trackzone.kids com.local_cell_tracker com.tuner.funnelwebview
 com.avi.scbase com.kids.whatsapp com.example.hellospy com.example.wosc.androidclient com.app.spy_call_recorder com.apps.rct.CellTrackerActivity com.monitorchecker com.monitor.phone.s0ft.phonemonitor com.softalogy.thiefguard
 com.guardian.childapp mobile.protect.children mob.protect.children""")
for n in ('com.example.hellospy', 'com.example.wosc.androidclient', 'com.monitor.phone.s0ft.phonemonitor', 'com.avi.scbase', 'com.kids.whatsapp'): w2.pop(n)   # specific enough to keep
for n in ('com.monitorchecker', 'com.app.spy_call_recorder', 'com.apps.rct.CellTrackerActivity', 'mobile.protect.children', 'mob.protect.children', 'com.guardian.childapp'): w2.pop(n)
certpk = collections.defaultdict(set); hashpk = {}
for r in csv.DictReader(open(B + 'echap/samples.csv')):
    p, c1 = r['Package Name'].strip(), r['Certificate'].strip().lower(); hashpk[r['SHA256'].lower()] = p
    if c1 and p: certpk[c1].add(p)
for (k, v), r in rows.items():
    if r[3] == 'furasque' and k == 'apk_sha256': hashpk[v] = r[5].split(' ')[0]
    if r[3] == 'diskurse' and k == 'apk_sha256': hashpk[v] = r[5].split(' ')[0]
moved = collections.Counter()
def fix(k, v, r):
    fam, cat, st, src, sn, note = r
    if k == 'pkg' and v in MOVE:
        fam, cat, s2, n2 = MOVE[v]; st = s2 or st; note = n2 if n2 else ('' if note in ('from a sample',) else note)
    elif k == 'pkg' and v in w2: st, note = 'weak', w2[v] + ('; ' + note if note and note != 'from a sample' else '')
    elif k == 'apk_sha256' and hashpk.get(v) in MOVE: fam, cat = MOVE[hashpk[v]][:2]
    elif k == 'cert_sha1' and certpk.get(v) and v not in PUBLIC_CERT:
        fams = {(MOVE.get(p) or (fam, cat))[:2] for p in certpk[v]}
        if len(fams) == 1: fam, cat = fams.pop()
        elif any(f[1] in ('tracking', 'parental') for f in fams): fam, cat = next(f for f in fams if f[1] in ('tracking', 'parental')); st, note = 'weak', 'the same key signs an openly sold app and hidden builds'
    if fam == 'Cerberus': fam, cat = CERB, 'tracking'                 # rows with no package given
    if fam == 'TrackView' and cat == 'stalkerware':
        if k == 'pkg' or (k == 'apk_sha256' and hashpk.get(v)): fam = 'TrackView (hidden builds)'
        else: cat = 'tracking'
    fam = RENAME.get(fam, fam); cat = FAMFIX.get(fam, cat)
    if fam in ('SmartKeylogger', 'FlashKeylogger') and v not in PUBLIC_CERT: st = 'strong'; note = 'records everything typed'
    if v == '219d542f901d8db85c729b0f7ae32410096077cb': st, note = 'weak', 'Echap lists it for two products, Catwatchful and SpyNote'
    if v == '9b48840cbf93379410172b4b85989624d2b33d59': st, note = 'weak', 'Echap lists it for two products, WiseMo and Find My Kids'
    if cat in ('tracking', 'parental', 'remote_access'):
        if k in ('pkg', 'cert_sha1', 'cert_sha256', 'domain'): st = 'weak'
        note = note.replace('maker also signs honest apps with it', "the maker's key: it signs all their apps")
    if v in PUBLIC_CERT: fam, cat, st, note = 'Shared or public signing key', 'other', 'weak', PUBLIC_CERT[v]
    return [fam, cat, st, src, sn, note]
rows = {kv: fix(kv[0], kv[1], r) for kv, r in rows.items()}
for f, h in (('PhoneSheriff (Retina-X)', '62bc31db17343049ba70d0f8c9be0ba8'),):
    if ('apk_md5', h) in rows: rows[('apk_md5', h)][0] = f
if ('pkg', 'com.gpssettings.src.v65') in rows: rows[('pkg', 'com.gpssettings.src.v65')][0] = 'Unnamed spyware from the ISDi list'
if ('domain', 'spyfone.com') in rows: rows[('domain', 'spyfone.com')] = ['SpyFone', 'stalkerware', 'strong'] + rows[('domain', 'spyfone.com')][3:]
for v in ('spyhide.com', 'spyhide.ir'): rows[('domain', v)][0] = 'Spyhide'
if ('domain', 'kidlogger.net') in rows: rows[('domain', 'kidlogger.net')][:3] = ['KidLogger', 'parental', 'weak']
if ('domain', 'mspylite.com') in rows: rows[('domain', 'mspylite.com')][:3] = ['mLite', 'parental', 'weak']
if ('domain', 'mliteapp.com') in rows: rows[('domain', 'mliteapp.com')][:3] = ['mLite', 'parental', 'weak']
for v in ('childsafetytrackerapp.com', 'seniorsafetyapp.com'):
    if ('domain', v) in rows: rows[('domain', v)][:3] = ['Child and Senior Safety trackers', 'tracking', 'weak']
for kv, r in rows.items():
    if kv[1] == 'ecac763feff38144e2834c43de813216' or kv[1].startswith('monitorminor.'): r[0] = 'MonitorMinor'
    if kv[0] == 'domain' and kv[1].startswith('spytrac'): r[0] = 'SpyTrac'
# hosts that serve thousands of unrelated apps, or a stranger's site: not indicators of anything
SHARED_HOST = {'waws-prod-blu-247-e7b3.eastus.cloudapp.azure.com', 'waws-prod-blu-247.sip.azurewebsites.windows.net', 'alog.umeng.com', 'appjiagu.com', 'apprtc.appspot.com', 'sbt.tv', '300624.com', 'accounts.wondershare.com', 'hike.in', 'thd.cc'}
DROPPED = []
def drop(k, v, why, src='echap'): DROPPED.append((k, v, src, why)); rows.pop((k, v), None)
for v in SHARED_HOST:
    if ('domain', v) in rows: drop('domain', v, 'shared service or a site not tied to the product: would match honest links')
if ('pkg', 'com.google.android.apps.adm') in rows: drop('pkg', 'com.google.android.apps.adm', "Google's own Find My Device: normal on most phones", 'isdi')
for v, src in (('com.microsoft.rdc.android', 'isdi'), ('com.realvnc.viewer.android', 'play')):  # learn.microsoft.com "Remote Desktop client for Android"; help.realvnc.com "RealVNC Server for Mobile"
    if ('pkg', v) in rows: drop('pkg', v, "only for controlling another computer from the phone (its maker has a separate app or none for the other way round), so it can't watch the phone it is on", src)
for v in IOS: DROPPED.append(('pkg', v, 'shipped list (Echap / MVT)', 'iPhone bundle id, cannot exist on Android; the Android app is listed under its own name'))
drop('pkg', 'com.heinemann.ontrackreading', 'a school reading app, not for watching anyone', 'isdi')
DROPPED.append(('pkg', 'com.lsdroid.cerberus.persona2', 'hexproof.dev', 'read only through a mirror of a refused host and never checked'))
DROPPED.append(('cert_sha256', 'b674ab757f8323c10735a600bb06f90354f68f4ee61c71baf22795fa2cc911e6', 'hexproof.dev', 'read only through a mirror of a refused host and never checked'))

# ---------- checks and output ----------
fams_with_rows = {v[0] for v in rows.values()}
famcat = collections.defaultdict(set)
for r in rows.values(): famcat[r[0]].add(r[1])
assert all(len(c) == 1 for c in famcat.values()), {f: [(kv, r) for kv, r in rows.items() if r[0] == f and r[1] != collections.Counter(x[1] for x in rows.values() if x[0] == f).most_common(1)[0][0]][:12] for f, c in famcat.items() if len(c) > 1}
order = ['pkg', 'cert_sha1', 'cert_sha256', 'apk_sha256', 'apk_sha1', 'apk_md5', 'domain']
with open(OUT + 'indicators.tsv', 'w', encoding='utf-8') as f:
    f.write('# kind\tvalue\tfamily\tcategory\tstrength\tsource\tseen\tnote\n')
    f.write('# Built by build.py. "seen" for source echap = month the value was first added to that list, not first seen in the wild.\n')
    for (k, v), r in sorted(rows.items(), key=lambda z: (order.index(z[0][0]), z[1][0].lower(), z[0][1])):
        assert '\t' not in ''.join(r) and r[1] in 'stalkerware parental tracking remote_access rat hacktool other'.split() and r[2] in ('strong', 'weak')
        f.write('\t'.join([k, v] + r) + '\n')
# ---------- families.tsv ----------
FAMS = {}
for l in open(OUT + 'families_hand.txt', encoding='utf-8'):
    if l.startswith('#') or not l.strip(): continue
    f = [x.strip() for x in l.rstrip('\n').split('|')]; assert len(f) == 7 and f[0] not in FAMS, l
    FAMS[f[0]] = f
missing = [n for n in FAMS if n not in famcat]; assert not missing, missing
BAD = re.compile(r'\b(clean|safe|protected|all clear|infected|hacked|threats?)\b|\u2014', re.I)
QUOTED_NAMES = ('safe service',)   # a name the app really shows
for f in FAMS.values():
    t = ' '.join([f[2], f[3], f[4]])
    for q in QUOTED_NAMES: t = t.replace(q, '')
    assert not BAD.search(t), (f[0], BAD.search(t))
    assert not (',' in f[1] and ';' not in f[1]) and not (',' in f[2] and ';' not in f[2]), ('the importer would split this on commas', f[0])
    assert all(u.startswith('https://') for u in f[6].split()) and len(f[6].split()) <= 2, f[0]
    assert re.fullmatch(r'((19|20)\d\d(-(19|20)\d\d)?)?', f[5]), f[0]
echap_alias = collections.defaultdict(list)
for x in ioc + watch:
    for n in x.get('names', []) or []: echap_alias[RENAME.get(x['name'], x['name'])].append(n)
DATED = {'furasque', 'eset2021', 'kaspersky2019', 'kaspersky2020', 'zscaler', 'pets2023', 'sebdraven'}
NOT_ALIAS = {'Hiddad', 'InMobi', 'SMForw'}   # malware families and an advertising company: not other names for these apps
ECHAP_URL, ISDI_URL = 'https://github.com/AssoEchap/stalkerware-indicators', 'https://github.com/stopipv/isdi'
norm = lambda n: re.sub(r'[^a-z0-9]', '', n.lower())
with open(OUT + 'families.tsv', 'w', encoding='utf-8') as f:
    f.write('# family\tcategory\taliases\tdoes\thides\tsold_as\tseen\trefs\n# aliases and does are separated by "; ", refs by a space. An empty field means the sources do not say.\n')
    for n in sorted(famcat, key=str.lower):
        cat = next(iter(famcat[n]))
        if n in FAMS: _, al, does, hides, sold, seen, refs = FAMS[n]
        else:
            seen_k, al = {norm(n)}, []
            for x in echap_alias.get(n, []):
                if norm(x) not in seen_k and x not in NOT_ALIAS: seen_k.add(norm(x)); al.append(x)
            srcs = {r[3] for r in rows.values() if r[0] == n}
            ys = sorted({r[4][:4] for r in rows.values() if r[0] == n and r[3] in DATED and r[4]})
            al, does, hides, sold = '; '.join(al), '', '', ''
            seen = '' if not ys else ys[0] if len(ys) == 1 else ys[0] + '-' + ys[-1]
            refs = ECHAP_URL if 'echap' in srcs else ISDI_URL if 'isdi' in srcs else ''
        if not refs and any(r[0] == n and r[3] == 'diskurse' for r in rows.values()): refs = 'https://github.com/diskurse/android-stalkerware'
        if not refs: refs = ECHAP_URL if any(r[0] == n and r[3] == 'echap' for r in rows.values()) else ''
        assert '\t' not in al + does + hides + sold
        f.write('\t'.join([n, cat, al, does, hides, sold, seen, refs]) + '\n')

# ---------- dropped.tsv: every shipped indicator that is not in this list, and why ----------
SHIP = '/home/user/plusmalias/rfwatch/core/src/main/resources/stalkerware/'
others = {}
for who in ('spyware', 'malware'):
    try:
        for l in open(f'/home/user/plusmalias/swarm/data/{who}/indicators.tsv', encoding='utf-8'):
            if l[0] != '#': c = l.split('\t'); others.setdefault((c[0], c[1].lower()), who)
    except FileNotFoundError: pass
why = {(k, v.lower()) for k, v, _, _ in DROPPED}; handover = collections.Counter()
for fn, k in (('apk_sha256.tsv', 'apk_sha256'), ('certificates.tsv', 'cert_sha1'), ('sample_certificates.tsv', 'cert_sha1'), ('packages.tsv', 'pkg'), ('spyware_packages.tsv', 'pkg')):
    for l in open(SHIP + fn, encoding='utf-8'):
        if l[0] == '#' or not l.strip(): continue
        c = l.rstrip('\n').split('\t'); v = c[0] if k == 'pkg' else c[0].lower()
        if (k, v) in rows or (k, v.lower()) in why: continue
        if (k, v.lower()) in others: handover['carried by ' + others[(k, v.lower())]] += 1; continue
        if c[1].startswith(('Coruna', 'DarkSword')): DROPPED.append((k, v, fn, f'file from an iPhone-only spyware ({c[1]}), cannot be an Android app; agent spyware left it out for the same reason')); continue
        if v == 'ef2e1c47166fe0c5ab3bf5216baf6ad6b96f759e15ac218d1a1a3cdcc9e0994f': DROPPED.append((k, v, fn, 'hash of a website icon (favicon_hash.txt in the MVT Spyrtacus folder), not of an app')); continue
        handover['not carried by anyone yet'] += 1; DROPPED.append((k, v, fn, f'NOT DROPPED, HANDED OVER: an MVT entry for {c[1]}, not stalkerware, so it belongs with agent spyware. Not in their list yet when this was built'))
with open(OUT + 'dropped.tsv', 'w', encoding='utf-8') as f:
    f.write('# kind\tvalue\twhere it was\twhy it is not in indicators.tsv\n')
    for d in sorted(set(DROPPED), key=lambda d: (d[3].startswith('NOT'), d[0], d[1])): f.write('\t'.join(d) + '\n')

if __name__ == '__main__':
    print('shipped rows carried by others', dict(handover)); print('rows', len(rows)); print(collections.Counter(k for k, _ in rows))
    print(collections.Counter((k[0], r[2]) for k, r in rows.items())); print(collections.Counter(r[1] for r in rows.values()))
    t = collections.Counter((r[3], k[0], r[2]) for k, r in rows.items())
    for a in sorted(t): print('  ', a, t[a])
    print('families', len(fams_with_rows)); print('left out:'); [print('  ', v, k) for k, v in sorted(skipped.items(), key=lambda z: -z[1]) if not k.startswith('duplicate')]
    print('installs-as names from diskurse', {k: sorted(v) for k, v in DISG.items()})
