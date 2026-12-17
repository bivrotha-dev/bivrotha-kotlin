# Changelog

All notable changes to this SDK. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow [semver](https://semver.org/) (see STABILITY.md).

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
