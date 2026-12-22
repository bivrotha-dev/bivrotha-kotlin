plugins { kotlin("jvm") version "2.2.0"; `maven-publish`; signing }

// Kotlin sources keep the net.bivrotha package; the Maven coordinates use the verified com.bivrotha namespace.
group = "com.bivrotha"
version = "0.5.0"

repositories { mavenCentral() }

// Zero runtime dependencies: only the JDK (java.net.http, java.nio) is used.
dependencies { testImplementation(kotlin("test")) }

kotlin { jvmToolchain(17) }
java { withSourcesJar(); withJavadocJar() }
tasks.test { useJUnitPlatform() }

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "bivrotha-kotlin"
            from(components["java"])
            pom {
                name.set("Bivrotha Kotlin SDK")
                description.set("Consent-first Bivrotha client for Android and the JVM: offline queue, flags, profile and recommendations.")
                url.set("https://github.com/bivrotha-dev/bivrotha-kotlin")
                licenses { license { name.set("Apache-2.0"); url.set("https://www.apache.org/licenses/LICENSE-2.0") } }
                developers { developer { id.set("bivrotha"); name.set("Bivrotha"); email.set("sdk@bivrotha.com") } }
                scm { url.set("https://github.com/bivrotha-dev/bivrotha-kotlin"); connection.set("scm:git:https://github.com/bivrotha-dev/bivrotha-kotlin.git") }
            }
        }
    }
    // CI zips this directory and uploads it to the Central Portal (tools/sdk-ci/kotlin.yml).
    repositories { maven { name = "staging"; url = uri(layout.buildDirectory.dir("staging")) } }
}

signing {
    val key = System.getenv("SIGNING_KEY")
    if (key != null) {
        useInMemoryPgpKeys(key, System.getenv("SIGNING_PASSWORD"))
        sign(publishing.publications["maven"])
    }
}
