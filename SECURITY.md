# Security Policy

RFWatch is used by people who may be targets of stalking or surveillance. A vulnerability
can put someone in physical danger, so please report privately and give us time to fix it.

## Reporting a vulnerability

**Do not open a public issue, discussion or pull request for a security problem.**

Report it privately through GitHub:

1. Go to this repository's **Security** tab.
2. Click **Report a vulnerability** (GitHub private vulnerability reporting).
3. Describe the issue, affected version/flavor, and steps to reproduce. A proof of concept
   helps, but never include real people's data.

Only the maintainers can see the report. We will work with you in that private advisory,
and credit you in the published advisory unless you prefer to stay anonymous.

## What we want to hear about

- Data leaving the device in the `offline` flavor (any network access at all), or in
  `mapsOnline` beyond map-tile requests.
- Bypasses of the app lock / biometric gate.
- Weaknesses in database encryption (SQLCipher) or Android Keystore key handling.
- Exported evidence files (JSON/CSV/KML) leaking more than the user chose to export.
- Exported components, intents, content providers or notifications exposing sightings,
  locations or identifiers to other apps.
- Ways for a tracker or stalkerware vendor to **reliably evade detection** or make RFWatch
  silently stop scanning (we treat these as security issues, not just detection bugs).

Ordinary missed detections and false positives are welcome as public
**Tracker field report** issues instead.

## Response targets

| Step                                   | Target            |
|----------------------------------------|-------------------|
| Acknowledge report                     | within 7 days     |
| Initial assessment / severity          | within 14 days    |
| Fix released for high/critical issues  | within 90 days    |

We will tell you if we need longer and agree on a disclosure date with you. Please do not
disclose publicly before a fix is released or 90 days have passed, whichever comes first.

## Supported versions

Only the latest release (GitHub Releases / Google Play) receives security fixes.

## Safe harbor

Good-faith research that respects user privacy, avoids accessing other people's data, and
follows this policy will not be pursued legally by the maintainers.
