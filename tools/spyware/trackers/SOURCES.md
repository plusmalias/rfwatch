# Sources for the tracker lists
Fetched 2026-12-28, 15:57 to 16:11 UTC. Rebuild with `python3 -I build_trackers.py <folder of clones>`.
The two lists ship in `core/src/main/resources/spyware/trackers/`, each with its own licence notice.

## Files and licences
| File | Rows | Licence | May it ship in the GPL-3.0 app? |
|---|---|---|---|
| trackers.tsv | 442 (428 Exodus, 14 ours) | ODbL 1.0, contents DbCL 1.0 | Yes, as a separate data file with its own notice and licence text. Changes to the list stay under ODbL. |
| trackers_extra.tsv | 180 | GPL-3.0-or-later | Yes. Keep it as a second file and do not merge it into trackers.tsv. |
| dropped.tsv | see file | same as origin | Not needed in the app. It records what was left out and why. |

The licence reading is mine, not legal advice. Notice to show in the app: "Contains information from the Exodus Privacy tracker
database, made available under the Open Database License (ODbL) 1.0."

## Lists used
| id | What | URL and version | Licence |
|---|---|---|---|
| exodus:N | Exodus Privacy tracker N: names, categories, code signatures. 432 entries, newest dated 2023-12-05 | Copy in TrackerControl, `app/src/main/assets/trackers.json`, commit 9083a97 (file last refreshed 2026-10-06): https://github.com/TrackerControl/tracker-control-android . Entry page: `https://reports.exodus-privacy.eu.org/trackers/N/` (not opened from here) | ODbL 1.0 / DbCL 1.0: https://github.com/Exodus-Privacy/exodus/blob/v1/README.md |
| appmanager | App Manager `trackers.xml` and `libs.xml`, 983 signatures | commit dc4154f, 2026-11-03: https://github.com/MuntashirAkon/AppManager | GPL-3.0-or-later (header in each file) |
| libchecker | LibChecker-Rules v5: native library and component names | commit adde18d, 2026-12-25: https://github.com/LibChecker/LibChecker-Rules | Apache-2.0 |
| markup | The Markup's list of 47 location-data companies, 2021 | https://github.com/the-markup/location-data-industry | Used as evidence only, not copied |

