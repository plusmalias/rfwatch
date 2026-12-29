# Sources for the government, hired and targeted spyware data

Built by `python3 -I build.py` on 29 December 2026 from text files only. No app or malware sample was downloaded. Exact counts, duplicates and
everything left out are in `counts.json`, which the script writes.

**8,716 rows can ship**: 113 package names (53 strong), 5 SHA-1 and 11 SHA-256 certificates, 3,856 app file hashes (760 SHA-256, 302 SHA-1,
2,794 MD5) and 4,731 internet addresses. 75 families have rows here; 94 are described in `families.tsv`.

**Read these numbers with care.** Different publishers use different kinds of hash, so one app file can be counted up to three times (EagleMsgSpy is 25
SHA-256 from MVT and 27 SHA-1 from Lookout, mostly the same files). Nearly half of the addresses are one 2023 campaign (Variston) and almost a third are Pegasus.
Addresses only help the "check a link" page; they can't match an installed app.

## Used: cloned repositories
| id | URL | commit (date) | licence | may ship in a GPL-3.0 app | rows |
|---|---|---|---|---|---|
| amnesty | https://github.com/AmnestyTech/investigations | 3d8f248 (2024-12-16) | CC BY 2.0 | yes, with credit | 4 pkg, 3 cert_sha256, 7 apk_sha256, 3,804 domain |
| mvt | https://github.com/mvt-project/mvt-indicators | 3dac5fb (2026-12-11) | MIT (the indicators; MVT's own code has another licence and was not used) | yes, with notice | 31 pkg, 8 cert_sha256, 207 apk_sha256, 630 domain |
| reddrip7 | https://github.com/RedDrip7/APT_Digital_Weapon | cc4cde3 (2026-02-28) | GPL-3.0 | yes | 2,755 apk_md5 |
| unit42 | https://github.com/pan-unit42/iocs | 315464d (2025-08-17) | MIT | yes, with notice | 11 pkg, 215 apk_sha256 |
| volexity | https://github.com/volexity/threat-intel | 0cac0a1 (2026-12-11) | BSD 2-Clause | yes, with notice | 211 apk_sha256, 7 domain |
| meta | https://github.com/facebook/threat-research | 2d664e9 (2026-08-27) | MIT | yes, with notice | 14 apk_sha256, 39 apk_md5, 140 domain |
| eset | https://github.com/eset/malware-ioc | b32ec0c (2026-12-15) | BSD 2-Clause | yes, with notice | 5 pkg, 71 apk_sha1, 61 domain |
| talos | https://github.com/Cisco-Talos/IOCs | 2d8f2e0 (2026-12-11) | CC0 1.0 | yes | 20 apk_sha256, 10 domain |
| sophos | https://github.com/sophoslabs/IoCs | 1ee0431 (2026-12-14) | none given | bare facts only, with credit | 6 pkg, 17 apk_sha256, 4 domain |
| ahmyth-source | https://github.com/AhMyth/AhMyth-Android-RAT | build.gradle, read 2026-12-28 | GPL-3.0 | yes | 1 pkg |

