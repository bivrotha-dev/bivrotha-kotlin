# Changelog

All notable changes to this SDK. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow [semver](https://semver.org/) (see STABILITY.md).

## [Unreleased]

### Removed

- **Breaking:** feature flags and experiments: `Flag`, `Rule`, `Condition`, `Variant`, `FlagContext`, `FlagDecision`, `Flags`, `decision`, `variant`, `value` and `refreshFlags`. The SDK no longer calls `GET /v1/flags` or sends `$exposure` by itself.

### Migration

- Read flags with your flag service's SDK or OpenFeature, using the account id (else the anonymous id) as the distinct id. `track` still accepts `$exposure`.

## [0.5.0] - 2026-12-22

The deprecation-notice period and the release-candidate week were waived for this pre-1.0 release; see Migration.

### Added

- Identifier helpers (shared vectors, `identifierHelpers`): `Identifiers`: `normalizeEmail`, `normalizePhone`, `hashIdentifier`, `scrubPii`.

### Fixed

- The campaign of the link that opened the app (`openUrl`) is kept in the context of the first session; it was cleared as the session was created.

### Added

- Signed envelopes (IN-P22): `sendEnvelopes(ingestUrl, secret, envelopes)` posts 1 to 100 envelopes to a connector source, signed like a webhook (`X-Bivrotha-Signature: t=<unix>,v1=<hex hmac-sha256 of "<t>.<body>">`), and returns one `EnvelopeResult` per envelope in request order; a refused request throws `BivrothaException` (`too_many` for an empty or oversized batch, without a request). `signWebhook` and `verifyWebhook` (constant-time, any `v1` of a rotated header, 300 s tolerance) are the signature helpers. This is a server-side call: do not ship a source secret in an app. No new dependency.
- `Units.of(amount, unit)` (EV-54, F-P21): the `{amount, unit}` value of a schema field of type units (points, credits, tokens), beside `Money`; the unit is upper-cased and the amount is a decimal string the edge rounds to the unit's registered decimals.
- Flag rules: the `known` and `unknown` condition operators (MK-20) match like `exists` and `not_exists`; the shared vectors pin them.
- Exposure epoch (AJ-83): `Flag.epoch` (raised each time an experiment on the flag starts or resumes) is part of the exposure memory's key, so a new epoch sends each `$exposure` again.
- `savedSearches()`, `saveSearch(id, search)` and `removeSearch(id)` list, save and remove the visitor's saved searches (standing queries, MK-43, `/v1/profiles/{subject}/standing-queries`); alerts need consent.
- `SizeEntry` and `setSizes(sizes)` write the `sizes` preference (PF-72, PF-P40): an entry per garment domain and sizing system; unset `system`, `scale`, `width` and `length` are left out.
- Paging and blending (RC-50, RC-58): `RecommendRequest.paging`, `cursor` and `mix` (`RecommendMixEntry`: strategy, share, itemId, itemIds, segmentId); `Recommendations.nextCursor` and `mix` (`RecommendMixServed`), and `RecItem.strategy`. `recommendationPages(q)` is a lazy `Sequence` of every page of one list up to 1000 items. A request with a `cursor` leaves the subject out, as the cursor already belongs to one person.
- App life-cycle events (EV-48): `autoLifecycle` constructor option (default true). With `androidx.lifecycle:lifecycle-process` on the classpath (reached by reflection, no new dependency) the client registers a process lifecycle observer and sends `app_installed` / `app_updated {previous_version, previous_build}` (`trackInstallOrUpdate()`; the version is kept in `bvr_ver` once consent is granted), the cold `app_opened`, a warm one on each return to the foreground and `app_backgrounded`. Creating an `AppLifecycle` yourself switches the automatic one off; the cold `app_opened` is sent once per client. `HostInfo.detect()` reads the running Application's version and build when no Context is passed.
- `pushReceived(payload)` reports `push_received` and `pushOpened(payload, action)` reports `push_opened` then `app_opened {from: "push"}`, with the message, campaign and journey ids read from the notification data (the FCM data map, or a map holding it).
- A 429 `quota_exceeded` is never retried (OP-45): it is a `QuotaExceededException` (a `BivrothaException`, `retryable` false) exposing `meter`, `scope`, `limit`, `used`, `resetsAt` and `upgradeUrl`. The queue is kept and nothing is sent until `resetsAt`; one warning is logged. `rate_limited` is still retried.
- `RecReason.owner`: the followed owner behind a `followed_owner` reason (the `from_followed` strategy). `RecommendRequest.filters` and `rules` are sent as given, so the typed filters (ranges, `excludeOwners`, `createdSince`, `hasImage`) and a rule with `preference` need no new type.
- `appId` constructor option (on Android pass `context.packageName`). Every request to the edge carries it as `X-Bivrotha-App`, so a public source that lists app ids accepts the app (EV-70). `Transport` gains a `post(url, body, headers)` overload that forwards it; a custom transport that only overrides the two-argument `post` drops the header.
- `eventIdFrom(namespace, vararg parts)`: a deterministic UUIDv5 event id every SDK derives the same way, so a fact reported twice is one event (EV-18).
- Batches are sent in the wire form with `defaults` (EV-20): the fields every event of a flush shares (`purposes`, `consentRef`, and the common sub-keys of `subject`, `context`, `provenance`) are sent once, plus one batch-level `sentAt` stamped when the batch is sent, never when queued. The disk queue format is unchanged, so events queued by an older version are sent the same way. `toWireBatch(events, sentAt)` is public.
- W3C trace context (DX-107): `track(name, attrs, traceparent)` and the `traceparent` constructor option (a function, called once per event) attach a valid `traceparent` as the event's top-level field; an invalid one, or a throwing option, sends none. `validTraceparent(value)` is public.
- Typed app context (EV-21): events carry `context.surface`, `app` (name, version, build, namespace, `installSource`), `os`, `device`, `screen` (size, density and the current screen name), `network.type` (the `network` option) and `campaign` (from `openUrl` utm_*). The `host` option takes a `HostInfo`; `HostInfo.detect(context)` reads `android.os.Build` and, given the app's `Context`, the app facts and `DisplayMetrics` (by reflection, no Android dependency); on a plain JVM it sends the OS name and version only. No identifiers are read.
- Session id (EV-22): every event carries `context.sessionId`. The `sessionId` option hands in the host app's own id; otherwise the SDK keeps one and rolls it after `sessionTimeoutMs` (default 30 minutes) without an event, or the property's `sessionTimeoutSeconds` from `refreshConfig()` when set.

### Changed

- A secret key (`bvk_`) or management token (`bvpat_`) passed as the property key throws `BivrothaException` with code `secret_key_in_client`; a key that does not start with `bvp_` logs one warning, `propertyKey should start with bvp_`. The key is never printed. Docs and examples spell the keys `bvp_...` (public), `bvk_...` (secret) and `bvpat_...` (management).
- Feature-key examples use `features(["affinity:*", "intent"])` and a result like `{ "affinity:commerce.fashion": 0.7, intent: 2 }` instead of `interest.*`, which the edge never served. Glob rule: `*` matches any run of characters, including `/`, `.` and `:`.

### Migration

- Nothing to change for correct keys: a public key (`bvp_...`) is accepted as before. If you pass a secret key (`bvk_`) or management token (`bvpat_`) as the property key, replace it with the public key.
- If you read feature keys by `interest.*`, use `affinity:*` (the edge never served `interest.*`).

## [0.4.1] - 2026-12-19

### Added

- `recommendations(q)` is the documented name of the full-response call (`recommend(q)` stays); `recommend(candidateIds)` returns `recommendations(...).items`.
- `Recommendations` carries `variant` and `personalized`.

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
