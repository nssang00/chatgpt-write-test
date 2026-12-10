# Official Ontong Daejeon integration review (2026-12-09)
## Requested behavior
Default to the same live merchant provider used by the official app. Do not substitute a public snapshot or an unrelated API and label it official.
## Verified by static inspection of user-provided APK version 6.4.6 (646)
- BuildConfig.BASE_URL: https://appapi.nmcs.co.kr/
- LocalLoveInterface: form-encoded POST appApi/searchMerchantList.do, distanceMerchantList.do, merchantDtl.do.
- MerchantActivity: name and distance queries both include values obtained from AppSharedPreferences for user ID, token and scomNo; the name request calls ConvertUtil.ConvertParamEnc, the observed distance request passes its map directly.
- NetworkApi: common names include siteNo, loginUserId, loginTokenId, scomNo.
- IntroActivity calls CreateKeyService.setEncryptKey. The service registers an encryption key and stores server-issued key sequence in preferences. ConvertUtil encrypts JSON for name search and decrypts applicable responses.
- Some form names in MerchantActivity are runtime-obfuscated. Exact names, external session issuance, whether anonymous queries are supported, server acceptance and current response fields remain unverified.
- StoreVo contains 23 fields including merchantNo, merchantNm, merchantAddr, merchantLat, merchantLng, merchantPhoneNo, merchantBizNm, merchantDistance, discountRate, custCashBagRate. Field declarations alone do not prove live data availability.
## Public evidence
- https://ontongdaejeoncard.kr/otdj/use directs users to the official app for merchant search.
- https://www.data.go.kr/data/15108279/openapi.do is a separate public KOMSCO card merchant API requiring an approved service key; NICE provider is listed. Coverage and equivalence to the official app are not verified.
## Implementation status
RC3.1 supports a build-time default authorized search gateway URL using the GitHub Actions repository variable ONTONG_SEARCH_ENDPOINT, without user setup on a fresh installation once a compatible endpoint is deployed. User override is optional. The default remains empty until that endpoint actually exists. No raw official app endpoint is configured. Current gateway protocol accepts only source=public-snapshot; it is not the official backend protocol. The app explicitly labels missing configuration and local fallback. Credentials must not be embedded in APK or repository.
No live requests to private merchant/authentication services were made. No third-party credentials, login/session tokens or encryption key material were acquired or stored. No payment features changed.
## Acceptance gate for an official integration
1. Obtain provider-approved external merchant API specification and legitimate authentication flow, including external-app authorization.
2. Validate a small authorized name/nearby/detail request and error/session expiry behavior; compare actual results with official app.
3. Implement provider-specific response mapping, pagination, credential handling, date/source semantics and failure UI. Exclude payment endpoints.
4. Test on Android with permitted access. Only then set the verified provider as default and label results official live.

## Additional manifest and activity review
Decoded the supplied APK manifest using JADX 1.5.7. Package kr.co.nmcs.daejeonpay. Exported IntroActivity is MAIN/LAUNCHER. Exported SchemeActivity receives app deep links and forwards to IntroActivity or the main UI; the inspected code calls startActivity and finish, not an authentication-result callback. No exported account authenticator or documented external login-result interface was identified in the manifest. This does not rule out an unpublished partner integration.
The prior direct connectivity check (run 48253833127) returned HTTP 200, resultCode 4200 for search without session and resultCode 9000 for incomplete distance search. No authenticated merchant request has been verified.
RC3.2 adds a user-initiated official-app launcher, with a clear disclosure that login and merchant lookup remain inside that official app. No session import, fake login form, access to private preferences, token sharing or new payment behavior. This is a fallback, NOT integrated authentication. The configured remote search contract remains unchanged.

## 2026-12-10: native SDK dependency and license review (P0 issue #48)
Re-examined the supplied original 6.4.6 APKS locally. The base has seven top-level classes*.dex and one additional asset dex; five shared libraries are in the ARM64 split. Used JADX 1.5.7 on classes5.dex for five targeted Java classes and readelf dynamic/symbol tables on the ARM64 libraries. No original APK, decompiled source, keys, licenses or credentials are committed.
- NSafer JNI library depends directly on four Android system libraries (libdl, liblog, libc, libm); no direct ELF NEEDED link to either DroidX library. This does not exclude Java or dynamic runtime dependencies.
- Java NSafer wrapper and native symbols both expose license initialization and product/date/host/IP configuration. Actual wrappers call license setup. Presence alone does not establish that the particular Ontong login call path requires a specific license or that a server checks it.
- CreateKeyService uses NFilter for protected key registration; SecurityKeyPadActivity constructs NFilter for protected input. NFilter resolves Android resources through its application context. Merely copying an ARM64 .so is not a complete integration.
- IntroActivity initializes DroidX through the library manager; Bengine exports security scanner functions. Runtime behavior not tested.
- JADX output contained decompilation warnings in SecurityKeyPadActivity (12) and IntroActivity (16); counts are warning-marker occurrences, not independently verified failed-method counts. readelf warned about malformed/out-of-range section metadata in Bengine; do not infer absence of additional functions from this inspection.
- Vendor description: https://isonesoft.com/mobileProduct/productnFilter.do ; public KISA reference: https://seed.kisa.or.kr/kisa/Board/121/detailView.do . A supported SDK distribution and app license terms are not available from those descriptions.
Decision: obtain the operator-supported authentication contract and licensed SDK/test environment before building a credential-handling client. No login attempts, SDK license testing, copying proprietary libraries into RC3, native binary modifications or session extraction performed. No evidence yet of external-app auth success or impossibility. RC3.2 unchanged; P0 remains open.
