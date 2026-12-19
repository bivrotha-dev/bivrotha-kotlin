# Changelog

All notable changes to this SDK. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow [semver](https://semver.org/) (see STABILITY.md).

## [Unreleased]

### Added

- `appId` constructor option (on Android pass `context.packageName`). Every request to the edge carries it as `X-Bivrotha-App`, so a public source that lists app ids accepts the app (EV-70). `Transport` gains a `post(url, body, headers)` overload that forwards it; a custom transport that only overrides the two-argument `post` drops the header.

## [0.4.0] - 2026-12-18

### Added

- Lookalikes: `lookalike(context, options)` (`POST /v1/lookalike`) and `lookalikeScore(seed)`
  (`POST /v1/lookalike/score`). Answers are aggregates over at least 50 neighbours; see
  docs/lookalikes.md. Scoring a known user (`accountId`/`userId`) needs a server secret key.
- `lookalike` / `lookalikeScore` send the visitor token (`setVisitorToken`) as `X-Bivrotha-Visitor`
  (through `Reader`'s headers overload).
- `BivrothaException.code` carries the edge's error code, e.g. 403 `server_only` when a public key
  names a known user without a visitor token.
- `RecommendRequest.candidates` and `Recommendations.removed` are covered by the shared conformance file.

## [0.3.0] - 2026-12-18

### Added

- `profile`, `preferences` / `setPreferences` / `clearPreferences` (via the new `Requester`), and `maxAccountsPerDevice` (shared-device cap, default 3; the remote config value wins).
- `alias(previousId)` and `group(id, traits)`; after `group`, events carry `$group_id` (never the
  consent revoke notice). Same event shapes as the browser SDK.
- `refreshConfig()` reads `GET /v1/sdk-config`; `enabled: false` is the remote kill switch: held
  and queued events are purged and nothing is tracked until a later config re-enables it.
- App lifecycle: `appOpened(cold)`, `appBackgrounded()` and `AppLifecycle` (no Android
  dependency; wire it to `ProcessLifecycleOwner`, see the README).
- `DATA_SAFETY.md`: what to declare in the Google Play data safety form.
- `recommend(RecommendRequest)` sends the one recommend body and returns `Recommendations` (`recId`, `strategy`, `fallback`, items with `reason` and catalog `fields`).
- Flags ruleset v2: `decision`, `value` and `traits` on `variant` (typed values, ordered rules, environments, schedules); `Flags.evaluate(Flag, FlagContext)`, `Condition`, `Rule`, `FlagDecision`. Exposure is deduped per flag, variant and subject. Pinned to the engine by `sdk/flags-v2-vectors.json`.

### Changed

- `recommend(candidateIds)` sends `subject` (not `subjectId`) and the edge's default purpose. The new body call works with consent but without personalization: it sends no subject and gets a non-personal answer (trending, then popular).

## [0.2.0] - 2026-12-17

### Added

- `screen`, `openUrl` (utm attribution), `setPushToken`, `setPersonalization`, `variant`, `features`, `recommend`, `refreshFlags`, `subjectId`, `Flags`, `uuidv7`, `attribution`.
- Optional `reader:` constructor parameter for read routes; `context.timezone`.
- Maven Central publishing as `com.bivrotha:bivrotha-kotlin` with sources and javadoc jars.

### Changed

- Maven group is `com.bivrotha` (the Kotlin package stays `net.bivrotha`).

### Fixed

- Events now carry `purposes: ["PURPOSE_ANALYTICS"]`. Without it the edge rejected every event with `400 invalid_envelope`, and because 4xx is permanent the queue dropped them: 0.1.0 delivered nothing.
- Event ids are UUIDv7 (0.1.0 sent UUIDv4, which the edge rejects).

## [0.1.0]

First release.
