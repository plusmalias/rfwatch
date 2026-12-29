#!/usr/bin/env python3
"""Rebuilds the tracker signature files. Standard library only.

  python3 -I tools/spyware/trackers/build_trackers.py <folder of clones>

The folder holds clones named owner_repo, listed in SOURCES.md. Only text files are read and nothing in them is run. Writes to
core/src/main/resources/spyware/trackers (dropped.tsv goes beside this script):
  trackers.tsv        ODbL 1.0 database: Exodus Privacy list + LibChecker names + our own additions and ratings
  trackers_extra.tsv  GPL-3.0-or-later: trackers App Manager knows that trackers.tsv lacks (kept apart for licence reasons)
  dropped.tsv         every signature left out, and why
Ratings, categories and sentences are hand-written below; edit them here, not in the .tsv files.
"""
import csv, glob, json, os, re, sys
from collections import Counter, defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
DL = sys.argv[1] if len(sys.argv) > 1 else sys.exit(__doc__)
OUT = os.path.join(HERE, '..', '..', '..', 'core', 'src', 'main', 'resources', 'spyware', 'trackers')
EXODUS = f'{DL}/TrackerControl_tracker-control-android/app/src/main/assets/trackers.json'
LIBCHECKER = f'{DL}/LibChecker_LibChecker-Rules/libraries/*.json'
APPMAN = f'{DL}/MuntashirAkon_AppManager/app/src/main/res/values/'
COLS = ['id', 'name', 'company', 'category', 'invasiveness', 'class_prefixes', 'component_prefixes', 'native_libs', 'what_it_does', 'source']

# category -> (default level, default plain sentence). {n} is the tracker name.
CATS = {
    'abusive':         (5, 'Security researchers caught this code secretly collecting data from phones.'),
    'location_broker': (5, 'Made by a company that sells or passes on location data collected through apps.'),
    'location_ads':    (4, 'Made to use where you go to aim advertising or to tell shops about your visits.'),
    'audio_beacon':    (4, 'Made to pick up sounds from TVs, adverts or shops through the microphone and link them to your phone.'),
    'session_replay':  (4, 'Can record your taps and what this app shows, so the app maker can play it back.'),
    'data_broker':     (4, 'Made to build a profile of you by combining data from many apps and sites.'),
    'movement':        (4, 'Made to work out how you travel, drive or spend your day from motion sensors and location.'),
    'device_id':       (3, 'Made to give your phone a lasting ID so companies can recognise it across apps.'),
    'location':        (3, 'Made to work out where you are, often with nearby Bluetooth or Wi-Fi signals.'),
    'network_survey':  (3, 'Made to measure mobile coverage in the background, usually noting where you were.'),
    'advertising':     (3, 'Shows adverts, and can use an ID that links your activity across apps.'),
    'attribution':     (3, 'Made to link the adverts you saw to the apps you installed and what you did in them.'),
    'audience':        (3, 'Measures audiences for adverts, TV or websites, often across several companies.'),
    'analytics':       (2, 'Made to report how you use this app to the app maker, through another company.'),
    'engagement':      (2, 'Sends notifications and marketing messages, and records how you respond.'),
    'identity':        (2, 'Handles sign-in or identity checks through another company.'),
    'maps':            (2, 'Shows maps or finds your position for a feature in this app.'),
    'crash':           (1, 'Tells the app maker when the app crashes or runs slowly. Normal in most apps.'),
    'utility':         (1, 'Provides an ordinary feature, such as video, sharing or consent pop-ups.'),
}

