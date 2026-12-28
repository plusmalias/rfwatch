# Stalkerware / spyware indicator data — sources and licences

The `*.tsv` files in this folder are derived from third-party indicator lists. They were
converted to tab-separated files (one indicator per line, `#` comments), de-duplicated, and
in places relabelled with a family name; the indicators themselves are unchanged.

| File | Source | Licence |
|---|---|---|
| `packages.tsv`, `certificates.tsv` | Echap — *stalkerware-indicators* (`ioc.yaml`), https://github.com/AssoEchap/stalkerware-indicators | Creative Commons Attribution 4.0 International (CC BY 4.0), https://creativecommons.org/licenses/by/4.0/ |
| `sample_certificates.tsv`, sample entries of `apk_sha256.tsv` and `spyware_packages.tsv` | Echap — *stalkerware-indicators* (`samples.csv`) | CC BY 4.0 (as above) |
| MVT-derived entries of `apk_sha256.tsv` and `spyware_packages.tsv` | Mobile Verification Toolkit indicator index, https://github.com/mvt-project/mvt-indicators, and the STIX2 files it links to (Amnesty International Security Lab, Citizen Lab, and others) | **To be confirmed before release:** each linked STIX2 file carries its own publisher's terms. |

Attribution: "Stalkerware indicators © Echap and contributors, CC BY 4.0."
