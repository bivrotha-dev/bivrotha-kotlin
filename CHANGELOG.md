# Changelog

All notable changes to this SDK. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow [semver](https://semver.org/) (see STABILITY.md).

## [Unreleased]

### Added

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