# Exodus id -> category. Anything not listed falls back on Exodus's own categories (see classify()).
E_CAT = {
    'location_broker': [1, 2, 37, 44, 55, 57, 142, 180, 181, 201, 245, 281, 285, 307, 313, 314, 354, 357, 408],
    'location_ads': [144, 160, 231, 279, 284, 289, 353, 358, 388, 396, 402, 406, 429],
    'audio_beacon': [79, 80, 82, 86, 87, 179, 208, 325, 391, 405],
    'session_replay': [126, 247, 253, 270, 291, 415, 435],
    'data_broker': [3, 153, 265, 286, 310, 319, 345],
    'abusive': [355, 443],
    'movement': [290, 414],
    'network_survey': [318, 352, 441],
    'location': [59, 60, 64, 77, 81, 94, 102, 143, 171, 219, 283, 288, 292, 315, 389, 394, 397, 398, 418],
    'maps': [69, 75, 76, 85, 97, 99, 103, 112, 298, 341, 361],
    'attribution': [12, 38, 52, 127, 150, 167, 175, 249, 250, 251, 256, 260, 297, 340, 360],
    'audience': [56, 61, 133, 197, 218, 227, 244, 316, 328],
    'engagement': [16, 17, 23, 28, 39, 42, 58, 63, 68, 111, 115, 123, 149, 174, 182, 192, 193, 212, 220, 234, 239, 264, 266,
                   268, 280, 306, 323, 343, 350, 356, 393, 409, 410, 417, 420, 430, 434],
    'identity': [67, 91, 148, 344, 351, 382, 386, 395, 413, 428],
    'crash': [9, 26, 27, 120, 130, 132, 137, 155, 190, 194, 206, 207, 233, 238, 241, 242, 246, 371, 376, 412, 432, 444, 445, 447, 448],
    'utility': [8, 70, 84, 117, 178, 202, 209, 213, 223, 296, 342, 387, 392, 399, 403, 404, 422, 440],
    'analytics': [18, 88, 29, 30, 31, 32, 40, 43, 45, 48, 49, 51, 54, 62, 66, 78, 95, 101, 105, 108, 114, 116, 118, 119, 122, 125, 129,
                  131, 135, 138, 140, 151, 152, 154, 172, 187, 205, 211, 221, 229, 237, 240, 243, 248, 255, 262, 267, 277, 287,
                  293, 299, 300, 304, 324, 333, 334, 339, 349, 362, 381, 384, 390, 400, 401, 416, 419, 423, 431],
    'advertising': [4, 6, 7, 11, 13, 14, 15, 20, 22, 24, 25, 33, 34, 35, 36, 41, 47, 53, 65, 72, 73, 74, 83, 89, 90, 92, 93, 96, 100, 104,
                    106, 107, 109, 110, 113, 121, 124, 136, 145, 146, 147, 156, 157, 158, 159, 161, 162, 163, 164, 165, 166, 168,
                    169, 170, 173, 176, 177, 183, 184, 185, 186, 188, 189, 191, 195, 196, 198, 199, 200, 203, 204, 210, 226, 228,
                    254, 259, 271, 278, 282, 294, 305, 322, 326, 336, 379, 252],
}

