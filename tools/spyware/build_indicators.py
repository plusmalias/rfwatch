#!/usr/bin/env python3
"""Merges the three spyware data sets into the compact files the app ships.

  python3 -I tools/spyware/build_indicators.py DATA_DIR --date 2026-12-29 [--out core/src/main/resources/spyware] [--include-held zimperium,drweb]

DATA_DIR holds stalkerware/, spyware/ and malware/, each with indicators.tsv and families.tsv (formats in the swarm BRIEF).
The same input and date always give the same bytes.

Merging
- One row per (kind, value). stalkerware beats spyware beats malware, and the winner's family, source and date are kept whole.
- Two data sets that disagree on strength: weak, never strong. A malware row does not weaken a stalkerware or spyware row; it is just a duplicate.
- Public signing keys are forced to weak. Domains that are a public suffix or a big shared host are dropped.

indicators.bin (big-endian)
  8 bytes "RFWSPY1\\n", u8 key length, u8 record length, u16 number of kinds, 10 bytes build date,
  32 bytes SHA-256 of families.tsv, 32 bytes SHA-256 of sources.tsv, then per kind: u32 records, u32 of them planted for the self-test,
  then the records of each kind sorted by key, then the SHA-256 of everything before it.
  record: key | u16 family line | u8 source line | u16 (bit 15 strong, bit 14 planted, bits 4-12 years since 2000, bits 0-3 month or 0)
  key: first 10 bytes of the hash itself, or of SHA-256(name) for package names and domains.
Ten bytes is 80 bits. With 200,000 records and 5,000 lookups in a scan, the chance of even one false match is about 1 in 10^15.
"""
import argparse, collections, datetime, hashlib, os, re, struct, sys

KINDS = ['pkg', 'cert_sha1', 'cert_sha256', 'apk_sha256', 'apk_sha1', 'apk_md5', 'domain']  # order is part of the file format
CATS = 'stalkerware parental tracking remote_access mercenary state banker rat spyloan adware fraud trojan hacktool other'.split()
HEXLEN = {'cert_sha1': 40, 'cert_sha256': 64, 'apk_sha256': 64, 'apk_sha1': 40, 'apk_md5': 32}
SETS = ['stalkerware', 'spyware', 'malware']
KEY, REC, MAGIC = 10, 15, b'RFWSPY1\n'
PKG = re.compile(r'^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$')  # Android's own rule
HOST = re.compile(r'^(?=.{4,253}$)(?:[a-z0-9_](?:[a-z0-9_-]{0,61}[a-z0-9_])?\.)+(?:[a-z]{2,24}|xn--[a-z0-9-]{2,59})$')
PUBLIC_KEYS = {'61ed377e85d386a8dfee6b864bd85b0bfaa5af81', 'a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc'}  # AOSP test key: anyone can sign with it
EMPTY = {hashlib.new(a, b'').hexdigest() for a in ('md5', 'sha1', 'sha256')}
SHARED = set('''firebaseio.com appspot.com github.io ddns.net duckdns.org hopto.org no-ip.org no-ip.biz ngrok.io portmap.host portmap.io telegra.ph t.me telegram.org x.com twitter.com
 google.com googleapis.com apple.com github.com githubusercontent.com gitlab.com pastebin.com facebook.com whatsapp.com microsoft.com amazonaws.com cloudfront.net
 aliyuncs.com myqcloud.com web-hosting.com your-server.de dropbox.com mediafire.com mega.nz discord.com discordapp.com youtube.com bit.ly archive.org virustotal.com'''.split())
# Doors that one tunnel, storage or anti-censorship service gives to all its users. Malware was seen behind them, and so are honest people.
SHARED |= {'tcp.cloudpub.ru', '181.ip.ply.gg', '224.ip.ply.gg', 'meek.azureedge.net'}
SELF = 'RF Watch self-test'
CANARY = {'pkg': 'com.rfwatch.selftest.canary', 'domain': 'canary.selftest.invalid'}
WEAK_CANARY = 'com.rfwatch.selftest.weak'

def canary(kind): return CANARY.get(kind) or hashlib.sha512(('rfwatch self-test ' + kind).encode()).hexdigest()[:HEXLEN[kind]]
def key(kind, v): return bytes.fromhex(v)[:KEY] if kind in HEXLEN else hashlib.sha256(v.encode()).digest()[:KEY]

def norm(kind, v):
    v = v.strip()
    if kind in HEXLEN:
        v = v.replace(':', '').lower()
        return v if re.fullmatch('[0-9a-f]{%d}' % HEXLEN[kind], v) and v not in EMPTY else None
    if kind == 'pkg': return v if PKG.match(v) else None
    v = v.lower().rstrip('.')
    return v if HOST.match(v) else None

