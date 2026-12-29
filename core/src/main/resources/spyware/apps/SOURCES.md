# Where these lists come from

Built by `tools/spyware/build_apps.py` from the hand-written files in `tools/spyware/apps/` and the sources below, read as text on
2026-12-28 and 2026-12-29. No app file was downloaded. Rebuild from the top of the repo with:
`python3 -I tools/spyware/build_apps.py <folder of the clones below> tools/spyware/apps/microg_pairs.tsv`

| File | What it holds |
|---|---|
| `apps.tsv` | 1,273 apps (package, name, one sentence, maker) and 36 family patterns such as `com.google.android.overlay.*` |
| `good_certs.tsv` | 491 signing certificates for 379 package names or patterns, each with its source. 20 records are marked `F` |
| `popular.tsv` | 32 names that fakes like to borrow, and the packages allowed to use them |
| `honest_names.txt` | 29 real apps whose package name starts like a part of Android or Google |
| `lookalikes.tsv` | characters from other alphabets that look like a plain letter or digit |
| `test_keys.txt` | Android's public test keys. Anyone can sign with them, so they never count |

`F` means every certificate we know the maker to use is listed, and it came from the maker (its website, or Google's passkey list) or
two sources agree. Only an `F` record can lead to "someone else signed it". The rest can confirm an app but never accuse one.

## What the apps are
The sentences were written for this project. The sources gave package names and facts, not wording.
- **Universal Android Debloater Next Generation**, commit `eeff282b` (2026-12-28), and the original by 0x192, commit `11f27c67`
  (2023-04-10). GPL-3.0. https://github.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation
- **GrapheneOS adevtool**, commit `cc158375` (2026-12-25), MIT, (c) Danny Lin and GrapheneOS: which apps are built into a Pixel 9 Pro.
  https://github.com/GrapheneOS/adevtool
- **Google Play listings**, found by web search, for the package names of Australian apps.
- **F-Droid's fdroiddata**, commit `17e9f752` (2026-12-28), AGPL-3.0: only package names, for `honest_names.txt`, and one certificate.
  https://gitlab.com/fdroid/fdroiddata

## Who signs what
The word in the last column of `good_certs.tsv`, and how many records use it:
- `appverifier` (100): **AppVerifier** by soupslurpr, commit `d39e32ef` (2026-09-18), ISC, notice below.
  https://github.com/soupslurpr/AppVerifier
- `microg` (41) and `microg-pairs` (185): **microG GmsCore**, commit `998388eb` (2026-12-18), Apache-2.0: `KnownGooglePackages.kt` and
  `fake-signature/src/main/AndroidManifest.xml`. The second file holds only SHA-256(package) with SHA-256(certificate). We matched it
  by hashing package names we already knew, so `microg_pairs.tsv` has just the ones that fit. https://github.com/microg/GmsCore
- `gpm` (67) and `bitwarden` (9): **Google's list of browsers trusted with passkeys** and Bitwarden's own additions, from
  `app/src/main/assets/fido2_privileged_google.json` and `fido2_privileged_community.json` in https://github.com/bitwarden/android
- `grapheneos` (9): **GrapheneOS platform_frameworks_base**, commit `ae5d4a1e` (2026-12-26), Apache-2.0: `PackageExtInit.java`.
  https://github.com/GrapheneOS/platform_frameworks_base
- `uamp` (4): **Android's sample music player**, Apache-2.0, `allowed_media_browser_callers.xml`. https://github.com/android/uamp
- `spotify` (1): **spotify/android-auth**, commit `eef9af9f` (2026-07-10), Apache-2.0, SHA-1. https://github.com/spotify/android-auth
- `braintree` (1): **braintree_android**, commit `467161b8` (2026-12-22), MIT: Venmo. https://github.com/braintree/braintree_android
- `microsoft` (1): **AzureAD common library**, commit `f94e15b6` (2026-12-27), MIT, SHA-1: Company Portal.
  https://github.com/AzureAD/microsoft-authentication-library-common-for-android
- `fdroid` (1): the developer's own key named in fdroiddata, above.

## Letters and test keys
- **Unicode confusables.txt** 18.0.0 (2026-08-06). (c) 2026 Unicode, Inc. Used under the Unicode licence,
  https://www.unicode.org/license.txt. https://www.unicode.org/reports/tr39
- **Android's test keys**: the public certificates in `build/target/product/security`, Apache-2.0. https://android.googlesource.com

## Left out on purpose
- fdroiddata has developer certificates for 2,325 apps. It is AGPL-3.0, so they were not taken in bulk.
- The certificates in Facebook's Android SDK: its licence limits use to Facebook's services.
- Google's Digital Asset Links service: not used.
- microG's own keys for `com.google.android.gms` and `com.android.vending`: they are microG's, not Google's.

## AppVerifier licence (ISC)
Copyright (c) 2024-2025 soupslurpr

Permission to use, copy, modify, and/or distribute this software for any purpose with or without fee is hereby granted, provided that
the above copyright notice and this permission notice appear in all copies.

THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES
OF MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR
ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS
ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