# Exodus id -> (level or None, company or None, sentence or None, extra source ids)
E_SPECIAL = {
    1: (5, 'Teemo', 'Collected location inside apps to aim adverts. France\'s privacy regulator formally warned the company in 2018.', 'cnil'),
    2: (5, 'Fidzup', 'Tracked shop visits through phones for adverts. France\'s privacy regulator formally warned the company in 2018.', 'cnil'),
    37: (5, 'Vectaury', 'Collected location inside apps to aim adverts. France\'s privacy regulator formally warned the company in 2018.', 'cnil'),
    142: (5, 'Singlespot', 'Collected location inside apps to aim adverts. France\'s privacy regulator formally warned the company in 2018.', 'cnil'),
    44: (5, 'SafeGraph', 'Made by SafeGraph, a company that sells data about where phones go.', 'markup'),
    55: (5, 'AreaMetrics', 'Made by a company that provides location data from phones to marketers and brands.', ''),
    57: (5, 'Cuebiq', 'Made by a company that sells analysis of where phones go.', 'markup'),
    180: (5, 'InMarket', 'Made to collect location for adverts. The US regulator banned the company from selling precise location data in 2024.', 'ftc-inmarket,markup'),
    181: (5, 'Foursquare', 'Made to track the places you visit in the background. Foursquare sells advertising based on real-world movement.', 'markup'),
    314: (5, 'Foursquare (Factual)', 'Made to collect location for advertising and audience data.', 'markup'),
    201: (5, 'Gimbal', 'Made to track visits with location and Bluetooth beacons. Named by journalists as part of the location-data trade.', 'markup'),
    245: (5, 'Reveal Mobile', 'Made to build advertising audiences from phone locations.', 'markup'),
    281: (5, 'BeaconsInSpace (Fysical)', 'Made by a company that supplies data about which places phones visit.', ''),
    285: (5, 'Placer.ai', 'Made by a company that tracks location through apps and sells reports on who visits places.', 'markup'),
    307: (5, 'Tamoco', 'Made by a company that sells location data from phones.', 'markup'),
    313: (5, 'Unacast', 'Made to collect location, nearby Wi-Fi and Bluetooth signals. Unacast sells data on how people move.', 'markup'),
    354: (5, 'X-Mode (now Outlogic)', 'Sold location data gathered through apps. The US regulator banned it from selling sensitive locations in 2024.', 'ftc-xmode,markup'),
    357: (5, 'Predicio', 'Made by a company that supplied precise phone location data.', 'markup'),
    408: (5, 'Huq Industries', 'Made by a company that collects location through partner apps and sells the results.', 'markup'),
    353: (4, 'SignalFrame', 'Made to map the Wi-Fi and Bluetooth devices around you. The US Air Force hired the company to explore military uses.', 'usaf-signalframe'),
    160: (4, 'Placed', 'Made to tell advertisers whether you visited a shop.', ''),
    279: (4, 'Anagog', 'Made to work out from the phone\'s sensors where you are, what you are doing and where you may go next.', ''),
    319: (5, 'TrueData (formerly Twine)', 'Buys data from app makers and supplies it to companies that target adverts.', ''),
    286: (4, 'PushSpring', 'Sorted phone owners into advertising audiences. The company ended this program in 2019.', ''),
    345: (4, 'Lenddo', 'Made to judge whether to lend you money using personal data that is not in your credit file.', ''),
    3: (4, 'Salesforce (Krux)', None, ''), 153: (4, 'Oracle (BlueKai)', None, 'markup'), 265: (4, 'Lotame', None, ''),
    355: (5, 'oneAudience', 'Facebook sued this company in 2020, saying its code improperly took people\'s account data.', 'fb-oneaudience'),
    443: (5, 'Measurement Systems', 'Researchers found it secretly harvesting data from phones. Google removed apps that contained it in 2022.', 'appcensus-coulus'),
    80: (5, 'SilverPush', 'Listened through the microphone for hidden sounds in TV adverts. The US regulator warned app makers about it in 2016.', 'ftc-silverpush'),
    82: (4, 'Alphonso', 'Made to work out through the microphone which TV programmes and adverts are on.', ''),
    310: (4, 'Zapr', 'Made to build data on your offline habits for advertisers.', ''),
    179: (3, 'DOV-E', 'Made to exchange data between speakers and your phone with sound.', ''),
    208: (3, 'Mood Media', 'Made to connect your phone to in-store music and screens for marketing.', ''),
    325: (3, 'ACRCloud', 'Recognises music, TV or radio through the microphone when the app uses it.', ''),
    209: (2, 'SoundHound', 'Provides voice recognition for a feature in this app.', ''),
    127: (4, 'Kochava', 'Made to link adverts to what you do in apps. The US regulator acted against the company in 2026 over selling location data.', 'ftc-kochava,markup,npm-kochava'),
    195: (4, 'Start.io (StartApp)', 'Shows adverts. The company also offers advertisers data on where people are.', 'markup'),
    252: (4, 'Calldorado', 'Shows caller ID with adverts, and can collect phone numbers from your calls.', ''),
    290: (4, 'Sentiance', 'Made to turn motion and location data into a picture of how you travel and behave.', ''),
    414: (4, 'Zendrive', 'Made to watch how you drive using the phone\'s sensors and location.', ''),
    171: (3, 'Mapbox', 'Shows maps, and can send location readings back to Mapbox to improve them.', ''),
    219: (2, 'Radius Networks (open source)', 'Detects nearby Bluetooth beacons for a feature in this app.', ''),
    81: (3, 'Shopkick', 'Made to detect shop visits to give you rewards.', ''),
    65: (3, 'Meta (Facebook)', None, ''), 47: (3, 'Meta (Facebook)', None, ''),
    66: (2, 'Meta (Facebook)', 'Made to report how you use this app to Facebook, even if you have no account.', ''),
    67: (2, 'Meta (Facebook)', 'Lets you sign in with Facebook.', ''), 91: (2, 'Meta (Facebook)', 'Lets you sign in with a phone number or email through Facebook.', ''),
    68: (2, 'Meta (Facebook)', None, ''), 69: (2, 'Meta (Facebook)', None, ''), 70: (1, 'Meta (Facebook)', 'Lets you share things to Facebook.', ''),
    392: (1, 'Meta (Facebook)', 'A tool programmers use to test the app. It should not normally be in a finished app.', ''),
    48: (2, 'Google', None, ''), 49: (2, 'Google', None, ''), 105: (2, 'Google', None, ''), 312: (3, 'Google', None, ''), 240: (2, 'Google', None, ''),
    27: (1, 'Google', None, ''), 387: (1, 'Google', None, ''), 412: (1, 'Open source', None, ''), 444: (1, 'Open source', None, ''), 246: (1, 'Open source', None, ''),
    92: (3, 'Amazon', None, ''), 93: (3, 'Amazon', None, ''), 95: (2, 'Amazon', None, ''), 423: (2, 'Amazon', None, ''),
    238: (1, 'Microsoft', None, ''), 243: (2, 'Microsoft', None, ''), 63: (2, 'Microsoft', None, ''), 26: (1, 'Microsoft', None, ''),
    40: (2, 'Adobe', None, ''), 43: (2, 'Adobe', None, ''), 229: (2, 'Adobe', None, ''), 430: (2, 'Adobe', None, ''),
    42: (2, 'Salesforce', None, ''), 220: (2, 'Salesforce', None, ''), 362: (2, 'IBM', None, ''), 420: (2, 'IBM (Acoustic)', None, ''), 270: (4, 'IBM (Acoustic)', None, ''),
    124: (3, 'Yandex', None, ''), 140: (2, 'Yandex', None, ''),
    75: (2, 'Baidu', None, ''), 96: (3, 'Baidu', None, ''), 97: (2, 'Baidu', None, ''), 99: (2, 'Baidu', None, ''), 100: (3, 'Baidu', None, ''), 101: (2, 'Baidu', None, ''), 103: (2, 'Baidu', None, ''),
    76: (2, 'Tencent', None, ''), 112: (2, 'Tencent', None, ''), 113: (3, 'Tencent', None, ''), 114: (2, 'Tencent', None, ''), 116: (2, 'Tencent', None, ''), 117: (1, 'Tencent', None, ''), 190: (1, 'Tencent', None, ''),
    119: (2, 'Umeng', None, ''), 120: (1, 'Umeng', 'Lets you send feedback to the app maker.', ''), 338: (3, 'Alibaba', None, ''), 361: (2, 'Alibaba (AutoNavi)', None, ''), 448: (1, 'Alibaba (UC)', None, ''),
    333: (2, 'Huawei', 'Huawei\'s services for usage reports and location in this app.', ''), 363: (3, 'ByteDance', None, ''),
    35: (3, 'MoPub (formerly Twitter)', None, ''), 221: (2, 'Mozilla', None, ''), 78: (2, 'Uber', None, ''), 336: (3, 'VK (Mail.ru)', None, ''), 382: (2, 'VK', 'Lets you sign in with VK.', ''),
    433: (3, 'Snap', None, ''), 413: (2, 'Snap', 'Lets you sign in with Snapchat.', ''),
    241: (2, 'Bugsee', 'Can send crash reports that include a recording of the screen just before the crash.', ''),
    206: (2, 'Instabug (now Luciq)', 'Lets you report bugs, which can include screenshots of the app.', 'npm-luciq'),
    247: (4, 'Repro', 'Can play back videos of how you used this app.', ''),
    415: (4, 'Fullstory', None, 'npm-fullstory'),
    342: (1, 'Didomi', 'Shows the pop-up that asks for your privacy choices.', ''),
    344: (2, 'Jumio', 'Checks your identity from a photo of your ID and your face.', ''), 386: (2, 'Acuant', 'Checks your identity from a photo of your ID.', ''),
    351: (2, 'IPQualityScore', 'Checks your phone and connection for signs of fraud.', ''), 428: (2, 'Adjust', 'Checks whether a real person is using the app.', ''),
    328: (2, 'IAB Tech Lab', 'Checks whether adverts were really shown on screen.', ''),
    39: (2, 'Pushwoosh', None, ''),
}

