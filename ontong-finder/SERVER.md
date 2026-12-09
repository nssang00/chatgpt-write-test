# Server search RC3
RC3 has an optional HTTPS search endpoint and local fallback. No endpoint is configured by default. It does NOT call the payment app backend or represent real-time official eligibility.
The included search_server.py serves a read-only SQLite public snapshot. Run it behind an HTTPS reverse proxy with connection and request limits:
  python search_server.py --db /path/to/merchants.sqlite --host 127.0.0.1 --port 8080
Configure reverse proxy to forward POST /v1/search, GET /health; disable request-body logging, set body/connection/rate limits. Replace the database atomically with a validated newer public snapshot. Do not expose the database file itself.
App → 데이터 → 서버 검색 주소 설정 → https://your-server.example/v1/search. Leaving blank disables remote queries. The app sends search text, filters and optionally current position/map bounds to the configured server, not account or payment details. Favorites stay local. Failures and older snapshots fall back to local. Server source is labelled public snapshot.
Official API investigation:
- private app's search/distance/detail interfaces exist, but no documented external authentication/authorization or successful live response has been established.
- https://www.data.go.kr/data/15108279/openapi.do : publicly documented KOMSCO card merchant API, includes operator/provider codes and merchant details. Requires an approved service key; Daejeon/NICE coverage and current eligibility must be tested before using it. Never embed credentials in APK or repository. Official API adapter is not implemented until approved spec and actual response are available.
- https://www.data.go.kr/data/15098064/openapi.do : application list, not current eligibility.
- https://www.data.go.kr/data/15178402/fileData.do : public merchant snapshot currently used.
Test locally: python -m unittest -v test_db test_search_server
The CI seed build uses the already verified RC2 artifact and is not a new data collection. The normal public build still downloads fresh public data. No publicly hosted search server is deployed by this commit.


## RC3.1 build-time default
Set repository variable `ONTONG_SEARCH_ENDPOINT` to an actually deployed, authorized HTTPS gateway conforming to the existing public-snapshot /v1/search contract. Empty is intentionally unconfigured. A fresh installation uses the compiled default without a manual URL; existing explicit overrides can restore it in settings. This does not establish official API connectivity. See OFFICIAL_API_REVIEW.md.