MITRE ATT&CK mobile (through MISP's galaxy, CC0 or BSD 2-Clause, commit 0e592d6) helped check what older families collect. No text was copied.

## Used: published reports
Hashes, names and addresses only, no text. These pages have ordinary copyright and no data licence, so only bare facts were taken, with credit.
Read on 28 and 29 December 2026 through a page-reading tool, so they are one step from the original. The hashes were copied by script, never retyped. Where a
repository held the same list (AridSpy, VajraSpy, ProSpy and ToSpy, eXotic Visit, ResidentBat) all 68 hashes agreed.

| id | page | rows |
|---|---|---|
| google-chrysaor | https://android-developers.googleblog.com/2017/04/an-investigation-of-chrysaor-malware-on.html | 3 pkg, 4 cert_sha1, 8 apk_sha256 |
| google-variston | https://blog.google/threat-analysis-group/spyware-vendors-use-0-days-and-n-days-against-popular-platforms/ | 2 domain |
| amnesty-finspy-report | https://www.amnesty.org/en/latest/research/2020/09/german-made-finspy-spyware-found-in-egypt-and-mac-and-linux-versions-revealed/ | 1 cert_sha1 (the page calls it SHA-256, but it has 40 digits) |
| rsf-residentbat | https://media.reporter-ohne-grenzen.de/production/5610/251218_report.pdf | 1 domain |
| osservatorio-ultramob | https://osservatorionessuno.org/blog/2026/11/ultramob-android-and-ios-spyware-framework/ | 4 apk_sha256, 3 domain |
| osservatorio-morpheus | https://osservatorionessuno.org/blog/2026/04/morpheus-a-new-spyware-linked-to-ips-intelligence/ | 1 domain |
| osservatorio-spyrtacus | https://osservatorionessuno.org/blog/2026/04/italian-spyware-maker-sio-still-developing-and-distributing-spyrtacus/ | 2 domain |
| unit42-landfall | https://unit42.paloaltonetworks.com/landfall-is-new-commercial-grade-android-spyware/ | 4 domain |
| lookout-hermit | https://www.lookout.com/threat-intelligence/article/hermit-spyware-discovery | 8 apk_sha1 |
| lookout-eaglemsgspy | https://www.lookout.com/threat-intelligence/article/eaglemsgspy-chinese-android-surveillanceware | 27 apk_sha1 |
| lookout-dchspy | https://www.lookout.com/threat-intelligence/article/lookout-discovers-iranian-dchsy-surveillanceware | 9 apk_sha1, 8 domain |
| lookout-guardzoo | https://www.lookout.com/threat-intelligence/article/guardzoo-houthi-android-surveillanceware | 21 apk_sha256, 2 domain |
| lookout-gamaredon | https://www.lookout.com/threat-intelligence/article/gamaredon-russian-android-surveillanceware | 1 pkg, 36 apk_sha256, 2 apk_sha1, 9 domain |
| lookout-kospy | https://www.lookout.com/threat-intelligence/article/lookout-discovers-new-spyware-by-north-korean-apt37 | 1 pkg, 14 apk_sha1, 4 domain |
| lookout-massistant | https://www.lookout.com/threat-intelligence/article/massistant-chinese-mobile-forensics | 23 apk_sha1 |
| lookout-badbazaar | https://lookout.com/threat-intelligence/article/uyghur-surveillance-campaign-badbazaar-moonshine | 1 pkg, 58 apk_sha1, 7 domain |
| lookout-bouldspy | https://www.lookout.com/blog/iranian-spyware-bouldspy | 1 pkg, 22 apk_sha1 |
| lookout-prospy | https://security.lookout.com/threat-intelligence/article/bitter-hack-for-hire | 7 pkg, 14 apk_sha1, 13 domain |
| lookout-sunbird | https://www.lookout.com/threat-intelligence/article/lookout-discovers-novel-confucius-apt-android-spyware-linked-to-india-pakistan-conflict | 37 apk_sha1, 10 domain |
| sentinelone-caprarat | https://sentinelone.com/labs/capratube-remix-transparent-tribes-android-spyware-targeting-gamers-weapons-enthusiasts | 3 pkg, 4 apk_sha1, 1 domain |
| eset-caprarat | https://www.eset.com/blog/en/research/love-scam-espionage-transparent-tribe-lures-indian-pakistani-officials/ | 1 pkg, 2 apk_sha1, 4 domain |
| eset-bahamut | https://www.welivesecurity.com/2022/11/23/bahamut-cybermercenary-group-targets-android-users-fake-vpn-apps/ | 2 pkg, 10 apk_sha1, 2 domain |
| eset-furball | https://www.eset.com/blog/en/research/domestic-kitten-campaign-spying-iranian-citizens-furball-malware/ | 1 pkg, 1 apk_sha1, 1 domain |
| eset-vajraspy | https://www.welivesecurity.com/en/eset-research/vajraspy-patchwork-espionage-apps | 13 pkg |
| eset-aridspy | https://www.welivesecurity.com/en/eset-research/arid-viper-poisons-android-apps-with-aridspy/ | 9 pkg |
| eset-exoticvisit | https://www.eset.com/blog/en/research/exotic-visit-campaign-tracing-footprints-virtual-invaders/ | 11 pkg |
| eset-ghostchat | https://www.eset.com/blog/en/research/love-actually-fake-dating-app-used-lure-targeted-spyware-campaign-pakistan/ | 1 pkg |
| sophos-pjobrat | https://www.sophos.com/en-us/blog/pjobrat-makes-a-comeback-takes-another-crack-at-chat-apps | 1 domain |

## Held: `indicators_held.tsv`, 1,715 rows, not for the app unless the owner says so
| id | URL | what its terms say | rows |
|---|---|---|---|
| zimperium | https://github.com/Zimperium/IOC (679fba9, 2026-12-17) | No licence file, "All rights reserved" | 1,514 apk_sha256, 122 domain (ClayRat and DoNot) |
| drweb | https://github.com/DoctorWebLtd/malware-iocs (c52f7e2, 2026-11-16) | No licence file, "Copyright" notice | 3 pkg, 3 cert_sha1, 17 apk_sha1, 53 domain |
| citizenlab | https://github.com/citizenlab/malware-indicators (7a7ae92, 2020-06-09) | CC BY-NC-SA 4.0: no commercial use, which GPL-3.0 does not let us add | 1 apk_md5, 2 domain (75 more are also in Amnesty's list and ship from there) |

## Left out, and why
- **Anything not marked Android by its source**: Windows, Mac, Linux and iPhone files; 176 Meta, 25 Amnesty, 23 Volexity and 12 Talos rows; the iPhone-only sets in MVT (QuaDream, Triangulation, Coruna, DarkSword, Candiru).
- **UltraMob's certificate**: published only as MD5 (`469c282c8bcd6288d929eb0f053faded`). The app has no way to match an MD5 certificate.
- **Bare IP addresses**: they are handed to new customers. ResidentBat and NoviSpy publish almost nothing else for the network.
- **Honest and shared sites**: a bare `ddns.net` or `firebaseio.com` is never listed. A named sub-host is, and it must be matched on that exact host.
- **Not apps**: dex and native files, two certificates in the BadBazaar list, a builder's helper, LightSpy's plug-ins, LANDFALL's picture files.
- **RedDrip7 folders with one or two Android files**, and LAPSUS and GreedyBear, which are not spyware.

## How sure are the labels?
- **RedDrip7 (a third of the rows)** sorts files by group, not by tool. A file in a group's folder may be a bought or free tool that the group used. Those families are named after the group.
- **Package names are weak unless no honest app would use them** (misspelt or made up). Most of these tools copy the name of a real app or of a part of Android.
- **`seen`** is the date the source gives, or else the date of the report. It is not the date the tool first appeared.
- Pegasus and Predator addresses were used against iPhones as well as Android phones.