# Signature repairs. Exodus treats these as "contains"; we only do prefixes, so spell out the real package or drop it.
E_SIG = {
    7: ['com.smartadserver.'], 13: ['com.ligatus.'], 20: ['com.sam4mobile.'], 22: ['com.sizmek.'], 30: ['com.schibsted.', 'no.schibsted.'],
    32: ['com.tealium.'], 77: ['com.hypertrack.sdk.', 'com.hypertracklive.', 'io.hypertrack.'], 41: ['com.adswizz.'], 127: ['com.kochava.'], 415: ['com.fullstory.'],
    169: ['com.vungle.'], 206: ['com.instabug.'], 328: ['com.iab.omid.library'],
    363: ['com.bytedance.sdk.openadsdk.', 'com.pangle.global.', 'com.pgl.'],
}
SIG_NOTE = {
    328: 'dropped com.prime31.util.IabHelperImpl and com.prime31.IAB: that is in-app billing, not adverts',
    77: 'narrowed com.hypertrack: it also matches HyperLog, an ordinary logging library',
    363: 'dropped com.bytedance: it also matches ByteDance\'s own apps and open-source libraries',
}

# Our own additions, each confirmed in the vendor's published wrapper source or repository.
OWN = [
    ('microsoft-clarity', 'Microsoft Clarity', 'Microsoft', 'session_replay', None, 'com.microsoft.clarity.', '', '', None, 'npm-clarity'),
    ('contentsquare', 'Contentsquare', 'Contentsquare', 'session_replay', None, 'com.contentsquare.', '', '', None, 'npm-contentsquare'),
    ('logrocket', 'LogRocket', 'LogRocket', 'session_replay', None, 'com.logrocket.', '', '', None, 'npm-logrocket'),
    ('quantum-metric', 'Quantum Metric', 'Quantum Metric', 'session_replay', None, 'com.quantummetric.', '', '', None, 'npm-quantummetric'),
    ('datadog-replay', 'Datadog Session Replay', 'Datadog', 'session_replay', None, 'com.datadog.android.sessionreplay.', '', '', None, 'npm-datadog'),
    ('datadog', 'Datadog', 'Datadog', 'crash', None, 'com.datadog.android.', '', 'libdatadog-native-lib.so', None, 'npm-datadog,libchecker'),
    ('sentry-replay', 'Sentry Session Replay', 'Sentry', 'session_replay', None, 'io.sentry.android.replay.', '', '', None, 'gh-sentry'),
    ('mixpanel-replay', 'Mixpanel Session Replay', 'Mixpanel', 'session_replay', None, 'com.mixpanel.android.sessionreplay.', '', '', None, 'npm-mixpanel'),
    ('amplitude-replay', 'Amplitude Session Replay', 'Amplitude', 'session_replay', None, 'com.amplitude.android.sessionreplay.', '', '', None, 'npm-amplitude'),
    ('posthog', 'PostHog', 'PostHog', 'analytics', 3, 'com.posthog.', '', '', 'Made to report how you use this app. The app maker can also switch on screen recording.', 'npm-posthog'),
    ('luciq', 'Luciq (formerly Instabug)', 'Luciq', 'crash', 2, 'ai.luciq.', '', '', 'Lets you report bugs, which can include screenshots of the app.', 'npm-luciq'),
    ('embrace', 'Embrace', 'Embrace', 'crash', None, 'io.embrace.android.embracesdk.', '', '', None, 'npm-embrace'),
    ('foursquare-movement', 'Foursquare Movement', 'Foursquare', 'location_broker', 5, 'com.foursquare.movement.', '', '', 'Made to track the places you visit in the background. Foursquare sells advertising based on real-world movement.', 'npm-foursquare,markup'),
    ('spinok', 'SpinOk', 'Unknown', 'abusive', 5, 'com.spin.ok.', '', '', 'An advert module that the antivirus company Dr.Web reported in 2023 as having spyware features.', 'drweb-spinok'),
]

