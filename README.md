# Bivrotha Kotlin SDK

Consent-first event collection for Android and the JVM. Zero runtime dependencies (JDK
`java.net.http` only, Android API 26+ via desugaring or a custom `Transport`/`Reader`), an offline
file queue, screen and deep-link events, push-token capture, profile features and
recommendations.

## Install

Not on Maven Central yet. Build and install locally from the mirror:

```
git clone https://github.com/bivrotha-dev/bivrotha-kotlin && cd bivrotha-kotlin && gradle publishToMavenLocal
```

```kotlin
// build.gradle.kts, with mavenLocal() in your repositories
implementation("com.bivrotha:bivrotha-kotlin:0.5.0") // package net.bivrotha
```

## Quick start

```kotlin
import net.bivrotha.*

val bvr = Bivrotha("bvp_...", File(context.filesDir, "bivrotha"))

bvr.setConsent(Consent.GRANTED)       // from your consent screen / UMP result; DENIED drops and purges
bvr.setPersonalization(true)          // features, recommendations

bvr.track("listing_viewed", mapOf("listingId" to "l_1"))
bvr.screen("Cart")
bvr.identify("acct_123")
intent.data?.let { bvr.openUrl(it.toString()) } // utm_* attribution only
bvr.setPushToken(fcmToken)

val interests = bvr.features(listOf("affinity:*", "intent"))
val ranked = bvr.recommend(listOf("l_1", "l_2"), limit = 2)
// The one recommend body (docs/recommendations.md). Non-personal until personalization is on.
val recs = bvr.recommend(RecommendRequest(slot = "home", strategy = "for_you"))
// One list in pages (up to 1000 items), or 2 to 5 strategies blended; item.strategy names the component:
for (page in bvr.recommendationPages(RecommendRequest(slot = "grid", limit = 20))) render(page.items)
bvr.recommend(RecommendRequest(slot = "home", mix = listOf(RecommendMixEntry("for_you", 3.0), RecommendMixEntry("newest", 1.0))))
// recs.recId goes on recommendation_shown / clicked; items carry id, score, reason, fields
```

### Lifecycle, groups and the kill switch

With `androidx.lifecycle:lifecycle-process` in your app and `autoLifecycle` (default true) the client wires
the process lifecycle itself and sends `app_installed` / `app_updated {previous_version, previous_build}` (from
`PackageInfo`, kept in `dir` once consent is granted), the cold `app_opened`, a warm one on each foreground and
`app_backgrounded`; the snippet below is then not needed. `autoLifecycle = false` turns it all off; creating an
`AppLifecycle` yourself replaces the automatic wiring.

```kotlin
bvr.pushReceived(remoteMessage.data)                  // push_received
bvr.pushOpened(intent.extras.toMap(), action = null)  // push_opened, then app_opened {from: "push"}
```

Both return false and send nothing for a notification Bivrotha did not send.

```kotlin
val life = AppLifecycle(bvr) // app_opened (cold, then each foreground) / app_backgrounded + flush
ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
    override fun onStart(owner: LifecycleOwner) = life.onForeground()
    override fun onStop(owner: LifecycleOwner) = life.onBackground()
})
bvr.group("org_9", mapOf("plan" to "pro")) // later events carry $group_id
bvr.alias(previousAnonId)
bvr.refreshConfig() // enabled: false in the property's SDK config stops all tracking
```

Play data safety: see [DATA_SAFETY.md](DATA_SAFETY.md).

Calls do blocking I/O: run them off the main thread (`Dispatchers.IO`). Call `flush()` from
`onStop`. Behaviour (consent states, at-least-once batches, UUIDv7 ids, fail-closed personalization)
matches every other mobile SDK.

## Develop

```sh
cd sdk/kotlin && gradle test   # JDK 17; includes the mobile cases of the shared sdk/conformance.json
```

## Profile, preferences and shared devices

