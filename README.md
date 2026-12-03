# Bivrotha Kotlin SDK

Zero runtime dependencies (JDK only). Tests run under Gradle with JDK 17 and include the shared
`mobile-conformance.json` cases.

```sh
make test-kotlin                      # from the repo root
# or directly:
export JAVA_HOME=/opt/homebrew/opt/openjdk@17   # brew's openjdk@17 is keg-only, so it is not on PATH
cd sdk/kotlin && gradle test
```

CI runs the same thing in the `kotlin` job (`actions/setup-java` 17 + `gradle test`).