# Extra manifest names and meta-data keys. "meta:" marks a <meta-data> name. Class prefixes are always tried on components too.
E_COMP = {
    312: ['com.google.android.gms.ads.', 'meta:com.google.android.gms.ads.APPLICATION_ID'],
    27: ['meta:com.google.firebase.components:com.google.firebase.crashlytics.'],
    66: ['com.facebook.internal.FacebookInitProvider', 'meta:com.facebook.sdk.ApplicationId'],
    343: ['cn.android.service.JTransitActivity'],
}
COMP_SRC = {312: 'libchecker', 27: 'gh-firebase', 66: 'gh-facebook', 343: 'libchecker'}
# Native library names distinctive enough to stand alone (a trailing * means "starts with"). All from LibChecker-Rules.
E_NAT = {
    27: ['libcrashlytics.so', 'libcrashlytics-common.so', 'libcrashlytics-handler.so', 'libcrashlytics-trampoline.so'],
    207: ['libbugsnag-ndk.so', 'libbugsnag-plugin-android-anr.so', 'libbugsnag-root-detection.so'],
    447: ['libsentry.so', 'libsentry-android.so'], 190: ['libBugly*', 'libbugly_dumper.so', 'libbuglybacktrace.so'],
    363: ['libpangleflipped.so', 'libpanglearmor.so', 'libtobEmbedEncrypt.so', 'libtobEmbedPagEncrypt.so'],
    114: ['libMtaNativeCrash.so', 'libmtanativecrash_v2.so'], 99: ['libBaiduMapSDK_*'], 97: ['liblocSDK*'],
    361: ['libAMapSDK_MAP_v*', 'libAMapSDK_NAVI_v*'], 343: ['libjcore*'], 206: ['libibg-native.so'], 119: ['libumeng-spy.so'],
}

