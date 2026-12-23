# VAL DASH 2.6.0

Unofficial Android VALORANT companion (Kotlin, Android 26+, target 35).

## Implemented
* Five-tab dark dashboard: Home, Store, Catalog, Collection, Account.
* Existing daily store and VP/RP balance flow; reset countdown and last refresh time.
* Public skin catalog with Korean names, weapon and tier filters, chromas, levels and external video preview; bundle, player card, spray, buddy and title catalogs. Catalogs use valorant-api.com public data, independently from login.
* Account-scoped local favorites, manual ownership, custom loadout and manual rank/RR/level and match log with win rate and K/D. Guest favorites from 2.0 are retained. These records are NOT synchronized to the game.
* Account switch clears the WebView cookie/storage before signing in. Logout clears current displayed summary and WebView cookie/storage. No new persistent access token storage. The pre-existing login and private request protocol is unchanged; callback host/path validation was tightened.
* VP budget calculator (amounts, not real-money pricing).

## Not implemented / limitations
* Server-side account details are an opt-in experimental snapshot in 2.5.0 (see below). Night Market, accessory store, featured bundle offers and background store polling are not connected. No invented statistics or simulated live status.
* Local records are scoped by hashed account ID; they remain until the user deletes that profile's data. Guest records are separate.
* Login may need to be repeated after process death or a configuration change. No automated login, no credential storage, no automatic purchase or changes to in-game equipment.
* Skin media availability depends on the public catalog. Videos open an external viewer.
* Existing login implementation is not an approved RSO integration. Riot product registration and official RSO access are separate requirements.
* Debug APK only; real-device login and UI acceptance testing are required.

## Build
From repository root: `gradle -p valorant-store-android --no-daemon assembleDebug` (JDK 17, Gradle 8.9, SDK 35); GitHub Actions workflow `build-valorant-apk.yml` uploads `valdash-2-6-0-debug-apk`.

## 2.5.0 account data experiment
- Opt-in read-only snapshot after store login, scoped to the current account. Owned cosmetics (six categories), equipped gear, account level, ten recent competitive updates and completed personal match statistics. Public metadata maps item IDs, agents, maps, tiers to display names. Per-feature failure states and cancellation; logout/account switch clears snapshot.
- Uses the existing client/session request infrastructure unchanged; no new login identity, retry on access denial, or game state mutations. Unauthorized, forbidden or rate-limited additional requests stop. No new stored credentials. Separate from local manual records.
- Community-documented endpoints, not an officially supported or approved third-party API. Live access has not been verified; it can fail or change. User consent is required separately. Only completed own-match rows are retained.

## 2.6.0 loadout and match history
- Own-account loadout read uses personalization v3, parses ActiveExpressions spray IDs and retains legacy v2 response shape compatibility.
- Two independently fetched recent history windows: all queues (10) and competitive (10). Merge competitive RR updates by match ID, request each distinct completed match's details once (maximum 20), and retain only current player's statistics and aggregate team outcome.
- Korean mode labels, map/agent, K/D/A, win/loss/draw, own/opponent team score and RR. Separate per-match detail error so partial results are not presented as confirmed statistics. Individual modes without a team score remain unscored.
- Unit fixtures cover v3 expressions, history filtering, RR merge, match score and identity checks, draws and unscored modes. No live server test or new authorization method.