## Looked at, not copied
| What | URL | Licence | Why not |
|---|---|---|---|
| android-libraries (feeds App Manager) | https://github.com/MuntashirAkon/android-libraries commit 8fb3919, 2022-11-03 | AGPL-3.0 | App Manager ships the same signatures under GPL-3.0-or-later |
| IzzyOnDroid library lists, 4,261 paths | https://gitlab.com/IzzyOnDroid/repo commit deddda8, 2026-04-20 | GPL-2.0, "or later" not stated | GPL-2.0-only cannot be combined with GPL-3.0 |
| ClassyShark3xodus | https://bitbucket.org/oF2pks/fdroid-classyshark3xodus commit a6b084c, 2024-01-06 | Apache-2.0 | Same Exodus signatures, older |
| 3xodus toolbox | https://gitlab.com/oF2pks/3xodusprivacy-toolbox commit 0d97bff, 2023-12-26 | None stated | No licence, so no permission to ship |
| ETIP (Exodus's intake list) | https://github.com/Exodus-Privacy/etip | ODbL 1.0 | Its data host is refused by this environment. Not fetched |

## Evidence ids used in the `source` column
"Title" means I saw only the title and address in search results and could not open the page.
| id | URL | Read? |
|---|---|---|
| ftc-xmode | https://ftc.gov/news-events/news/press-releases/2024/01/ftc-order-prohibits-data-broker-x-mode-social-outlogic-selling-sensitive-location-data | Title |
| ftc-inmarket | https://ftc.gov/news-events/news/press-releases/2024/01/ftc-order-will-ban-inmarket-selling-precise-consumer-location-data | Title |
| ftc-gravy | https://www.ftc.gov/news-events/news/press-releases/2022b/83?page=18 (listing: "FTC Finalizes Order Prohibiting Gravy Analytics, Venntel from Selling Sensitive Location Data") | Title |
| ftc-kochava | https://complianceconcourse.willkie.com/articles/ftc-prohibits-kochava-and-subsidiary-from-collecting-and-selling-consumers-geolocation-data/ and https://www.ftc.gov/system/files/ftc_gov/pdf/Kochava-Order.pdf | Title |
| ftc-silverpush | https://www.ftc.gov/news-events/press-releases/2016/03/ftc-issues-warning-letters-app-developers-using-silverpush-code | Title |
| cnil | https://www.lemondeinformatique.fr/actualites/lire-la-cnil-epingle-fidzup-et-teemo-pour-manquement-au-rgpd-72376.html , https://www.lemondeinformatique.fr/actualites/lire-la-cnil-met-en-demeure-la-start-up-de-ciblage-publicitaire-singlespot-73219.html , https://www.lsa-conso.fr/applications-mobiles-et-geolocalisation-vectaury-mise-en-demeure-par-la-cnil,302746 | Title |
| fb-oneaudience | https://www.axios.com/2020/02/27/facebook-mobile-analytics-user-data-lawsuit | Title |
| appcensus-coulus | https://blog.appcensus.io/2022/04/06/the-curious-case-of-coulus-coelib/ (linked from the Exodus entry), https://www.engadget.com/google-pulls-apps-that-harvested-data-from-millions-of-users-084515744.html | Title |
| lookout-igexin | https://blog.lookout.com/igexin-malicious-sdk , https://www.darkreading.com/threat-intelligence/google-removes-500-android-apps-following-spyware-scare/d/d-id/1329693 | Title |
| drweb-spinok | https://news.drweb.com/show/?i=14705 . The class prefix `com.spin.ok.` comes from the name of Dr.Web's report, `com.spin.ok.gp.pdf` | Title |
| usaf-signalframe | https://blog.executivebiz.com/2020/12/usaf-taps-signalframe-to-explore-military-application-of-wireless-tracking-tech/ | Title |
| gh-firebase | https://github.com/firebase/firebase-android-sdk/blob/main/firebase-crashlytics/src/main/AndroidManifest.xml | Yes |
| gh-facebook | https://github.com/facebook/facebook-android-sdk/blob/main/facebook-core/src/main/AndroidManifest.xml | Yes |
| gh-sentry | https://github.com/getsentry/sentry-java/tree/main/sentry-android-replay | File found |
| npm-clarity | https://www.npmjs.com/package/@microsoft/react-native-clarity 4.9.2 | Source |
| npm-contentsquare | https://www.npmjs.com/package/@contentsquare/react-native-bridge 6.8.0 | Source |
| npm-logrocket | https://www.npmjs.com/package/@logrocket/react-native 3.19.6 | Source |
| npm-quantummetric | https://www.npmjs.com/package/react-native-quantum-metric-library 3.202608.0 | Source |
| npm-datadog | https://www.npmjs.com/package/@datadog/mobile-react-native-session-replay 3.14.0 | Source |
| npm-mixpanel | https://www.npmjs.com/package/@mixpanel/react-native-session-replay 2.1.1 | Source |
| npm-amplitude | https://www.npmjs.com/package/@amplitude/plugin-session-replay-react-native 0.6.1 | Source |
| npm-posthog | https://www.npmjs.com/package/posthog-react-native-session-replay 1.6.0 | Source |
| npm-luciq | https://www.npmjs.com/package/@luciq/react-native 19.16.0 | Source |
| npm-embrace | https://www.npmjs.com/package/@embrace-io/react-native 8.0.0 | Source |
| npm-foursquare | https://www.npmjs.com/package/@foursquare/movement-sdk-react-native 4.1.0 | Source |
| npm-kochava | https://www.npmjs.com/package/react-native-kochava-tracker 2.8.2 | Source |
| npm-fullstory | https://www.npmjs.com/package/@fullstory/react-native 1.11.1 | Source |

## How the ratings were made
- Category, level, company and sentence are my judgement, written in build.py. Exodus has no invasiveness score.
- A row with only `exodus:N` or `appmanager` as its source has a general sentence for its category, or one based on the short Exodus description.
- "Company" is the brand in the tracker's name unless the owner is well known. Takeovers were not checked: UNVERIFIED.
- Level 5 needs one of: The Markup's list, a regulator's or court action, a security report, or an Exodus description that says the company supplies location data.
  Three level 5 rows rest on the Exodus description alone: AreaMetrics, BeaconsInSpace (Fysical) and Twine Data (TrueData).