def when(s):
    if not s: return 0
    m = re.fullmatch(r'(20[0-9]{2})(?:-(0[1-9]|1[0-2]))?(?:-\d\d)?', s)
    return ((int(m[1]) - 2000) << 4 | int(m[2] or 0)) if m else None

def table(path):
    with open(path, encoding='utf-8') as f:
        for n, l in enumerate(f, 1):
            l = l.rstrip('\r\n')
            if l and not l.startswith('#'): yield n, l.split('\t')

def suffix_test(path):
    """True for a name under which strangers register or rent their own. In the Public Suffix List '*.x' covers every direct child of x, and '!' takes one back out."""
    names, parents, allowed = set(), set(), set()
    with open(path, encoding='utf-8') as f:
        for l in f:
            l = l.strip()
            if not l or l.startswith('//'): continue
            group, l = (allowed, l[1:]) if l[0] == '!' else (parents, l[2:]) if l.startswith('*.') else (names, l)
            group.add(l if l.isascii() else l.encode('idna').decode())
    return lambda h: h not in allowed and (h in names or h in parents or h.partition('.')[2] in parents)

def items(s): return [x.strip() for x in re.split(r'[;|]' if re.search(r'[;|]', s) else ',', s) if x.strip()]
def tidy(s): return re.sub(r'\s+', ' ', s).strip()

