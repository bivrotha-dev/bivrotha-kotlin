# Bivrotha Kotlin SDK

Android and JVM client for Bivrotha: consent-gated events with a persisted offline queue. Zero runtime dependencies (JDK `HttpClient`).

## Install

Not on Maven Central yet. Build from the mirror:

```
git clone https://github.com/bivrotha-dev/bivrotha-kotlin && cd bivrotha-kotlin && gradle publishToMavenLocal
```

Then `implementation("net.bivrotha:bivrotha:0.1.0")` with `mavenLocal()`.

## Known issue in 0.1.0

Events are built without a `purposes` field and the edge rejects them with `400 invalid_envelope` ([K7](https://bivrotha.com/docs/known-issues#k7)). The consent handling below is correct; until a release lists the fix in the changelog, send events through your backend (see the [React Native quickstart](https://bivrotha.com/docs/quickstarts/react-native) for the pattern).

## Usage

```kotlin
import net.bivrotha.Bivrotha
import net.bivrotha.Consent

val bv = Bivrotha(propertyKey = "bvp_...", dir = context.filesDir)

bv.track("app_open", mapOf("source" to "push"))
bv.setConsent(Consent.GRANTED)     // feed the Play consent result here
bv.identify("u_123")
bv.flush()
bv.reset()                         // on sign-out
```

Constructor: `propertyKey`, `dir`, `endpoint = "https://edge.bivrotha.com"`, `batchSize = 20`, `maxQueue = 500`, `transport` (a `fun interface` you can fake in tests). Calls are synchronous; run them off the main thread.

## Consent lifecycle

- Starts `unknown`: events wait in memory only; nothing touches disk or network.
- `denied`: queued events are dropped.
- `granted`: the queue is persisted (it survives restarts) and sent in batches to `https://edge.bivrotha.com/v1/batch?k=<key>`.
- Leaving `granted`: storage and the anonymous id are purged, and only a `consent.revoke` notice is sent.

Feed your consent screen's result (and the platform's tracking-permission result) into `setConsent`. The public `bvp_` key needs no verified domain from a native app.

## Development

`cd sdk/kotlin && gradle test` (JDK 17). Tests include the shared `mobile-conformance.json` cases.

## Documentation

- [React Native quickstart](https://bivrotha.com/docs/quickstarts/react-native)
- [Purposes and consent](https://bivrotha.com/docs/concepts/purposes)
- [SDK matrix](https://bivrotha.com/docs/sdks)
- [Known issues](https://bivrotha.com/docs/known-issues)
- Changelog: https://bivrotha.com/docs/changelog

## License

Apache-2.0.

This repository is a read-only mirror of the package in the Bivrotha monorepo. Open issues here; changes land upstream and sync automatically.
