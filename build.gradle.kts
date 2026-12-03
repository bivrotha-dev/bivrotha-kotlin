plugins { kotlin("jvm") version "2.2.0"; `maven-publish` }

group = "net.bivrotha"
version = "0.1.0"

repositories { mavenCentral() }

// Zero runtime dependencies: only the JDK (java.net.http, java.nio) is used.
dependencies { testImplementation(kotlin("test")) }

kotlin { jvmToolchain(17) }
tasks.test { useJUnitPlatform() }
