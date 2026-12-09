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
