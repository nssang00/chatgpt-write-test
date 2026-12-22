# VAL DASH 2.4.0

Unofficial Android VALORANT companion (Kotlin, Android 26+, target 35).

## Implemented
* Five-tab dark dashboard: Home, Store, Catalog, Collection, Account.
* Existing daily store and VP/RP balance flow; reset countdown and last refresh time.
* Public skin catalog with Korean names, weapon and tier filters, chromas, levels and external video preview; bundle, player card, spray, buddy and title catalogs. Catalogs use valorant-api.com public data, independently from login.
* Account-scoped local favorites, manual ownership, custom loadout and manual rank/RR/level and match log with win rate and K/D. Guest favorites from 2.0 are retained. These records are NOT synchronized to the game.
* Account switch clears the WebView cookie/storage before signing in. Logout clears current displayed summary and WebView cookie/storage. No new persistent access token storage. The pre-existing login and private request protocol is unchanged; callback host/path validation was tightened.
* VP budget calculator (amounts, not real-money pricing).

## Not implemented / limitations
* Server-side inventory, equipment, account levels, ranked RR, match history, Night Market, accessory store, featured bundle offers and background store polling are not connected. Need documented, appropriate access and consent; no invented statistics or simulated live status.
* Local records are scoped by hashed account ID; they remain until the user deletes that profile's data. Guest records are separate.
* Login may need to be repeated after process death or a configuration change. No automated login, no credential storage, no automatic purchase or changes to in-game equipment.
* Skin media availability depends on the public catalog. Videos open an external viewer.
* Existing login implementation is not an approved RSO integration. Riot product registration and official RSO access are separate requirements.
* Debug APK only; real-device login and UI acceptance testing are required.

## Build
From repository root: `gradle -p valorant-store-android --no-daemon assembleDebug` (JDK 17, Gradle 8.9, SDK 35); GitHub Actions workflow `build-valorant-apk.yml` uploads `valdash-2-4-0-debug-apk`.