def main():
    a = argparse.ArgumentParser(); a.add_argument('data'); a.add_argument('--date', required=True); a.add_argument('--include-held', default='')
    a.add_argument('--out', default='core/src/main/resources/spyware'); o = a.parse_args()
    datetime.date.fromisoformat(o.date)
    held = {x for x in o.include_held.split(',') if x}
    suffix = suffix_test(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'public_suffix_list.dat'))
    if not (suffix('co.uk') and suffix('in1.localto.net') and suffix('foo.ck') and not suffix('www.ck') and not suffix('a.b.localto.net')): sys.exit('The public suffix list was not understood.')
    fam_info, rows, notes, bad = {}, {}, collections.Counter(), []
    read = collections.Counter(); missing = []
    for rank, ds in enumerate(SETS):
        files = [(os.path.join(o.data, ds, 'indicators.tsv'), None)]
        if ds == 'malware' and held: files.append((os.path.join(o.data, ds, 'indicators_held.tsv'), held))
        fp = os.path.join(o.data, ds, 'families.tsv')
        if os.path.exists(fp):
            for n, c in table(fp):
                c = [tidy(x) for x in c] + [''] * 8
                if not c[0] or c[0] == 'family' or c[1] not in CATS: bad.append(f'{fp}:{n}: bad family row {c[:2]}') if c[0] != 'family' else None; continue
                old = fam_info.setdefault(c[0].casefold(), c[:8])
                if old[:8] != c[:8]:  # described twice: the first set's words win, blanks are filled from the next, aliases and links are joined
                    for i in (3, 4, 5, 6): old[i] = old[i] or c[i]
                    old[2] = '; '.join(dict.fromkeys(items(old[2]) + items(c[2])))
                    old[7] = ' '.join(dict.fromkeys(old[7].split() + c[7].split()))
        else: missing.append(fp)
        for path, only in files:
            if not os.path.exists(path): missing.append(path); continue
            for n, c in table(path):
                c = [x.strip() for x in c] + [''] * 8
                kind, v, fam, cat, strength, src, seen = c[:7]
                if only and src not in only: continue
                read[ds] += 1
                if kind == 'kind': read[ds] -= 1; continue
                nv = norm(kind, v) if kind in KINDS else None
                w = when(seen)
                if nv is None or w is None or cat not in CATS or strength not in ('strong', 'weak') or not fam or not src:
                    bad.append(f'{path}:{n}: {kind} {v[:70]} | {cat} | {strength} | {seen}'); continue
                if kind == 'domain' and (nv in SHARED or suffix(nv)): notes['dropped: domain is a public suffix or shared host'] += 1; continue
                if nv in PUBLIC_KEYS and strength == 'strong': strength = 'weak'; notes['public signing key forced to weak'] += 1
                k = (kind, nv); old = rows.get(k)
                if old is None: rows[k] = [tidy(fam), cat, strength == 'strong', src, w, rank]; continue
                notes[f'duplicate: {ds} row already in {SETS[old[5]]}'] += 1
                if old[2] and strength == 'weak' and ds != 'malware': old[2] = False; notes['strong and weak disagreed: kept weak'] += 1
    if bad:
        print(f'{len(bad)} rows skipped as invalid:', *bad[:15], sep='\n  ', file=sys.stderr)
        if len(bad) > max(20, sum(read.values()) // 100): sys.exit('Too many invalid rows: nothing written.')
    if not rows: sys.exit('No rows: nothing written.')
    for m in missing: print('MISSING', m, file=sys.stderr)

    # A family can carry rows of more than one category; each pair gets its own line so a match always shows the category of its own row.
    fams, nofam = {}, set()
    for r in rows.values():
        if r[0].casefold() not in fam_info: nofam.add(r[0])
        fams.setdefault((fam_info.get(r[0].casefold(), [r[0]])[0], r[1]), None)
    main_cat = lambda f: (fam_info.get(f[0].casefold(), ['', f[1]])[1] != f[1])
    order = sorted(fams, key=lambda f: (f[0].casefold(), f[0], main_cat(f), f[1])) + [(SELF, 'other')]
    if len(order) > 65535: sys.exit('Too many families')
    fidx = {f: i for i, f in enumerate(order)}
    flines = []
    for name, cat in order:
        i = fam_info.get(name.casefold(), [name, cat, '', '', '', '', '', ''])
        flines.append('\t'.join([name, cat, '; '.join(items(i[2])), '; '.join(items(i[3])), i[4], i[5], i[6], ' '.join(re.findall(r'https?://[^\s;,|]+', i[7]))]))
    srcs = sorted({r[3] for r in rows.values()}) + ['self-test']
    if len(srcs) > 255: sys.exit('Too many sources')
    sidx = {s: i for i, s in enumerate(srcs)}
    ftxt, stxt = ('\n'.join(flines) + '\n').encode(), ('\n'.join(srcs) + '\n').encode()

    recs = {k: {} for k in KINDS}
    def put(kind, v, f, s, strong, planted, w):
        kb = key(kind, v)
        if kb in recs[kind]: sys.exit(f'Two {kind} values share a key: {v}')
        recs[kind][kb] = struct.pack('>HBH', f, s, strong << 15 | planted << 14 | w)
    for (kind, v), (fam, cat, strong, src, w, _) in rows.items():
        put(kind, v, fidx[(fam_info.get(fam.casefold(), [fam])[0], cat)], sidx[src], strong, 0, w)
    for kind in KINDS: put(kind, canary(kind), fidx[(SELF, 'other')], sidx['self-test'], 1, 1, 0)
    put('pkg', WEAK_CANARY, fidx[(SELF, 'other')], sidx['self-test'], 0, 1, 0)
    out = bytearray(MAGIC + struct.pack('>BBH', KEY, REC, len(KINDS)) + o.date.encode() + hashlib.sha256(ftxt).digest() + hashlib.sha256(stxt).digest())
    for k in KINDS: out += struct.pack('>II', len(recs[k]), 2 if k == 'pkg' else 1)
    start = {}
    for k in KINDS:
        start[k] = len(out)
        for kb in sorted(recs[k]): out += kb + recs[k][kb]
    out += hashlib.sha256(out).digest()

    # Read it back the way the app does before writing anything.
    def find(kind, v):
        lo, hi, kb = 0, len(recs[kind]) - 1, key(kind, v)
        while lo <= hi:
            m = (lo + hi) // 2; at = start[kind] + m * REC; g = bytes(out[at:at + KEY])
            if g == kb: return struct.unpack('>HBH', out[at + KEY:at + REC])
            lo, hi = (m + 1, hi) if g < kb else (lo, m - 1)
    for (kind, v), r in rows.items():
        f, s, x = find(kind, v)
        assert order[f] == (fam_info.get(r[0].casefold(), [r[0]])[0], r[1]) and srcs[s] == r[3] and bool(x >> 15) == r[2] and x & 0x1FFF == r[4], (kind, v)
    os.makedirs(o.out, exist_ok=True)
    for n, b in (('indicators.bin', bytes(out)), ('families.tsv', ftxt), ('sources.tsv', stxt)):
        with open(os.path.join(o.out, n), 'wb') as f: f.write(b)

    by = collections.Counter((r[3], k[0]) for k, r in rows.items()); total = len(rows)
    print(f'{total} rows, {len(order) - 1} family records, built {o.date}; indicators.bin {len(out):,} bytes, families.tsv {len(ftxt):,}')
    print('read:', dict(read)); print('kinds:', dict(collections.Counter(k[0] for k in rows)))
    print('strength:', dict(collections.Counter(('strong' if r[2] else 'weak') for r in rows.values())))
    print('categories:', dict(collections.Counter(r[1] for r in rows.values()).most_common()))
    apps = sum(1 for k in rows if k[0] != 'domain'); print(f'can match an installed app: {apps}; internet addresses: {total - apps}')
    for s in sorted(srcs[:-1], key=lambda s: -sum(v for (x, _), v in by.items() if x == s)):
        d = {k: by[(s, k)] for k in KINDS if by[(s, k)]}; print(f'  {s}: {sum(d.values())} ({100 * sum(d.values()) / total:.1f}%) {d}')
    for k, v in sorted(notes.items()): print(f'  {k}: {v}')
    if nofam: print(f'  families with no details yet: {len(nofam)}: ' + ', '.join(sorted(nofam)[:40]))

if __name__ == '__main__': main()