# App Manager extras: name -> (category, level or None, company or None, sentence or None, extra sources)
X = {
    'Gravy Analytics': ('location_broker', 5, 'Gravy Analytics', 'Sold location data gathered through apps. The US regulator banned it from selling sensitive locations.', 'ftc-gravy,markup'),
    'Quadrant Data Acquisition SDK': ('location_broker', 5, 'Quadrant', 'Made by a company that sells phone location data.', 'markup'),
    'GroundTruth': ('location_broker', 5, 'GroundTruth', 'Made to use visits to real places to aim and measure adverts.', 'markup'),
    'Phunware Advertising': ('advertising', 4, 'Phunware', 'Shows adverts. Journalists named the company as part of the location-data trade.', 'markup'),
    # The same package name is today's Getui push service, used by many honest apps, so this is not rated as abusive.
    'Igexin': ('engagement', 3, 'Getui (Igexin)', 'Sends notifications. In 2017 researchers found this company\'s advert code could download spying add-ons.', 'lookout-igexin'),
    'Tapad': ('data_broker', None, None, None, ''), 'Contentsquare': None, 'Embrace': None, 'Posthog': None, 'Datadog': None,
    'Intrasonics': ('audio_beacon', None, None, None, ''), 'Trillbit': ('audio_beacon', 3, None, 'Made to exchange data between speakers and your phone with sound.', ''),
}
XC = {
    'location_ads': ['39Geopla', 'Advangelists', 'Mobiquity Networks', 'DearOne(LocationValue)', 'Beemray', 'Woorlds', 'iridge popinfo', 'Profile Passport', 'pinable'],
    'location': ['3bitter Beacon', 'BeaconBank', 'beaconstac/NearBee (MobStac Inc.)', 'Situm SDK', 'Skyhook', 'GeoUniq (Cloud4Win)', 'Shuwei', 'Agoop', 'Yext', 'Teliver'],
    'network_survey': ['NetVelocity Passive SDK', 'Vodafone NetPerform'],
    'device_id': ['Alibaba UserTrack Device IDentity (UTDID)', 'Digital Union (shuzilm)', 'Weibo DeviceID', 'OpenUDID'],
    'attribution': ['Airbridge', 'PartyTrack', 'F.O.X', 'mTraction (mFaaS)', 'TAPTrack'],
    'engagement': ['Umeng Push SDK', 'Vivo Push SDK', 'Xiaomi Push Service', 'Pushy', 'WonderPush', 'Growth Push', 'Sailthru', 'Pulsate', 'netmera', 'KARTE',
                   'Quantumgraph(QGraph)/Appier', 'Usabilla by Salesforce', 'Askingpoint', 'IAC', 'WalkMe/Abbi.io', 'Appirits', 'SAS', 'PubNub', 'AIHelp', '7Moor SDK', 'HeyTap'],
    'crash': ['Baidu Crash Reporter', 'BugClipper', 'Buglife', 'CrashSDK', 'Critic', 'deploygate', 'FlowUp', 'froger_mcs', 'Mozilla Crashreport', 'SmartBeat', 'react-native-fabric', 'Acrarium'],
    'utility': ['AppConsent CMP', 'Crownpeak', 'Evidon (now Crownpeak)', 'Onetrust'],
}
X_SENT = {'AppConsent CMP': 'consent', 'Crownpeak': 'consent', 'Evidon (now Crownpeak)': 'consent', 'Onetrust': 'consent'}
CONSENT = 'Shows the pop-up that asks for your privacy choices.'
X_DROP = {  # not trackers, or the signature is too broad to be fair to honest apps
    'not a tracker (ordinary feature or developer tool)': ['Agora Analytics', 'Alipay SDK', 'Alibaba Cloud Messaging', 'Alibaba HTTPDNS', 'Anet channel library', 'APICloud', 'appPlant',
        'Backendless', 'Braintree', 'ClearBlade', 'CleanInsights', 'Custom Activity On Crash library', 'DebugDrawer', 'Databox', 'EVRYTHNG', 'Google ML Kit', 'Google Play Billing Library / Service',
        'Game Sparks', 'KakaoTalk Link', 'MEGVII', 'Morgoo Packer', 'ONEstore', 'Parse', 'Pinterest', 'PlayFab java', 'Qihoo Packer', 'RevenueCat', 'SDKBOX', 'Sino Weibo SDK', 'Skillz Android Unity',
        'Rumble', 'Tencent Wechat SDK', 'TikTok SDK', 'Zendesk', 'GreenRobot', 'Google Cloud Audit', 'Cloud Audit Logs', 'AWS Kinesis', 'DaoCheng(Thinkyeah)', 'IGG.com', 'Eyewind', 'AppLink.io', 'Mojise', 'Yougoodtech', 'Moblin'],
    'signature too broad or generic': ['Unknown Trackers', 'SNS SDK(bytedance)', 'Houseads', 'Twitter ads', 'Ehawk', 'IntroMi'],
    'malware claim we could not check; passed to the malware agent': ['Ai.type *Malverting related', 'Malverting/Adfrauds', 'Malverting/Adfrauds#2', 'Apperhand'],
    'covered by trackers.tsv': ['Contentsquare', 'Embrace', 'Posthog', 'Datadog', 'Firebase Analytics'],
}