| Call                                                            | Edge route                               | Notes                                                                                         |
| --------------------------------------------------------------- | ---------------------------------------- | --------------------------------------------------------------------------------------------- |
| `profile(include, keys, explain)`                               | `GET /v1/profiles/{subject}`             | null without personalization consent                                                          |
| `preferences()`, `setPreferences(values)`, `setSizes(sizes)`, `clearPreferences()` | `/v1/profiles/{subject}/preferences`     | analytics consent is enough; uses `requester`                                                 |
| `savedSearches()`, `saveSearch(id, search)`, `removeSearch(id)` | `/v1/profiles/{subject}/standing-queries` | saved searches (MK-43); analytics consent is enough; uses `requester` |
| `messages(limit)`, `markRead(ids)`                              | `/v1/profiles/{subject}/messages[/read]` | in-app journey messages; analytics consent is enough                                          |
| `maxAccountsPerDevice` (default 3)                              |                                          | an account past the cap gets a fresh anonymous id; the remote config value wins               |
| `appId` (default none; on Android pass `context.packageName`)   |                                          | sent as `X-Bivrotha-App` on every request; a public source that lists app ids accepts the app |

## Event ids, batches, trace and context

```kotlin
val id = eventIdFrom("orders", "shop-1", "o-1") // same facts, same id, in every SDK (EV-18)

val bvr = Bivrotha(
    "bvp_...", filesDir,
    host = HostInfo.detect(applicationContext),      // surface, app, os, device, screen (EV-21); no identifiers
    network = { "wifi" },                            // context.network.type: wifi, cellular, ethernet, offline, other
    traceparent = { tracer.currentTraceparent() },   // W3C trace context (DX-107); invalid values are not sent
    sessionId = null,                                // or { hostSessionId } to send your own (EV-22)
    sessionTimeoutMs = 30 * 60_000L,                 // the property's sessionTimeoutSeconds (refreshConfig) wins
)
bvr.track("checkout", mapOf("total" to 12), traceparent = "00-<trace id>-<parent id>-01") // per event wins
```

- `eventIdFrom(namespace, vararg parts)` is a UUIDv5; use it as the event id of a fact other systems also report.
- A flush sends `{"events": [...], "defaults": {...}}` (EV-20): fields shared by every event are in `defaults` once, with one `sentAt` stamped when the batch is sent. `toWireBatch(events, sentAt)` builds it; the disk queue keeps plain events.
- `validTraceparent(value)` returns the value when it is valid W3C trace context, else null.
- `sendEnvelopes(ingestUrl, secret, envelopes)` (server-side: a source secret does not belong in an app) posts 1 to 100 signed envelopes to a connector source and returns one `EnvelopeResult` per envelope in request order (`lane` is `"anonymous"` when the consent lane did not profile a single envelope). A refused request throws `BivrothaException` (`bad_signature`, `too_many`). `signWebhook(secret, body, unixSeconds)` and `verifyWebhook(secret, body, header, toleranceSeconds, nowSeconds)` are the `X-Bivrotha-Signature` helpers (`t=<unix>,v1=<hex hmac-sha256 of "<t>.<body>">`; constant-time compare).
- `HostInfo` fills `context.surface`, `app` (including `installSource`), `os`, `device` and `screen`; build one by hand for another host.
- Every event carries `context.sessionId`; it rolls after the inactivity timeout.

## Lookalikes

```kotlin
val out = bv.lookalike(mapOf("localHour" to 21))               // anonymous, context-only
bv.setVisitorToken(tokenFromYourServer)                          // rides in X-Bivrotha-Visitor
val s = bv.lookalikeScore("best_customers", mapOf("subject" to mapOf("accountId" to "u_9")))
```

A public key naming a known user without a valid visitor token throws `BivrothaException` with
`status == 403` and `code == "server_only"`. A custom `Reader` must override the headers overload
to forward the token.

A 429 `quota_exceeded` is a `QuotaExceededException` (a `BivrothaException`, never retryable) with `meter`,
`scope` (`plan` or `dev_allowance`), `limit`, `used`, `resetsAt` and `upgradeUrl`. The queue is kept and
nothing is sent until `resetsAt`.

## Compatibility and support

- Feature support across every SDK: [SDK support matrix](SUPPORT-MATRIX.md). Every SDK runs the one shared conformance file (`sdk/conformance.json`, `testdata/conformance.json` in this repo): consent gating, batching, retries, UUIDv7 ids, purposes.
- Versioning: semver. Before 1.0 a minor release may change the API and says so in `CHANGELOG.md`; see the [stability promise](STABILITY.md).
- This repository is a read-only mirror of the SDK in the Bivrotha monorepo. Open issues [here](https://github.com/bivrotha-dev/bivrotha-kotlin/issues/new?template=sdk.yml); changes land upstream and sync automatically.
