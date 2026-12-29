# Sources for the stalkerware, parental, tracking and remote-access list
Built by `build.py` (`python3 -I build.py`). Counts are from the build of 2026-12-29.

## What may ship
| id | Source | Version | Licence | Ships in a GPL-3.0 app? | Rows |
|---|---|---|---|---|---|
| echap | https://github.com/AssoEchap/stalkerware-indicators | 4261561, 2026-10-20 | CC BY 4.0 | Yes, with credit and a note that we changed it | 5,668: 700 pkg, 996 cert_sha1, 3,228 apk_sha256, 744 domain |
| isdi | https://github.com/stopipv/isdi (`src/isdi/data/app-flags.csv`) | 223cf50, 2026-12-21 | MIT | Yes, with the MIT notice | 2,150 pkg, all weak but 3 |
| play | App names and ids in Google Play addresses returned by web search | 2026-12-28 | Bare facts | Yes | 111 pkg, all weak |
| furasque | https://github.com/Furasque/static_stalkerware_artifacts | ff5b571, 2026-11-12 | None given | Hashes, one package name and dates only | 99: 98 apk_sha256, 1 pkg |
| sebdraven | https://github.com/sebdraven/stalkerwares_analyses | 18f57d4, 2026-10-21 | None given | Package names and one domain only | 11: 10 pkg, 1 domain |
| diskurse | https://github.com/diskurse/android-stalkerware | b7f5892, 2020-04-24 | None given | Hashes, package names and shown names only | 50: 37 apk_sha256, 13 pkg |
| ch33r10 | https://github.com/ch33r10/Stalkerware | e2540ae, 2021-06-28 | None given | Hashes only | 6 apk_sha256 |
| eset2021 | ESET "Android stalkerware vulnerabilities" paper, 2021 (web-assets.esetstatic.com/blog/2021/05/eset_android_stalkerware.pdf) | read 2026-12-28 | All rights reserved | Hashes only | 71 apk_sha1 |
| pets2023 | https://par.nsf.gov/servlets/purl/10470414 | read 2026-12-28 | All rights reserved | Hashes only | 13 apk_sha1 |
| kaspersky2019 | https://securelist.com/beware-of-stalkerware/90264/ | read 2026-12-28 | All rights reserved | Hashes only | 11 apk_md5 |
| kaspersky2020 | https://securelist.com/monitorminor-vicious-stalkerware/95575/ | read 2026-12-28 | All rights reserved | One hash | 1 apk_md5 |
| zscaler | https://www.zscaler.com/blogs/security-research/new-wave-stalkerware-apps | read 2026-12-28 | All rights reserved | Hashes only | 6 apk_md5 |
| certo2026 | https://www.certosoftware.com/insights/the-new-hacking-tool-that-lets-anyone-launch-their-own-spyware-company/ | read 2026-12-28 | All rights reserved | Hashes and one package name only | 6: 5 apk_sha256, 1 pkg |

"Bare facts" means a hash, package name, domain or date that someone published. We copied single values, not text, layout or the
source's own selection as a whole. We credit every source anyway. This is our reading, not legal advice.

A value found in several places is counted once, under the first source in build order (echap, diskurse, ch33r10, isdi, play, then the reports).

## Credit line for the About screen
"Stalkerware indicators by Association Echap (CC BY 4.0), changed by us: regrouped, re-graded and combined with other lists.
Dual-use app list from ISDi (MIT)."

## How each source was read
- echap, isdi, diskurse, ch33r10: git clone. furasque, sebdraven: text files only, taken without a checkout because the sebdraven repo
  also holds an APK. No APK was downloaded.
- **108 rows came through a page reader and not from the site itself**: eset2021, pets2023, kaspersky2019, kaspersky2020, zscaler,
  certo2026. The ESET paper and the Certo page were read through Firecrawl before the lead ruled that out. The rest came through the
  built-in page reader. A second read of the PETS, Kaspersky, Zscaler and Certo pages gave the same hashes. The ESET hashes were read
  from the paper's text layer and not read a second time. To build without all of these, set `INCLUDE_OFF_ROUTE = False`.
- Two Cerberus rows had been read from a mirror of a site we could not reach. They are left out (dropped.tsv).

## Looked at and not used
- MISP galaxy stalkerware list: a copy of echap.
- https://github.com/eset/malware-ioc (BSD-2): no stalkerware rows we lacked.
- silascutler/stalkerware-urls, shreshta-labs/stalkerware-iocs (no licence): domains only, none added.
- Universal Android Debloater list (GPL-3.0) and the F-Droid index: used only to check that no honest app is graded strong. Nothing copied.
- Furasque rows for Traccar, Where's My Droid and other openly sold apps: left out, they would only pad the count.

## File formats
- `indicators.tsv`: as in BRIEF.md. For echap, `seen` is the month the value was added to that list, not when it was first in use.
- `families.tsv`: `family category aliases does hides sold_as seen refs`. `aliases` and `does` are separated by "; ", `refs` by a space.
  Empty means the sources do not say. Each family has exactly one category. Written by hand in `families_hand.txt` (97 records); the
  other 102 hold only the name, other names, years and a link.
- `dropped.tsv`: `kind value where-it-was why`.