def norm(sig):
    """'com\\.foo.' -> 'com.foo.' ; add the closing dot when the last part is a package, so com.tune never matches com.tunein."""
    s = sig.replace('\\.', '.').replace('\\', '').strip()
    if not s or s.startswith('.'): return None
    s = s.rstrip('*')
    if s.endswith('.'): return s
    return s if s.rsplit('.', 1)[-1][:1].isupper() or s.rsplit('.', 1)[-1] == 'library' else s + '.'

def tidy(prefixes):
    """Sort, drop repeats and anything already covered by a shorter prefix."""
    out = []
    for p in sorted(set(p for p in prefixes if p)):
        if not any(p.startswith(q) for q in out): out.append(p)
    return out

def classify(i, cats):
    for c, ids in E_CAT.items():
        if i in ids: return c
    if 'Advertisement' in cats: return 'advertising'
    if 'Crash reporting' in cats: return 'crash'
    if 'Location' in cats: return 'location'
    return 'analytics'

def arrays(path):
    t = open(path, encoding='utf-8').read()
    return {n: [re.sub(r'\\(.)', r'\1', s).replace('&amp;', '&') for s in re.findall(r'<item>(.*?)</item>', b, re.S)]
            for n, b in re.findall(r'<(?:string-|integer-)?array name="(\w+)">(.*?)</(?:string-|integer-)?array>', t, re.S)}

def main():
    dropped, rows, extra = [], [], []
    ex = json.load(open(EXODUS, encoding='utf-8'))['trackers']
    dup = [i for i, n in Counter(i for ids in E_CAT.values() for i in ids).items() if n > 1]
    assert not dup, f'ids in two categories: {dup}'
    for k in sorted(ex, key=int):
        t = ex[k]; i = t['id']; name = t['name'].strip()
        raw = [s for s in (t['code_signature'] or '').split('|') if s.strip()]
        if not raw and i not in E_SIG:
            dropped.append((f'exodus-{i}', name, '', 'website or network tracker only: no app code to look for')); continue
        pre = tidy(norm(s) for s in raw)
        if i in E_SIG:
            pre = tidy(E_SIG[i])
            if i in SIG_NOTE: dropped.append((f'exodus-{i}', name, '|'.join(raw), SIG_NOTE[i]))
        bad = [p for p in pre if '-' in p]  # a Maven name, not a Java package
        if bad: dropped.append((f'exodus-{i}', name, '|'.join(bad), 'not a possible package name')); pre = [p for p in pre if p not in bad]
        cat = classify(i, t['categories']); lvl, sent = CATS[cat]
        sl, comp, ss, src = E_SPECIAL.get(i, (None, None, None, ''))
        cp = E_COMP.get(i, []); source = [f'exodus:{i}'] + [s for s in src.split(',') if s]
        if i in COMP_SRC: source.append(COMP_SRC[i])
        if i in E_NAT and 'libchecker' not in source: source.append('libchecker')
        rows.append([f'exodus-{i}', name, comp or re.sub(r'\s*\(.*\)$', '', name), cat, sl or lvl, pre, cp, E_NAT.get(i, []), ss or sent, source])
    for slug, name, comp, cat, lvl, cls, cps, nat, sent, src in OWN:
        rows.append([f'rfw-{slug}', name, comp, cat, lvl or CATS[cat][0], tidy(cls.split('|')), [c for c in cps.split('|') if c], [n for n in nat.split('|') if n], sent or CATS[cat][1], src.split(',')])

    have = [p for r in rows for p in r[5]]
    a = arrays(APPMAN + 'trackers.xml'); l = arrays(APPMAN + 'libs.xml')
    ltype = dict(zip(l['lib_names'], l['lib_types']))
    groups = defaultdict(list)
    for s, n in zip(a['tracker_signatures'], a['tracker_names']): groups[n.lstrip('²')].append(s)
    why = {n: w for w, ns in X_DROP.items() for n in ns}
    xcat = {n: c for c, ns in XC.items() for n in ns}
    seen_names = {r[1].lower() for r in rows}
    for name in sorted(groups):
        pre = [norm(s) for s in groups[name]]
        fresh = tidy(p for p in pre if p and not any(p.startswith(h) or h.startswith(p) for h in have))
        single = [p for p in fresh if p.rstrip('.').count('.') == 0]
        fresh = [p for p in fresh if p not in single]
        if name in why: dropped.append(('appmanager', name, '|'.join(groups[name]), why[name])); continue
        if single: dropped.append(('appmanager', name, '|'.join(single), 'one-word package name: too likely to match honest code'))
        if not fresh or name.lower() in seen_names: continue
        x = X.get(name)
        if x: cat, lvl, comp, sent, src = x
        else:
            cat = xcat.get(name) or ('advertising' if ltype.get(name) == 'Advertisement' else 'analytics')
            lvl, comp, sent, src = None, None, CONSENT if name in X_SENT else None, ''
        slug = re.sub(r'[^a-z0-9]+', '-', name.lower()).strip('-')
        extra.append([f'am-{slug}', name, comp or re.sub(r'\s*\(.*\)$', '', name), cat, lvl or CATS[cat][0], fresh, [], [], sent or CATS[cat][1], ['appmanager'] + [s for s in src.split(',') if s]])
        have += fresh

    check(rows + extra)
    head = ('# Prefix ending in "." = whole package. Otherwise = start of a class name. Try class_prefixes on manifest component names too.\n'
            '# component_prefixes: extra manifest names; "meta:" = a <meta-data> name. native_libs: exact file name, trailing * = starts with.\n')
    write('trackers.tsv', '# Licence: Open Database License 1.0 (contents: Database Contents License 1.0). Contains information from Exodus Privacy. See SOURCES.md\n' + head, rows)
    write('trackers_extra.tsv', '# Licence: GPL-3.0-or-later, from App Manager (MuntashirAkon). Keep separate from trackers.tsv. See SOURCES.md\n' + head, extra)
    with open(f'{HERE}/dropped.tsv', 'w', encoding='utf-8') as f:
        f.write('# Signatures left out on purpose\n# from\tname\tsignature\treason\n')
        for d in dropped: f.write('\t'.join(re.sub(r'\s+', ' ', str(x)) for x in d) + '\n')
    for nm, rs in (('trackers.tsv', rows), ('trackers_extra.tsv', extra)):
        print(f'{nm}: {len(rs)} rows, {sum(len(r[5]) for r in rs)} class prefixes, {sum(len(r[6]) for r in rs)} extra component names, {sum(len(r[7]) for r in rs)} native libs')
        print('   levels', dict(sorted(Counter(r[4] for r in rs).items(), reverse=True))); print('   categories', dict(Counter(r[3] for r in rs).most_common()))
    print('dropped.tsv:', len(dropped), 'rows')

def check(rows):
    ids = Counter(r[0] for r in rows); assert max(ids.values()) == 1, [i for i, n in ids.items() if n > 1]
    owner = {}
    for r in rows:
        assert r[3] in CATS and 1 <= int(r[4]) <= 5, r
        assert len(r[8]) <= 140, (r[0], len(r[8]))
        assert r[5], r
        for p in r[5]:
            assert re.fullmatch(r'[A-Za-z_][\w$]*(\.[A-Za-z_][\w$]*)+\.?', p), (r[0], p)
            if p in owner: print('WARNING same prefix twice:', p, owner[p], r[0], file=sys.stderr)
            owner[p] = r[0]
        for x in r: assert '\t' not in str(x) and '\n' not in str(x)

def write(name, header, rows):
    with open(f'{OUT}/{name}', 'w', encoding='utf-8') as f:
        f.write(header + '# ' + '\t'.join(COLS) + '\n')
        for r in rows: f.write('\t'.join([r[0], r[1], r[2], r[3], str(r[4]), '|'.join(r[5]), '|'.join(r[6]), '|'.join(r[7]), r[8], ' '.join(r[9])]) + '\n')

if __name__ == '__main__': main()
